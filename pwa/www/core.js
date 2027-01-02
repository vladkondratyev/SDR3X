import { T } from './i18n.js';
// Логика без браузера: декодер, сканер, расчёт уровня. Перенос из Android-приложения (ImaAdpcm.kt, Scanner.kt).
const SYNC = [83, 89, 78, 67]; // "SYNC"
const INDEX = [-1, -1, -1, -1, 2, 4, 6, 8];
const STEP = [
  7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
  50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
  337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
  2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
  15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767];
const clamp = (v, a, b) => v < a ? a : v > b ? b : v;

/** IMA ADPCM в варианте OpenWebRX: в звук каждые 1001 байт вставлено "SYNC" + состояние. */
export class Adpcm {
  index = 0; predictor = 0; step = 0;
  phase = 0; matched = 0; counter = 0; head = [];

  nibble(n) {
    this.index = clamp(this.index + INDEX[n & 7], 0, 88);
    const s = this.step;
    let d = s >> 3;
    if (n & 1) d += s >> 2;
    if (n & 2) d += s >> 1;
    if (n & 4) d += s;
    this.predictor = clamp(n & 8 ? this.predictor - d : this.predictor + d, -32768, 32767);
    this.step = STEP[this.index];
    return this.predictor;
  }

  /** Кадр водопада: каждый с нуля. */
  frame(data) {
    this.index = this.predictor = this.step = 0;
    const out = new Int16Array(data.length * 2);
    let o = 0;
    for (const v of data) { out[o++] = this.nibble(v & 15); out[o++] = this.nibble(v >> 4); }
    return out;
  }

  /** Непрерывный звук, моно. */
  stream(data) {
    const out = new Int16Array(data.length * 2);
    let o = 0;
    for (const v of data) {
      if (this.phase === 0) {
        this.matched = v === SYNC[this.matched] ? this.matched + 1 : v === 83 ? 1 : 0;
        if (this.matched === 4) { this.matched = 0; this.head = []; this.phase = 1; }
      } else if (this.phase === 1) {
        this.head.push(v);
        if (this.head.length === 4) {
          const [a, b, c, d] = this.head;
          this.index = clamp((a | b << 8) << 16 >> 16, 0, 88);
          this.predictor = (c | d << 8) << 16 >> 16;
          this.counter = 1000; this.phase = 2;
        }
      } else {
        out[o++] = this.nibble(v & 15);
        out[o++] = this.nibble(v >> 4);
        if (this.counter-- === 0) this.phase = 0;
      }
    }
    return out.slice(0, o);
  }
}

/** Выбор канала сканером. levels: Map частота -> дБ по возрастанию частоты. stayMs = 0: без лимита стоянки. */
export class ScanLogic {
  held = null; heldAt = 0; lastBusy = 0; last = 0; streak = new Map(); skipped = new Set(); priorityStreak = 0;
  constructor(hangMs = 3000, stayMs = 0) { this.hangMs = hangMs; this.stayMs = stayMs; }
  step(levels, thr, now, priority = null) {
    const at = f => levels.get(f) ?? -999;
    for (const f of [...this.skipped]) if (at(f) < thr - 2) this.skipped.delete(f);
    this.priorityStreak = priority !== null && !this.skipped.has(priority) && at(priority) >= thr ? this.priorityStreak + 1 : 0;
    if (priority !== null && this.held !== priority && this.priorityStreak >= 2) return this.hold(priority, now);
    if (this.held !== null) {
      const v = at(this.held);
      if (v >= thr - 2) this.lastBusy = now;
      if (this.stayMs > 0 && now - this.heldAt >= this.stayMs) this.skipped.add(this.held); // дальше только после паузы на этом канале
      else if (levels.has(this.held) && now - this.lastBusy < this.hangMs) return this.held;
      this.held = null;
    }
    for (const [f, v] of levels) this.streak.set(f, v >= thr && !this.skipped.has(f) ? (this.streak.get(f) ?? 0) + 1 : 0);
    const busy = [...levels.keys()].filter(f => this.streak.get(f) >= 2);
    return busy.length ? this.hold(busy.find(f => f > this.last) ?? busy[0], now) : null;
  }
  hold(f, now) { this.held = this.last = f; this.heldAt = this.lastBusy = now; return f; }
  /** Уйти с канала и не возвращаться, пока на нём не закончится передача. */
  skip() { if (this.held !== null) this.skipped.add(this.held); this.held = null; }
}

/** Находит начало и конец передач сразу на всех каналах. */
export class ActivityTracker {
  open = new Map();
  constructor(onStart, onEnd, gapMs = 3000) { this.onStart = onStart; this.onEnd = onEnd; this.gapMs = gapMs; }
  step(levels, thr, now) {
    // почти все каналы разом: это широкополосная помеха, а не передачи
    const wide = levels.size >= 4 && [...levels.values()].filter(v => v >= thr).length > levels.size * 0.6;
    if (!wide) for (const [f, v] of levels) {
      let o = this.open.get(f);
      if (v < thr - (o ? 2 : 0)) { if (o && o.frames < 2) this.open.delete(f); continue; }
      if (!o) this.open.set(f, o = { start: now, end: now, freq: f, peak: v, frames: 0 });
      o.end = now; o.peak = Math.max(o.peak, v);
      if (++o.frames === 2) this.onStart(f, v);
    }
    for (const [f, o] of [...this.open]) if (now - o.end >= this.gapMs) this.end(f);
  }
  end(f) { const { frames, ...h } = this.open.get(f); this.open.delete(f); if (frames >= 2) this.onEnd(h); }
  flush() { for (const f of [...this.open.keys()]) this.end(f); }
}

/** Мощность в полосе канала по спектру, дБ. */
export function level(fft, freq, center, rate, half = 4000) {
  const hz = rate / fft.length, mid = fft.length / 2 + (freq - center) / hz;
  const a = clamp(Math.trunc(mid - half / hz), 0, fft.length - 1);
  const b = clamp(Math.trunc(mid + half / hz), a, fft.length - 1);
  let sum = 0;
  for (let i = a; i <= b; i++) sum += 10 ** (fft[i] / 10);
  return 10 * Math.log10(sum);
}

