import fs from 'node:fs';
import * as i18n from '../www/i18n.js';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { Adpcm, ScanLogic, ActivityTracker, level, noiseLevel, nextStep } from '../www/core.js';
import * as Look from '../www/look.js';
const res = n => readFileSync(new URL(n, import.meta.url));

test('ADPCM совпадает с эталоном OpenWebRX', () => {
  const b = res('audio.bin'), c = new Adpcm(), out = [];
  for (let p = 0; p < b.length;) { const n = b.readInt32LE(p); p += 4; out.push(Buffer.from(c.stream(b.subarray(p, p + n)).buffer)); p += n; }
  const pcm = Buffer.concat(out);
  assert.ok(pcm.length > 20000);
  assert.ok(pcm.equals(res('audio.pcm')));
});
test('размер кадра водопада', () => assert.equal(new Adpcm().frame(new Uint8Array(1029)).length, 2058));
test('сканер держит и отпускает канал', () => {
  const s = new ScanLogic(3000), t = (a, b, now) => s.step(new Map([[1, a], [2, b]]), -60, now);
  assert.equal(t(-70, -70, 0), null); assert.equal(t(-70, -40, 200), null); assert.equal(t(-70, -40, 400), 2);
  assert.equal(t(-30, -40, 600), 2); assert.equal(t(-30, -70, 3500), 2); assert.equal(t(-30, -70, 3700), null);
  assert.equal(t(-30, -70, 3900), 1); s.skip();
  for (let i = 0; i < 5; i++) assert.equal(t(-30, -70, 4000 + i), null);
  t(-70, -70, 5000); t(-30, -70, 5200); assert.equal(t(-30, -70, 5400), 1);
});
test('лимит стоянки и приоритет', () => {
  const s = new ScanLogic(3000, 10000), t = (a, b, now, p) => s.step(new Map([[1, a], [2, b]]), -60, now, p);
  t(-30, -70, 0); assert.equal(t(-30, -70, 200), 1); assert.equal(t(-30, -70, 10000), 1);
  assert.equal(t(-30, -70, 10300), null); assert.equal(t(-30, -70, 10500), null);
  t(-30, -30, 10700); assert.equal(t(-30, -30, 10900), 2);
  t(-70, -30, 11100, 1); assert.equal(t(-30, -30, 11300, 1), 2); assert.equal(t(-30, -30, 11500, 1), 1);
});
test('журнал передач', () => {
  const st = [], en = [], k = new ActivityTracker(f => st.push(f), h => en.push(h)), t = (now, ...v) => k.step(new Map(v.map((x, i) => [i, x])), -60, now);
  t(0, -30, -70, -70, -70); assert.deepEqual(st, []); t(200, -30, -70, -70, -70); assert.deepEqual(st, [0]);
  t(1000, -25, -50, -70, -70); t(1200, -70, -70, -70, -70); t(5000, -70, -70, -70, -70);
  assert.deepEqual(en, [{ start: 0, end: 1000, freq: 0, peak: -25 }]);
  t(6000, -30, -30, -30, -30); t(6200, -30, -30, -30, -30); assert.equal(st.length, 1);
});
test('уровень канала', () => {
  const f = new Float32Array(2048).fill(-100); f[1024 + 523] = -40;
  assert.ok(Math.abs(level(f, 145500000, 145010000, 1920000) + 40) < 0.1);
  assert.ok(level(f, 145550000, 145010000, 1920000) < -85);
});
test('шум не зависит от сильных сигналов', () => {
  const f = new Float32Array(2048).fill(-100), a = noiseLevel(f, 145010000, 1920000);
  for (let i = 900; i < 1300; i++) f[i] = -20;
  assert.equal(noiseLevel(f, 145010000, 1920000), a);
  assert.ok(Math.abs(a - level(f, 144300000, 145010000, 1920000)) < 1);
});
test('шаг частоты', () => {
  assert.equal(nextStep(145500000, 12500, true), 145512500); assert.equal(nextStep(145500000, 12500, false), 145487500);
  assert.equal(nextStep(145501000, 12500, false), 145500000);
});

