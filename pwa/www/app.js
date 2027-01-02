import { T, lang, translatePage } from './i18n.js';
import { STEPS, placeLabels, HF_TOP, hfMode, modeFor, LOG_MAX, Reserve, activity, logCsv, logFilter, readGroups, fitCut, stepCut, dragCut, nrOwrx, nrKiwi, Upsample, nearest, CW, DIGI, addDecoded, decoded, digiFreq, digiModes, BANDS, KIWI_WINDOW, bandText, exportData, fits, importData, kiwiAudio, kiwiBands, kiwiCodec, kiwiFind, kiwiFrame, kiwiPcm, kiwiWindow, parseShare, planIn, resample, shareLink, siteLink, installGuide, Adpcm, ScanLogic, ActivityTracker, SwitchGuard, SCAN_STEPS, distanceKm, locator, parsePlace, dropCenter, grid, isDropped, level, mhz, nextStep, noiseLevel, parseLink, peaks, profileFor, rangeFromName, shared, shrink } from './core.js';
import { Morse, letter } from './morse.js';
import { lanMark, lanMerge, lanRead, lanSource, lanTouch } from './core.js';
import { lanWindow } from './lan.js';
import * as Look from './look.js';

translatePage();
const $ = id => document.getElementById(id);
const RATE = 12000, HD_RATE = 48000, SQL_OFF = -150, FFT_PAD = 10, SILENCE_MS = 20000;
const MODES = { nfm: 'FM', am: 'AM', usb: 'USB', lsb: 'LSB', cw: 'CW', wfm: 'WFM' };
let LAN = null; // обмен по Wi-Fi, только в программе для компьютера
const store = {
  get(k, d) { try { return JSON.parse(localStorage.getItem('pwa.' + k)) ?? d; } catch { return d; } },
  set(k, v) { try { localStorage.setItem('pwa.' + k, JSON.stringify(v)); } catch { /* приватный режим */ } if (k === 'sources' || k === 'own') LAN?.changed(); },
  del(k) { try { localStorage.removeItem('pwa.' + k); } catch { /* приватный режим */ } }
};

// ---------- источники ----------
const HOME = 'home', HOME_URL = location.origin + '/';
if (!store.get('sources', null)) { // первый запуск: справочник пуст. После версии для одного приёмника остаётся он сам
  const old = ['creds', 'freq', 'bookmarks'].some(k => store.get(k, null) !== null);
  store.set('sources', old ? [{ id: HOME, name: T('Мой приёмник') }] : []);
  if (old) store.set('st.' + HOME, { freq: store.get('freq', 0), mod: store.get('mod', 'nfm'), squelch: store.get('squelch', SQL_OFF), bookmarks: store.get('bookmarks', []) });
  for (const k of ['freq', 'mod', 'squelch', 'bookmarks', 'title']) store.del(k);
}
/** Приёмник этого же сервера: к нему подключаемся через /pwa-ws/ со входом. */
const isOwn = url => { const h = new URL(url).host; return h === location.host || h.endsWith('-' + location.host); }; // и второе имя того же сервера: xxx-sdr.site.ru
const NONE = { id: '', name: T('Приёмник не выбран'), url: '' };
let sources = store.get('sources', []), sourceId = store.get('source', HOME);
const source = () => sources.find(s => s.id === sourceId) ?? sources[0] ?? NONE;
const isHome = () => source().id === HOME;
const urlOf = s => s.id === HOME ? HOME_URL : s.url;
const isKiwi = () => source().type === 'kiwi';
/** Программа для компьютера с версии 2.0 умеет и http. Браузер со страницы https туда не пускает. */
const canHttp = +(/sdr3x\/(\d+)/i.exec(navigator.userAgent)?.[1] ?? 0) >= 2;
const canPlay = url => canHttp || url.startsWith('https:');
const HTTP_NOTE = T('только в программе для компьютера и на Android');
const desk = matchMedia('(min-width:900px) and (min-height:500px),(min-width:760px) and (min-height:400px) and (orientation:landscape) and (max-aspect-ratio:2/1)'); // раскладка для компьютера
const tall = matchMedia('(min-width:700px) and (max-width:899px) and (min-height:850px)'); // iPad вертикально: водопад высокий
/** Память источника: частота, вид модуляции, SQ, диапазон, границы диапазонов, закладки сервера. */
const memory = () => store.get('st.' + source().id, {});
const remember = patch => source() !== NONE && store.set('st.' + source().id, { ...memory(), ...patch });

// ---------- состояние ----------
const S = {
  status: 'stopped', message: '', // stopped | connecting | playing | waiting | error
  freq: 0, mod: 'nfm', squelch: SQL_OFF, profiles: [], profile: null, // profile: «приёмник|диапазон»
  priority: store.get('priority', null), smeter: NaN, clients: 0, max: 0, cpu: NaN, temp: NaN, center: 0, rate: 0, step: 12500,
  bookmarks: [], group: '', dropped: [], wfMin: -88, wfMax: -20, colors: null, sleepAt: 0, digi: '', digis: {}, dial: [], heard: [], base: -100, wfm: false, cuts: store.get('cuts', {}), nr: store.get('nr', 0) // wfm: приёмник умеет широкую FM; cuts: своя ширина фильтра; nr: подавление шума; digi: цифровой вид; base: низ шкалы S-метра и SQ
};
let creds = store.get('creds', null); // basic-авторизация своего сайта
let noScan = new Set(store.get('noScan', []));
const active = () => ['connecting', 'playing', 'waiting'].includes(S.status);
const low = () => S.center - S.rate / 2, high = () => S.center + S.rate / 2;
const inBand = f => S.rate > 0 && f >= low() && f <= high();
const current = () => S.bookmarks.find(b => b.freq === S.freq);

const alerts = new Set(store.get('alerts', []));
const snooze = new Map(); // частота -> до какого времени сканер её пропускает
const snoozed = f => snooze.get(f) > Date.now() ? snooze.get(f) : 0;

/** Свои закладки важнее серверных на той же частоте. */
function loadBookmarks() {
  const seen = new Set(), list = (all, own) => all.map(b => ({
    name: String(b.name), freq: Number(b.frequency), mod: b.modulation || 'nfm', own,
    scan: b.scannable !== false && !noScan.has(Number(b.frequency))
  }));
  S.bookmarks = [...list(store.get('own', []), true), ...list(memory().bookmarks ?? [], false)].filter(b => !seen.has(b.freq) && seen.add(b.freq)).sort((a, b) => a.freq - b.freq);
  S.dropped = memory().dropped ?? []; // частоты, которые сканер по шагу обходит на этом приёмнике
  const m = memory().group ?? '';
  S.group = groupNames().includes(m) ? m : ''; // на другом приёмнике такой группы может не быть
  drawBookmarks();
}

// Группы живут отдельно от закладок: в группу можно положить и закладку, которую прислал приёмник.
let groups = readGroups(store.get('groups', {}));
const groupNames = () => [...new Set(S.bookmarks.map(b => groups[b.freq]).filter(Boolean))].sort((a, b) => a.localeCompare(b));
const inGroup = b => !S.group || groups[b.freq] === S.group;
function setGroup(f, name) {
  if (name) groups[f] = name; else delete groups[f];
  store.set('groups', groups); loadBookmarks(); regroup();
}
/** Состав каналов сменился: сканер начинает круг заново. */
function regroup() { if (scanner.on && !scanner.byGrid) newLogic(); changed(); }

/** old: прежняя частота или null; b = null удаляет. */
function editOwn(old, b) {
  const l = store.get('own', []).filter(x => x.frequency !== old && x.frequency !== b?.frequency);
  if (b) l.push(b);
  store.set('own', l); loadBookmarks(); changed();
}

/** Подпись кнопки внизу, значок рядом не трогаем. */
const tab = (id, text) => { const b = $(id).querySelector('span'); if (b.textContent !== text) b.textContent = text; };

let queued = false;
function changed() {
  setGain();
  publish(); // работает и при выключенном экране, в отличие от requestAnimationFrame
  if (!queued) { queued = true; requestAnimationFrame(() => { queued = false; render(); }); }
}

// ---------- оформление ----------
const systemDark = matchMedia('(prefers-color-scheme: dark)');
const look = { colors: null, ink: '#ffffff', wf: Look.waterfallColors(0, false, null) };
function applyLook() {
  const c = look.colors = store.get('auto', false) ? Look.PRESETS[systemDark.matches ? 0 : 1].colors : Look.parse(store.get('colors', '')) ?? Look.PRESETS[0].colors;
  const [bg, box, btn, text, accent] = c, light = Look.luminance(bg) > 0.4, root = document.documentElement.style;
  const textBox = Look.contrast(text, box) >= 3 ? text : Look.ink(box);
  const vars = { bg, box, btn, text, accent, 'btn-ink': Look.ink(btn), 'accent-ink': Look.ink(accent), 'text-box': textBox, dim: Look.mix(text, bg, 0.35), line: Look.mix(text, bg, 0.8), warn: light ? 0xa84300 : 0xffb74d, bad: light ? 0xc62828 : 0xff8a80 };
  for (const [k, v] of Object.entries(vars)) root.setProperty('--' + k, Look.css(v));
  root.colorScheme = light ? 'light' : 'dark';
  document.querySelector('meta[name=theme-color]').content = Look.css(bg);
  applyPalette();
}
/** Старые строки водопада нарисованы прежней палитрой, поэтому он начинается заново. */
function applyPalette() {
  const w = Look.waterfallColors(store.get('palette', 0), store.get('invert', false), S.colors);
  if (w.empty !== look.wf.empty || w.colors.join() !== look.wf.colors.join()) waterfall.buf = null;
  look.wf = w; look.ink = Look.css(Look.ink(w.empty));
  changed();
}
systemDark.addEventListener('change', () => { if (store.get('auto', false)) { applyLook(); syncLook(); } });

/** Подписи и отметки в окне «Интерфейс». Сами элементы не пересоздаются, иначе закроется выбор цвета. */
function syncLook() {
  const auto = store.get('auto', false), now = Look.encode(look.colors), pal = store.get('palette', 0), inv = store.get('invert', false);
  for (const b of $('lPresets').children) {
    const p = Look.PRESETS[b.dataset.n], on = p ? !auto && Look.encode(p.colors) === now && p.palette === pal && !inv : auto;
    b.setAttribute('aria-pressed', on);
    b.firstChild.textContent = (on ? '✓ ' : '') + (p?.name ?? T('Как в системе'));
  }
  [...$('lColors').querySelectorAll('input')].forEach((x, i) => { x.value = Look.css(look.colors[i]); });
  $('lPalette').value = pal; $('lInvert').checked = inv;
  const [bg, , , text] = look.colors;
  $('lWarn').textContent = Look.contrast(text, bg) < 3 ? T('Текст плохо виден на таком фоне') : '';
}
function initLook() {
  const card = (p, n) => {
    const b = document.createElement('button'), c = (p ?? Look.PRESETS[0]).colors;
    b.type = 'button'; b.dataset.n = n; b.append(document.createElement('span'));
    b.style.background = Look.css(c[0]); b.style.color = Look.css(c[3]); b.style.borderColor = Look.css(c[4]);
    for (const i of [1, 2, 4, 5]) { const x = document.createElement('i'); x.style.background = Look.css(c[i]); b.append(x); }
    b.onclick = () => {
      store.set('auto', !p); store.set('palette', p?.palette ?? 0); store.set('invert', false);
      if (p) store.set('colors', Look.encode(p.colors));
      applyLook(); syncLook();
    };
    return b;
  };
  $('lPresets').append(card(null, -1), ...Look.PRESETS.map(card));
  $('lColors').append(...Look.ELEMENTS.map((name, i) => {
    const l = document.createElement('label'), x = document.createElement('input');
    x.type = 'color'; l.append(name, x);
    x.oninput = () => {
      const v = parseInt(x.value.slice(1), 16), c = look.colors.map((o, k) => k === i ? v : o);
      store.set('auto', false); store.set('colors', Look.encode(c)); applyLook(); syncLook();
    };
    return l;
  }));
  Look.PALETTES.forEach(([n], i) => $('lPalette').append(new Option(n, i)));
  $('lPalette').onchange = e => { store.set('palette', +e.target.value); applyPalette(); syncLook(); };
  $('lInvert').onchange = e => { store.set('invert', e.target.checked); applyPalette(); syncLook(); };
  $('lookBtn').onclick = () => { $('menu').close(); syncLook(); $('look').showModal(); $('look').scrollTop = 0; };
}

// ---------- вход ----------
/** Safari не передаёт basic auth в WebSocket, поэтому логин уходит в cookie, видимой только адресам /pwa-ws/. */
function setCookie(c) {
  const v = c ? btoa(String.fromCharCode(...new TextEncoder().encode(c.user + ':' + c.pass))) : '';
  document.cookie = `sdr_pwa=${v}; path=/pwa-ws/; Secure; SameSite=None${c ? '' : '; max-age=0'}`;
}

/** ok | denied | offline. Сервер отвечает 403, а не 401, чтобы браузер не показывал своё окно входа. */
async function check(c) {
  setCookie(c);
  try {
    const r = await fetch('/pwa-ws/check', { cache: 'no-store' });
    return r.ok ? 'ok' : r.status === 401 || r.status === 403 ? 'denied' : 'offline';
  } catch { return 'offline'; }
}

// ---------- звук ----------
let ctx = null, node = null, gain = null, keep = null, pausedTimer = 0;

/**
 * Фоновая дорожка: держит медиауведомление и не даёт системе усыпить страницу, пока SQ закрыт.
 * Chrome считает страницу звучащей только при уровне выше -72 дБ, поэтому там еле заметный шум; в Safari чистая тишина.
 */
function keepAliveUrl() {
  const n = 8000 * 12, b = new DataView(new ArrayBuffer(44 + n * 2));
  const str = (o, s) => [...s].forEach((c, i) => b.setUint8(o + i, c.charCodeAt(0)));
  str(0, 'RIFF'); b.setUint32(4, 36 + n * 2, true); str(8, 'WAVEfmt '); b.setUint32(16, 16, true);
  b.setUint16(20, 1, true); b.setUint16(22, 1, true); b.setUint32(24, 8000, true); b.setUint32(28, 16000, true);
  b.setUint16(32, 2, true); b.setUint16(34, 16, true); str(36, 'data'); b.setUint32(40, n * 2, true);
  if (navigator.userAgentData) for (let i = 0; i < n; i++) b.setInt16(44 + i * 2, Math.round(Math.random() * 40 - 20), true);
  return URL.createObjectURL(new Blob([b], { type: 'audio/wav' }));
}

/** Тишина на паузе и пока сканер ждёт сигнал: иначе был бы слышен канал, с которого он ушёл. */
function setGain() { if (gain) gain.gain.value = keep?.paused || scanner.on && scanner.logic.held === null || S.muted ? 0 : (store.get('vol', 100) / 100) ** 2; }

/** Запас звука и выравнивание громкости считает worklet.js. */
let reserve = new Reserve(store.get('reserve', 'auto'));
const syncReserve = () => node?.port.postMessage({ reserve: reserve.sec });
function syncSound() { syncReserve(); node?.port.postMessage({ even: store.get('even', false) }); }

/** Экран не гаснет, пока приёмник включён и страница видна. При уходе со страницы система снимает запрет сама. */
let wake = null, waking = false;
async function keepAwake() {
  const want = () => store.get('awake', false) && active() && !document.hidden;
  if (!want()) { wake?.release().catch(() => {}); wake = null; return; }
  if (wake || waking || !navigator.wakeLock) return;
  waking = true;
  try {
    const w = await navigator.wakeLock.request('screen');
    w.addEventListener('release', () => { if (wake === w) wake = null; });
    wake = w;
  } catch (e) { console.warn('экран', e); } // например, режим энергосбережения
  waking = false;
  if (!want()) { wake?.release().catch(() => {}); wake = null; }
}