/** Уровень шума в полосе канала: медиана по диапазону, поэтому отдельные сигналы на него не влияют. */
export function noiseLevel(fft, center, rate) {
  const l = [];
  for (let i = 0; i <= 80; i++) l.push(level(fft, center + rate * (i / 100 - 0.4), center, rate));
  return l.sort((a, b) => a - b)[40];
}

export const nextStep = (freq, step, up) => up ? (Math.floor(freq / step) + 1) * step : Math.floor((freq - 1) / step) * step;

// ---------- источники и диапазоны (то же в Android: Sources.kt) ----------
/** Частота с точностью до 10 Гц, если шаг мельче 100 Гц (КВ). */
export const mhz = f => f > 0 ? (f / 1e6).toFixed(f % 100 ? 5 : 4) : '—';

/** Адрес приёмника. Понимает и ссылку с настройкой: https://sdr.ru/#freq=7112000,mod=lsb,sql=-150 */
export function parseLink(text) {
  let u;
  const t = String(text).trim();
  if (!t || /\s/.test(t)) return null;
  try { u = new URL(t.includes('://') ? t : 'https://' + t); } catch { return null; }
  if (!/^https?:$/.test(u.protocol)) return null;
  const q = new Map(u.hash.slice(1).split(',').map(x => x.split('=')));
  return { url: `${u.protocol}//${u.host}${u.pathname.endsWith('/') ? u.pathname : u.pathname + '/'}`, freq: Math.round(+q.get('freq')) || 0, mod: q.get('mod') ?? null };
}

/** Границы из названия профиля: «Диапазон 40м / 6.6-7.6 MHz» -> [6600000, 7600000]. */
export function rangeFromName(name) {
  const m = /(\d+(?:[.,]\d+)?)\s*[-–—]\s*(\d+(?:[.,]\d+)?)\s*(k|к|m|м|g|г)(?:hz|гц)/i.exec(name);
  if (!m) return null;
  const k = { k: 1e3, 'к': 1e3, m: 1e6, 'м': 1e6, g: 1e9, 'г': 1e9 }[m[3].toLowerCase()];
  const [a, b] = [m[1], m[2]].map(x => Math.round(parseFloat(x.replace(',', '.')) * k));
  return b > a ? [a, b] : null;
}

const sdrOf = id => id.split('|')[0];
/** Один приёмник на несколько диапазонов: переключение сменит его у всех слушателей. */
export const shared = (profiles, id) => profiles.filter(p => sdrOf(p.id) === sdrOf(id)).length > 1;
/** Диапазон, где есть частота. Сначала те, что не мешают другим. ranges: id -> [низ, верх]. */
export function profileFor(profiles, ranges, freq) {
  const l = profiles.filter(p => { const r = ranges[p.id] ?? rangeFromName(p.name); return r && freq >= r[0] && freq <= r[1]; });
  return (l.find(p => !shared(profiles, p.id)) ?? l[0])?.id ?? null;
}

/** OpenWebRX+ банит на 12 часов за частую смену диапазонов (счёт 30). Считаем так же и останавливаемся раньше. */
export class SwitchGuard {
  score = 0; last = -Infinity;
  /** 0: можно, иначе сколько секунд подождать. */
  wait(now) { const add = 10 - (now - this.last) / 1000; return add > 0 && this.score + add >= 20 ? Math.ceil(add) : 0; }
  used(now) { const add = 10 - (now - this.last) / 1000; this.score = add < 0 ? 0 : this.score + add; this.last = now; }
}

/** QTH-локатор (4, 6 или 8 знаков) либо «широта, долгота» -> [широта, долгота] или null. */
export function parsePlace(text) {
  const t = String(text ?? '').trim().toUpperCase();
  if (/^[A-R]{2}\d{2}([A-X]{2}(\d{2})?)?$/.test(t)) {
    const at = i => t.charCodeAt(i) - (i % 4 < 2 ? 65 : 48);
    const size = [10, 1, 1 / 24, 1 / 240];
    let lon = 0, lat = 0, i = 0;
    for (; i * 2 < t.length; i++) { lon += at(i * 2) * size[i] * 2; lat += at(i * 2 + 1) * size[i]; }
    return [lat + size[i - 1] / 2 - 90, lon + size[i - 1] - 180];
  }
  const m = t.match(/^(-?\d+(?:\.\d+)?)[\s,;]+(-?\d+(?:\.\d+)?)$/) ?? t.match(/^(-?\d+,\d+)[\s;]+(-?\d+,\d+)$/);
  if (!m) return null;
  const [lat, lon] = [m[1], m[2]].map(x => +x.replace(',', '.'));
  return Math.abs(lat) <= 90 && Math.abs(lon) <= 180 ? [lat, lon] : null;
}
/** Координаты -> QTH-локатор из 6 знаков, квадрат примерно 5 на 5 км. */
export function locator(lat, lon) {
  const x = Math.min(Math.max(lon + 180, 0), 359.9999) / 2, y = Math.min(Math.max(lat + 90, 0), 179.9999);
  const pair = (a, base) => String.fromCharCode(base + a);
  return [x, y].map(v => pair(Math.floor(v / 10), 65)).join('') + [x, y].map(v => Math.floor(v % 10)).join('') + [x, y].map(v => pair(Math.floor(v % 1 * 24), 97)).join('');
}