test('подборки читаемы', () => {
  assert.equal(Look.PRESETS.length, 10);
  for (const { name, colors, palette } of Look.PRESETS) {
    const [bg, box, btn, text, accent] = colors;
    assert.equal(Look.encode(colors).length, 41); assert.ok(Look.PALETTES[palette], name);
    for (const on of [bg, box]) { assert.ok(Look.contrast(text, on) >= 7, name); assert.ok(Look.contrast(accent, on) >= 4.5, name); }
    assert.ok(Look.contrast(Look.ink(btn), btn) >= 4.5, name);
  }
  assert.equal(Look.parse(''), null); assert.equal(Look.parse('1 2 3 4 5 6'), null);
});
test('палитра и инверсия водопада', () => {
  const srv = [0x000000, 0xff0000];
  assert.deepEqual(Look.waterfallColors(0, false, srv), { colors: srv, empty: 0 });
  assert.deepEqual(Look.waterfallColors(0, true, srv), { colors: [0xffffff, 0x00ffff], empty: 0xffffff });
  const bw = Look.waterfallColors(5, false, srv).colors;
  assert.equal(bw.length, 256); assert.equal(bw[255], 0xffffff); assert.ok(bw.every(c => (c & 255) === c >> 16));
});
test('масштаб', () => {
  assert.equal(Look.sliderToZoom(0), 1); assert.ok(Math.abs(Look.zoomToSlider(Look.sliderToZoom(37)) - 37) < 1e-9);
  assert.ok(1920000 / Look.ZOOM_MAX < 12500);
});
test('версия и список файлов', () => {
  assert.equal(JSON.parse(res('../www/version.json')).version, Look.VERSION);
  const sw = String(res('../www/sw.js'));
  for (const f of ['app.js', 'core.js', 'look.js', 'worklet.js', 'style.css']) assert.ok(sw.includes(`'${f}'`), f);
});