/** Вызывать только из обработчика нажатия: без него браузер звук не разрешит. */
function openAudio() {
  if (!keep) {
    keep = new Audio(keepAliveUrl());
    keep.loop = true;
    // звонок или выдернутые наушники: система сама ставит дорожку на паузу
    keep.addEventListener('pause', () => {
      if (!active()) return;
      setGain();
      clearTimeout(pausedTimer);
      pausedTimer = setTimeout(() => { if (keep.paused) stop(); }, 180000); // не держим место на приёмнике впустую
    });
    keep.addEventListener('play', () => { clearTimeout(pausedTimer); setGain(); ctx?.resume(); });
  }
  const p = keep.play();
  if (!ctx) {
    ctx = new AudioContext({ sampleRate: HD_RATE, latencyHint: 'playback' });
    ctx.ready = ctx.audioWorklet.addModule('worklet.js').then(() => {
      node = new AudioWorkletNode(ctx, 'player', { numberOfInputs: 0, outputChannelCount: [1] });
      gain = ctx.createGain();
      node.connect(gain).connect(ctx.destination);
      setGain(); syncSound();
    });
  }
  return Promise.all([p, ctx.resume(), ctx.ready]);
}

// ---------- соединение ----------
let client = null, retryTimer = 0, sleepTimer = 0, attempt = 0, session = 0;

class Client {
  bandpass = { nfm: [-5000, 5000], am: [-4000, 4000], usb: [150, 2750], lsb: [-2750, -150], cw: [700, 900], wfm: [-75000, 75000] };
  limit = 8000; hd = false; up = new Upsample();
  ready = false; gotAudio = false; closed = false; opened = false; placed = false; sdr = null; prof = null; want = null; busy = null; sdrError = null;
  audioAdpcm = true; fftAdpcm = true; audio = new Adpcm(); fft = new Adpcm(); lastRx = Date.now();

  open() {
    const ws = this.ws = new WebSocket((isHome() ? location.origin + '/pwa-ws/' : source().url + 'ws/').replace(/^http/, 'ws'));
    ws.binaryType = 'arraybuffer';
    reserve.reset();
    guard.last = Date.now(); // сервер отсчитывает первую смену диапазона от подключения
    ws.onopen = () => {
      this.opened = true;
      ws.send('SERVER DE CLIENT client=r3x-pwa type=receiver');
      this.send({ type: 'connectionproperties', params: { output_rate: RATE, hd_output_rate: HD_RATE, ...(S.nr ? nrOwrx(S.nr) : {}) } });
    };
    ws.onmessage = e => {
      if (this.closed) return;
      this.heard();
      if (typeof e.data !== 'string') return this.binary(e.data);
      if (e.data[0] !== '{') return;
      try { this.handle(JSON.parse(e.data)); } catch (err) { console.warn('сообщение сервера', err); }
    };
    ws.onclose = () => this.lost(this.busy ? T('Приёмник занят: ') + this.busy : this.sdrError ?? (this.opened ? T('Сервер закрыл соединение') : T('Нет связи с приёмником')), this.busy ? 16000 : 0);
    this.guardSilence();
  }
  heard() { this.lastRx = Date.now(); if (reserve.packet(performance.now())) syncReserve(); }
  guardSilence() {
    this.watch = setInterval(() => { if (Date.now() - this.lastRx > SILENCE_MS) this.lost(T('Нет данных от приёмника')); }, 2000);
  }

  send(o) { if (this.ws.readyState === 1) this.ws.send(JSON.stringify(o)); }
  close() { this.closed = true; clearInterval(this.watch); this.ws.close(); }
  lost(reason, minDelay = 0) { if (!this.closed) { this.close(); onLost(reason, minDelay); } }

  binary(buf) {
    const d = new Uint8Array(buf, 1), type = new Uint8Array(buf, 0, 1)[0];
    if (type === 1) {
      let f;
      if (this.fftAdpcm) f = Float32Array.from(this.fft.frame(d).subarray(FFT_PAD), v => v / 100);
      else f = new Float32Array(buf.slice(1));
      this.spectrum(f);
    } else if (type === 2 || type === 4) { // 4: широкая FM, 48 кГц
      if (this.hd !== (type === 4)) { this.hd = type === 4; this.audio = new Adpcm(); }
      this.sound(this.audioAdpcm ? this.audio.stream(d) : new Int16Array(buf.slice(1)));
    }
  }
  spectrum(f) { if (!document.hidden) waterfall.add(f); scanner.frame(f); }
  sound(pcm) {
    if (S.digi === 'cw' && !this.hd) morse(pcm);
    if (pcm.length) { const p = this.hd ? pcm : this.up.push(pcm); node?.port.postMessage(p, [p.buffer]); }
    if (!this.gotAudio) { this.gotAudio = true; onAudio(); }
  }
  /** Диапазон для частоты вне полосы. */
  find(f) { const id = profileFor(S.profiles, memory().ranges ?? {}, f); return id === S.profile ? null : id; }

  handle({ type, value: v, reason }) {
    switch (type) {
      case 'config': this.config(v); break;
      case 'smeter': S.smeter = 10 * Math.log10(Math.max(v, 1e-15)); break;
      case 'clients': S.clients = v; break;
      case 'cpuusage': S.cpu = v; break;
      case 'temperature': S.temp = v; break;
      case 'bookmarks': remember({ bookmarks: v }); loadBookmarks(); break;
      case 'profiles': S.profiles = v; drawBands(); this.place(); break;
      case 'modes':
        for (const m of v) if (m.bandpass && m.modulation !== 'nfm') this.bandpass[m.modulation] = [m.bandpass.low_cut, m.bandpass.high_cut];
        S.wfm = v.some(m => m.modulation === 'wfm'); S.mod = usable(S.mod);
        S.digis = digiModes(v); if (!S.digis[S.digi]) S.digi = '';
        this.tuning(); break;
      case 'dial_frequencies': S.dial = v; return;
      case 'secondary_demod': case 'metadata': {
        const d = S.digi && decoded(type, v);
        if (!d) return;
        S.heard = addDecoded(S.heard, d, Date.now()); drawHeard(); break;
      }
      case 'backoff': this.busy = reason || T('слишком много слушателей'); break;
      case 'sdr_error': case 'demodulator_error': S.message = this.sdrError = String(v); break;
      default: return;
    }
    changed();
  }

  config(v) {
    if ('audio_compression' in v) this.audioAdpcm = v.audio_compression === 'adpcm';
    if ('fft_compression' in v) this.fftAdpcm = v.fft_compression === 'adpcm';
    if ('max_clients' in v) S.max = v.max_clients;
    if (v.tuning_step > 0) S.step = v.tuning_step;
    if (Array.isArray(v.waterfall_colors)) { S.colors = v.waterfall_colors; applyPalette(); }
    if (v.waterfall_levels) { S.wfMin = v.waterfall_levels.min; S.wfMax = v.waterfall_levels.max; }
    if (v.sdr_id) this.sdr = v.sdr_id;
    if ('profile_id' in v) this.prof = v.profile_id;
    if ('center_freq' in v) S.center = v.center_freq ?? 0; // null, пока сервер меняет диапазон
    if ('samp_rate' in v) S.rate = v.samp_rate ?? 0;
    if (!('center_freq' in v || 'samp_rate' in v) || !(S.rate > 0 && S.center > 0)) return;
    const id = `${this.sdr}|${this.prof}`, fresh = !this.ready || id !== S.profile, first = !this.ready;
    S.profile = id; loadStep();
    const mem = memory(), tuned = mem.tunes?.[id];
    if (fresh && !first) { S.digi = ''; S.fm = false; }
    if (fresh) { remember({ ranges: { ...mem.ranges, [id]: [low(), high()] } }); this.audio = new Adpcm(); scanner.reset(); waterfall.buf = null; waterfall.follow = true; }
    if (this.want && inBand(this.want.freq)) { S.freq = this.want.freq; S.mod = this.want.mod ?? tuned?.[1] ?? (v.start_mod in MODES ? usable(v.start_mod) : S.mod); S.squelch = tuned?.[2] ?? SQL_OFF; }
    else if (!inBand(S.freq)) {
      if (tuned && inBand(tuned[0])) [S.freq, S.mod, S.squelch] = tuned;
      else { S.freq = v.start_freq ?? S.center; if (v.start_mod in MODES) S.mod = usable(v.start_mod); if (!first) S.squelch = SQL_OFF; } // шум на другом диапазоне другой
    }
    if (fresh && S.mod === 'nfm' && S.freq < HF_TOP && !S.fm) S.mod = hfMode(S.freq, v.start_mod); // FM осталась с УКВ
    if (this.want) { this.want = null; S.message = S.status === 'playing' ? '' : T('Приёмник запускается…'); keepTune(); }
    this.ready = true;
    this.tuning();
    drawBands();
    // демодулятор запускаем только после config с samp_rate и заново на каждом диапазоне, иначе звука нет
    if (fresh) this.send({ type: 'dspcontrol', action: 'start' });
    if (first) {
      S.message = T('Приёмник запускается…');
      // при закрытом шумоподавителе звука может не быть, это тоже нормальная работа
      setTimeout(() => { if (client === this && S.status === 'connecting') onAudio(); }, 10000);
    }
    if (S.profiles.length) this.place();
  }

  /** Один раз после подключения: вернуться на диапазон, где слушали в прошлый раз. */
  place() {
    if (this.placed || !this.ready) return;
    this.placed = true;
    const m = memory(), known = S.profiles.find(p => p.id === m.profile), r = known && rangeOf(known);
    const id = known && (!r || !m.freq || m.freq >= r[0] && m.freq <= r[1]) ? known.id : m.freq ? profileFor(S.profiles, m.ranges ?? {}, m.freq) : null;
    if (!id || id === S.profile) return;
    if (disturbs(id)) toast(T('Диапазон не переключён: он общий, а на приёмнике есть другие слушатели'));
    else this.select(id, m.freq ? { freq: m.freq, mod: m.mod } : {});
  }

  select(id, want) {
    this.want = want;
    guard.used(Date.now());
    tracker.flush(); scanner.on = false;
    S.message = T('Переключаю диапазон…');
    this.send({ type: 'selectprofile', params: { profile: id, ...(source().key ? { key: source().key } : {}) } });
    const w = want;
    setTimeout(() => { if (client === this && this.want === w) { this.want = null; S.message = ''; drawBands(); changed(); toast(T('Приёмник не переключил диапазон, возможно, он закрыт ключом')); } }, 8000);
    changed();
  }

  cuts() {
    const d = S.digis[S.digi], all = this.bandpass;
    if (d?.local && S.mod === d.mod) return fitCut(S.cuts[d.mod], d.mod, this.limit) ?? d.cut;
    if (d && !d.local) return d.cut ?? all[d.mod] ?? [-4000, 4000];
    return fitCut(S.cuts[S.mod], S.mod, this.limit) ?? all[S.mod] ?? [-4000, 4000];
  }
  noise() { this.send({ type: 'connectionproperties', params: nrOwrx(S.nr) }); }
  tuning() {
    if (!this.ready || this.closed) return;
    const [low_cut, high_cut] = this.cuts(), d = S.digis[S.digi], mod = d && !d.local ? d.mod : S.mod;
    this.send({ type: 'dspcontrol', params: { low_cut, high_cut, offset_freq: S.freq - S.center, mod, squelch_level: d ? SQL_OFF : S.squelch, secondary_mod: d?.sec || false, ...(d?.sec ? { secondary_offset_freq: 0 } : {}), ...(mod === 'dmr' ? { dmr_filter: 3 } : {}) } });
  }
}

/** KiwiSDR: два соединения, звук и водопад. Подключаемся как сторонняя программа, чтобы действовал лимит владельца. */
class Kiwi extends Client {
  bandpass = { nfm: [-5000, 5000], am: [-4900, 4900], usb: [300, 2700], lsb: [-2700, -300], cw: [600, 1000] };
  limit = 6000; free = true; placed = true; codec = kiwiCodec(); rs = {}; rateIn = RATE; shift = 0; band = 30e6; alive = 0; until = 0; rows = 0; wfOk = false;

  open() {
    const base = source().url.replace(/^http/, 'ws') + Math.trunc(Date.now() / 1000) + '/';
    reserve.reset();
    this.sock = ['SND', 'W/F'].map((kind, i) => {
      const ws = new WebSocket(base + kind);
      ws.binaryType = 'arraybuffer';
      ws.onopen = () => { this.opened = true; const p = encodeURIComponent(source().key ?? ''); ws.send(`SET auth t=${p ? 'prot' : 'kiwi'} p=${p}`); };
      ws.onmessage = e => { if (this.closed || typeof e.data === 'string') return; this.heard(); this.frame(kiwiFrame(e.data), i); };
      if (!i) ws.onclose = () => this.lost(this.opened ? T('Приёмник закрыл соединение') : T('Нет связи с приёмником'), this.opened ? 5000 : 0);
      return ws;
    });
    this.guardSilence();
  }
  send() {} // команды OpenWebRX здесь не нужны
  tx(i, ...l) { if (this.sock[i].readyState === 1) for (const s of l) this.sock[i].send('SET ' + s); }
  close() { this.closed = true; clearInterval(this.watch); for (const ws of this.sock) ws.close(); }
  fail(reason) { if (!this.closed) finish('error', reason); }

