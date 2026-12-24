'use strict';
/*
 * PWA komut kuyrugu + zorunlu imza testleri.
 * Test edilen kod docs/index.html icinden cikarilir (uretimle ayni kaynak).
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const nodeCrypto = require('node:crypto');

const htmlPath = path.join(__dirname, '..', '..', 'docs', 'index.html');
const html = fs.readFileSync(htmlPath, 'utf8');
const start = html.indexOf('/* ---- komut imzasi');
const end = html.indexOf("window.addEventListener('online'");
assert.ok(start > 0 && end > start, 'komut imzasi/kuyruk blogu bulunamadi: index.html degismis olabilir');
const block = html.slice(start, end);
assert.ok(block.includes('async function flushQueue'), 'flushQueue blogu eksik');

function makeSandbox() {
  const store = new Map();
  const hints = { textContent: '' };
  const requests = [];
  let fetchImpl = async () => ({ status: 200, ok: true });
  const sandbox = {
    console,
    Date,
    JSON,
    Object,
    Array,
    Math,
    Error,
    Promise,
    String,
    Number,
    Uint8Array,
    TextEncoder,
    setTimeout: () => 0,
    setInterval: () => 0,
    poll: () => {},
    server: () => 'https://ntfy.adminforge.de',
    topic: () => 'ornek-konu',
    localStorage: {
      getItem: k => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => store.set(k, String(v)),
      removeItem: k => store.delete(k),
    },
    navigator: { onLine: true },
    crypto: globalThis.crypto,
    window: { crypto: globalThis.crypto, addEventListener: () => {} },
    $: sel => {
      if (sel === '#recHint') return hints;
      return { textContent: '' };
    },
    fetch: async (url, opts) => {
      requests.push({ url, opts });
      return fetchImpl(url, opts);
    },
  };
  sandbox.globalThis = sandbox;
  const code = block + `
;globalThis.__t = { QUEUE_SAFE, QUEUE_TTL_MS, CMD_KEY_MIN, cmdKey, cmdCanon,
  signCmd, cmdQueue, saveQueue, queueCmd, flushQueue };
`;
  vm.runInNewContext(code, sandbox, { filename: 'docs/index.html (queue block)' });
  return {
    t: sandbox.__t,
    store,
    hints,
    requests,
    setFetch: fn => { fetchImpl = fn; },
  };
}

test('QUEUE_SAFE yalnizca salt-okunur stat/diag icerir; foto/byd/park/rec/live kuyruga girmez', async () => {
  const s = makeSandbox();
  assert.deepEqual(Object.keys(s.t.QUEUE_SAFE).sort(), ['diag', 'stat']);
  assert.equal(s.t.QUEUE_SAFE.foto, undefined);
  for (const obj of [
    { cmd: 'foto', cam: 'On' },
    { cmd: 'byd', action: 'lock' },
    { cmd: 'byd', action: 'locate' },
    { cmd: 'park', on: true },
    { cmd: 'dash', on: true },
    { cmd: 'rec', cam: 'On', sec: 15 },
    { cmd: 'live', cam: 'all', sec: 30 },
    { cmd: 'clear', what: 'all', hours: 0 },
    { cmd: 'update' },
  ]) {
    s.t.queueCmd(obj);
  }
  assert.equal(s.t.cmdQueue().length, 0);
  s.t.queueCmd({ cmd: 'stat' });
  s.t.queueCmd({ cmd: 'diag' });
  assert.equal(s.t.cmdQueue().length, 2);
});

test('ayni komutun tekrari kuyruga ikinci kez eklenmez', () => {
  const s = makeSandbox();
  s.t.queueCmd({ cmd: 'stat' });
  s.t.queueCmd({ cmd: 'stat' });
  s.t.queueCmd({ cmd: 'diag' });
  s.t.queueCmd({ cmd: 'diag' });
  assert.equal(s.t.cmdQueue().length, 2);
});

test('komut anahtari yoksa veya kisa ise imza atilmaz (imzasiz komut YOK)', async () => {
  const s = makeSandbox();
  await assert.rejects(() => s.t.signCmd({ cmd: 'stat' }), /ayarlı değil/);
  s.store.set('pwa_cmdkey', 'kisa');
  await assert.rejects(() => s.t.signCmd({ cmd: 'stat' }), /en az 16/);
  s.store.set('pwa_cmdkey', 'a'.repeat(15));
  await assert.rejects(() => s.t.signCmd({ cmd: 'stat' }), /en az 16/);
});

test('imzali komut cid/ts/nonce/sig uretir ve HMAC-SHA256 dogrulanir', async () => {
  const s = makeSandbox();
  const key = '0123456789abcdef0123456789abcdef';
  s.store.set('pwa_cmdkey', key);
  const o = await s.t.signCmd({ cmd: 'stat' });
  assert.match(o.cid, /^[0-9a-f]{32}$/);
  assert.match(o.nonce, /^[0-9a-f]{24}$/);
  assert.match(o.sig, /^[0-9a-f]{64}$/);
  assert.ok(Math.abs(Math.floor(Date.now() / 1000) - o.ts) <= 2);
  const msg = o.ts + '|' + o.nonce + '|' + s.t.cmdCanon(o);
  const expect = nodeCrypto.createHmac('sha256', key).update(msg).digest('hex');
  assert.equal(o.sig, expect);
  const o2 = await s.t.signCmd({ cmd: 'stat' });
  assert.notEqual(o2.nonce, o.nonce);
  assert.notEqual(o2.cid, o.cid);
});

test('suresi gecmis kuyruk komutu gonderilmez ve kullaniciya acikca soylenir', async () => {
  const s = makeSandbox();
  s.store.set('pwa_cmdkey', '0123456789abcdef0123456789abcdef');
  const now = Date.now();
  s.t.saveQueue([
    { obj: { cmd: 'stat' }, t: now - s.t.QUEUE_TTL_MS - 1000 },
    { obj: { cmd: 'stat' }, t: now - 11 * 60 * 1000 },
    { obj: { cmd: 'diag' }, t: now },
  ]);
  await s.t.flushQueue();
  assert.equal(s.requests.length, 1, 'yalnizca taze komut gonderilmeli');
  const sent = JSON.parse(s.requests[0].opts.body);
  assert.equal(sent.cmd, 'diag');
  assert.match(s.hints.textContent, /Süresi geçen 2 kuyruk komutu gönderilmedi/);
  assert.equal(s.t.cmdQueue().length, 0);
});

test('eski/uygunsuz kuyruk kayitlari (foto/byd/park) imzalanip gonderilmez', async () => {
  const s = makeSandbox();
  s.store.set('pwa_cmdkey', '0123456789abcdef0123456789abcdef');
  const now = Date.now();
  s.t.saveQueue([
    { obj: { cmd: 'foto', cam: 'On' }, t: now },
    { obj: { cmd: 'byd', action: 'unlock' }, t: now },
    { obj: { cmd: 'park', on: true }, t: now },
    { t: now },
  ]);
  await s.t.flushQueue();
  assert.equal(s.requests.length, 0);
  assert.equal(s.t.cmdQueue().length, 0);
  assert.match(s.hints.textContent, /Güvenlik gereği 4 uygun olmayan kuyruk komutu düşürüldü/);
});

test('anahtar yokken kuyruktaki taze komut gonderilmez, imza hatasi bildirilir', async () => {
  const s = makeSandbox();
  s.t.saveQueue([{ obj: { cmd: 'stat' }, t: Date.now() }]);
  await s.t.flushQueue();
  assert.equal(s.requests.length, 0);
  assert.match(s.hints.textContent, /imzalanamadı/);
  assert.equal(s.t.cmdQueue().length, 0);
});

test('basarili gonderimde imzali govde yollar, kuyruk bosalir, bilgi verilir', async () => {
  const s = makeSandbox();
  const key = '0123456789abcdef0123456789abcdef';
  s.store.set('pwa_cmdkey', key);
  const now = Date.now();
  s.t.saveQueue([
    { obj: { cmd: 'stat' }, t: now },
    { obj: { cmd: 'diag' }, t: now },
  ]);
  await s.t.flushQueue();
  assert.equal(s.requests.length, 2);
  for (const r of s.requests) {
    assert.equal(r.url, 'https://ntfy.adminforge.de/ornek-konu-c');
    const b = JSON.parse(r.opts.body);
    const msg = b.ts + '|' + b.nonce + '|' + s.t.cmdCanon(b);
    const expect = nodeCrypto.createHmac('sha256', key).update(msg).digest('hex');
    assert.equal(b.sig, expect);
    assert.match(b.cid, /^[0-9a-f]{32}$/);
  }
  assert.equal(s.t.cmdQueue().length, 0);
  assert.match(s.hints.textContent, /Bekleyen 2 komut gönderildi/);
});

test('sunucu 429 verirse komut kuyrukta kalir (sonradan kaybolmaz)', async () => {
  const s = makeSandbox();
  s.store.set('pwa_cmdkey', '0123456789abcdef0123456789abcdef');
  s.t.saveQueue([{ obj: { cmd: 'stat' }, t: Date.now() }]);
  s.setFetch(async () => ({ status: 429, ok: false }));
  await s.t.flushQueue();
  assert.equal(s.requests.length, 1);
  assert.equal(s.t.cmdQueue().length, 1);
});
