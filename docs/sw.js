const CACHE = 'nobetci-v13';
const ASSETS = ['./', './index.html', './manifest.webmanifest', './icon-192.png', './icon-512.png'];

self.addEventListener('install', function (e) {
  e.waitUntil(
    caches.open(CACHE).then(function (c) {
      return c.addAll(ASSETS.map(function (u) { return new Request(u, { cache: 'reload' }); })).catch(function () {});
    })
  );
  self.skipWaiting();
});

self.addEventListener('activate', function (e) {
  e.waitUntil(
    caches.keys().then(function (keys) {
      return Promise.all(
        keys.filter(function (k) { return k !== CACHE; }).map(function (k) { return caches.delete(k); })
      );
    }).then(function () {
      return self.clients.matchAll({ type: 'window' });
    }).then(function (cs) {
      cs.forEach(function (c) { c.postMessage({ type: 'sw-updated', cache: CACHE }); });
    })
  );
  self.clients.claim();
});

// Sayfa (HTML) istekleri: network-first -> her acilista taze surum.
// Diger yerel dosyalar (ikon, manifest): stale-while-revalidate.
self.addEventListener('fetch', function (e) {
  if (e.request.method !== 'GET') { return; }
  var url = new URL(e.request.url);
  if (url.hostname.indexOf('ntfy.sh') !== -1) { return; }
  if (url.origin !== self.location.origin) { return; }

  var isPage = e.request.mode === 'navigate' ||
    url.pathname === '/' ||
    url.pathname.slice(-1) === '/' ||
    /\/index\.html$/i.test(url.pathname);

  if (isPage) {
    e.respondWith(
      fetch(e.request, { cache: 'no-store' }).then(function (res) {
        if (res && res.ok) {
          var copy = res.clone();
          caches.open(CACHE).then(function (c) { c.put(e.request, copy); }).catch(function () {});
        }
        return res;
      }).catch(function () {
        return caches.match(e.request).then(function (hit) {
          return hit || caches.match('./index.html');
        });
      })
    );
    return;
  }

  e.respondWith(
    caches.match(e.request).then(function (hit) {
      var net = fetch(e.request).then(function (res) {
        if (res && res.ok) {
          var copy = res.clone();
          caches.open(CACHE).then(function (c) { c.put(e.request, copy); }).catch(function () {});
        }
        return res;
      }).catch(function () {
        return hit || Response.error();
      });
      return hit || net;
    })
  );
});

// Cevrimdisi kuyruk: baglanti gelince sayfaya haber ver.
self.addEventListener('sync', function (e) {
  if (e.tag === 'nobetci-cmd') {
    e.waitUntil(
      self.clients.matchAll({ includeUncontrolled: true }).then(function (cs) {
        cs.forEach(function (c) { c.postMessage({ type: 'flush-queue' }); });
      })
    );
  }
});
