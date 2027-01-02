// Кэшируется только оболочка в /pwa/. Сначала сеть, чтобы обновления приходили сразу; без сети берём кэш.
const CACHE = 'sdr-pwa-23';
const FILES = ['./', 'app.js', 'core.js', 'lan.js', 'morse.js', 'look.js', 'i18n.js', 'en.js', 'worklet.js', 'style.css', 'manifest.webmanifest', 'icon-192.png', 'icon-512.png', 'hertz.svg', 'privacy.html', 'privacy.en.html', 'privacy.css', 'map.html', 'map.js', 'map.css', 'leaflet/leaflet.js', 'leaflet/leaflet.css'];
self.addEventListener('install', e => e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES)).then(() => self.skipWaiting())));
self.addEventListener('activate', e => e.waitUntil(caches.keys()
  .then(k => Promise.all(k.filter(n => n.startsWith('sdr-pwa-') && n !== CACHE).map(n => caches.delete(n))))
  .then(() => self.clients.claim())));
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET' || !e.request.url.startsWith(self.registration.scope)) return;
  if (e.request.url.endsWith('/version.json')) return; // только с сервера
  e.respondWith(fetch(e.request).then(r => {
    if (r.ok) { const c = r.clone(); e.waitUntil(caches.open(CACHE).then(k => k.put(e.request, c))); }
    return r;
  }).catch(async () => (await caches.match(e.request, { ignoreSearch: true })) ?? Response.error()));
});
self.addEventListener('notificationclick', e => {
  e.notification.close();
  const { freq, mod } = e.notification.data ?? {};
  e.waitUntil(self.clients.matchAll({ type: 'window' }).then(l => {
    const c = l.find(c => c.url.startsWith(self.registration.scope));
    if (!c) return self.clients.openWindow(`./?tune=${freq}&mod=${mod}`);
    c.postMessage({ type: 'tune', freq, mod });
    return c.focus();
  }));
});