  frame(f, i) {
    if (f.msg) { for (const [k, v] of f.msg) if (!this.closed) this.note(k, v, i); return; }
    const now = Date.now();
    if (now - this.alive > 1000) { this.alive = now; this.tx(0, 'keepalive'); this.tx(1, 'keepalive'); }
    if (f.row) {
      if (!this.ready) return;
      this.rows++;
      const mid = f.row.slice().sort()[512], k = this.rows < 5 ? 1 : 0.05; // яркость водопада по уровню шума
      S.wfMin += (mid - 4 - S.wfMin) * k; S.wfMax = S.wfMin + 60;
      this.spectrum(f.row);
    } else if (f.data) {
      S.smeter = f.snd;
      const pcm = f.packed ? kiwiAudio(this.codec, f.data) : kiwiPcm(f.data);
      if (S.digi || S.squelch === SQL_OFF || f.snd >= S.squelch) this.until = now + 300;
      if (now < this.until) this.sound(resample(pcm, this.rateIn, RATE, this.rs));
      if (!this.warned && this.ready && !this.rows && now - this.since > 8000) {
        this.warned = true; scanner.pending = false;
        toast(T('Водопады на этом приёмнике заняты: слушать можно, сканер не работает'));
      }
      changed();
    }
  }
  note(k, v, i) {
    if (k === 'too_busy') this.lost(T('Приёмник занят: места для сторонних программ кончились'), 60000);
    else if (k === 'down') this.lost(T('Владелец временно выключил приёмник'), 60000);
    else if (k === 'badp' && v === '5') this.fail(T('Приёмник принимает одно подключение с вашего адреса, а оно уже есть'));
    else if (k === 'badp' && +v) this.fail(source().key ? T('Пароль приёмника не подошёл или свободных мест нет') : T('Приёмник просит пароль или свободных мест без пароля нет'));
    else if (k === 'redirect') this.fail(T('Приёмник занят и предлагает другой адрес: ') + decodeURIComponent(v).slice(0, 80));
    else if (k === 'ip_limit') this.fail(T`Владелец ограничил прослушивание: ${parseInt(decodeURIComponent(v))} мин в сутки. На сегодня время вышло`);
    else if (k === 'inactivity_timeout') this.fail(T`Приёмник отключает через ${parseInt(v)} мин без действий. Нажмите «Слушать», чтобы продолжить`);
    else if (k === 'freq_offset') this.shift = Math.round(+v * 1000) || 0;
    else if (k === 'bandwidth') this.band = +v || 30e6;
    else if (k === 'rx_chans') S.max = +v || 0;
    else if (i === 0 && k === 'audio_rate') this.tx(0, `AR OK in=${+v || RATE} out=${RATE}`);
    else if (i === 0 && k === 'sample_rate' && !this.ready) this.begin(+v || RATE);
    else if (i === 1 && k === 'wf_setup') { this.wfOk = true; this.tx(1, 'ident_user=SDR3X', 'maxdb=-10 mindb=-110', 'wf_comp=1', 'wf_speed=3', 'interp=13'); this.view(); }
  }
  begin(rate) {
    this.rateIn = rate; this.since = Date.now();
    this.tx(0, 'ident_user=SDR3X', 'squelch=0 max=0', 'genattn=0', 'gen=0 mix=-1', 'agc=1 hang=0 thresh=-100 slope=6 decay=1000 manGain=50', 'compression=1');
    if (S.nr) this.noise();
    S.wfm = false; S.mod = usable(S.mod);
    S.digis = { ...CW };
    S.profiles = kiwiBands();
    if (!S.colors) { S.colors = Look.gradient(Look.PALETTES[1][1]); applyPalette(); }
    const m = memory(), f = m.freq > 0 ? m.freq : this.shift + 7.1e6;
    if (!(m.freq > 0)) { S.freq = f; S.mod = 'lsb'; }
    this.window(S.profiles.some(p => p.id === m.profile) && m.profile !== KIWI_WINDOW && this.holds(m.profile, f) ? m.profile : this.find(f) ?? kiwiFind(7.1e6), f);
  }
  holds(id, f) { const w = kiwiWindow(id, f - this.shift, this.band); return Math.abs(f - this.shift - w.center) <= w.rate / 2; }
  window(id, f) {
    const w = this.win = kiwiWindow(id, f - this.shift, this.band), name = S.profiles.find(p => p.id === id)?.name ?? '';
    this.view();
    waterfall.buf = null; waterfall.follow = true; scanner.reset();
    const [sdr_id, profile_id] = id.split('|'), center = w.center + this.shift;
    this.config({ sdr_id, profile_id, center_freq: center, samp_rate: w.rate, start_freq: id === KIWI_WINDOW ? f : Math.round(center / 1000) * 1000, start_mod: name.includes(T('вещание')) ? 'am' : w.center < 10e6 ? 'lsb' : 'usb' });
  }
  noise() { this.tx(0, ...nrKiwi(S.nr)); }
  view() { if (this.wfOk && this.win) this.tx(1, `zoom=${this.win.zoom} cf=${(this.win.center / 1000).toFixed(3)}`); }
  find(f) { const b = f - this.shift; return b > 0 && b <= this.band ? kiwiFind(b) : null; }
  select(id, want) {
    tracker.flush(); scanner.on = false;
    this.want = want.freq ? want : null;
    this.window(id, want.freq ?? S.freq);
  }
  tuning() {
    if (!this.ready || this.closed) return;
    const [lo, hi] = this.cuts();
    this.tx(0, `mod=${S.mod === 'nfm' ? 'nbfm' : S.mod} low_cut=${lo} high_cut=${hi} freq=${((S.freq - this.shift) / 1000).toFixed(3)}`);
  }
}

async function start() {
  if (active()) return;
  if (source() === NONE) return openFind();
  if (isHome() && !creds) return showLogin();
  const my = ++session;
  attempt = 0; S.muted = false;
  S.status = 'connecting'; S.message = T('Подключение…'); changed(); keepAwake();
  try { await openAudio(); } catch (e) {
    console.warn(e);
    if (my === session) finish('error', T('Браузер не разрешил звук. Нажмите «Слушать» ещё раз'));
    return;
  }
  if (my === session) connect();
}

async function connect() {
  clearTimeout(retryTimer);
  const my = session;
  S.status = 'connecting'; S.message = T('Подключение…'); changed();
  const r = isHome() ? await check(creds) : 'ok';
  if (my !== session) return;
  if (r === 'denied') { finish('error', T('Неверный логин или пароль')); return showLogin(T('Неверный логин или пароль')); }
  if (r === 'offline') return onLost(T('Нет связи с сервером'), 0);
  client?.close();
  node?.port.postMessage('clear');
  client = isKiwi() ? new Kiwi() : new Client();
  client.open();
}

function onAudio() { attempt = 0; S.status = 'playing'; S.message = ''; changed(); }

function onLost(reason, minDelay) {
  client = null; tracker.flush(); S.smeter = S.cpu = S.temp = NaN; scanner.offset = scanner.floor = NaN;
  const delay = Math.max(minDelay, Math.min(30000, 1000 * 2 ** Math.min(attempt++, 5)));
  S.status = 'waiting'; S.message = T`${reason}. Повтор через ${Math.round(delay / 1000)} с`;
  waitBusyUntil = Date.now() + minDelay;
  clearTimeout(retryTimer);
  retryTimer = setTimeout(connect, delay);
  changed();
}
let waitBusyUntil = 0;
addEventListener('online', () => { if (S.status === 'waiting' && Date.now() > waitBusyUntil) { attempt = 0; connect(); } });

const stop = () => finish('stopped', '');
function finish(status, message) {
  session++;
  clearTimeout(retryTimer); clearTimeout(sleepTimer); clearTimeout(pausedTimer);
  client?.close(); client = null;
  S.status = status; S.message = message; S.smeter = S.cpu = S.temp = NaN; S.sleepAt = 0;
  scanner.on = scanner.pending = false; scanner.offset = scanner.floor = NaN;
  tracker.flush();
  keep?.pause();
  node?.port.postMessage('clear'); ctx?.suspend();
  keepAwake(); changed();
}

// ---------- настройка ----------
/** Широкую FM умеют не все приёмники; до подключения это неизвестно. */
function usable(m) { if (m === 'bcfm') m = 'wfm'; return m in MODES && (m !== 'wfm' || S.wfm || client && !client.ready && !isKiwi() || !client) ? m : 'nfm'; }
const stepName = hz => hz < 1000 ? T`${hz} Гц` : T`${+(hz / 1000).toFixed(2)} кГц`.replace('.', lang === 'en' ? '.' : ',');
const step = () => S.ownStep || (S.mod === 'wfm' ? 100000 : S.mod === 'cw' ? Math.min(100, S.step) : S.step);
function tune(f, m = S.mod, byScanner = false) {
  if (!(f > 0) || (S.rate > 0 ? !inBand(f) : client)) return false;
  if (!byScanner) scanner.on = false;
  if (f !== S.freq) waterfall.follow = true;
  scanner.tunedAt = performance.now();
  S.freq = f; S.mod = m in MODES || m === 'bcfm' || f >= HF_TOP ? usable(m) : hfMode(f);
  keepTune();
  client?.tuning();
  changed();
  return true;
}
/** Запомнить настройку источника и отдельно каждого диапазона. */
function keepTune() {
  const now = { freq: S.freq, mod: S.mod, squelch: S.squelch };
  if (S.rate > 0) { now.profile = S.profile; now.tunes = { ...memory().tunes, [S.profile]: [S.freq, S.mod, S.squelch] }; }
  remember(now);
}
/** Свой шаг помним для каждого диапазона: на 40 м и на 2 м он разный. */
function setStep(hz) {
  S.ownStep = hz;
  remember({ steps: { ...memory().steps, [S.profile ?? '']: hz } });
  changed();
}
const loadStep = () => { const m = memory(), v = m.steps?.[S.profile ?? m.profile ?? '']; S.ownStep = STEPS.includes(v) ? v : 0; };
/** Морзе расшифровывает сама программа, поэтому вид можно менять, не выключая её: на FM маяки и репитеры передают телеграф тоном. */
function setMode(m) { S.fm = m === 'nfm'; go(S.freq, m, S.digi === 'cw' && m !== 'wfm'); }
/** Частота вне полосы: ищем диапазон, где она есть. */
function go(f, m, keep = false) {
  if (m && !keep) S.digi = '';
  if (tune(f, m ?? (client ? S.mod : modeFor(f, S.mod, S.freq, S.fm)))) return;
  const id = client?.ready ? client.find(f) : null;
  if (id) selectBand(id, { freq: f, mod: m });
  else toast(S.rate ? T`Приёмник принимает ${mhz(low())}–${mhz(high())} МГц` : T('Сначала включите приёмник'));
}
/** Своя ширина фильтра для вида модуляции; null возвращает ширину приёмника. */
let cutTimer = 0;
function setCut(cut) {
  if (cut) S.cuts[S.mod] = cut; else delete S.cuts[S.mod];
  store.set('cuts', S.cuts);
  cutTimer ||= setTimeout(() => { cutTimer = 0; client?.tuning(); }, 120); // пока край тянут, не засыпаем приёмник командами
  changed();
}
/** Ширину задаёт цифровой вид, менять её нельзя. */
const foreign = () => !!S.digi && !S.digis[S.digi]?.local;
function widen(wider) {
  if (S.mod === 'wfm' || foreign()) return;
  const c = client?.ready && stepCut(client.cuts(), S.mod, wider, client.limit);
  if (c) setCut(c); else toast(client?.ready ? wider ? T('Шире некуда') : T('Уже некуда') : T('Сначала включите приёмник'));
}
const NR = [T('выключено'), T('слабое'), T('сильное')];
function setNr(n) { S.nr = n; store.set('nr', n); if (client?.ready) client.noise(); toast(T`Подавление шума: ${NR[n]}`); changed(); }
function squelch(db) { S.squelch = db; keepTune(); client?.tuning(); changed(); }

// ---------- диапазоны и смена источника ----------
const guard = new SwitchGuard();
const rangeOf = p => memory().ranges?.[p.id] ?? rangeFromName(p.name);
const disturbs = id => S.clients > 1 && shared(S.profiles, id);
function selectBand(id, want = {}) {
  const wait = client?.free ? 0 : guard.wait(Date.now());
  if (!client?.ready || client.want) toast(T('Подождите, приёмник запускается'));
  else if (wait) toast(T`Слишком часто: приёмник может заблокировать. Подождите ${wait} с`);
  else if (!disturbs(id) || confirm(T`Этот диапазон общий: он переключится у всех слушателей (сейчас их ${S.clients}). Переключить?`)) return client.select(id, want);
  drawBands();
}
function drawBands() {
  $('band').replaceChildren(...S.profiles.map(p => new Option(p.name, p.id)));
  $('band').value = S.profile;
  $('band').hidden = S.profiles.length < 2;
}
const favFirst = () => [...sources].sort((a, b) => !!b.fav - !!a.fav);
function drawSources() {
  const group = document.createElement('optgroup');
  group.label = '────────';
  group.append(new Option(T('Найти в открытой базе…'), '+find'), new Option(T('Справочник источников…'), '+list'));
  $('source').replaceChildren(...(sources.length ? favFirst() : [NONE]).map(s => new Option((s.fav ? '★ ' : '') + s.name, s.id)), group);
  $('source').value = source().id;
}
/** Настройки источника с диска в состояние. */
function loadSource() {
  const m = memory();
  Object.assign(S, { freq: m.freq ?? 0, mod: m.mod ?? 'nfm', squelch: m.squelch ?? SQL_OFF, profiles: [], profile: null, center: 0, rate: 0, step: isKiwi() ? 500 : 12500, clients: 0, max: 0, digi: '', fm: false, ownStep: 0, muted: false, digis: {}, wfm: false, dial: [], heard: [], colors: null, wfMin: -88, wfMax: -20, base: isKiwi() ? -130 : -100 });
  loadStep();
  waterfall.buf = null;
  drawSources(); drawBands(); loadBookmarks(); applyPalette();
}
function setSource(id) {
  const on = active();
  if (client) { client.close(); client = null; }
  session++; clearTimeout(retryTimer); attempt = 0;
  tracker.flush(); scanner.on = scanner.pending = false; scanner.reset();
  S.smeter = S.cpu = S.temp = NaN; S.message = '';
  node?.port.postMessage('clear');
  sourceId = id; store.set('source', id);
  loadSource();
  if (on && isHome() && !creds) { stop(); showLogin(); } else if (on) connect(); // звук уже разрешён, дорожку не прерываем
  else { S.status = 'stopped'; changed(); }
}
const noise = () => scanner.floor + scanner.offset; // уровень шума в шкале S-метра, NaN пока неизвестен
const autoSquelch = () => Math.min(S.base + 100, Math.max(S.base + 1, Math.round(noise() + 10)));
const belowNoise = () => S.squelch < noise() + 5; // шум будет открывать шумоподавитель; false, пока шум неизвестен

/** Соседняя закладка по кругу; при сканировании: пропустить текущий канал. */
function skip(up) {
  if (scanner.on) { scanner.logic.skip(); return changed(); }
  const l = S.bookmarks.filter(b => inGroup(b) && (!S.rate || inBand(b.freq)));
  if (!l.length) return;
  const b = up ? l.find(b => b.freq > S.freq) ?? l[0] : l.findLast(b => b.freq < S.freq) ?? l.at(-1);
  tune(b.freq, b.mod);
}

/** Сканер больше не стоит на этой закладке 30 минут, потом она вернётся сама. */
function snoozeMark(f) { snooze.set(f, Date.now() + 1800000); setTimeout(() => { drawBookmarks(); changed(); }, 1800500); }
/** Убрать частоту, на которой стоит сканер, и искать дальше: по шагу исключить совсем, закладку пропустить на время. */
function dropFreq() {
  const f = scanner.logic.held;
  if (!scanner.on || f === null) return;
  if (!scanner.byGrid) {
    snoozeMark(f); scanner.logic.skip(); drawBookmarks(); changed();
    return toast(T`${mhz(f)} МГц: пропуск 30 минут. Вернуть: ⋯ у закладки`);
  }
  setDropped([...S.dropped, f].sort((a, b) => a - b));
  scanner.logic.skip(); changed();
  toast(T`${mhz(f)} МГц исключена. Вернуть: меню, «Приём»`);
}
function setDropped(l) { S.dropped = l; remember({ dropped: l }); syncScan(); changed(); }
function droppedDialog() {
  const acts = S.dropped.map(f => [T`Вернуть ${mhz(f)} МГц`, () => setDropped(S.dropped.filter(x => x !== f))]);
  if (acts.length > 1) acts.push([T('Вернуть все'), () => setDropped([])]);
  $('menu').close();
  $('bmTitle').textContent = T('Исключённые частоты');
  $('bmActs').replaceChildren(...acts.map(([t, f]) => {
    const x = document.createElement('button');
    x.type = 'button'; x.textContent = t;
    x.onclick = () => { f(); if (S.dropped.length) droppedDialog(); else $('bm').close(); };
    return x;
  }));
  if (!$('bm').open) $('bm').showModal();
}