/** Близкие на экране точки собираются в группы: px даёт координаты точки в пикселях, size: наименьшее расстояние. */
export function groupPoints(list, px, size) {
  const cells = new Map(), out = [];
  for (const x of list) {
    const p = px(x), cx = Math.floor(p.x / size), cy = Math.floor(p.y / size);
    let hit = null;
    for (let i = -1; i <= 1 && !hit; i++) for (let k = -1; k <= 1 && !hit; k++) hit = cells.get(`${cx + i},${cy + k}`)?.find(g => Math.hypot(g.p.x - p.x, g.p.y - p.y) < size);
    if (hit) { hit.g.push(x); continue; }
    const n = { p, g: [x] }, key = `${cx},${cy}`;
    cells.has(key) ? cells.get(key).push(n) : cells.set(key, [n]);
    out.push(n.g);
  }
  return out;
}

export function distanceKm(a, b, c, d) {
  const r = Math.PI / 180, h = Math.sin((c - a) * r / 2) ** 2 + Math.cos(a * r) * Math.cos(c * r) * Math.sin((d - b) * r / 2) ** 2;
  return Math.round(12742 * Math.asin(Math.sqrt(h)));
}

/** Водопаду хватает 4096 точек; у широких приёмников их до 65536, а холст браузера ограничен. */
export function shrink(f, max = 4096) {
  if (f.length <= max) return f;
  const out = new Float32Array(max), k = f.length / max;
  for (let i = 0; i < max; i++) { let v = -Infinity; for (let j = Math.floor(i * k); j < Math.floor((i + 1) * k); j++) if (f[j] > v) v = f[j]; out[i] = v; }
  return out;
}

// ---------- сканер по сетке частот ----------
export const SCAN_STEPS = [1000, 2500, 5000, 6250, 25000 / 3, 9000, 10000, 12500, 25000, 50000, 100000];
export const GRID_MAX = 4000;
/** Каналы, кратные шагу. Края полосы (по 2%) не берём: там спад фильтра приёмника. */
export function grid(center, rate, step) {
  const out = [], lo = center - rate * 0.48, hi = center + rate * 0.48;
  if (rate / step > GRID_MAX) return out;
  for (let n = Math.ceil(lo / step); n * step <= hi; n++) out.push(Math.round(n * step));
  return out;
}
/** Один сигнал задевает соседние каналы сетки: оставляем только самый сильный. Канал held не трогаем. */
export function peaks(levels, step, held) {
  const f = [...levels.keys()], v = [...levels.values()], n = Math.max(1, Math.ceil(8000 / step)), out = new Map();
  for (let i = 0; i < f.length; i++) {
    let top = true;
    for (let j = Math.max(0, i - n); top && j <= Math.min(f.length - 1, i + n); j++) if (v[j] > v[i] || v[j] === v[i] && j < i) top = false;
    out.set(f[i], top || f[i] === held ? v[i] : -999);
  }
  return out;
}
/** Частоту исключили из сканера. Допуск 3 кГц: на мелком шаге пик того же сигнала гуляет по соседним каналам. */
export const isDropped = (list, f) => list.some(x => Math.abs(x - f) <= 3000);
/** RTL-приёмники дают ложный пик ровно в центре полосы. Для сетки заменяем его соседним шумом, широкий сигнал при этом виден. */
export function dropCenter(fft, rate) {
  const mid = fft.length >> 1, n = Math.max(2, Math.ceil(300 / (rate / fft.length)));
  if (mid <= n + 1) return fft;
  const out = Float32Array.from(fft);
  out.fill((fft[mid - n - 1] + fft[mid + n + 1]) / 2, mid - n, mid + n + 1);
  return out;
}