const core = await import('../www/core.js');
test('адрес и ссылка с настройкой', () => {
  assert.deepEqual(core.parseLink(' https://sdr.example.org/#freq=7112000,mod=lsb,sql=-150 '), { url: 'https://sdr.example.org/', freq: 7112000, mod: 'lsb' });
  assert.deepEqual(core.parseLink('h.ru:8073/sdr'), { url: 'https://h.ru:8073/sdr/', freq: 0, mod: null });
  assert.equal(core.parseLink('https://u:p@h.ru/').url, 'https://h.ru/');
  for (const bad of ['', 'ftp://h.ru', 'не адрес', 'javascript://x']) assert.equal(core.parseLink(bad), null, bad);
});
test('диапазоны', () => {
  const p = [['a|1', 'Диапазон 40м / 6.6-7.6 MHz'], ['b|1', '2м 144-146 МГц'], ['c|1', 'Один 144,5–145 MHz'], ['c|2', '70 см']].map(([id, name]) => ({ id, name }));
  assert.deepEqual(core.rangeFromName(p[0].name), [6600000, 7600000]); assert.equal(core.rangeFromName('70 см'), null);
  assert.equal(core.profileFor(p, {}, 7112000), 'a|1');
  assert.equal(core.profileFor([p[2], p[3], p[1]], {}, 144800000), 'b|1'); // не мешает другим
  assert.equal(core.profileFor(p, { 'c|2': [430000000, 432000000] }, 431000000), 'c|2');
  assert.equal(core.profileFor(p, {}, 100000000), null);
  assert.ok(core.shared(p, 'c|1')); assert.ok(!core.shared(p, 'a|1'));
});
test('защита от бана за частую смену диапазона', () => {
  const g = new core.SwitchGuard(); let server = 0, last = -Infinity, now = 0, done = 0;
  for (let i = 0; i < 200; i++, now += 500) if (!g.wait(now)) { // счёт как на сервере
    g.used(now); done++; const add = 10 - (now - last) / 1000; last = now; server = add < 0 ? 0 : server + add; assert.ok(server < 30, String(server));
  }
  assert.ok(done > 5);
});
test('сканер по сетке', () => {
  const g = core.grid(145010000, 1920000, 12500);
  assert.ok(g.every(f => f % 12500 === 0)); assert.ok(g.includes(145500000)); assert.ok(g.length > 140 && g[0] > 144050000);
  assert.deepEqual(core.grid(1e8, 2e7, 1000), []);
  const f = new Float32Array(2048).fill(-90), at = hz => Math.round(1024 + (hz - 145010000) / 937.5);
  for (let i = at(145500000) - 8; i <= at(145500000) + 8; i++) f[i] = -40; // ЧМ шириной 15 кГц
  const lv = new Map(g.map(x => [x, core.level(f, x, 145010000, 1920000)]));
  assert.deepEqual([...core.peaks(lv, 12500, null)].filter(([, v]) => v > -60).map(([x]) => x), [145500000]);
  const five = core.grid(145010000, 1920000, 5000), l5 = new Map(five.map(x => [x, core.level(f, x, 145010000, 1920000, 2500)]));
  const hit = [...core.peaks(l5, 5000, null)].filter(([, v]) => v > -60).map(([x]) => x);
  assert.ok(hit.length === 1 && Math.abs(hit[0] - 145500000) <= 5000, String(hit));
});
test('сравнение версий', () => {
  assert.ok(Look.isNewer('2.3.2', '2.3.1') && Look.isNewer('2.10.0', '2.9.9') && Look.isNewer('3.0', '2.9.9'));
  assert.ok(!Look.isNewer('2.3.1', '2.3.2') && !Look.isNewer('2.3.2', '2.3.2'));
});
test('исключённые частоты сканера', () => {
  assert.ok(core.isDropped([145500000], 145500000) && core.isDropped([145500000], 145503000));
  assert.ok(!core.isDropped([145500000], 145512500) && !core.isDropped([], 145500000));
  const s = new ScanLogic(3000), all = new Map([[145500000, -40], [145600000, -40]]);
  s.step(all, -60, 0); assert.equal(s.step(all, -60, 100), 145500000);
  s.skip(); const left = new Map([...all].filter(([f]) => !core.isDropped([145500000], f)));
  for (let t = 200; t < 20000; t += 100) assert.notEqual(s.step(left, -60, t), 145500000);
  assert.equal(s.held, 145600000);
});
test('сжатие водопада и расстояние', () => {
  const f = new Float32Array(16384).fill(-90); f[9999] = -10;
  const s = core.shrink(f); assert.equal(s.length, 4096); assert.equal(s[2499], -10); assert.equal(core.shrink(s), s);
  assert.ok(Math.abs(core.distanceKm(55.75, 37.62, 54.92, 37.43) - 93) < 5);
  assert.equal(core.mhz(7112000), '7.1120'); assert.equal(core.mhz(7112050), '7.11205');
});
test('ложный пик в центре полосы', () => {
  const f = new Float32Array(16384).fill(-90); f.fill(-30, 8191, 8194);
  assert.ok(core.level(core.dropCenter(f, 2048000), 145000000, 145000000, 2048000) < -70);
  for (let i = 8192 - 60; i <= 8192 + 60; i++) f[i] = -40; // настоящая ЧМ в центре остаётся
  assert.ok(core.level(core.dropCenter(f, 2048000), 145000000, 145000000, 2048000) > -25);
});
test('инструкция по установке для каждой платформы', () => {
  const g = (ua, t) => core.installGuide(ua, t)[0], mac = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605 Version/18 Safari/605';
  assert.equal(g('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Safari'), 'iPhone и iPad'); assert.equal(g(mac, 5), 'iPhone и iPad'); assert.equal(g(mac), 'Mac, Safari');
  assert.equal(g('Linux; Android 14 Chrome/130 Mobile'), 'Android'); assert.equal(g('Android 14; Mobile; Firefox/130'), 'Android, Firefox');
  assert.equal(g('Windows NT 10.0 Chrome/130 Safari/537 Edg/130'), 'Компьютер, Edge'); assert.equal(g('Windows NT 10.0 Chrome/130 Safari/537'), 'Компьютер');
});
test('своё место и локатор', () => {
  assert.equal(core.locator(55.75, 37.62), 'KO85ts');
  assert.equal(core.locator(-33.87, 151.21), 'QF56od');
  for (const t of ['KO85ts', 'ko85TS', '55.75, 37.62', '55.75 37.62', '55,75 37,62']) { const [a, b] = core.parsePlace(t); assert.ok(Math.abs(a - 55.75) < .03 && Math.abs(b - 37.62) < .05, t); }
  assert.deepEqual(core.parsePlace('KO85'), [55.5, 37]);
  for (const t of ['', null, 'Город', 'ZZ99', 'KO8', '95, 10', '55.75']) assert.equal(core.parsePlace(t), null);
  for (const [a, b] of [[90, 180], [-90, -180], [0, 0]]) assert.match(core.locator(a, b), /^[A-R]{2}\d\d[a-x]{2}$/);
});
test('группы на карте', () => {
  const px = x => ({ x: x.lon, y: x.lat }), at = (lat, lon) => ({ lat, lon });
  assert.deepEqual(core.groupPoints([at(0, 0), at(3, 3), at(100, 0), at(0, 36), at(0, 33)], px, 34).map(g => g.length), [3, 1, 1]);
  assert.equal(core.groupPoints([], px, 34).length, 0);
});

