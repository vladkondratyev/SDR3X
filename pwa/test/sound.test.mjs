import test from 'node:test'; import assert from 'node:assert/strict'; import fs from 'node:fs'; import vm from 'node:vm';
import { Reserve, activity, exportData, importData, logCsv, logFilter } from '../www/core.js';

/** worklet.js вне браузера. */
function player() {
  let P;
  const g = { sampleRate: 48000, AudioWorkletProcessor: class { port = { postMessage() {} }; }, registerProcessor: (_, c) => { P = c; }, Math, Float32Array };
  vm.runInNewContext(fs.readFileSync(new URL('../www/worklet.js', import.meta.url), 'utf8'), g);
  const p = new P();
  return { p, send: data => p.port.onmessage({ data }), run(n = 1) { let o; for (let i = 0; i < n; i++) { o = new Float32Array(128); p.process(null, [[o]]); } return o; } };
}
const tone = (amp, n = 48000) => Int16Array.from({ length: n }, (_, i) => Math.sin(i / 10) * amp * 32767);
const top = a => Math.max(...a.map(Math.abs));

test('плеер: ждёт запас, лишнее отбрасывает', () => {
  const { p, send, run } = player();
  send({ reserve: 1 }); send(tone(0.5, 24000));
  assert.equal(top(run(10)), 0);
  send(tone(0.5, 24000)); assert.ok(top(run(2)) > 0.4);
  for (let i = 0; i < 10; i++) send(tone(0.5, 24000));
  assert.ok(p.size <= 48000 * 2.5);
  send('clear'); assert.equal(p.size, 0); assert.equal(top(run()), 0);
  send(tone(0.5, 2400)); assert.ok([...Array(400)].some(() => top(run()) > 0.3)); // короткая передача всё равно прозвучит
});
test('выравнивание: тихая и громкая станции сближаются, без перегруза', () => {
  const end = amp => { const { send, run } = player(); send({ reserve: 3 }); send({ even: true }); for (let i = 0; i < 4; i++) send(tone(amp)); let m = 0; run(1400); for (let i = 0; i < 20; i++) m = Math.max(m, top(run())); return m; };
  const quiet = end(0.05), loud = end(0.9);
  assert.ok(quiet > 0.12, quiet); assert.ok(loud < 0.3, loud); assert.ok(loud / quiet < 2);
});
test('запас звука растёт после задержки и возвращается', () => {
  const r = new Reserve();
  let t = 0;
  for (let i = 0; i < 50; i++) assert.equal(r.packet(t += 200), false);
  assert.equal(r.packet(t += 1500), true); assert.ok(r.sec > 1.5 && r.sec < 3);
  r.packet(t += 15000); assert.equal(r.sec, 3);
  for (let i = 0; i < 6000; i++) r.packet(t += 200);
  assert.equal(r.sec, 0.5);
  r.reset(); assert.equal(r.packet(t += 30000), false);
  const h = new Reserve('high'); h.packet(0); assert.equal(h.packet(9000), false); assert.equal(h.sec, 2.5); assert.equal(new Reserve('low').sec, 0.25);
});
const at = (d, h, m, s = 0) => new Date(2027, 0, d, h, m, s).getTime(), rec = (start, sec, freq = 145500000, name = 'Вызывная') => ({ start, end: start + sec * 1000, freq, name, peak: -60 });
test('журнал: отбор и таблица', () => {
  const l = [rec(at(2, 10, 0), 5), rec(at(1, 23, 0), 5, 145600000, '=1+1;"x"'), rec(at(-10, 9, 0), 5)], now = at(2, 12, 0);
  assert.equal(logFilter(l, '', 0, now).length, 3); assert.equal(logFilter(l, '', 1, now).length, 1); assert.equal(logFilter(l, '', 7, now).length, 2);
  assert.equal(logFilter(l, '145,6', 0, now).length, 1); assert.equal(logFilter(l, 'ВЫЗЫВ', 0, now).length, 2);
  const c = logCsv(l, ['a']).split('\r\n');
  assert.equal(c[1], '2027-01-02;10:00:00;145.5000;"Вызывная";5;-60'); assert.ok(c[2].includes(`"'=1+1;""x"""`));
});
test('активность: передача на стыке часов делится', () => {
  const { hours, channels } = activity([rec(at(1, 9, 59, 30), 60), rec(at(1, 23, 59, 50), 20, 145600000)]);
  assert.equal(hours[9].ms, 30000); assert.equal(hours[10].ms, 30000); assert.equal(hours[9].n, 1); assert.equal(hours[10].n, 0);
  assert.equal(hours[23].ms, 10000); assert.equal(hours[0].ms, 10000);
  assert.deepEqual(channels.map(c => c.freq), [145500000, 145600000]);
});
test('группы в файле экспорта', () => {
  const t = JSON.stringify(exportData([], [], { 145600000: 'Репитеры' }));
  assert.deepEqual(importData(t).groups, { 145600000: 'Репитеры' });
  assert.deepEqual(importData('{"app":"SDR3X","sources":[],"bookmarks":[],"groups":{"x":"y","145500000":5}}'), { sources: [], bookmarks: [] });
});
test('модуляция на коротких волнах', async () => {
  const { hfMode, modeFor } = await import('../www/core.js');
  assert.equal(hfMode(7.1e6, 'lsb'), 'lsb'); assert.equal(hfMode(7.1e6, 'nfm'), 'lsb'); assert.equal(hfMode(14.2e6), 'usb'); assert.equal(hfMode(9.6e6), 'am');
  assert.equal(modeFor(7.1e6, 'nfm', 145.5e6), 'lsb'); assert.equal(modeFor(7.1e6, 'nfm', 7e6, true), 'nfm'); assert.equal(modeFor(7.1e6, 'cw', 7e6), 'cw');
  assert.equal(modeFor(145.5e6, 'lsb', 7.1e6), 'nfm'); assert.equal(modeFor(144.3e6, 'usb', 145.5e6), 'usb'); assert.equal(modeFor(27.135e6, 'nfm', 145.5e6), 'nfm'); assert.equal(modeFor(145.5e6, 'nfm', 0), 'nfm');
});
test('подписи закладок: без наездов, за край и на линию частоты', async () => {
  const { placeLabels } = await import('../www/core.js');
  const items = [{ x: 200, w: 60 }, { x: 190, w: 60 }, { x: 210, w: 60 }, { x: 390, w: 60 }, { x: 5, w: 60 }, { x: 202, w: 60 }], l = placeLabels(items, 400, 200);
  assert.deepEqual(l[0], { i: 0, x: 204, row: 0 });
  for (const a of l) {
    const w = items[a.i].w; assert.ok(a.x >= 0 && a.x + w <= 400); assert.ok(a.x > 200 || a.x + w < 200);
    for (const b of l) if (a !== b && a.row === b.row) assert.ok(a.x + w < b.x || b.x + items[b.i].w < a.x);
  }
  assert.ok(l.some(a => a.i === 3) && l.some(a => a.i === 4));
});