// ---------- сканер ----------
const scanner = {
  on: false, pending: false, logic: new ScanLogic(), offset: NaN, floor: NaN, tunedAt: 0, cells: [], cellsKey: '',
  get byGrid() { return store.get('scanMode', 'marks') === 'grid'; },
  get step() { return SCAN_STEPS[store.get('scanStep', 7)] ?? 12500; },
  reset() { this.offset = this.floor = NaN; },
  channels() {
    if (!this.byGrid) return S.bookmarks.filter(b => b.scan && inGroup(b) && inBand(b.freq) && !snoozed(b.freq));
    const key = `${S.center} ${S.rate} ${this.step}`;
    if (key !== this.cellsKey) { this.cellsKey = key; this.cells = grid(S.center, S.rate, this.step).map(freq => ({ freq })); }
    return snooze.size ? this.cells.filter(b => !snoozed(b.freq)) : this.cells;
  },
  levels(fft, list, known) {
    if (!this.byGrid) return new Map(list.map(b => [b.freq, known.get(b.freq)]));
    const half = Math.min(4000, this.step / 2), clean = dropCenter(fft, S.rate);
    const top = peaks(new Map(list.map(b => [b.freq, level(clean, b.freq, S.center, S.rate, half) + this.offset])), this.step, this.logic.held);
    for (const f of S.dropped.length ? [...top.keys()] : []) if (isDropped(S.dropped, f)) top.delete(f); // после отбора пиков, иначе сканер встал бы рядом с исключённым сигналом
    return top;
  },
  frame(fft) {
    if (!fft.length || !S.rate) return;
    const now = performance.now();
    // порог SQ задан в шкале S-метра, поэтому спектр постоянно калибруется по нему
    if (!Number.isNaN(S.smeter) && now - this.tunedAt > 1500) {
      const d = S.smeter - level(fft, S.freq, S.center, S.rate);
      this.offset = Number.isNaN(this.offset) ? d : this.offset + (d - this.offset) * 0.05;
    }
    const n = noiseLevel(fft, S.center, S.rate);
    this.floor = Number.isNaN(this.floor) ? n : this.floor + (n - this.floor) * 0.1;
    if (Number.isNaN(this.offset)) return;
    const levels = new Map(S.bookmarks.filter(b => inBand(b.freq)).map(b => [b.freq, level(fft, b.freq, S.center, S.rate) + this.offset]));
    tracker.step(levels, belowNoise() ? autoSquelch() : S.squelch, Date.now());
    if (this.pending && S.status === 'playing') { this.pending = false; toggleScan(); }
    if (!this.on || S.squelch === SQL_OFF) return;
    const before = this.logic.held, list = this.channels();
    const f = this.logic.step(this.levels(fft, list, levels), S.squelch, now, !this.byGrid && list.some(b => b.freq === S.priority) ? S.priority : null);
    if (f !== null && f !== before) tune(f, list.find(b => b.freq === f).mod ?? S.mod, true);
    else if (f !== before) changed();
  }
};
const newLogic = () => { scanner.logic = new ScanLogic(store.get('hang', 3) * 1000, store.get('stay', 120) * 1000); };
function toggleScan() {
  if (scanner.on) scanner.on = false;
  else if (S.status !== 'playing' || Number.isNaN(noise())) { // нажали до включения приёмника: включим всё сами
    scanner.pending = !scanner.pending;
    if (scanner.pending) start();
  } else if (!scanner.channels().length) return toast(scanner.byGrid ? T('Шаг слишком мелкий для такой широкой полосы, выберите крупнее') : T('Отметьте каналы для сканера в списке'));
  else {
    // с порогом ниже шума все каналы выглядели бы занятыми
    if (belowNoise()) { squelch(autoSquelch()); toast(T`Порог SQ был ниже шума, поставлен ${S.squelch} дБ`); }
    S.digi = ''; client?.tuning(); newLogic(); scanner.on = true;
  }
  changed();
}

// ---------- цифровые виды ----------
/** Расшифровывает сам приёмник, мы только показываем. Ничего не сохраняется. */
function setDigi(key) {
  $('digiDlg').close();
  if (key === S.digi) return;
  if (!key) { S.digi = ''; client?.tuning(); return changed(); }
  const f = S.rate ? digiFreq(key, S.freq, low(), high(), S.dial) : null, d = S.digis[key];
  scanner.on = false; S.digi = key; S.heard = []; if (key === 'cw') { reader = null; cw = []; }
  tune(f ?? S.freq, d.mod in MODES ? d.mod : 'nfm'); drawHeard();
  if (key === 'cw') toast(T('Настройтесь на телеграфный сигнал. Если морзе передают тоном в FM, нажмите FM'));
  else if (key === 'dmr') toast(T('Настройтесь на частоту DMR: звук и позывные появятся, когда кто-то говорит'));
  else if (!inBand(DIGI[key].freqs.find(inBand) ?? 0)) toast(T`Обычных частот ${DIGI[key].name} в этой полосе нет, слушаю здесь`);
}
function openDigi() {
  const can = Object.keys(S.digis), on = S.status === 'playing';
  $('digiNote').textContent = !on ? T('Сначала включите приёмник') : can.length > 1 ? T('CW расшифровывает программа, остальное сам приёмник. Частота настроится сама, если она есть в полосе.') : T('На этом приёмнике доступен только CW. FT8, APRS и DMR умеют расшифровывать многие приёмники OpenWebRX.');
  $('digiPick').replaceChildren(...(on ? ['', ...can] : []).filter((k, i, l) => l.length > 1).map(k => {
    const b = document.createElement('button');
    b.type = 'button'; b.textContent = k === 'cw' ? T('CW, морзе') : k ? DIGI[k].name : T('Выключить'); b.setAttribute('aria-pressed', k === S.digi); b.onclick = () => setDigi(k);
    return b;
  }));
  $('digiDlg').showModal();
}
/** Телеграф: коды знаков храним отдельно, чтобы менять алфавит без потери текста. Только в памяти. */
let reader = null, cw = [];
function morse(pcm) {
  if (!reader) { reader = new Morse(); reader.setSpeed(store.get('cwSpeed', 0)); }
  const l = reader.push(pcm);
  if (l.length) { cw = [...cw, ...l].slice(-3000); drawHeard(); }
}
for (let w = 5; w <= 45; w += w < 30 ? 1 : 5) $('cwSpeed').append(new Option(`${w} WPM`, w));
$('cwSpeed').value = store.get('cwSpeed', 0);
$('cwSpeed').onchange = e => { store.set('cwSpeed', +e.target.value); reader?.setSpeed(+e.target.value); changed(); };
$('cwRus').onclick = () => { store.set('cwRus', !store.get('cwRus', false)); drawHeard(); };
$('cwClear').onclick = () => { cw = []; drawHeard(); };
function drawHeard() {
  const isCw = S.digi === 'cw', rus = store.get('cwRus', false), box = $('cwText'), end = box.scrollHeight - box.scrollTop - box.clientHeight < 40;
  $('cwBox').hidden = !isCw; $('digiList').hidden = isCw;
  if (isCw) {
    box.textContent = cw.map(c => letter(c, rus)).join('').trimStart(); if (end) box.scrollTop = box.scrollHeight;
    $('cwRus').textContent = rus ? T('Кириллица') : T('Латиница');
    $('digiEmpty').textContent = T('Жду телеграф. Нужен один ясно слышный сигнал.'); $('digiEmpty').hidden = cw.length > 0;
    return;
  }
  $('digiEmpty').textContent = T('Жду сообщения. FT8 приходит раз в 15 секунд, APRS реже.');
  const me = myPlace();
  $('digiEmpty').hidden = S.heard.length > 0;
  $('digiList').replaceChildren(...S.heard.map(h => {
    const li = document.createElement('li'), b = document.createElement('b'), s = document.createElement('span');
    b.textContent = h.head;
    s.textContent = [new Date(h.time).toLocaleTimeString('ru'), ...h.info, ...(me && h.at ? [T`${distanceKm(...me, ...h.at)} км от вас`] : [])].join(' · ');
    li.append(b, s);
    return li;
  }));
}

// ---------- журнал и уведомления ----------
const alerted = new Map();
const tracker = new ActivityTracker(alertSignal, h => {
  store.set('log', [{ ...h, peak: Math.round(h.peak), name: S.bookmarks.find(b => b.freq === h.freq)?.name ?? '' }, ...store.get('log', [])].slice(0, LOG_MAX));
  if (logShown()) drawLog();
});

async function alertSignal(f, v) {
  const b = S.bookmarks.find(b => b.freq === f), now = Date.now();
  if (!b || !alerts.has(f) || snoozed(f) || now - (alerted.get(f) ?? 0) < 300000) return;
  if (!document.hidden && S.freq === f) return; // и так на этом канале
  alerted.set(f, now);
  const text = T`${mhz(f)} МГц, ${Math.round(v)} дБ`;
  if (!document.hidden) return toast(T`Сигнал: ${b.name}, ${text}`);
  if (globalThis.Notification?.permission !== 'granted') return;
  const reg = await navigator.serviceWorker?.ready;
  reg?.showNotification(T('Сигнал: ') + b.name, { body: text + T('. Нажмите, чтобы слушать'), tag: 'signal-' + f, icon: 'icon-192.png', data: { freq: f, mod: b.mod } }).catch(e => console.warn(e));
}

async function toggleAlert(b) {
  if (alerts.has(b.freq)) alerts.delete(b.freq);
  else {
    if (!globalThis.Notification) return toast(T('На iPhone сначала добавьте приложение на экран «Домой»'));
    if (await Notification.requestPermission() !== 'granted') return toast(T('Уведомления запрещены в настройках браузера'));
    alerts.add(b.freq); toast(T('Работает, пока приёмник включён'));
  }
  store.set('alerts', [...alerts]); drawBookmarks(); changed();
}

/** Пришли из уведомления о сигнале. */
function fromAlert(freq, mod) { if (freq > 0) { tune(freq, mod); if (!active()) start(); } }
navigator.serviceWorker?.addEventListener('message', e => { if (e.data?.type === 'tune') fromAlert(e.data.freq, e.data.mod); });