// ---------- 2.0 ----------
test('KiwiSDR: кадры звука и водопада', () => {
  const j = JSON.parse(res('kiwi.json')), buf = a => Uint8Array.from(a).buffer;
  const s = core.kiwiFrame(buf(j.snd[1]));
  assert.ok(s.packed); assert.ok(s.snd < -60 && s.snd > -120);
  assert.equal(core.kiwiAudio(core.kiwiCodec(), s.data).length, 2048);
  const { row } = core.kiwiFrame(buf(j.wf));
  assert.equal(row.length, 1024);
  const mid = [...row].sort((a, b) => a - b)[512];
  assert.ok(mid > -110 && mid < -70, String(mid)); assert.ok(Math.max(...row) <= 0 && row[0] > -130, 'начало строки без разгона');
  assert.deepEqual(core.kiwiFrame(buf([...Buffer.from('MSG a=1 b c=x=y')])).msg, [['a', '1'], ['b', ''], ['c', 'x=y']]);
  assert.deepEqual(core.kiwiFrame(buf([1, 2])), {});
});
test('KiwiSDR: окна водопада', () => {
  const w = core.kiwiWindow(core.kiwiFind(7.1e6), 7.1e6);
  assert.equal(w.rate, 234375); assert.equal(w.center, 7.1e6);
  assert.equal(core.kiwiFind(8.5e6), core.KIWI_WINDOW);
  const low = core.kiwiWindow(core.KIWI_WINDOW, 10000); assert.equal(low.center, low.rate / 2);
  const top = core.kiwiWindow(core.KIWI_WINDOW, 30e6); assert.equal(top.center + top.rate / 2, 30e6);
  for (const { id, name } of core.kiwiBands()) { const r = core.rangeFromName(name); if (!r) continue; const k = core.kiwiWindow(id, 0); assert.ok(k.center - k.rate / 2 <= r[0] && k.center + k.rate / 2 >= r[1], name); assert.equal(core.kiwiFind((r[0] + r[1]) / 2), id); }
  assert.equal(core.shared(core.kiwiBands(), 'k3|0'), false);
});
test('пересчёт частоты звука', () => {
  const s = {}, src = Int16Array.from({ length: 20250 }, (_, i) => Math.round(10000 * Math.sin(i / 20250 * 2 * Math.PI * 400)));
  let n = 0, cross = 0, last = 0;
  for (let i = 0; i < src.length; i += 1000) for (const v of core.resample(src.subarray(i, i + 1000), 20250, 12000, s)) { n++; if (last < 0 && v >= 0) cross++; last = v; }
  assert.ok(Math.abs(n - 12000) <= 1, String(n)); assert.ok(Math.abs(cross - 400) <= 1, String(cross));
  const same = new Int16Array(5); assert.equal(core.resample(same, 11998.97, 12000, {}), same);
});
test('ссылка «Поделиться»', () => {
  const l = core.shareLink('https://sdr.qso-log.ru/pwa/', { url: 'http://k.example:8073/', name: 'Приём & Ко', type: 'kiwi', freq: 7100000, mod: 'lsb' });
  assert.deepEqual(core.parseShare(new URL(l).hash), { url: 'http://k.example:8073/', name: 'Приём & Ко', type: 'kiwi', freq: 7100000, mod: 'lsb' });
  assert.equal(new URL(l).search, '');
  for (const bad of ['', '#rx=javascript:alert(1)', '#rx=', '#freq=1']) assert.equal(core.parseShare(bad), null, bad);
  assert.equal(core.siteLink({ url: 'https://a.ru/', type: 'owrx', freq: 145500000, mod: 'nfm' }), 'https://a.ru/#freq=145500000,mod=nfm');
  assert.equal(core.siteLink({ url: 'http://k.ru/', type: 'kiwi', freq: 7100000, mod: 'nfm' }), 'http://k.ru/?f=7100.00nbfm');
});
test('отбор в базе и подписи диапазонов', () => {
  const x = { ok: 1, b: ['2m', '70cm'] }, k = { t: 'kiwi', ok: 0, b: ['40m'] };
  assert.ok(core.fits(x, { live: true, band: '2m', type: 'owrx' })); assert.ok(!core.fits(k, { live: true })); assert.ok(!core.fits(x, { type: 'kiwi' })); assert.ok(!core.fits({}, { band: '2m' })); assert.ok(core.fits(k));
  assert.equal(core.bandText(x.b), '2 м, 70 см');
  assert.equal(core.bandText(Object.keys(core.BANDS).slice(0, 12)), 'КВ, ДВ и СВ');
  assert.deepEqual(core.planIn(144.05e6, 145.97e6), [[144.05e6, 145.97e6, '2 м']]);
});
test('экспорт без паролей и импорт', () => {
  const t = JSON.stringify(core.exportData([{ id: 's1', name: 'A', url: 'https://a.ru/', owrxUser: 'u', owrxPass: 'секрет', key: 'ключ', fav: true }], [{ name: 'Канал', frequency: 145500000, modulation: 'nfm' }]));
  assert.ok(!/секрет|ключ|owrx/i.test(t));
  assert.deepEqual(core.importData(t), { sources: [{ name: 'A', url: 'https://a.ru/', fav: true }], bookmarks: [{ name: 'Канал', frequency: 145500000, modulation: 'nfm' }] });
  assert.equal(core.importData('{}'), null); assert.equal(core.importData('нет'), null);
  assert.deepEqual(core.importData('{"app":"SDR3X","sources":[{"url":"ftp://x"},null],"bookmarks":[{"frequency":-1}]}'), { sources: [], bookmarks: [] });
});

