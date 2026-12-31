import { T, translatePage } from './i18n.js';
translatePage();
// Карта приёмников. Открывается внутри PWA (iframe) и приложения для Android (WebView).
// Настройка приходит после # и на сервер не попадает: {me:[lat,lon], at:адрес, added:[адреса], http:true, kiwi:true, f:{live,band,type}, app:'android'}.
import { bandText, distanceKm, fits, groupPoints, locator } from './core.js';

const L = window.L, $ = id => document.getElementById(id);
let opt = {};
try { opt = JSON.parse(decodeURIComponent(location.hash.slice(1) || '%7B%7D')); } catch { /* пустая настройка */ }
const added = new Set(opt.added ?? []);
const send = (act, url) => opt.app === 'android' ? location.href = `sdr3x://${act}?url=${encodeURIComponent(url)}` : parent.postMessage({ type: 'map', act, url }, location.origin);

const map = L.map('map', { worldCopyJump: true, minZoom: 2, maxZoom: 14 });
map.attributionControl.setPrefix('<a href="https://leafletjs.com" target="_blank" rel="noopener">Leaflet</a>');
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a>, <a href="https://www.receiverbook.de/" target="_blank" rel="noopener">receiverbook.de</a>' }).addTo(map);
opt.me ? map.setView(opt.me, 6) : map.setView([52, 25], 4);
if (opt.me) L.marker(opt.me, { icon: L.divIcon({ className: 'me', iconSize: [18, 18] }), interactive: false, zIndexOffset: 1000 }).bindTooltip(T('Вы'), { permanent: true, direction: 'right', offset: [9, 0], className: 'name' }).addTo(map);

const el = (tag, text, cls) => { const e = document.createElement(tag); if (text) e.textContent = text; if (cls) e.className = cls; return e; };
/** Карточка приёмника. Названия чужие, поэтому только textContent. */
function card(x) {
  const box = el('div', '', 'rx'), can = opt.http || x.url.startsWith('https:'), state = x.ok === 1 ? T('работает') : x.ok === 0 ? T('не отвечает') : '';
  const play = el('button', T('Слушать'), 'go'), add = el('button', added.has(x.url) ? T('✓ Добавлен') : T('Добавить'));
  add.disabled = !can || added.has(x.url); play.disabled = !can;
  add.onclick = () => { added.add(x.url); add.textContent = T('✓ Добавлен'); add.disabled = true; send('add', x.url); };
  play.onclick = () => send('play', x.url);
  box.append(el('b', x.name), el('small', [state, bandText(x.b), x.n && T`мест ${x.n}`, x.t ? 'KiwiSDR' : 'OpenWebRX', opt.me && T`${distanceKm(...opt.me, x.lat, x.lon)} км от вас`, locator(x.lat, x.lon), new URL(x.url).host, !can && T('только в программе для компьютера и на Android')].filter(Boolean).join(' · ')), play, add);
  return box;
}
function popup(items, at) {
  const box = el('div'); box.append(...items.map(card));
  L.popup({ maxWidth: 260, minWidth: 200, autoPanPadding: [12, 12] }).setLatLng(at).setContent(box).openOn(map);
}

let all = [];
const layer = L.layerGroup().addTo(map);
function draw() {
  const z = map.getZoom(), px = x => map.project([x.lat, x.lon], z);
  const view = map.getBounds().pad(0.3);
  layer.clearLayers();
  for (const g of groupPoints(all, px, 34)) {
    const at = L.latLng(g[0].lat, g[0].lon);
    if (!view.contains(at)) continue;
    const same = g.every(x => x.lat === g[0].lat && x.lon === g[0].lon), size = g.length > 1 ? 34 : 18;
    const m = L.marker(at, { title: g.length > 1 ? T`Приёмников: ${g.length}` : g[0].name, icon: L.divIcon({ className: (g.length > 1 ? 'group' : 'pin') + (g.every(x => x.ok === 0) ? ' off' : g.every(x => x.t) ? ' kiwi' : ''), html: g.length > 1 ? String(g.length) : '', iconSize: [size, size] }) });
    if (z >= 5 && (g.length === 1 || same || z >= 9)) m.bindTooltip(el('span', g.length > 1 ? T`${g[0].name} и ещё ${g.length - 1}` : g[0].name), { permanent: true, direction: 'right', offset: [size / 2, 0], className: 'name' });
    m.on('click', () => same || z >= map.getMaxZoom() ? popup(g, at) : map.fitBounds(L.latLngBounds(g.map(x => [x.lat, x.lon])), { padding: [50, 50], maxZoom: Math.max(z + 2, 9) }));
    m.addTo(layer);
  }
}
map.on('moveend', draw);

fetch('receivers2.json').then(r => r.ok ? r.json() : Promise.reject(r.status)).then(j => {
  // версии до 2.0 не умеют KiwiSDR
  all = j.receivers.filter(x => (opt.kiwi || !x.t) && (fits(x, opt.f) || x.url === opt.at)); $('msg').textContent = ''; draw();
  const x = opt.at && all.find(x => x.url === opt.at);
  if (x) { map.setView([x.lat, x.lon], 9, { animate: false }); popup(all.filter(y => y.lat === x.lat && y.lon === x.lon).sort((a, b) => (b === x) - (a === x)), [x.lat, x.lon]); }
}).catch(() => { $('msg').textContent = T('Не удалось загрузить список приёмников'); });
