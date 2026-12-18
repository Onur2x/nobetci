#!/usr/bin/env node
/*
 * CI guard: depoya imza anahtari/parolasi veya eski sabit sirlar girerse FAIL.
 * Kullanim: node tools/ci_guard.cjs   (depo kokunden)
 */
'use strict';
const { execFileSync } = require('child_process');
const fs = require('fs');

let failed = false;
function fail(msg) { console.error('GUARD FAIL: ' + msg); failed = true; }

let tracked = [];
try {
  tracked = execFileSync('git', ['ls-files', '-z'], { encoding: 'utf8' })
    .split('\0').filter(Boolean);
} catch (e) {
  fail('git ls-files calistirilamadi: ' + e.message);
}

const forbiddenTracked = [
  /(^|\/)keystore\//i,
  /\.jks$/i, /\.keystore$/i, /\.p12$/i,
  /(^|\/)signing\.properties$/i,
  /(^|\/)local\.properties$/i,
  /(^|\/)dist\/.*\.(apk|idsig|aab)$/i,
  /\.(apk|aab)$/i,
];
for (const f of tracked) {
  if (forbiddenTracked.some(re => re.test(f))) {
    fail('takip edilen yasak dosya: ' + f + ' (git rm --cached ile depodan cikarin)');
  }
}

// Eski ifsa olmus parola ve kaynakta sabit imza parolasi kaliplari.
const secretPatterns = [
  { re: /nobetci123/, name: 'eski sabit keystore parolasi' },
  { re: /\b(storePassword|keyPassword)\s*(=|\s)\s*["'][^"'$][^"']*["']/, name: 'sabit imza parolasi' },
  { re: /--(ks-pass|key-pass)\s+["']?pass:(?!\$)/, name: 'komut satirinda sabit imza parolasi' },
];
const skipExt = /\.(png|jpg|jpeg|gif|webp|ico|jar|so|dex|apk|jks|keystore|pdf|zip)$/i;
const selfPath = 'tools/ci_guard.cjs';
for (const f of tracked) {
  if (f === selfPath) continue; // guard kendi desenlerini icerir
  if (skipExt.test(f)) continue;
  if (/^nobetci_teknik_inceleme_ve_gelistirme_plani/i.test(f)) continue; // plan dokumanlari
  let txt;
  try {
    const st = fs.statSync(f);
    if (st.size > 2 * 1024 * 1024) continue;
    txt = fs.readFileSync(f, 'utf8');
  } catch (e) { continue; }
  for (const p of secretPatterns) {
    if (p.re.test(txt)) fail(f + ': ' + p.name + ' bulundu');
  }
}

if (failed) {
  console.error('Guvenlik guard basarisiz.');
  process.exit(1);
}
console.log('Guvenlik guard gecti (' + tracked.length + ' takipli dosya tarandi).');