/** Как поставить PWA на экран: заголовок и шаги для устройства. touch: число касаний экрана (iPad выдаёт себя за Mac). */
export function installGuide(ua, touch = 0) {
  const ios = /iPhone|iPad|iPod/.test(ua) || /Macintosh/.test(ua) && touch > 1;
  if (ios) return [T('iPhone и iPad'), [
    ...(/CriOS|FxiOS|EdgiOS|YaBrowser|OPiOS|OPT\//.test(ua) ? [T('Если пункта «На экран „Домой“» здесь нет, откройте эту страницу в Safari')] : []),
    T('Нажмите «Поделиться»: квадрат со стрелкой вверх'), T('Прокрутите список и выберите «На экран „Домой“»'), T('Нажмите «Добавить» и дальше открывайте SDR3X с экрана: так работают уведомления о сигнале')]];
  if (/Android/.test(ua)) {
    if (/Firefox/.test(ua)) return ['Android, Firefox', [T('Откройте меню ⋮'), T('Выберите «Установить» или «Добавить на главный экран»'), T('Подтвердите добавление')]];
    if (/SamsungBrowser/.test(ua)) return ['Android, Samsung Internet', [T('Откройте меню ☰ внизу'), T('Выберите «Добавить страницу на», затем «Главный экран»'), T('Подтвердите добавление')]];
    return ['Android', [T('Откройте меню браузера ⋮'), T('Выберите «Установить приложение» или «Добавить на главный экран»'), T('Подтвердите установку')]];
  }
  if (/Firefox/.test(ua)) return [T('Компьютер, Firefox'), [T('Firefox не везде умеет ставить такие приложения: откройте страницу в Chrome или Edge'), T('Нажмите значок установки в правой части адресной строки')]];
  if (/Edg\//.test(ua)) return [T('Компьютер, Edge'), [T('Нажмите значок «Приложение доступно» в адресной строке или меню ⋯ → «Приложения»'), T('Выберите «Установить этот сайт как приложение»')]];
  if (/Macintosh/.test(ua) && !/Chrome|Chromium/.test(ua)) return ['Mac, Safari', [T('Откройте меню «Файл» или кнопку «Поделиться»'), T('Выберите «Добавить в Dock»'), T('Нажмите «Добавить»')]];
  return [T('Компьютер'), [T('Нажмите значок установки в правой части адресной строки'), T('Если его нет, найдите в меню браузера ⋮ пункт «Установить»'), T('Подтвердите установку')]];
}

// ---------- диапазоны ----------
/** Код в базе приёмников -> подпись. */
export const BANDS = { 'LW/MW': T('ДВ и СВ'), '160m': T('160 м'), '80m': T('80 м'), '60m': T('60 м'), '40m': T('40 м'), '30m': T('30 м'), '20m': T('20 м'), '17m': T('17 м'), '15m': T('15 м'), '12m': T('12 м'), CB: T('Си-Би'), '10m': T('10 м'),
  '6m': T('6 м'), FM: T('УКВ-вещание'), AIR: T('Авиация'), '2m': T('2 м'), '70cm': T('70 см'), '23cm': T('23 см') };
const HF = Object.keys(BANDS).slice(1, 12);
/** Подпись диапазонов приёмника: почти все коротковолновые сразу называем «КВ». */
export function bandText(b = []) {
  const all = HF.filter(x => b.includes(x)).length >= 9;
  return [...(all ? [T('КВ')] : []), ...b.filter(x => BANDS[x] && !(all && HF.includes(x))).map(x => BANDS[x])].join(', ');
}
/** Отбор в базе. o: {band, type: 'owrx' | 'kiwi', live: только работающие}. */
export const fits = (x, o = {}) => (!o.live || x.ok === 1) && (!o.band || !!x.b?.includes(o.band)) && (!o.type || (x.t ?? 'owrx') === o.type);

/** Участки для подписей на шкале водопада, кГц (Россия, 1-й район МСЭ). */
export const PLAN = [
  [148.5, 283.5, T('ДВ вещание')], [526.5, 1606.5, T('СВ вещание')], [1810, 2000, T('160 м')], [3500, 3800, T('80 м')], [5351.5, 5366.5, T('60 м')], [5900, 6200, T('49 м вещание')], [7000, 7200, T('40 м')], [7200, 7450, T('41 м вещание')],
  [9400, 9900, T('31 м вещание')], [10100, 10150, T('30 м')], [11600, 12100, T('25 м вещание')], [13570, 13870, T('22 м вещание')], [14000, 14350, T('20 м')], [15100, 15800, T('19 м вещание')], [17480, 17900, T('16 м вещание')], [18068, 18168, T('17 м')],
  [21000, 21450, T('15 м')], [21450, 21850, T('13 м вещание')], [24890, 24990, T('12 м')], [26965, 27405, T('Си-Би')], [28000, 29700, T('10 м')], [50000, 52000, T('6 м')], [87500, 108000, T('УКВ-вещание')], [118000, 137000, T('Авиация')],
  [144000, 146000, T('2 м')], [156000, 162050, T('Морская')], [430000, 433075, T('70 см')], [433075, 434775, 'LPD'], [434775, 440000, T('70 см')], [446000, 446200, 'PMR'], [1240000, 1300000, T('23 см')]];
export const planIn = (lo, hi) => PLAN.filter(([a, b]) => b * 1000 > lo && a * 1000 < hi).map(([a, b, n]) => [Math.max(lo, a * 1000), Math.min(hi, b * 1000), n]);

// ---------- KiwiSDR ----------
/** Полоса KiwiSDR 0-30 МГц общая для всех, а «диапазон» здесь только окно водопада: слушателям оно не мешает. */
const KIWI = [[T('ДВ'), 148, 284], [T('СВ'), 526, 1607], [T('160 м'), 1800, 2000], [T('80 м'), 3500, 3800], [T('60 м'), 5250, 5450], [T('49 м'), 5900, 6200], [T('40 м'), 7000, 7200], [T('41 м'), 7200, 7450], [T('31 м'), 9400, 9900], [T('30 м'), 10100, 10150], [T('25 м'), 11600, 12100],
  [T('22 м'), 13570, 13870], [T('20 м'), 14000, 14350], [T('19 м'), 15100, 15800], [T('16 м'), 17480, 17900], [T('17 м'), 18068, 18168], [T('15 м'), 21000, 21450], [T('13 м'), 21450, 21850], [T('12 м'), 24890, 24990], [T('Си-Би'), 26965, 27405], [T('10 м'), 28000, 29700]];
const HAM = new Set([T('160 м'), T('80 м'), T('60 м'), T('40 м'), T('30 м'), T('20 м'), T('17 м'), T('15 м'), T('12 м'), T('10 м'), T('Си-Би')]);
export const KIWI_WINDOW = 'win|0', KIWI_ALL = 'all|0';
export const kiwiBands = () => [...KIWI.map(([n, a, b], i) => ({ id: `k${i}|0`, name: T`${n}${HAM.has(n) ? '' : T(' вещание')} · ${+(a / 1000).toFixed(3)}–${+(b / 1000).toFixed(3)} МГц` })), { id: KIWI_WINDOW, name: T('Вокруг частоты') }, { id: KIWI_ALL, name: T('Весь эфир') }];
/** Окно водопада: масштаб 0..11 и середина. band: ширина эфира приёмника, Гц, freq нужна для окна «Вокруг частоты». */
export function kiwiWindow(id, freq, band = 30e6) {
  if (id === KIWI_ALL) return { zoom: 0, center: band / 2, rate: band };
  const k = KIWI[+/^k(\d+)\|/.exec(id)?.[1]], width = k ? (k[2] - k[1]) * 1000 : 400000;
  let zoom = 0;
  while (zoom < 11 && band / 2 ** (zoom + 1) >= width) zoom++;
  const rate = band / 2 ** zoom, mid = k ? (k[1] + k[2]) * 500 : freq;
  return { zoom, rate, center: Math.round(clamp(mid, rate / 2, band - rate / 2)) };
}
export const kiwiFind = f => { const i = KIWI.findIndex(([, a, b]) => f >= a * 1000 && f <= b * 1000); return i < 0 ? KIWI_WINDOW : `k${i}|0`; };
const plain = data => { const c = new Adpcm(); c.step = STEP[0]; return kiwiAudio(c, data); };
/** Звук KiwiSDR: тот же ADPCM, но без вставок SYNC. c: состояние между кадрами. */
export function kiwiAudio(c, data) {
  const out = new Int16Array(data.length * 2);
  let o = 0;
  for (const v of data) { out[o++] = c.nibble(v & 15); out[o++] = c.nibble(v >> 4); }
  return out;
}
export const kiwiCodec = () => { const c = new Adpcm(); c.step = STEP[0]; return c; };
/** Двоичный кадр: {snd: уровень дБм, data, packed} или {row: Float32Array дБм} или {msg: [[имя, значение]]}. */
export function kiwiFrame(buf) {
  const b = new Uint8Array(buf), tag = String.fromCharCode(b[0], b[1], b[2]);
  if (tag === 'MSG') return { msg: new TextDecoder().decode(b.subarray(4)).split(' ').filter(Boolean).map(p => { const i = p.indexOf('='); return i < 0 ? [p, ''] : [p.slice(0, i), p.slice(i + 1)]; }) };
  if (tag === 'SND' && b.length > 10) return { snd: (b[8] << 8 | b[9]) / 10 - 127, data: b.subarray(10), packed: !!(b[3] & 0x10) };
  if (tag === 'W/F' && b.length > 16) {
    const row = Float32Array.from(plain(b.subarray(16)).subarray(10), v => clamp(v, 0, 255) - 255);
    row.fill(row[2], 0, 2); // декодер ещё разгоняется
    return { row };
  }
  return {};
}
export const kiwiPcm = data => { const v = new DataView(data.buffer, data.byteOffset, data.length), out = new Int16Array(data.length >> 1); for (let i = 0; i < out.length; i++) out[i] = v.getInt16(i * 2); return out; };
/** Пересчёт частоты звука: у части KiwiSDR она 20,25 кГц. s: состояние {pos, last}. */
export function resample(pcm, from, to, s) {
  const k = from / to;
  if (Math.abs(k - 1) < 0.01) return pcm;
  const out = [];
  let p = s.pos ?? 0;
  for (; p < pcm.length; p += k) { const i = Math.floor(p), a = i ? pcm[i - 1] : s.last ?? 0; out.push(a + (pcm[i] - a) * (p - i)); }
  s.pos = p - pcm.length; s.last = pcm.at(-1) ?? s.last;
  return Int16Array.from(out);
}

// ---------- ссылка «Поделиться» ----------
/** Всё после #: такая часть адреса не уходит на сервер. Логинов и паролей в ссылке нет. */
export const shareLink = (page, { url, name, type, freq, mod }) => `${page}#rx=${encodeURIComponent(url)}${type === 'kiwi' ? '&t=kiwi' : ''}${freq > 0 ? `&f=${freq}&m=${mod}` : ''}&n=${encodeURIComponent(name.slice(0, 60))}`;
export function parseShare(hash) {
  const q = new URLSearchParams(String(hash).replace(/^#/, '')), l = parseLink(q.get('rx') ?? '');
  if (!l) return null;
  return { url: l.url, name: (q.get('n') ?? '').trim().slice(0, 60) || new URL(l.url).host, type: q.get('t') === 'kiwi' ? 'kiwi' : 'owrx', freq: Math.max(0, Math.round(+q.get('f')) || 0), mod: q.get('m') };
}
/** Страница самого приёмника с той же настройкой. */
export const siteLink = ({ url, type, freq, mod }) => !(freq > 0) ? url : type === 'kiwi' ? `${url}?f=${(freq / 1000).toFixed(2)}${mod === 'nfm' ? 'nbfm' : mod ?? ''}` : `${url}#freq=${freq},mod=${mod ?? 'nfm'}`;

// ---------- цифровые виды ----------
/** Код OpenWebRX -> название и обычные частоты. То же в Android: Digi.kt. */
export const DIGI = {
  ft8: { name: 'FT8', freqs: [1840000, 3573000, 5357000, 7074000, 10136000, 14074000, 18100000, 21074000, 24915000, 28074000, 50313000, 144174000] },
  ft4: { name: 'FT4', freqs: [3575000, 7047500, 10140000, 14080000, 18104000, 21140000, 24919000, 28180000, 50318000, 144170000] },
  packet: { name: 'APRS', freqs: [144800000] },
  dmr: { name: 'DMR', freqs: [] },
  cw: { name: 'CW', freqs: [] } // расшифровывает сама программа: morse.js
};
/** Телеграф есть всегда. Полоса шире обычной, чтобы не настраиваться до герца; своя ширина фильтра важнее. */
export const CW = { cw: { mod: 'cw', sec: false, cut: [400, 1200], local: true } };
/** Что из этого умеет приёмник: код -> { mod, sec, cut }. */
export function digiModes(modes) {
  const out = {};
  for (const key of Object.keys(DIGI)) {
    if (key === 'cw') continue;
    const m = modes.find(x => x.modulation === key);
    if (!m) continue;
    const cut = m.bandpass ? [m.bandpass.low_cut, m.bandpass.high_cut] : null;
    out[key] = m.type === 'digimode' ? { mod: m.underlying?.[0] ?? 'usb', sec: key, cut } : { mod: key, sec: false, cut };
  }
  return { ...out, ...CW };
}
/** Куда настроиться: остаёмся, если уже рядом; иначе ближайшая рабочая частота в полосе или null. */
const SPACE = 145825000; // APRS через спутники: сама выбирается, только если другой нет
export function digiFreq(key, freq, lo, hi, dial = []) {
  const l = [...new Set([...dial.filter(d => d.mode === key).map(d => d.frequency), ...DIGI[key].freqs])].filter(f => f >= lo && f <= hi);
  if (!l.length || l.some(f => Math.abs(f - freq) < 1500)) return null;
  const ground = l.filter(f => f !== SPACE);
  return (ground.length ? ground : l).reduce((a, b) => Math.abs(b - freq) < Math.abs(a - freq) ? b : a);
}
/** Сообщение приёмника -> строка списка { key, head, info, at } или null. key: повторы заменяют прежнюю строку. */
export function decoded(type, v) {
  if (!v || typeof v !== 'object') return null;
  const place = (lat, lon) => Number.isFinite(lat) && Number.isFinite(lon) && (lat || lon) ? [lat, lon] : null;
  if (type === 'metadata') {
    if (v.protocol !== 'DMR' || v.sync !== 'voice') return null;
    const a = v.additional ?? {}, who = [a.callsign || v.talkeralias || v.source, a.fname].filter(Boolean).join(' ');
    if (!who) return null;
    const to = v.target ? [v.type === 'direct' ? T`вызов ${v.target}` : T`группа ${v.target}`] : [];
    return { key: `dmr:${v.slot}:${v.source ?? who}:${v.target ?? ''}`, head: who, info: [T`слот ${+v.slot + 1}`, ...to], at: place(v.lat, v.lon) };
  }
  if (v.mode === 'FT8' || v.mode === 'FT4') {
    if (!v.msg) return null;
    return { key: `${v.mode}:${v.timestamp}:${v.msg}`, head: String(v.msg), info: [T`${v.db} дБ`, T`${(v.freq / 1000).toFixed(1)} кГц`], at: v.locator ? parsePlace(v.locator) : null };
  }
  if (v.mode !== 'APRS') return null;
  if (v.type === 'thirdparty' && v.forwarded) v = v.forwarded;
  if (v.type === 'nmea') return null;
  const who = (v.type === 'item' ? v.item : v.type === 'object' ? v.object : null) || v.source;
  if (!who) return null;
  const w = v.weather ?? {}, num = Number.isFinite;
  const text = v.comment || v.message || [num(w.temperature) && `${w.temperature.toFixed(1)} °C`, num(w.humidity) && T`влажность ${w.humidity}%`, num(w.barometricpressure) && T`${w.barometricpressure.toFixed(0)} гПа`,
    v.speed > 0 && T`${v.speed.toFixed(0)} км/ч`, num(v.altitude) && T`${v.altitude.toFixed(0)} м над морем`].filter(Boolean).join(', ') || String(v.data ?? '');
  return { key: `aprs:${who}:${text}`, head: String(who), info: text ? [text.slice(0, 200)] : [], at: place(v.lat, v.lon) };
}
/** Новые сверху; повтор обновляет время прежней строки. */
export const addDecoded = (list, d, now) => [{ ...d, time: now }, ...list.filter(x => x.key !== d.key)].slice(0, 200);

// ---------- экспорт ----------
/** Справочник и свои закладки в файл. Логины, пароли и ключи не выгружаются. */
export const exportData = (sources, own, groups = {}) => ({ app: 'SDR3X', format: 1, sources: sources.map(({ name, url, type, fav }) => ({ name, url, ...(type === 'kiwi' ? { type } : {}), ...(fav ? { fav: true } : {}) })), bookmarks: own.map(b => ({ name: b.name, frequency: b.frequency, modulation: b.modulation })), ...(Object.keys(groups).length ? { groups } : {}) });
/** Группы закладок: частота -> название. */
export const readGroups = g => Object.fromEntries(Object.entries(g && typeof g === 'object' ? g : {}).flatMap(([f, n]) => +f > 0 && typeof n === 'string' && n.trim() ? [[Math.round(+f), n.trim().slice(0, 30)]] : []));
export function importData(text) {
  let j;
  try { j = JSON.parse(text); } catch { return null; }
  if (j?.app !== 'SDR3X' || !Array.isArray(j.sources) || !Array.isArray(j.bookmarks)) return null;
  const groups = readGroups(j.groups);
  return {
    ...(Object.keys(groups).length ? { groups } : {}),
    sources: j.sources.flatMap(s => { const l = parseLink(s?.url ?? ''); return l ? [{ name: String(s.name || new URL(l.url).host).slice(0, 60), url: l.url, ...(s.type === 'kiwi' ? { type: 'kiwi' } : {}), ...(s.fav === true ? { fav: true } : {}) }] : []; }),
    bookmarks: j.bookmarks.flatMap(b => +b?.frequency > 0 && b.name ? [{ name: String(b.name).slice(0, 60), frequency: Math.round(+b.frequency), modulation: String(b.modulation || 'nfm') }] : [])
  };
}

// ---------- ширина фильтра ----------
/** Ступени ширины, Гц. То же в Android: Filter.kt. У WFM ширина постоянная. */
export const WIDTHS = {
  nfm: [5000, 6000, 8000, 10000, 12500, 15000], am: [4000, 5000, 6000, 8000, 10000, 12000],
  usb: [1000, 1400, 1800, 2200, 2600, 3000, 3500], lsb: [1000, 1400, 1800, 2200, 2600, 3000, 3500], cw: [100, 200, 300, 500, 800]
};
const both = mod => mod === 'nfm' || mod === 'am';
/** Уже этого полосу не делаем: FM в 2 кГц неразборчива. */
const least = mod => mod === 'cw' ? 100 : both(mod) ? WIDTHS[mod][0] : 500;
/** Границы в пределах возможного или null, в том числе для слишком узкой FM и AM: её оставляло случайное касание в 2.2 и 2.3. limit: сколько Гц приёмник отдаёт в одну сторону. */
export function fitCut(cut, mod, limit = 8000) {
  if (!WIDTHS[mod] || !Array.isArray(cut) || !cut.every(Number.isFinite)) return null;
  const [min, max] = both(mod) ? [-limit, limit] : mod === 'lsb' ? [-6000, 0] : [0, 6000];
  const lo = clamp(cut[0], min, max), hi = clamp(cut[1], min, max);
  return hi - lo >= (both(mod) ? least(mod) : 50) ? [lo, hi] : null;
}
/** Соседняя ступень: wider или уже. На краю null. SSB держит край у несущей, CW середину. */
export function stepCut([lo, hi], mod, wider, limit = 8000) {
  const w = hi - lo, all = (WIDTHS[mod] ?? []).filter(x => !both(mod) || x <= limit * 2);
  const n = wider ? all.find(x => x > w + 20) : all.findLast(x => x < w - 20);
  if (!n) return null;
  const mid = Math.round((lo + hi) / 2);
  return both(mod) ? [-n / 2, n / 2] : mod === 'usb' ? [lo, lo + n] : mod === 'lsb' ? [hi - n, hi] : [mid - n / 2, mid + n / 2];
}
/** Край фильтра тянут на водопаде: side 0 нижний, 1 верхний; at: Гц от выбранной частоты. FM и AM остаются симметричными. */
export function dragCut(cut, mod, side, at, limit = 8000) {
  const q = mod === 'cw' ? 10 : 50, min = least(mod), v = Math.round(at / q) * q;
  if (both(mod)) { const h = clamp(Math.abs(v), min / 2, limit); return (side ? v > 0 : v < 0) ? [-h, h] : cut; }
  return fitCut(side ? [cut[0], Math.max(v, cut[0] + min)] : [Math.min(v, cut[1] - min), cut[1]], mod, limit) ?? cut;
}

// ---------- подавление шума ----------
/** 0 выключено, 1 слабое, 2 сильное. Считает сам приёмник. Уровни подобраны на живых приёмниках. */
export const nrOwrx = n => ({ nr_enabled: n > 0, nr_threshold: [0, 5, 10][n] });
export const nrKiwi = n => n ? ['nr algo=3', 'nr type=0 param=0 pval=1', 'nr type=0 param=1 pval=0.95', `nr type=0 param=2 pval=${n > 1 ? 1000 : 10}`, 'nr type=0 param=3 pval=0', 'nr type=0 en=1', 'nr type=1 en=0'] : ['nr algo=0'];

// ---------- звук 12 кГц -> 48 кГц ----------
/** Плеер работает на 48 кГц, чтобы без щелчков переходить на широкую FM. Фильтр убирает отражения выше 6 кГц. */
export class Upsample {
  static K = 4; static TAPS = 24;
  static H = (() => {
    const n = Upsample.K * Upsample.TAPS, h = new Float32Array(n), fc = 5400 / 48000;
    for (let i = 0; i < n; i++) { const x = i - (n - 1) / 2, w = 0.42 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)) + 0.08 * Math.cos(4 * Math.PI * i / (n - 1)); h[i] = Upsample.K * w * Math.sin(2 * Math.PI * fc * x) / (Math.PI * x); }
    return h;
  })();
  tail = new Float32Array(Upsample.TAPS - 1);
  push(pcm) {
    const { K, TAPS, H } = Upsample, x = new Float32Array(TAPS - 1 + pcm.length), out = new Int16Array(pcm.length * K);
    x.set(this.tail); x.set(pcm, TAPS - 1);
    for (let i = 0; i < pcm.length; i++) for (let p = 0; p < K; p++) {
      let s = 0;
      for (let t = 0; t < TAPS; t++) s += x[i + TAPS - 1 - t] * H[t * K + p];
      out[i * K + p] = clamp(Math.round(s), -32768, 32767);
    }
    this.tail = x.slice(pcm.length);
    return out;
  }
}

// ---------- первый запуск ----------
/** Ближайшие работающие приёмники, по одному с каждого места. */
export function nearest(list, me, can, n = 3) {
  const seen = new Set(), out = [];
  for (const x of list.filter(x => x.ok === 1 && can(x.url)).map(x => ({ ...x, km: distanceKm(...me, x.lat, x.lon) })).sort((a, b) => a.km - b.km)) {
    const at = `${x.lat.toFixed(1)},${x.lon.toFixed(1)}`;
    if (!seen.has(at)) { seen.add(at); out.push(x); }
    if (out.length === n) break;
  }
  return out;
}

// ---------- обмен по Wi-Fi ----------
/** Слияние; то же в Android: LanData.kt. Запись {k, t, v}: k «s:адрес» или «b:частота», t когда менялась, v [имя, вид, избранный] или [имя, модуляция], null: удалена. */
const LAN_KEEP = 180 * 24 * 3600e3, same = (a, b) => a === b || !!a && !!b && a.join('\n') === b.join('\n');
export const lanSource = (name, kiwi, fav) => [String(name).slice(0, 60), kiwi ? 'kiwi' : '', fav ? '1' : ''];
export const lanMark = (name, mod) => [String(name).slice(0, 60), String(mod || 'nfm').slice(0, 12)];
/** Отметить, что изменилось с прошлого раза. now: Map ключ -> v; old null: первый раз, всё считается давним. */
export function lanTouch(now, old, time) {
  const out = new Map();
  for (const [k, v] of now) { const o = old?.get(k); out.set(k, o && same(o.v, v) ? o : { k, t: old ? Math.max(time, (o?.t ?? 0) + 1) : 1, v }); }
  for (const [k, o] of old ?? []) if (!now.has(k)) { if (o.v) out.set(k, { k, t: Math.max(time, o.t + 1), v: null }); else if (time - o.t < LAN_KEEP) out.set(k, o); }
  return out;
}
/** Обе стороны выбирают одно и то же, в каком бы порядке ни сравнивали. */
const lanPick = (a, b) => !b || same(a.v, b.v) && a.t >= b.t ? a : a.t !== b.t ? (a.t > b.t ? a : b) : !a.v ? b : !b.v ? a : a.v.join('\n') >= b.v.join('\n') ? a : b;
export const lanMerge = (mine, theirs) => { const out = new Map(mine); for (const t of theirs) out.set(t.k, lanPick(t, out.get(t.k))); return out; };
/** Из сети берём только то, что программа умеет хранить. */
export const lanRead = list => (Array.isArray(list) ? list : []).slice(0, 20000).flatMap(j => {
  const k = String(j?.k ?? ''), t = j?.t, v = j?.v, src = k.startsWith('s:');
  if (!(Number.isSafeInteger(t) && t > 0) || k.length > 500 || !(src ? parseLink(k.slice(2))?.url === k.slice(2) : /^b:[1-9]\d{0,14}$/.test(k))) return [];
  if (v === null) return [{ k, t, v }];
  if (!Array.isArray(v) || !String(v[0] ?? '').trim()) return [];
  return [{ k, t, v: src ? lanSource(v[0], v[1] === 'kiwi', v[2] === '1') : lanMark(v[0], v[1]) }];
});

// ---------- шаг и подписи ----------
/** Шаги кнопок − и +, Гц. */
export const STEPS = [10, 50, 100, 500, 1000, 5000, 6250, 9000, 10000, 12500, 25000, 50000, 100000];
/**
 * Подписи закладок в два ряда: без наездов друг на друга, на линию частоты и за край. Первая в списке важнее.
 * items: [{ x, w }] точка и ширина текста; line: где линия частоты. Возвращает [{ i, x, row }].
 */
export function placeLabels(items, width, line, rows = 2) {
  const busy = Array.from({ length: rows }, () => [[line - 2, line + 2]]), out = [];
  items.forEach(({ x, w }, i) => {
    for (let row = 0; row < rows; row++) for (const at of [x + 4, x - 4 - w]) {
      if (at < 2 || at + w > width - 2 || busy[row].some(([a, b]) => at < b + 6 && at + w > a - 6 && !(a === line - 2 && (at >= line + 3 || at + w <= line - 3)))) continue;
      busy[row].push([at, at + w]); out.push({ i, x: at, row });
      return;
    }
  });
  return out;
}

// ---------- модуляция по частоте ----------
export const HF_TOP = 25e6; // ниже на FM не работают; 27 МГц уже не трогаем
/** Вид для коротких волн: что советует приёмник, иначе радиовещание AM, до 10 МГц LSB, выше USB. */
export const hfMode = (f, start) => ['am', 'usb', 'lsb', 'cw'].includes(start) ? start : KIWI.some(([n, a, b]) => !HAM.has(n) && f >= a * 1000 && f <= b * 1000) ? 'am' : f < 10e6 ? 'lsb' : 'usb';
/** Вид при наборе частоты до включения приёмника: прежний годится, пока не перешли между короткими волнами и УКВ. */
export const modeFor = (f, mod, was, ownFm = false) => f < HF_TOP ? mod === 'nfm' && !ownFm || mod === 'wfm' ? hfMode(f) : mod : f > 30e6 && was > 0 && was < HF_TOP ? 'nfm' : mod;

// ---------- запас звука ----------
/** Запас звука в секундах против рывков сети. auto: растёт после задержки данных, через минуту покоя понемногу уменьшается. */
export const RESERVES = { auto: 0.5, low: 0.25, high: 2.5 };
export class Reserve {
  constructor(mode = 'auto') { this.auto = !(mode in RESERVES) || mode === 'auto'; this.sec = RESERVES[mode] ?? RESERVES.auto; this.last = this.calm = NaN; }
  /** Новое подключение: пауза между соединениями не в счёт. */
  reset() { this.last = NaN; }
  /** Пришли данные; true, если запас изменился. При закрытом SQ звука нет, но водопад идёт, поэтому считаем любые данные. */
  packet(now) {
    const gap = (now - this.last) / 1000, was = this.sec;
    this.last = now;
    if (!this.auto || Number.isNaN(gap)) { this.calm = now; return false; }
    if (gap > this.sec * 0.8) { this.sec = Math.min(3, Math.max(this.sec, gap * 1.3)); this.calm = now; }
    else if (now - this.calm > 60000) { this.sec = Math.max(RESERVES.auto, this.sec * 0.8); this.calm = now; }
    return this.sec !== was;
  }
}

// ---------- журнал ----------
export const LOG_MAX = 2000;
/** days: 0 всё, 1 сегодня, 7 последние семь дней вместе с сегодняшним. */
export function logFilter(list, text = '', days = 0, now = Date.now()) {
  const q = text.trim().toLowerCase().replace(',', '.'), day = new Date(now);
  day.setHours(0, 0, 0, 0); day.setDate(day.getDate() - days + 1);
  return list.filter(h => (!days || h.start >= day.getTime()) && (!q || `${mhz(h.freq)} ${h.name}`.toLowerCase().replace(',', '.').includes(q)));
}
/** Для таблиц: точка с запятой и BOM, чтобы Excel понял кириллицу. Имена приходят с приёмников, формулами они стать не должны. */
export function logCsv(list, head) {
  const two = n => String(n).padStart(2, '0'), cell = s => `"${String(s).replace(/^[=+\-@\t\r]/, "'$&").replaceAll('"', '""')}"`;
  return '\ufeff' + [head.map(cell).join(';'), ...list.map(h => {
    const d = new Date(h.start);
    return [`${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}`, `${two(d.getHours())}:${two(d.getMinutes())}:${two(d.getSeconds())}`, mhz(h.freq), cell(h.name), Math.max(1, Math.round((h.end - h.start) / 1000)), h.peak].join(';');
  })].join('\r\n') + '\r\n';
}
/** Время в эфире по часам суток и по частотам. Передача на стыке часов делится между ними. */
export function activity(list) {
  const hours = Array.from({ length: 24 }, () => ({ ms: 0, n: 0 })), by = new Map();
  for (const h of list) {
    const c = by.get(h.freq) ?? { freq: h.freq, name: h.name, n: 0, ms: 0 };
    by.set(h.freq, c); c.n++; c.ms += Math.max(1000, h.end - h.start); c.name ||= h.name;
    hours[new Date(h.start).getHours()].n++;
    for (let a = h.start, end = Math.max(h.end, a + 1000); a < end;) {
      const next = new Date(a); next.setMinutes(60, 0, 0);
      const b = Math.min(end, next.getTime());
      hours[new Date(a).getHours()].ms += b - a; a = b;
    }
  }
  return { hours, channels: [...by.values()].sort((a, b) => b.ms - a.ms) };
}