test('цифровые виды: что умеет приёмник и куда настроиться', () => {
  const m = core.digiModes([{ modulation: 'nfm', type: 'analog' }, { modulation: 'ft8', type: 'digimode', underlying: ['usb'], bandpass: { low_cut: 0, high_cut: 3000 } }, { modulation: 'dmr', type: 'analog', bandpass: { low_cut: -6250, high_cut: 6250 } }]);
  assert.deepEqual(m, { ft8: { mod: 'usb', sec: 'ft8', cut: [0, 3000] }, dmr: { mod: 'dmr', sec: false, cut: [-6250, 6250] }, ...core.CW });
  assert.equal(core.digiFreq('ft8', 7100000, 6588000, 7612000), 7074000);
  assert.equal(core.digiFreq('ft8', 7074500, 6588000, 7612000), null);
  assert.equal(core.digiFreq('packet', 145500000, 144050000, 145970000), 144800000);
  assert.equal(core.digiFreq('ft8', 438e6, 437e6, 439e6), null);
  assert.equal(core.digiFreq('packet', 144500000, 144e6, 146e6, [{ frequency: 144390000, mode: 'packet' }]), 144390000);
  assert.equal(core.digiFreq('packet', 145500000, 144e6, 146e6, [{ frequency: 145825000, mode: 'packet' }]), 144800000);
  assert.equal(core.digiFreq('packet', 145825000, 144e6, 146e6, [{ frequency: 145825000, mode: 'packet' }]), null);
});
test('цифровые виды: настоящие сообщения FT8, APRS и DMR', () => {
  const ft = core.decoded('secondary_demod', { timestamp: 1798711712000, db: -10, dt: -2.3, freq: 7075289, msg: 'CQ R4DEMO LN28', callsign: 'R4DEMO', locator: 'LN28', mode: 'FT8' });
  assert.equal(ft.head, 'CQ R4DEMO LN28'); assert.deepEqual(ft.info, ['-10 дБ', '7075.3 кГц']); assert.ok(Math.abs(ft.at[0] - 48.5) < 0.1);
  const ap = core.decoded('secondary_demod', { source: 'ON7DEMO-7', lat: 50.96, lon: 3.97, comment: 'ON7DEMO/P', altitude: 46, speed: 0, type: 'Mic-E', mode: 'APRS' });
  assert.deepEqual([ap.head, ap.info, ap.at], ['ON7DEMO-7', ['ON7DEMO/P'], [50.96, 3.97]]);
  assert.deepEqual(core.decoded('secondary_demod', { source: 'SR9DEMO', data: 'T#011,064', mode: 'APRS' }).info, ['T#011,064']);
  assert.deepEqual(core.decoded('secondary_demod', { source: 'WX1', weather: { temperature: -3.25, humidity: 80 }, mode: 'APRS' }).info, ['-3.3 °C, влажность 80%'].map(x => x.replace('-3.3', (-3.25).toFixed(1))));
  assert.equal(core.decoded('metadata', { protocol: 'DMR', slot: '0', sync: 'data' }), null);
  assert.equal(core.decoded('metadata', { protocol: 'DMR', slot: '1' }), null);
  const d = core.decoded('metadata', { protocol: 'DMR', slot: '1', sync: 'voice', type: 'group', source: 2501234, target: 2501, additional: { callsign: 'R3DEMO', fname: 'Ivan' } });
  assert.deepEqual([d.head, d.info], ['R3DEMO Ivan', ['слот 2', 'группа 2501']]);
  let l = core.addDecoded([], ap, 1); l = core.addDecoded(l, ft, 2); l = core.addDecoded(l, ap, 3);
  assert.deepEqual(l.map(x => [x.head, x.time]), [['ON7DEMO-7', 3], ['CQ R4DEMO LN28', 2]]);
  for (const x of [null, 'текст', {}, { mode: 'APRS' }, { mode: 'APRS', type: 'nmea', source: 'A' }]) assert.equal(core.decoded('secondary_demod', x), null);
});

