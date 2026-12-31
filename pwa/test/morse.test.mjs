import test from 'node:test';
import assert from 'node:assert/strict';
import { Morse, letter } from '../www/morse.js';

const CODE = { A: '.-', C: '-.-.', D: '-..', E: '.', F: '..-.', H: '....', I: '..', K: '-.-', L: '.-..', M: '--', N: '-.', O: '---', P: '.--.', Q: '--.-', R: '.-.', S: '...', T: '-', U: '..-', W: '.--', X: '-..-', 3: '...--', 5: '.....', 9: '----.' };
let seed = 1;
const rnd = () => (seed = (seed * 1103515245 + 12345) % 2147483648) / 2147483648, gauss = () => Math.sqrt(-2 * Math.log(rnd() + 1e-12)) * Math.cos(2 * Math.PI * rnd());
/** Передача с заданной скоростью, тоном, шумом и неровностью руки. */
export function send(text, { wpm = 20, tone = 800, noise = 300, amp = 6000, jitter = 0.08, fade = 0 } = {}) {
  const u = 14400 / wpm, out = [], put = (n, on) => { n = Math.round(n * (1 + jitter * gauss())); for (let i = 0; i < n; i++) { const e = Math.min(1, i / 60, (n - i) / 60); const t = out.length; out.push((on ? amp * e * (1 - fade / 2 + fade / 2 * Math.sin(t / 9000)) * Math.sin(2 * Math.PI * tone * t / 12000) : 0) + noise * gauss()); } };
  put(12000 * 1.5);
  for (const w of text.split(' ')) { for (const c of w) { for (const s of CODE[c]) { put(s === '-' ? 3 * u : u, true); put(u); } put(2 * u); } put(4 * u); }
  put(12000 * 3);
  return Int16Array.from(out, v => Math.max(-32768, Math.min(32767, v)));
}
const read = (pcm, rus) => { const m = new Morse(); let s = ''; for (let i = 0; i < pcm.length; i += 700) s += m.push(pcm.subarray(i, i + 700)).map(c => letter(c, rus)).join(''); return [s.trim(), m]; };
const MSG = 'CQ CQ DE R3XED R3XED PSE K';
for (const o of [{}, { wpm: 6 }, { wpm: 12 }, { wpm: 30 }, { wpm: 38, jitter: 0.03 }, { tone: 520 }, { tone: 1100, wpm: 25 }, { noise: 2500 }, { noise: 1000, fade: 0.8 }, { jitter: 0.15 }])
  test('морзе ' + JSON.stringify(o), () => { const [s, m] = read(send(MSG, o)); assert.equal(s, MSG); assert.ok(Math.abs(m.wpm - (o.wpm ?? 20)) <= 3, `скорость ${m.wpm}`); });
test('морзе: кириллица', () => assert.equal(read(send('CQ DE R3XED'), true)[0], 'ЦЩ ДЕ Р3ЬЕД'));
test('морзе: шум не превращается в текст', () => { const [s] = read(send('', { noise: 3000 }).constructor.from({ length: 12000 * 60 }, () => 3000 * gauss())); assert.ok(s.length < 6, s); });
test('морзе: короткий вызов после тишины', () => assert.equal(read(send('R3XED'))[0], 'R3XED'));
test('морзе: тишина между передачами', () => { const a = send('CQ DE R3XED'), b = send('R3XED K', { wpm: 28 }), x = new Int16Array(a.length + b.length + 96000).map(() => 300 * gauss()); x.set(a); x.set(b, a.length + 96000); assert.equal(read(x)[0], 'CQ DE R3XED R3XED K'); });
test('морзе: слабый сигнал с замираниями, ошибок мало', () => { seed = 7; let bad = 0; for (let i = 0; i < 10; i++) if (read(send(MSG, { noise: 2000, fade: 0.6, jitter: 0.1 }))[0] !== MSG) bad++; assert.ok(bad <= 3, `с ошибками ${bad} из 10`); });
test('морзе: скорость вручную', () => {
  const run = (wpm, set) => { const m = new Morse(); m.setSpeed(set); return m.push(send('R3XED K', { wpm })).map(c => letter(c)).join('').trim(); };
  assert.equal(run(20, 20), 'R3XED K'); assert.equal(run(20, 24), 'R3XED K'); assert.notEqual(run(12, 40), 'R3XED K'); assert.equal(run(28, 0), 'R3XED K');
});