const logTime = t => new Date(t).toLocaleString('ru', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' });
const duration = ms => { const s = Math.max(1, Math.round(ms / 1000)); return s < 60 ? T`${s} с` : T`${Math.floor(s / 60)} мин ${s % 60} с`; };
const logShown = () => $('log').open || desk.matches && store.get('tab', 'marks') === 'log';
function drawLog() {
  const all = store.get('log', []), l = logged(all), max = 300;
  $('logEmpty').hidden = all.length > 0;
  $('logNote').textContent = !all.length ? '' : !l.length ? T('Ничего не найдено') : T`Записей: ${l.length}` + (l.length > max ? T`, показаны последние ${max}` : '');
  for (const id of ['logStat', 'logCsv']) $(id).disabled = !l.length;
  $('logList').replaceChildren(...l.slice(0, max).map(h => {
    const li = listRow(`${mhz(h.freq)}   ${h.name}`, T`${logTime(h.start)} · ${duration(h.end - h.start)} · до ${h.peak} дБ`, () => { $('log').close(); go(h.freq, S.bookmarks.find(b => b.freq === h.freq)?.mod); });
    return li;
  }));
}

const logged = all => logFilter(all, $('logFind').value, +$('logDays').value);
$('logFind').oninput = $('logDays').onchange = drawLog;
$('logFind').onkeydown = e => { if (e.key === 'Enter') e.preventDefault(); };
/** На телефоне и планшете файл уходит через «Поделиться»: в приложении на экране «Домой» обычное скачивание неудобно. */
$('logCsv').onclick = async () => {
  const text = logCsv(logged(store.get('log', [])), [T('Дата'), T('Время'), T('Частота, МГц'), T('Название'), T('Длительность, с'), T('Пик, дБ')]);
  const file = new File([text], 'sdr3x-log.csv', { type: 'text/csv' });
  if (matchMedia('(pointer:coarse)').matches && navigator.canShare?.({ files: [file] })) {
    try { return await navigator.share({ files: [file] }); } catch (e) { if (e.name === 'AbortError') return; }
  }
  const a = document.createElement('a'), u = URL.createObjectURL(file);
  a.href = u; a.download = file.name; a.click(); setTimeout(() => URL.revokeObjectURL(u), 60000);
};

/** Столбцы: сколько времени в каждом часу суток был сигнал. */
let statHour = -1;
function drawStat() {
  const all = logFilter(store.get('log', []), '', +$('statDays').value), list = activity(all).channels, pick = +$('statFreq').value;
  $('statFreq').replaceChildren(new Option(T('Все частоты'), 0), ...list.map(c => new Option(`${mhz(c.freq)} ${c.name}`, c.freq)));
  const f = list.some(c => c.freq === pick) ? pick : 0;
  $('statFreq').value = f;
  const { hours } = activity(f ? all.filter(h => h.freq === f) : all), top = Math.max(...hours.map(h => h.ms)), best = hours.findIndex(h => h.ms === top);
  const say = i => T`${i}:00–${i + 1}:00: в эфире ${duration(hours[i].ms)}, передач ${hours[i].n}`;
  $('statMax').textContent = top ? T`Верх шкалы: ${duration(top)}` : '';
  $('statInfo').textContent = !top ? T('За этот период передач нет') : statHour >= 0 ? hours[statHour].ms ? say(statHour) : T`${statHour}:00–${statHour + 1}:00: тихо` : T('Чаще всего: ') + say(best);
  $('statBars').replaceChildren(...hours.map((h, i) => {
    const b = document.createElement('button'), bar = document.createElement('i');
    b.type = 'button'; b.setAttribute('aria-label', h.ms ? say(i) : T`${i}:00–${i + 1}:00: тихо`); b.title = b.getAttribute('aria-label'); b.setAttribute('aria-pressed', i === statHour);
    bar.style.height = h.ms ? `max(2px,${h.ms / top * 100}%)` : 0;
    b.append(bar); b.onclick = () => { statHour = statHour === i ? -1 : i; drawStat(); $('statBars').children[i].focus(); };
    return b;
  }));
  $('statList').replaceChildren(...list.slice(0, 20).map(c => listRow(`${mhz(c.freq)}   ${c.name}`, T`в эфире ${duration(c.ms)}, передач ${c.n}`, () => { $('statFreq').value = c.freq; statHour = -1; drawStat(); })));
}
$('statFreq').onchange = $('statDays').onchange = () => { statHour = -1; drawStat(); };
$('logStat').onclick = () => { $('statDays').value = $('logDays').value; $('statFreq').value = 0; statHour = -1; drawStat(); $('stat').showModal(); };

function openLog() { drawLog(); if (desk.matches) showTab('log'); else $('log').showModal(); }

// ---------- раскладка для компьютера ----------
const TABS = { marks: 'marksBox', log: 'logBox' };
function showTab(t) { store.set('tab', t); layout(); if (t === 'log') drawLog(); }
/** На компьютере журнал живёт в боковой панели, на телефоне в окне. */
function layout() {
  const d = desk.matches, saved = store.get('tab', 'marks'), t = d && TABS[saved] ? saved : 'marks';
  if (d && $('log').open) $('log').close();
  if (d) $('panel').append($('logBox')); else $('logForm').prepend($('logBox'));
  for (const [k, id] of Object.entries(TABS)) $(id).hidden = d && k !== t;
  for (const b of $('tabs').children) b.setAttribute('aria-pressed', b.dataset.tab === t);
  changed();
}

// ---------- водопад ----------
const waterfall = {
  cv: $('wf'), rows: 160, hover: null, last: null, row: 0, buf: null, zoom: 1, pos: 0, pts: new Map(), moved: false,
  add(fft) {
    const f = shrink(fft);
    if (!this.buf || this.buf.width !== f.length) {
      this.rows = desk.matches || tall.matches ? 1200 : 160; this.last = null;
      this.buf = document.createElement('canvas');
      this.buf.width = f.length; this.buf.height = this.rows; this.row = 0;
      this.g = this.buf.getContext('2d'); this.line = this.g.createImageData(f.length, 1);
    }
    const px = this.line.data, pal = look.wf.colors, span = Math.max(1, S.wfMax - S.wfMin);
    for (let i = 0; i < f.length; i++) {
      const v = Math.min(1, Math.max(0, (f[i] - S.wfMin) / span));
      const c = pal[Math.trunc(v * (pal.length - 1))];
      px[i * 4] = c >> 16 & 255; px[i * 4 + 1] = c >> 8 & 255; px[i * 4 + 2] = c & 255; px[i * 4 + 3] = 255;
    }
    this.row = (this.row || this.rows) - 1;
    this.g.putImageData(this.line, 0, this.row);
    if (this.last) for (let i = 0; i < f.length; i++) this.last[i] += (f[i] - this.last[i]) * 0.35; else this.last = Float32Array.from(f);
    changed();
  },
  /** Кнопки и ползунок держат выбранную частоту посередине. */
  zoomTo(z) { this.zoom = Math.min(Look.ZOOM_MAX, Math.max(1, z)); this.center(); },
  center() { if (S.rate) this.pos = (S.freq - low()) / S.rate - 0.5 / this.zoom; this.clamp(); },
  clamp() { this.zoom = Math.min(Look.ZOOM_MAX, Math.max(1, this.zoom)); this.pos = Math.min(1 - 1 / this.zoom, Math.max(0, this.pos)); changed(); },
  draw() {
    if (this.follow && S.rate) { this.follow = false; if (this.zoom > 1) { this.pos = (S.freq - low()) / S.rate - 0.5 / this.zoom; this.pos = Math.min(1 - 1 / this.zoom, Math.max(0, this.pos)); } }
    $('zoom').value = Look.zoomToSlider(this.zoom);
    const cv = this.cv, dpr = devicePixelRatio || 1, w = cv.clientWidth, h = cv.clientHeight, scale = 22;
    const lo = low() + this.pos * S.rate, vis = S.rate / this.zoom, x = f => (f - lo) / vis * w, plan = S.rate ? planIn(lo, lo + vis) : [];
    const spec = h >= 380 ? Math.round(Math.min(260, h * 0.3)) : 0, top = scale + 15 + spec;
    const pw = Math.round(w * dpr), ph = Math.round(h * dpr);
    if (cv.width !== pw || cv.height !== ph) { cv.width = pw; cv.height = ph; }
    const c = cv.getContext('2d'), panel = Look.css(look.colors[0]), dim = Look.css(Look.mix(look.colors[3], look.colors[0], 0.35)), accent = Look.css(look.colors[4]);
    c.setTransform(dpr, 0, 0, dpr, 0, 0);
    c.fillStyle = Look.css(look.wf.empty); c.fillRect(0, top, w, h - top);
    c.fillStyle = panel; c.fillRect(0, 0, w, top);
    if (this.buf) {
      const b = this.buf, l = this.pos * b.width, sw = b.width / this.zoom, hh = h - top, show = this.rows > 160 ? Math.min(this.rows, hh) : this.rows;
      const n1 = Math.min(this.rows - this.row, show), split = hh * n1 / show; // на компьютере строка водопада занимает ровно один пиксель
      c.drawImage(b, l, this.row, sw, n1, 0, top, w, split);
      if (show > n1) c.drawImage(b, l, 0, sw, show - n1, 0, top + split, w, hh - split);
    }
    if (!S.rate) return;
    const y = v => scale + 15 + spec - 2 - Math.min(1, Math.max(0, (v - S.wfMin + 4) / (S.wfMax - S.wfMin + 4))) * (spec - 6);
    if (spec && this.last) {
      c.font = '11px system-ui'; c.textAlign = 'left';
      for (let v = Math.ceil(S.wfMin / 10) * 10; v <= S.wfMax; v += 10) { c.fillStyle = Look.css(look.colors[3]) + '18'; c.fillRect(0, y(v), w, 1); c.fillStyle = dim; if (v % 20 === 0) c.fillText(v, 4, y(v) - 2); }
      const f = this.last, a = this.pos * f.length, k = f.length / this.zoom / w;
      c.beginPath(); c.moveTo(0, top);
      for (let i = 0; i <= w; i++) { let v = -Infinity; for (let j = Math.floor(a + i * k), e = Math.max(j + 1, Math.floor(a + (i + 1) * k)); j < e && j < f.length; j++) v = Math.max(v, f[j]); if (v > -Infinity) c.lineTo(i, y(v)); }
      c.lineTo(w, top); c.closePath();
      c.fillStyle = accent + '30'; c.fill(); c.strokeStyle = accent; c.lineWidth = 1; c.stroke();
    }
    const tick = [500, 1250, 2500, 6250, 12500, 25000, 50000, 100000, 200000, 500000, 1e6, 2e6].find(t => t / vis * w > 62) ?? 5e6;
    c.fillStyle = dim; c.font = '11px system-ui'; c.textAlign = 'center';
    for (let t = (Math.floor(lo / tick) + 1) * tick; t < lo + vis; t += tick) { c.fillText((t / 1e6).toFixed(tick < 25000 ? 4 : tick < 100000 ? 3 : 1), x(t), 13); if (spec) c.fillRect(x(t), 17, 1, 5); }
    for (const [a, b, name] of plan) {
      const l = x(a), r = x(b);
      c.fillStyle = accent + '40'; c.fillRect(l, scale, Math.max(1, r - l - 1), 13);
      if (r - l > c.measureText(name).width + 6) { c.fillStyle = Look.css(look.colors[3]); c.fillText(name, (l + r) / 2, scale + 10); }
    }
    c.fillStyle = accent;
    const seen = S.bookmarks.filter(b => x(b.freq) >= 0 && x(b.freq) <= w);
    for (const b of seen) c.fillRect(x(b.freq) - 0.75, scale + 13, 1.5, spec ? 8 : 2);
    const names = spec ? seen.sort((a, b) => (b.freq === S.freq) - (a.freq === S.freq)) : [];
    const fx = x(S.freq), [bl, bh] = client?.cuts() ?? [-4000, 4000], from = x(S.freq + bl), size = Math.max(2, (bh - bl) / vis * w), body = scale + 15;
    const wide = size > 24; // крупно: прозрачная полоса с краями, чтобы был виден сам сигнал
    c.fillStyle = look.ink + (wide ? '14' : '55'); c.fillRect(from, body, size, h);
    if (wide) { c.fillStyle = look.ink + 'aa'; c.fillRect(from, body, 1, h); c.fillRect(from + size, body, 1, h); }
    c.fillStyle = Look.css(look.colors[5]); c.fillRect(fx - 0.75, body, 1.5, h);
    if (names.length) { // поверх линии частоты, на подложке
      c.font = '11px system-ui'; c.textAlign = 'left';
      const texts = names.map(b => b.name.slice(0, 18));
      for (const { i, x: at, row } of placeLabels(names.map((b, i) => ({ x: x(b.freq), w: c.measureText(texts[i]).width })), w, fx)) {
        const tw = c.measureText(texts[i]).width;
        c.fillStyle = panel + 'cc'; c.fillRect(at - 2, scale + 16 + row * 14, tw + 4, 13);
        c.fillStyle = accent; c.fillText(texts[i], at, scale + 26 + row * 14);
      }
    }
    if (this.hover === null) return;
    const hx = this.hover, hf = this.at(hx), mark = S.bookmarks.find(b => Math.abs(x(b.freq) - hx) < 5), db = this.last?.[Math.trunc((this.pos + hx / w / this.zoom) * this.last.length)];
    const text = [mhz(mark?.freq ?? hf), db !== undefined && T`${Math.round(db)} дБ`, mark?.name].filter(Boolean).join(' · ');
    c.fillStyle = look.ink + '88'; c.fillRect(hx, body, 1, h);
    c.font = '12px system-ui'; c.textAlign = 'left';
    const tw = c.measureText(text).width + 12, tx = Math.min(w - tw, hx + 8);
    c.fillStyle = panel; c.fillRect(tx, top + 6, tw, 20); c.fillStyle = Look.css(look.colors[3]); c.fillText(text, tx + 6, top + 20);
  },
  /** Частота под точкой экрана с шагом приёмника. */
  at(px) { const q = S.ownStep || (S.mod === 'wfm' ? 50000 : S.mod === 'cw' ? Math.min(50, S.step) : S.step); return Math.round((low() + (this.pos + px / this.cv.clientWidth / this.zoom) * S.rate) / q) * q; },
  /** Край фильтра под точкой: 0 нижний, 1 верхний, -1 нет. Только когда канал виден крупно. */
  edge(px, near) {
    if (!S.rate || !client?.ready || foreign() || S.mod === 'wfm') return -1;
    const [lo, hi] = client.cuts(), k = this.cv.clientWidth * this.zoom / S.rate, x = f => (S.freq + f - low()) * k - this.pos * this.zoom * this.cv.clientWidth;
    if ((hi - lo) * k < near * 3) return -1;
    return Math.abs(px - x(hi)) <= near ? 1 : Math.abs(px - x(lo)) <= near ? 0 : -1;
  },
  /** Пальцем край фильтра берут удержанием: простая протяжка только сдвигает водопад. */
  grab() {
    if (!this.touch || this.pts.size !== 1) return false;
    if (this.side >= 0) return true;
    if (this.moved || (this.side = this.edge(this.x0, 16)) < 0) return false;
    this.moved = true; navigator.vibrate?.(20);
    return true;
  },
  init() {
    const cv = this.cv, at = e => e.clientX - cv.getBoundingClientRect().left;
    let hold = 0;
    cv.addEventListener('pointerdown', e => { cv.setPointerCapture(e.pointerId); if (!this.pts.size) { this.moved = false; this.x0 = at(e); this.touch = e.pointerType !== 'mouse'; this.side = this.touch ? -1 : this.edge(this.x0, 6); clearTimeout(hold); if (this.touch) hold = setTimeout(() => this.grab(), 400); } else { this.moved = true; this.side = -1; } this.pts.set(e.pointerId, at(e)); });
    cv.addEventListener('pointermove', e => {
      if (!this.pts.has(e.pointerId)) return;
      const w = cv.clientWidth, old = [...this.pts.values()], prev = this.pts.get(e.pointerId), x = at(e);
      if (Math.abs(x - this.x0) > 8) this.moved = true;
      this.pts.set(e.pointerId, x);
      if (!this.moved) return;
      if (old.length > 1) {
        const now = [...this.pts.values()], d0 = Math.abs(old[0] - old[1]), d1 = Math.abs(now[0] - now[1]);
        if (d0 > 10 && d1 > 10) this.scale(d1 / d0, (now[0] + now[1]) / 2 / w);
      } else if (this.side >= 0) {
        const f = low() + (this.pos + x / w / this.zoom) * S.rate - S.freq;
        if (client?.ready) setCut(dragCut(client.cuts(), S.mod, this.side, f, client.limit));
      } else { this.pos -= (x - prev) / w / this.zoom; this.clamp(); }
    });
    const up = e => {
      clearTimeout(hold);
      const tap = this.pts.delete(e.pointerId) && !this.moved && !this.pts.size && e.type === 'pointerup';
      if (tap && S.rate && e.button === 0) go(this.at(at(e)));
    };
    cv.addEventListener('pointerup', up); cv.addEventListener('pointercancel', up);
    cv.addEventListener('wheel', e => {
      e.preventDefault();
      if (e.shiftKey) { const d = e.deltaY || e.deltaX; if (d) go(nextStep(S.freq, step(), d < 0)); } // с Shift: перестройка
      else if (Math.abs(e.deltaX) > Math.abs(e.deltaY)) { this.pos += e.deltaX / cv.clientWidth / this.zoom; this.clamp(); }
      else if (e.deltaY) this.scale(e.deltaY < 0 ? 1.2 : 1 / 1.2, at(e) / cv.clientWidth);
    }, { passive: false });
    cv.addEventListener('pointermove', e => { if (e.pointerType === 'mouse') { this.hover = at(e); cv.style.cursor = this.edge(this.hover, 6) >= 0 ? 'ew-resize' : ''; changed(); } });
    cv.addEventListener('pointerleave', () => { this.hover = null; changed(); });
    cv.addEventListener('contextmenu', e => { e.preventDefault(); if (S.rate && !this.grab()) editDialog(null, this.at(at(e))); });
  },
  scale(k, x) { const f = this.pos + x / this.zoom; this.zoom = Math.min(Look.ZOOM_MAX, Math.max(1, this.zoom * k)); this.pos = f - x / this.zoom; this.clamp(); }
};

// ---------- экран ----------
const sqlLabel = db => db === SQL_OFF ? T('SQ выкл') : T`SQ ${db} дБ`;
const toDb = v => +v === 0 ? SQL_OFF : +v + S.base; // 0 = выключен, 1..100 = шкала S-метра
let sqlDrag = false;

function statusText() {
  if (S.message) return S.message;
  if (scanner.pending) return T('Включаю сканер…');
  if (scanner.on) return S.squelch === SQL_OFF ? T('Сканер: установите порог SQ') : scanner.logic.held !== null ? T('Сканер: сигнал на канале') : T`Сканер: слежу за ${scanner.byGrid ? T('частотами') : T('каналами')} (${scanner.byGrid && S.dropped.length ? scanner.channels().filter(b => !isDropped(S.dropped, b.freq)).length : scanner.channels().length})`;
  if (S.status !== 'playing') return source() === NONE ? T('Нажмите «Слушать», чтобы выбрать приёмник') : T('Остановлено');
  return T('В эфире') + (S.sleepAt ? T(' · до ') + new Date(S.sleepAt).toLocaleTimeString('ru', { hour: '2-digit', minute: '2-digit' }) : '');
}

function render() {
  $('status').textContent = statusText();
  $('status').className = S.status === 'playing' ? 'on' : S.status === 'error' ? 'err' : '';
  $('stats').textContent = S.status !== 'playing' ? '' : [isKiwi() ? T`KiwiSDR · мест ${S.max}` : T`слушателей ${S.clients} из ${S.max}`,
    Number.isNaN(S.cpu) ? '' : T`ЦП ${Math.round(S.cpu * 100)}%`, Number.isNaN(S.temp) ? '' : `${Math.round(S.temp)} °C`].filter(Boolean).join(' · ');
  $('stats').className = S.cpu >= 0.9 || S.temp >= 75 ? 'hot' : ''; // Pi 3 сам снижает частоту при 80 °C
  $('freqText').textContent = mhz(S.freq);
  $('mid').classList.toggle('long', $('freqText').textContent.length > 8);
  $('name').textContent = current()?.name ?? T('МГц');
  $('step').value = S.ownStep; $('step').options[0].textContent = T`шаг ${stepName(step())}`;
  for (const b of document.querySelectorAll('.mute')) b.setAttribute('aria-pressed', S.muted);
  for (const b of $('modes').children) { b.setAttribute('aria-pressed', b.dataset.mod === S.mod); if (b.dataset.mod === 'wfm') b.hidden = !S.wfm && S.mod !== 'wfm'; }
  const cut = client?.ready ? client.cuts() : fitCut(S.cuts[S.mod], S.mod), fixed = S.mod === 'wfm' || foreign();
  $('flt').textContent = cut ? T`Фильтр ${stepName(cut[1] - cut[0])}` : T('Фильтр');
  $('flt').classList.toggle('own', !!fitCut(S.cuts[S.mod], S.mod) && !fixed);
  for (const id of ['flt', 'fltDown', 'fltUp']) $(id).disabled = fixed;
  $('nr').textContent = S.nr ? `NR ${S.nr}` : T('NR выкл'); $('nr').setAttribute('aria-pressed', S.nr > 0);
  const empty = source() === NONE;
  if (empty !== document.body.classList.contains('first')) { document.body.classList.toggle('first', empty); if (empty) drawStart(); }
  const none = Number.isNaN(S.smeter);
  $('bar').style.transform = `scaleX(${none ? 0 : Math.min(1, Math.max(0, (S.smeter - S.base) / 100))})`;
  $('smeter').textContent = none ? '—' : T`${Math.round(S.smeter)} дБ`;
  $('mark').style.display = S.squelch === SQL_OFF ? 'none' : 'block';
  $('mark').style.left = S.squelch - S.base + '%';
  if (!sqlDrag) { $('sql').value = S.squelch === SQL_OFF ? 0 : S.squelch - S.base; $('sqlText').textContent = sqlLabel(S.squelch); }
  tab('play', active() ? T('Стоп') : T('Слушать')); $('play').classList.toggle('on', active());
  tab('scan', scanner.on || scanner.pending ? T('Стоп сканер') : T('Сканер'));
  $('scan').setAttribute('aria-pressed', scanner.on || scanner.pending);
  $('digi').hidden = $('prev').hidden = scanner.on; $('drop').hidden = !scanner.on; tab('drop', scanner.byGrid ? T('Исключить') : T('Пропустить')); $('drop').title = scanner.byGrid ? T('Исключить частоту и искать дальше') : T('Пропускать в сканере 30 минут'); $('drop').disabled = scanner.logic.held === null;
  document.body.classList.toggle('digital', !!S.digi);
  tab('digi', S.digi ? DIGI[S.digi].name : T('Цифра/CW')); $('digi').setAttribute('aria-pressed', !!S.digi);
  if (S.digi) $('digiName').textContent = T`Расшифровка ${DIGI[S.digi].name}`;
  if (S.digi === 'cw') $('cwSpeed').options[0].textContent = reader?.wpm && !reader.fixed ? T`Авто: ${reader.wpm} WPM` : T('Авто');
  const site = source() === NONE ? '' : siteLink({ url: urlOf(source()), type: source().type, freq: S.freq, mod: S.mod });
  $('site').hidden = !site;
  if (site && $('site').getAttribute('href') !== site) { $('site').href = site; $('siteHost').textContent = new URL(site).host; }
  for (const li of $('bookmarks').children) { li.classList.toggle('cur', +li.dataset.freq === S.freq); li.classList.toggle('far', S.rate > 0 && !inBand(+li.dataset.freq)); }
  waterfall.draw();
}

function drawBookmarks() {
  const names = groupNames();
  $('bmGroup').hidden = !names.length;
  $('bmGroup').replaceChildren(new Option(T('Все закладки'), ''), ...names.map(n => new Option(n, n)));
  $('bmGroup').value = S.group;
  $('bookmarks').replaceChildren(...S.bookmarks.filter(inGroup).map(b => {
    const li = document.createElement('li'), btn = document.createElement('button'), cb = document.createElement('input'), more = document.createElement('button');
    li.dataset.freq = b.freq; li.dataset.text = `${mhz(b.freq)} ${b.name}`.toLowerCase();
    btn.textContent = `${mhz(b.freq)}   ${b.name}` + (S.priority === b.freq ? ' ★' : '') + (alerts.has(b.freq) ? ' ♪' : '') +
      (snoozed(b.freq) ? T(' · пропуск до ') + new Date(snoozed(b.freq)).toLocaleTimeString('ru', { hour: '2-digit', minute: '2-digit' }) : '');
    btn.onclick = () => go(b.freq, b.mod);
    more.textContent = '⋯'; more.className = 'more'; more.setAttribute('aria-label', T('Действия: ') + b.name); more.onclick = () => bookmarkMenu(b);
    cb.type = 'checkbox'; cb.checked = b.scan; cb.setAttribute('aria-label', T('Сканировать ') + b.name);
    cb.onchange = () => { b.scan = cb.checked; noScan[b.scan ? 'delete' : 'add'](b.freq); store.set('noScan', [...noScan]); changed(); };
    li.append(btn, more, cb);
    return li;
  }));
  filterMarks();
}
function filterMarks() { const q = $('bmFind').value.trim().toLowerCase().replace(',', '.'); for (const li of $('bookmarks').children) li.hidden = !!q && !li.dataset.text.includes(q); }

function bookmarkMenu(b) {
  const acts = [
    snoozed(b.freq) ? [T('Вернуть в сканер'), () => snooze.delete(b.freq)] : [T('Пропускать в сканере 30 минут'), () => snoozeMark(b.freq)],
    S.priority === b.freq ? [T('Снять приоритет'), () => { S.priority = null; }] : [T('Сделать приоритетным'), () => { S.priority = b.freq; }],
    [groups[b.freq] ? T`Группа: ${groups[b.freq]}` : T('Добавить в группу'), () => groupDialog(b)],
    [alerts.has(b.freq) ? T('Не уведомлять о сигнале') : T('Уведомлять о сигнале'), () => toggleAlert(b)]
  ];
  if (b.own) acts.push([T('Изменить закладку'), () => editDialog(b)], [T('Удалить закладку'), () => { if (confirm(T`Удалить закладку «${b.name}»?`)) { editOwn(b.freq, null); if (!S.bookmarks.some(x => x.freq === b.freq)) setGroup(b.freq, ''); } }]);
  $('bmTitle').textContent = `${mhz(b.freq)} ${b.name}`;
  $('bmActs').replaceChildren(...acts.map(([t, f]) => {
    const x = document.createElement('button');
    x.type = 'button'; x.textContent = t;
    x.onclick = () => { $('bm').close(); f(); store.set('priority', S.priority); drawBookmarks(); changed(); };
    return x;
  }));
  $('bm').showModal();
}

let grouping = 0;
function groupDialog(b) {
  grouping = b.freq;
  const now = groups[b.freq] ?? '', save = n => () => { $('grp').close(); setGroup(grouping, n); };
  const all = [...new Set([...Object.values(groups), T('Репитеры'), T('Вызывные')])].sort((a, b) => a.localeCompare(b));
  $('grpFor').textContent = `${mhz(b.freq)} ${b.name}`;
  $('grpName').value = now;
  $('grpPick').replaceChildren(...[...all.filter(n => n !== now).map(n => [n, save(n)]), ...(now ? [[T('Убрать из группы'), save('')]] : [])].map(([t, f]) => Object.assign(document.createElement('button'), { type: 'button', textContent: t, onclick: f })));
  $('grp').showModal();
}
$('grpForm').onsubmit = e => { e.preventDefault(); $('grp').close(); setGroup(grouping, $('grpName').value.trim()); };
$('grpCancel').onclick = () => $('grp').close();
$('bmGroup').onchange = e => { S.group = e.target.value; remember({ group: S.group }); drawBookmarks(); regroup(); };

let editing = null;
function editDialog(b, f = S.freq) {
  editing = b;
  $('eTitle').textContent = b ? T('Закладка') : T('Новая закладка');
  $('eName').value = b?.name ?? '';
  $('eFreq').value = b || f ? mhz(b?.freq ?? f) : '';
  $('eMod').value = b?.mod ?? S.mod;
  $('eErr').textContent = '';
  $('edit').showModal();
}

/** Экран блокировки и кнопки гарнитуры. */
let shown = '';
function publish() {
  if (!('mediaSession' in navigator)) return;
  const title = scanner.on && scanner.logic.held === null ? T('Сканер: жду сигнал') : `${mhz(S.freq)} ${MODES[S.mod]}${current() ? ' · ' + current().name : ''}`;
  const artist = S.message || (active() ? source().name : T('Остановлено'));
  const key = S.status + title + artist;
  if (key === shown) return;
  shown = key;
  navigator.mediaSession.metadata = new MediaMetadata({ title, artist, artwork: [{ src: 'icon-512.png', sizes: '512x512', type: 'image/png' }] });
  navigator.mediaSession.playbackState = active() ? 'playing' : 'paused';
}
if ('mediaSession' in navigator) for (const [a, f] of Object.entries({ play: () => active() ? openAudio().catch(stop) : start(), pause: stop, stop, nexttrack: () => skip(true), previoustrack: () => skip(false) }))
  try { navigator.mediaSession.setActionHandler(a, f); } catch { /* действие не поддерживается */ }

let toastTimer = 0;
function toast(s) { $('toast').textContent = s; $('toast').classList.add('show'); clearTimeout(toastTimer); toastTimer = setTimeout(() => $('toast').classList.remove('show'), 3000); }

function showLogin(err = '') {
  $('loginErr').textContent = err;
  $('user').value = creds?.user ?? '';
  if (!$('login').open) $('login').showModal();
}

for (const [mod, label] of Object.entries(MODES)) {
  const b = document.createElement('button');
  b.textContent = label; b.dataset.mod = mod; b.onclick = () => setMode(mod);
  $('modes').append(b);
}
$('fltDown').onclick = () => widen(false);
$('fltUp').onclick = () => widen(true);
$('flt').onclick = () => { if (S.cuts[S.mod]) { setCut(null); toast(T('Обычная ширина фильтра')); } else toast(T('Ширину меняют − и + или край полосы на водопаде: удержать и тянуть')); };
$('nr').onclick = () => setNr((S.nr + 1) % 3);
$('play').onclick = () => active() ? stop() : start();
$('scan').onclick = toggleScan;
$('prev').onclick = () => skip(false);
$('next').onclick = () => skip(true);
$('drop').onclick = dropFreq;
$('dropped').onclick = droppedDialog;
/** Удержание − и +: частота идёт сама, через 3 с впятеро крупнее. На краю полосы стоп: диапазон удержанием не переключаем. */
for (const [id, up] of [['down', false], ['up', true]]) {
  const b = $(id);
  let wait = 0, run = 0, held = false;
  const stop = () => { clearTimeout(wait); clearInterval(run); wait = run = 0; };
  b.onpointerdown = e => {
    if (e.button) return;
    stop(); held = false;
    wait = setTimeout(() => {
      held = true;
      let n = 0;
      run = setInterval(() => { if (!tune(nextStep(S.freq, step() * (++n > 30 ? 5 : 1), up))) stop(); }, 100);
    }, 400);
  };
  for (const t of ['pointerup', 'pointercancel', 'blur']) addEventListener(t, stop);
  b.onpointerleave = stop;
  b.oncontextmenu = e => e.preventDefault();
  b.onclick = e => { if (held && e.detail) held = false; else go(nextStep(S.freq, step(), up)); }; // отпускание после удержания не шаг
}
$('freq').onclick = () => { $('tFreq').value = S.freq ? (S.freq / 1e6).toString() : ''; $('tErr').textContent = ''; $('tune').showModal(); $('tFreq').select(); };
$('tuneForm').onsubmit = e => {
  e.preventDefault();
  const f = Math.round(parseFloat($('tFreq').value.replace(',', '.')) * 1e6);
  if (!(f > 0)) { $('tErr').textContent = T('Введите частоту, например 145.500'); return; }
  $('tune').close(); go(f);
};
$('tCancel').onclick = () => $('tune').close();
let sqlTimer = 0;
const sqlDone = () => {
  clearTimeout(sqlTimer); sqlDrag = false;
  squelch(toDb($('sql').value));
  if (S.squelch !== SQL_OFF && belowNoise()) toast(T`Порог ниже шума (${Math.round(noise())} дБ), шипение останется. Нажмите «SQ авто»`);
};
$('sql').oninput = e => { // применяем и без события change: на iPhone жест может прерваться
  sqlDrag = true; $('sqlText').textContent = sqlLabel(toDb(e.target.value));
  clearTimeout(sqlTimer); sqlTimer = setTimeout(sqlDone, 400);
};
$('sql').onchange = sqlDone;
$('sqlAuto').onclick = () => Number.isNaN(noise()) ? toast(active() ? T('Подождите пару секунд, измеряю шум') : T('Сначала включите приёмник')) : squelch(autoSquelch());
$('loginForm').onsubmit = async e => {
  e.preventDefault();
  const c = { user: $('user').value.trim(), pass: $('pass').value };
  openAudio().catch(() => {}); // пока действует разрешение от нажатия
  $('loginOk').disabled = true;
  const r = await check(c);
  $('loginOk').disabled = false;
  if (r !== 'ok') { keep?.pause(); $('loginErr').textContent = r === 'denied' ? T('Неверный логин или пароль') : T('Нет связи с сервером'); return; }
  creds = c;
  $('remember').checked ? store.set('creds', c) : store.del('creds');
  $('pass').value = '';
  $('login').close();
  start();
};
for (const [k, v] of Object.entries(MODES)) $('eMod').append(new Option(v, k));
$('editForm').onsubmit = e => {
  e.preventDefault();
  const name = $('eName').value.trim(), frequency = Math.round(parseFloat($('eFreq').value.replace(',', '.')) * 1e6);
  if (!name || !(frequency > 0)) { $('eErr').textContent = T('Введите название и частоту, например 145.500'); return; }
  const was = editing?.freq, group = groups[was];
  editOwn(was ?? null, { name, frequency, modulation: $('eMod').value });
  if (group && was !== frequency) { if (!S.bookmarks.some(x => x.freq === was)) delete groups[was]; setGroup(frequency, group); }
  $('edit').close();
};
$('eCancel').onclick = () => $('edit').close();
$('login').addEventListener('cancel', () => { scanner.pending = false; changed(); });
$('add').onclick = () => { $('menu').close(); editDialog(null); };
$('logBtn').onclick = () => { $('menu').close(); openLog(); };
$('logClear').onclick = () => { if (confirm(T('Удалить весь журнал?'))) { store.set('log', []); drawLog(); } };
for (const [id, def] of [['hang', 3], ['stay', 120]]) {
  $(id).value = store.get(id, def);
  $(id).onchange = e => { store.set(id, +e.target.value); if (scanner.on) newLogic(); };
}
$('menuBtn').onclick = () => { $('sleep').value = 0; for (const d of $('menu').querySelectorAll('.mg')) d.open = false; $('ver').textContent = T`Версия ${Look.VERSION} · ${new Date(Look.DATE + 'T12:00').toLocaleDateString(lang === 'en' ? 'en-GB' : 'ru', { day: 'numeric', month: 'long', year: 'numeric' })}`; $('menu').showModal(); fresh(); };
$('sleep').onchange = e => {
  const min = +e.target.value;
  if (min && !active()) { e.target.value = 0; $('menu').close(); return toast(T('Сначала включите приёмник')); }
  clearTimeout(sleepTimer);
  S.sleepAt = min ? Date.now() + min * 60000 : 0;
  if (min) sleepTimer = setTimeout(stop, min * 60000);
  $('menu').close(); changed();
};
const syncVol = () => { const v = store.get('vol', 100); for (const [a, b] of [['vol', 'volText'], ['vol2', 'vol2Text']]) { $(a).value = v; $(b).textContent = `${v}%`; } };
syncVol();
$('vol').oninput = $('vol2').oninput = e => { store.set('vol', +e.target.value); S.muted = false; syncVol(); changed(); };
const mute = () => { if (!active()) return toast(T('Сначала включите приёмник')); S.muted = !S.muted; changed(); };
for (const b of document.querySelectorAll('.mute')) b.onclick = mute;
STEPS.forEach((hz, i) => { if (!i) $('step').append(new Option('', 0)); $('step').append(new Option(T`шаг ${hz < 1000 ? T`${hz} Гц` : stepName(hz)}`, hz)); });
$('step').onchange = e => setStep(+e.target.value);
$('even').checked = store.get('even', false);
$('even').onchange = e => { store.set('even', e.target.checked); syncSound(); };
$('reserve').value = store.get('reserve', 'auto');
$('reserve').onchange = e => { store.set('reserve', e.target.value); reserve = new Reserve(e.target.value); node?.port.postMessage('clear'); syncSound(); }; // буфер набирается заново уже с новым запасом
$('awake').checked = store.get('awake', false);
$('awake').onchange = e => { store.set('awake', e.target.checked); if (e.target.checked && !navigator.wakeLock) toast(T('Этот браузер не умеет держать экран включённым')); keepAwake(); };
$('zIn').onclick = () => waterfall.zoomTo(waterfall.zoom * Look.ZOOM_STEP);
$('zOut').onclick = () => waterfall.zoomTo(waterfall.zoom / Look.ZOOM_STEP);
$('zAll').onclick = () => waterfall.zoomTo(1);
$('zoom').oninput = e => waterfall.zoomTo(Look.sliderToZoom(+e.target.value));
let newer = null; // версия на сервере, если она новее открытой
/** Низ меню: новая версия и что в ней, иначе что нового в этой. */
function drawNews(notes) {
  $('newsTitle').textContent = newer ? T`Доступна версия ${newer}` : T('Что нового');
  $('news').replaceChildren(...(newer ? [['', [notes]]] : Look.NEWS).flatMap(([v, l]) => [...(v ? [Object.assign(document.createElement('h3'), { textContent: T`Версия ${v}` })] : []), ...l.map(t => Object.assign(document.createElement('li'), { textContent: t }))]));
  $('update').classList.toggle('new', !!newer); // заливка только когда есть что ставить
  $('update').textContent = newer ? T`Обновить до ${newer}` : T('Проверить обновление');
}
async function fresh() {
  let v = null, notes = '';
  try { const r = await fetch('version.json', { cache: 'no-store' }); if (r.ok) { const j = await r.json(); v = j.version; notes = (lang === 'en' && j.notes_en) || j.notes || ''; } } catch { /* нет сети */ }
  newer = v && Look.isNewer(v, Look.VERSION) ? v : null; drawNews(notes);
  return { v, notes };
}
drawNews();
$('newsBtn').onclick = () => { $('menu').close(); $('whatsnew').showModal(); };
$('update').onclick = async () => {
  if (newer) { stop(); return location.reload(); }
  $('menu').close();
  const { v, notes } = await fresh();
  if (!v) return toast(T('Не удалось проверить обновление'));
  if (!newer) return toast(T`У вас последняя версия: ${Look.VERSION}`);
  if (confirm(T`Доступна версия ${v}, у вас ${Look.VERSION}.\n${notes}\nОбновить?`)) { stop(); location.reload(); }
};
/** Не занимаем два места на приёмнике. С учётной записью OpenWebRX открываем сразу после входа. */
$('web').onclick = () => {
  const s = source();
  if (s === NONE) { $('menu').close(); return openFind(); }
  const url = new URL(urlOf(s));
  stop();
  if (!s.owrxUser || isKiwi()) { location.href = siteLink({ url: urlOf(s), type: s.type, freq: S.freq, mod: S.mod }); return; }
  const f = document.createElement('form');
  f.method = 'POST'; f.action = `${url}login?ref=${encodeURIComponent(url.pathname)}`; f.hidden = true;
  for (const [name, value] of [['user', s.owrxUser], ['password', s.owrxPass ?? '']]) { const x = document.createElement('input'); x.type = 'hidden'; x.name = name; x.value = value; f.append(x); }
  document.body.append(f); f.submit(); f.remove();
};

// ---------- справочник источников ----------
$('band').onchange = e => selectBand(e.target.value);
$('source').onchange = e => {
  const v = e.target.value;
  drawSources();
  if (v === '+find') openFind(); else if (v === '+list') openSources(); else setSource(v);
};
/** Строка списка: заголовок и мелкая подпись. */
function listRow(title, sub, click) {
  const li = document.createElement('li'), b = document.createElement('button'), small = document.createElement('small');
  b.type = 'button'; small.textContent = sub; b.append(title, small); b.onclick = click; li.append(b);
  return li;
}
function saveSources() { store.set('sources', sources); drawSources(); }
function openSources() {
  $('srcList').replaceChildren(...favFirst().map(s => {
    const x = catalog?.find(x => x.url === urlOf(s));
    const li = listRow(s.name, [...(x ? whereIs(x) : []), new URL(urlOf(s)).host, T('изменить')].join(' · '), () => { $('sources').close(); editSource(s); });
    const acts = document.createElement('div');
    acts.append(textBtn(s.fav ? '★' : '☆', s.fav ? T('Убрать из избранных') : T('В избранные'), () => { s.fav = !s.fav; saveSources(); openSources(); }), ...(x ? [mapLink(x)] : []));
    li.append(acts);
    li.firstChild.setAttribute('aria-current', s === source());
    return li;
  }));
  $('srcEmpty').hidden = sources.length > 0;
  if (!$('sources').open) $('sources').showModal();
}
let editedSource = null;
function editSource(s) {
  editedSource = s;
  const home = s?.id === HOME;
  $('sTitle').textContent = s ? T('Источник SDR') : T('Новый источник');
  $('sType').value = s?.type ?? 'owrx'; $('sType').disabled = home; syncType();
  $('sName').value = s?.name ?? ''; $('sUrl').value = s ? urlOf(s) : ''; $('sUrl').disabled = home;
  $('sBasic').hidden = !home; $('sNoBasic').hidden = home;
  $('sUser').value = home ? creds?.user ?? '' : ''; $('sPass').value = home ? creds?.pass ?? '' : '';
  $('sOwrxUser').value = s?.owrxUser ?? ''; $('sOwrxPass').value = s?.owrxPass ?? ''; $('sKey').value = s?.key ?? '';
  $('sDelete').hidden = !s; $('sErr').textContent = '';
  $('source1').showModal(); $('source1').scrollTop = 0;
}
/** У KiwiSDR нет ни basic-авторизации, ни учётной записи OpenWebRX: только пароль приёмника. */
function syncType() {
  const kiwi = $('sType').value === 'kiwi';
  $('sOwrx').hidden = kiwi; $('sNoBasic').hidden = kiwi || editedSource?.id === HOME;
  $('sBasicTitle').hidden = kiwi;
  $('sKeyName').textContent = kiwi ? T('Пароль приёмника, если его дал владелец') : T('Ключ смены диапазона (magic key), если его дал владелец');
}
$('sType').onchange = syncType;
$('sUrl').onchange = () => { const l = parseLink($('sUrl').value), x = l && catalog?.find(x => x.url === l.url); if (x) { $('sType').value = x.t ?? 'owrx'; syncType(); } };
function addSource(name, link) {
  const own = isOwn(link.url), id = own ? HOME : 's' + Date.now();
  sources.push(own ? { id, name } : { id, name, url: link.url, ...(link.type === 'kiwi' ? { type: 'kiwi' } : {}) });
  if (link.freq) store.set('st.' + id, { freq: link.freq, mod: link.mod in MODES ? link.mod : 'nfm' });
  return sources.at(-1);
}
$('srcForm').onsubmit = async e => {
  e.preventDefault();
  let s = editedSource;
  const link = parseLink($('sUrl').value), home = s?.id === HOME, fresh = !s;
  if (!home) {
    if (!link) { $('sErr').textContent = T('Введите адрес, например https://sdr.example.ru'); return; }
    if (!canPlay(link.url)) { $('sErr').textContent = T('Браузер пускает только на адреса https. Приёмники по http работают в программе для компьютера и на Android'); return; }
    if (isOwn(link.url)) link.url = HOME_URL;
    if (sources.some(x => x !== s && urlOf(x) === link.url)) { $('sErr').textContent = T('Этот адрес уже есть в справочнике'); return; }
  }
  const user = $('sUser').value.trim(), pass = $('sPass').value;
  if (home && (user !== (creds?.user ?? '') || pass !== (creds?.pass ?? ''))) {
    if (!user) { creds = null; store.del('creds'); setCookie(null); if (isHome()) stop(); }
    else {
      const r = await check({ user, pass });
      if (r === 'denied') { if (creds) setCookie(creds); $('sErr').textContent = T('Неверный логин или пароль сайта'); return; }
      creds = { user, pass }; store.set('creds', creds);
    }
  }
  const name = $('sName').value.trim() || (home ? T('Мой приёмник') : new URL(link.url).host);
  const type = $('sType').value;
  if (fresh) s = addSource(name, { ...link, type });
  const moved = !home && (urlOf(s) !== link.url || (s.type ?? 'owrx') !== type);
  if (!home) { if (type === 'kiwi') s.type = 'kiwi'; else delete s.type; }
  Object.assign(s, { name, owrxUser: $('sOwrxUser').value.trim(), owrxPass: $('sOwrxPass').value, key: $('sKey').value.trim() });
  if (moved) {
    const now = s === source();
    store.del('st.' + s.id);
    if (link.url === HOME_URL) { s.id = HOME; delete s.url; } else s.url = link.url;
    if (now) sourceId = s.id;
  }
  saveSources();
  $('source1').close();
  if (fresh || moved && s === source()) setSource(s.id);
};
$('sCancel').onclick = () => $('source1').close();
$('sDelete').onclick = () => {
  const s = editedSource;
  if (!confirm(T`Удалить источник «${s.name}»?`)) return;
  const was = s === source();
  sources = sources.filter(x => x !== s); store.del('st.' + s.id); saveSources();
  if (s.id === HOME) { creds = null; store.del('creds'); setCookie(null); }
  $('source1').close();
  if (was) { stop(); setSource(sources[0]?.id ?? ''); }
};
$('srcBtn').onclick = () => { $('menu').close(); openSources(); if (!catalog) loadCatalog().then(() => { if ($('sources').open) openSources(); }, () => {}); };
$('srcAdd').onclick = () => { $('sources').close(); editSource(null); };
$('srcFind').onclick = () => { $('sources').close(); openFind(); };
$('srcMap').onclick = async () => { $('sources').close(); await openFind(); showMap(true); };

/** Своё место: локатор или координаты. Хранится только в этом браузере. */
const myPlace = () => parsePlace(store.get('place', ''));
const whereIs = x => { const me = myPlace(); return [...(me ? [T`${distanceKm(...me, x.lat, x.lon)} км от вас`] : []), locator(x.lat, x.lon)]; };
const textBtn = (text, label, click) => { const b = Object.assign(document.createElement('button'), { type: 'button', textContent: text, className: 'map', onclick: click }); b.setAttribute('aria-label', label); return b; };
const mapLink = x => textBtn(T('Карта'), T`${x.name} на карте`, () => { $('sources').close(); $('find').open ? showMap(true, x.url) : openFind(x.url); });
const known = x => sources.find(s => urlOf(s) === (isOwn(x.url) ? HOME_URL : x.url));
/** Добавить приёмник из базы в справочник; play: сразу слушать. */
function take(x, play) {
  const first = !sources.length, s = known(x) ?? addSource(x.name.slice(0, 60), { url: x.url, type: x.t, freq: x.freq, mod: x.mod });
  saveSources();
  if (play) { $('find').close(); setSource(s.id); if (!active()) start(); }
  else { if (first) setSource(s.id); toast(T`Добавлен: ${s.name}`); drawFind(); }
}
/** Список или карта. Карта грузится, только когда её открыли. */
function showMap(on, at = null) {
  $('fAsList').setAttribute('aria-pressed', !on); $('fAsMap').setAttribute('aria-pressed', on);
  $('fListBox').hidden = on; $('fMap').hidden = !on;
  $('fMap').replaceChildren();
  if (!on) return;
  const f = document.createElement('iframe');
  f.title = T('Карта приёмников');
  f.src = 'map.html#' + encodeURIComponent(JSON.stringify({ me: myPlace(), at, http: canHttp, kiwi: true, f: filter(), added: (catalog ?? []).filter(known).map(x => x.url) }));
  $('fMap').append(f);
}
addEventListener('message', e => {
  if (e.origin !== location.origin || e.data?.type !== 'map' || e.source !== $('fMap').firstChild?.contentWindow) return;
  const x = catalog?.find(x => x.url === e.data.url);
  if (x) take(x, e.data.act === 'play');
});
$('fAsList').onclick = () => { showMap(false); drawFind(); };
$('fAsMap').onclick = () => showMap(true);
$('find').addEventListener('close', () => $('fMap').replaceChildren());
let catalog = null, checked = '';
const filter = () => ({ live: $('fLive').checked, band: $('fBand').value, type: $('fType').value });
$('fBand').append(new Option(T('Любой диапазон'), ''), ...Object.entries(BANDS).map(([k, v]) => new Option(v, k)));
$('fLive').checked = store.get('fLive', true);
for (const id of ['fBand', 'fType', 'fLive']) $(id).onchange = () => { store.set('fLive', $('fLive').checked); drawFind(); if (!$('fMap').hidden) showMap(true); };
async function loadCatalog() {
  const r = await fetch('receivers2.json');
  if (!r.ok) throw new Error(r.status);
  const j = await r.json();
  catalog = j.receivers; checked = j.checked ?? '';
}
function setPlace(text, err = 'fPlaceErr') {
  const ok = !text.trim() || parsePlace(text);
  $(err).textContent = ok ? '' : T('Не понял место. Примеры: KO85ts или 55.75, 37.62');
  if (ok) { store.set('place', text.trim()); drawFind(); if (!$('fMap').hidden) showMap(true); drawStart(); }
}
/** Поле «моё место» и кнопка «Определить»: в открытой базе и на первом экране. */
function placeField(input, btn, err) {
  $(input).onchange = e => setPlace(e.target.value, err);
  $(input).onkeydown = e => { if (e.key === 'Enter') { e.preventDefault(); setPlace(e.target.value, err); } };
  $(btn).onclick = () => {
    if (!navigator.geolocation) { $(err).textContent = T('Браузер не умеет определять место, введите его вручную'); return; }
    $(err).textContent = T('Определяю…');
    navigator.geolocation.getCurrentPosition(p => { $(input).value = locator(p.coords.latitude, p.coords.longitude); setPlace($(input).value, err); },
      e => { $(err).textContent = (e.code === 1 ? T('Нет разрешения на геолокацию') : T('Не удалось определить место')) + T(', введите его вручную'); }, { timeout: 15000, maximumAge: 3600000 });
  };
}
placeField('fPlace', 'fLocate', 'fPlaceErr');
placeField('stPlace', 'stLocate', 'stErr');
$('stAll').onclick = () => openFind();
$('stMap').onclick = () => $('srcMap').click();
$('stAdd').onclick = () => editSource(null);
/** Справочник пуст: предлагаем три ближайших приёмника. Сами ничего не добавляем. */
async function drawStart() {
  if (source() !== NONE) return;
  const me = myPlace();
  $('stPlace').value = store.get('place', '');
  $('stNote').textContent = me ? T('Ближайшие работающие приёмники:') : T('Укажите своё место, и здесь появятся три ближайших приёмника.');
  $('stList').replaceChildren();
  if (!me) return;
  try { if (!catalog) await loadCatalog(); } catch { $('stNote').textContent = T('Не удалось загрузить список'); return; }
  $('stList').replaceChildren(...nearest(catalog, me, canPlay).map(x => listRow(x.name, [T`${x.km} км от вас`, bandText(x.b), x.t ? 'KiwiSDR' : 'OpenWebRX'].filter(Boolean).join(' · '), () => take(x, true))));
}
async function openFind(at = null) {
  $('fPlace').value = store.get('place', ''); $('fPlaceErr').textContent = '';
  $('fText').value = ''; $('fNote').textContent = T('Загрузка…'); $('fList').replaceChildren();
  showMap(false); $('find').showModal();
  try {
    await loadCatalog();
  } catch { if (!catalog) { $('fNote').textContent = T('Не удалось загрузить список'); return; } }
  drawFind();
  if (at) showMap(true, at);
}
function drawFind() {
  if (!catalog) return;
  const q = $('fText').value.toLowerCase().split(/\s+/).filter(Boolean);
  const o = filter(), l = catalog.filter(x => { if (!fits(x, o)) return false; const t = (x.name + ' ' + x.url + ' ' + locator(x.lat, x.lon) + ' ' + bandText(x.b) + (x.t ? ' kiwisdr' : ' openwebrx')).toLowerCase(); return q.every(w => t.includes(w)); });
  const me = myPlace();
  if (me) { const km = new Map(l.map(x => [x, distanceKm(...me, x.lat, x.lon)])); l.sort((a, b) => km.get(a) - km.get(b)); }
  $('fNote').textContent = T`Найдено ${l.length}` + (l.length > 100 ? T(', показаны первые 100') : '') + (me ? T(', сначала ближние') : T('. Укажите своё место, и ближние будут первыми')) + (checked ? T`. Проверено ${new Date(checked).toLocaleDateString('ru')}` : '');
  $('fList').replaceChildren(...l.slice(0, 100).map(x => {
    const ok = canPlay(x.url), state = x.ok === 1 ? T('● работает') : x.ok === 0 ? T('○ не отвечает') : '';
    const li = listRow(x.name, [state, bandText(x.b), x.n && T`мест ${x.n}`, ...whereIs(x), x.t ? 'KiwiSDR' : 'OpenWebRX', new URL(x.url).host, !ok && HTTP_NOTE].filter(Boolean).join(' · '), () => take(x, true));
    const acts = document.createElement('div'), has = known(x), add = textBtn(has ? T('✓ Добавлен') : T('Добавить'), `${has ? T('Добавлен') : T('Добавить')}: ${x.name}`, () => take(x, false));
    li.firstChild.disabled = !ok; add.disabled = !ok || !!has;
    acts.append(add, mapLink(x)); li.append(acts);
    return li;
  }));
}
$('fText').oninput = drawFind;
$('fText').onkeydown = e => { if (e.key === 'Enter') e.preventDefault(); };

SCAN_STEPS.forEach((s, i) => $('scanStep').append(new Option(stepName(s), i)));
const syncScan = () => { $('scanMode').value = scanner.byGrid ? 'grid' : 'marks'; $('scanStep').value = store.get('scanStep', 7); $('scanStepBox').hidden = !scanner.byGrid; $('dropped').hidden = !S.dropped.length; $('dropped').textContent = T`Исключённые частоты: ${S.dropped.length}`; };
$('scanMode').onchange = e => { store.set('scanMode', e.target.value); syncScan(); if (scanner.on) newLogic(); changed(); };
$('scanStep').onchange = e => { store.set('scanStep', +e.target.value); if (scanner.on) newLogic(); changed(); };
syncScan();
let installEvent = null;
const installed = matchMedia('(display-mode: standalone)').matches || navigator.standalone === true || / Electron\//.test(navigator.userAgent);
function openGuide() {
  const [title, steps] = installGuide(navigator.userAgent, navigator.maxTouchPoints);
  $('gTitle').textContent = title;
  $('gSteps').replaceChildren(...steps.map(t => Object.assign(document.createElement('li'), { textContent: t })));
  $('gNever').checked = store.get('noGuide', false);
  $('guide').showModal();
}
addEventListener('beforeinstallprompt', e => { e.preventDefault(); installEvent = e; $('gInstall').hidden = false; });
addEventListener('appinstalled', () => { store.set('noGuide', true); $('guide').close(); });
$('gInstall').onclick = () => { installEvent?.prompt(); installEvent = null; $('gInstall').hidden = true; };
$('gNever').onchange = e => store.set('noGuide', e.target.checked);
$('install').hidden = installed;
$('install').onclick = () => { $('menu').close(); openGuide(); };
for (const m of [desk, tall]) m.addEventListener('change', () => { waterfall.buf = null; layout(); });
addEventListener('resize', changed);
document.addEventListener('visibilitychange', () => { keepAwake(); if (!document.hidden) { if (active() && !keep?.paused) ctx?.resume(); changed(); } });

// ---------- «Поделиться» ----------
$('shareBtn').onclick = $('shareItem').onclick = async () => {
  $('menu').close();
  const s = source();
  if (s === NONE) return toast(T('Сначала выберите приёмник'));
  const url = shareLink(location.origin + location.pathname, { url: urlOf(s), name: s.name, type: s.type, freq: S.freq, mod: S.mod }), text = `${s.name}${S.freq ? T`, ${mhz(S.freq)} МГц ${MODES[S.mod]}` : ''}`;
  if (matchMedia('(pointer:coarse)').matches && navigator.share) return navigator.share({ title: 'SDR3X', text, url }).catch(() => {});
  try { await navigator.clipboard.writeText(url); toast(T('Ссылка скопирована: ') + text); } catch { $('shUrl').value = url; $('shLink').showModal(); $('shUrl').select(); }
};
$('shLink').querySelector('form').onsubmit = () => {};
/** Открыли ссылку «Поделиться»: сначала показываем, что в ней. */
function openShared() {
  const x = parseShare(location.hash);
  if (!location.hash.startsWith('#rx=')) return false;
  history.replaceState(null, '', location.pathname);
  if (!x) { toast(T('Ссылка на приёмник повреждена')); return true; }
  const ok = canPlay(x.url);
  $('shName').textContent = x.name;
  $('shInfo').textContent = [x.freq && T`${mhz(x.freq)} МГц ${MODES[x.mod] ?? ''}`, x.type === 'kiwi' ? 'KiwiSDR' : 'OpenWebRX', new URL(x.url).host].filter(Boolean).join(' · ');
  $('shNote').textContent = ok ? T('Приёмник добавится в ваш справочник.') : T('Этот приёмник работает по http, браузер туда не пускает. Откройте его сайт или возьмите SDR3X для компьютера или Android.');
  $('shPlay').hidden = !ok;
  $('shPlay').onclick = () => {
    $('shared').close();
    const s = known(x), have = s && x.freq > 0;
    if (have) store.set('st.' + s.id, { ...store.get('st.' + s.id, {}), freq: x.freq, mod: x.mod in MODES ? x.mod : 'nfm', profile: null });
    take({ ...x, t: x.type === 'kiwi' ? 'kiwi' : undefined }, true);
  };
  $('shSite').href = siteLink(x);
  $('shared').showModal();
  return true;
}
addEventListener('hashchange', openShared);

// ---------- экспорт и импорт ----------
$('srcExport').onclick = () => {
  const a = document.createElement('a'), u = URL.createObjectURL(new Blob([JSON.stringify(exportData(sources.map(s => ({ ...s, url: urlOf(s) })), store.get('own', []), groups), null, 2)], { type: 'application/json' }));
  a.href = u; a.download = 'sdr3x.json'; a.click(); setTimeout(() => URL.revokeObjectURL(u), 60000);
  toast(T('Сохранены источники и закладки. Паролей в файле нет'));
};
$('srcImport').onclick = () => $('srcFile').click();
$('srcFile').onchange = async e => {
  const file = e.target.files[0], d = file && file.size < 5e6 ? importData(await file.text()) : null;
  e.target.value = '';
  if (!d) return toast(T('Это не файл SDR3X'));
  const first = !sources.length;
  let n = 0;
  for (const s of d.sources) {
    if (sources.some(x => urlOf(x) === (isOwn(s.url) ? HOME_URL : s.url))) continue;
    n++; const made = addSource(s.name, s); made.id += made.id === HOME ? '' : '-' + n; if (s.fav) made.fav = true;
  }
  const own = store.get('own', []), have = new Set(own.map(b => b.frequency)), add = d.bookmarks.filter(b => !have.has(b.frequency) && have.add(b.frequency));
  store.set('own', [...own, ...add]); saveSources();
  if (d.groups) { groups = { ...d.groups, ...groups }; store.set('groups', groups); }
  if (first && n) setSource(sources[0].id); else loadBookmarks();
  openSources(); toast(T`Добавлено: источников ${n}, закладок ${add.length}`);
};

// ---------- обмен по Wi-Fi ----------
// маскот внизу меню: только в программе для Raspberry Pi, остальным картинка не загружается
if (window.sdr3xApp?.pi) { $('mascot').src = 'hertz.svg'; $('mascot').hidden = false; }
if (window.sdr3xLan) {
  const now = () => {
    const m = new Map(), put = (k, v) => m.has(k) || m.set(k, v);
    for (const s of sources) put('s:' + (s.lan ?? urlOf(s)), lanSource(s.name, s.type === 'kiwi', s.fav));
    for (const b of store.get('own', [])) put('b:' + b.frequency, lanMark(b.name, b.modulation));
    return m;
  };
  const marks = () => { const l = store.get('lanMarks', null); return l && new Map(l.map(x => [x.k, x])); };
  const touch = () => store.set('lanMarks', [...lanTouch(now(), marks(), Date.now()).values()]);
  const trash = () => store.get('lanTrash', []), redraw = was => {
    if (!sources.includes(was) && was !== NONE) { stop(); setSource(sources[0]?.id ?? ''); } else if (was === NONE && sources.length) setSource(sources[0].id);
    drawSources(); loadBookmarks(); changed(); if ($('sources').open) openSources();
  };
  LAN = { changed: () => { touch(); window.sdr3xLan.send('changed'); } };
  touch();
  /** null только отдать своё, иначе слить с чужим и сохранить. */
  const exchange = items => {
    touch();
    const mine = marks();
    if (!items) return { items: [...mine.values()] };
    const theirs = lanRead(items), seen = new Map(theirs.map(x => [x.k, x])), all = lanMerge(mine, theirs), line = v => v ? v.join('\n') : '', was = source();
    const change = [...all.values()].filter(x => line(x.v) !== line(mine.get(x.k)?.v)), gone = [];
    let own = store.get('own', []), n = 0;
    for (const { k, v } of change) {
      const id = k.slice(2);
      if (k[0] === 's') {
        let s = sources.find(s => (s.lan ?? urlOf(s)) === id);
        if (!v) { if (s) { gone.push({ ...s }); sources = sources.filter(x => x !== s); } continue; }
        if (!s) { // приёмник этого же сервера может прийти под вторым именем: помним его адрес
          s = isOwn(id) && !sources.some(x => x.id === HOME) ? { id: HOME, ...(id === HOME_URL ? {} : { lan: id }) } : { id: 's' + Date.now() + '-' + ++n, url: id };
          sources.push(s);
        }
        s.name = v[0]; if (v[1]) s.type = 'kiwi'; else delete s.type; if (v[2]) s.fav = true; else delete s.fav;
      } else {
        const b = own.find(b => b.frequency === +id);
        if (!v) { if (b) { gone.push(b); own = own.filter(x => x !== b); } } else if (b) Object.assign(b, { name: v[0], modulation: v[1] }); else own.push({ name: v[0], frequency: +id, modulation: v[1] });
      }
    }
    const keep = LAN; LAN = null; // это не правка пользователя
    if (change.length) { store.set('own', own); store.set('sources', sources); }
    if (gone.length) store.set('lanTrash', [...trash(), ...gone].slice(-500));
    LAN = keep;
    const have = now();
    store.set('lanMarks', [...all.values()].filter(x => !x.v || have.has(x.k))); // не сохранилось: не считать удалённым
    if (change.length) redraw(was);
    return { items: [...all.values()], got: change.filter(x => x.v).length, gone: gone.length, sent: [...all.values()].filter(x => line(x.v) !== line(seen.get(x.k)?.v)).length };
  };
  window.sdr3xLan.onExchange(exchange);
  const win = lanWindow($('lanBox'), window.sdr3xLan, {
    gone: () => trash().length, forget: () => store.del('lanTrash'),
    restore() {
      const was = source(), own = store.get('own', []), t = trash();
      for (const x of t) if (x.frequency) { if (!own.some(b => b.frequency === x.frequency)) own.push(x); } else if (!sources.some(s => s.id === x.id || urlOf(s) === urlOf(x))) sources.push(x);
      store.del('lanTrash'); store.set('sources', sources); store.set('own', own); redraw(was);
    }
  });
  $('lanBtn').hidden = false;
  $('lanBtn').onclick = () => { $('menu').close(); $('lan').showModal(); win.open(); };
  $('lan').addEventListener('close', win.close);
  window.sdr3xLan.send('hello');
}

// ---------- кнопки и клавиши ----------
$('lang').value = store.get('lang', '');
$('lang').onchange = e => { if (e.target.value) store.set('lang', e.target.value); else store.del('lang'); location.reload(); };
$('digi').onclick = openDigi;
$('digiOff').onclick = () => setDigi('');
for (const b of $('tabs').children) b.onclick = () => showTab(b.dataset.tab);
$('bmFind').oninput = filterMarks;
$('addMark').onclick = () => editDialog(null);
$('keysBtn').onclick = () => { $('menu').close(); $('keys').showModal(); };
const KEYS = {
  Space: () => $('play').click(), Enter: () => $('freq').click(), KeyS: toggleScan, KeyD: openDigi, KeyX: dropFreq, KeyB: () => editDialog(null), KeyL: () => $('shareBtn').click(),
  ArrowRight: e => go(nextStep(S.freq, step() * (e.shiftKey ? 10 : 1), true)), ArrowLeft: e => go(nextStep(S.freq, step() * (e.shiftKey ? 10 : 1), false)),
  ArrowUp: () => skip(false), ArrowDown: () => skip(true),
  BracketLeft: () => widen(false), BracketRight: () => widen(true), KeyN: () => $('nr').click(), KeyV: mute,
  KeyM: () => { const l = Object.keys(MODES).filter(m => m !== 'wfm' || S.wfm); setMode(l[(l.indexOf(S.mod) + 1) % l.length]); }, KeyQ: () => $('sqlAuto').click(),
  Equal: () => $('zIn').click(), NumpadAdd: () => $('zIn').click(), Minus: () => $('zOut').click(), NumpadSubtract: () => $('zOut').click(), Digit0: () => $('zAll').click(),
  KeyF: () => document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen?.().catch(() => {}), Slash: () => $('keys').showModal()
};
addEventListener('keydown', e => {
  if (e.ctrlKey || e.metaKey || e.altKey || document.querySelector('dialog[open]')) return;
  const t = e.target;
  if (t.matches?.('input:not([type=range]):not([type=checkbox]),select,textarea,audio') || t.matches?.('input[type=range]') && e.code.startsWith('Arrow')) return;
  if (t.matches?.('button,summary,a,input') && ['Space', 'Enter'].includes(e.code) && e.detail !== undefined && t.matches(':focus-visible')) return; // кнопка с фокусом нажимается сама
  const f = KEYS[e.code];
  if (f && !(e.repeat && !e.code.startsWith('Arrow'))) { e.preventDefault(); f(e); }
});

waterfall.init();
initLook();
applyLook();
loadSource();
layout();
changed();
{ // открыты из уведомления, когда приложение было закрыто
  const q = new URLSearchParams(location.search), f = +q.get('tune');
  if (f > 0) { tune(f, q.get('mod') ?? 'nfm'); history.replaceState(null, '', './'); toast(T('Нажмите «Слушать»')); }
}
if (!openShared() && !installed && !store.get('noGuide', false)) openGuide();
navigator.serviceWorker?.register('sw.js').catch(e => console.warn('service worker', e));