test('английский: переведены все строки программы и страницы', () => {
  const www = new URL('../www/', import.meta.url), miss = new Set(), need = k => { if (/[а-яё]/i.test(k) && i18n.find(k) === undefined) miss.add(k); };
  for (const f of ['app.js', 'core.js', 'look.js', 'map.js']) {
    const s = fs.readFileSync(new URL(f, www), 'utf8');
    for (const m of s.matchAll(/\bT\('((?:[^'\\]|\\.)*)'\)/g)) need(m[1].replace(/\\n/g, '\n'));
  }
  for (const f of ['index.html', 'map.html']) {
    const s = fs.readFileSync(new URL(f, www), 'utf8');
    for (const m of s.matchAll(/>([^<]+)</g)) need(m[1].replace(/\s+/g, ' ').trim());
    for (const m of s.matchAll(/(?:aria-label|placeholder|title)="([^"]+)"/g)) need(m[1]);
  }
  for (const k of ['Язык / Language', 'Русский']) miss.delete(k); // одинаковы на обоих языках
  assert.deepEqual([...miss], []);
});
test('английский: подстановки', () => {
  i18n.setLang('en');
  try {
    assert.equal(i18n.T`слушателей ${3} из ${10}`, 'listeners 3 of 10'); assert.equal(i18n.T('160 м'), '160 m'); assert.equal(i18n.T('49 м вещание'), '49 m broadcast');
    assert.equal(i18n.T('Сканер'), 'Scanner'); assert.equal(i18n.T('нет в словаре'), 'нет в словаре');
    assert.deepEqual(core.decoded('metadata', { protocol: 'DMR', slot: '0', sync: 'voice', type: 'group', source: 1, target: 9 }).info, ['slot 1', 'group 9']);
  } finally { i18n.setLang('ru'); }
});
test('ширина фильтра', () => {
  const { stepCut, fitCut, dragCut } = core;
  assert.deepEqual(stepCut([150, 2750], 'usb', false), [150, 2350]); assert.deepEqual(stepCut([-2750, -150], 'lsb', false), [-2350, -150]);
  assert.deepEqual(stepCut([700, 900], 'cw', false), [750, 850]); assert.equal(stepCut([750, 850], 'cw', false), null);
  assert.deepEqual(stepCut([-4000, 4000], 'nfm', true), [-5000, 5000]); assert.equal(stepCut([-6000, 6000], 'nfm', true, 6000), null);
  assert.equal(stepCut([-75000, 75000], 'wfm', false), null);
  assert.deepEqual(fitCut([-7500, 7500], 'nfm', 6000), [-6000, 6000]); assert.equal(fitCut(undefined, 'usb'), null); assert.equal(fitCut(['x', 1], 'usb'), null);
  assert.deepEqual(dragCut([150, 2750], 'usb', 1, 1810), [150, 1800]); assert.deepEqual(dragCut([150, 2750], 'usb', 1, -400), [150, 650]);
  assert.deepEqual(dragCut([-2750, -150], 'lsb', 0, -2010), [-2000, -150]); assert.deepEqual(dragCut([-4000, 4000], 'am', 1, 3020), [-3000, 3000]);
  assert.deepEqual(dragCut([-4000, 4000], 'am', 0, 500), [-4000, 4000]);
  assert.deepEqual(dragCut([-4000, 4000], 'nfm', 1, 300), [-2500, 2500]); assert.equal(fitCut([-1000, 1000], 'nfm'), null); // FM не уже 5 кГц
});
test('подавление шума', () => {
  assert.deepEqual(core.nrOwrx(0), { nr_enabled: false, nr_threshold: 0 }); assert.deepEqual(core.nrOwrx(2), { nr_enabled: true, nr_threshold: 10 });
  assert.deepEqual(core.nrKiwi(0), ['nr algo=0']); assert.equal(core.nrKiwi(1).length, 7);
});
test('звук 12 -> 48 кГц: сигнал цел, отражения убраны, стыки кусков не слышны', () => {
  const amp = (a, f, r) => { let s = 0, c = 0; for (let i = 0; i < a.length; i++) { s += a[i] * Math.sin(2 * Math.PI * f * i / r); c += a[i] * Math.cos(2 * Math.PI * f * i / r); } return 2 * Math.hypot(s, c) / a.length; };
  const u = new core.Upsample(), x = Int16Array.from({ length: 12000 }, (_, i) => 10000 * Math.sin(2 * Math.PI * 1000 * i / 12000)), out = [];
  for (let i = 0; i < x.length; i += 500) out.push(...u.push(x.subarray(i, i + 500)));
  assert.equal(out.length, 48000);
  const a = out.slice(4800, 43200);
  assert.ok(Math.abs(amp(a, 1000, 48000) - 10000) < 100); for (const f of [11000, 13000, 23000]) assert.ok(amp(a, f, 48000) < 10, `${f}: ${amp(a, f, 48000)}`);
});
test('первый запуск: ближайшие приёмники', () => {
  const x = (url, lat, lon, ok = 1) => ({ url, lat, lon, ok }), l = [x('https://far', 60, 30), x('https://a', 55.85, 37.7), x('http://no', 55.75, 37.6), x('https://b', 55.86, 37.71), x('https://dead', 55.75, 37.6, 0), x('https://c', 57.0, 39.0), x('https://d', 70, 30)];
  assert.deepEqual(core.nearest(l, [55.75, 37.6], u => u.startsWith('https')).map(r => r.url), ['https://a', 'https://c', 'https://far']);
});
