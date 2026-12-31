// Расшифровка телеграфа по звуку, прямо в программе: приёмник для этого ничего уметь не должен. То же в Android: Morse.kt.
const LAT = { '.-': 'A', '-...': 'B', '-.-.': 'C', '-..': 'D', '.': 'E', '..-.': 'F', '--.': 'G', '....': 'H', '..': 'I', '.---': 'J', '-.-': 'K', '.-..': 'L', '--': 'M', '-.': 'N', '---': 'O', '.--.': 'P', '--.-': 'Q', '.-.': 'R', '...': 'S', '-': 'T', '..-': 'U', '...-': 'V', '.--': 'W', '-..-': 'X', '-.--': 'Y', '--..': 'Z' };
const RUS = { '.-': 'А', '-...': 'Б', '.--': 'В', '--.': 'Г', '-..': 'Д', '.': 'Е', '...-': 'Ж', '--..': 'З', '..': 'И', '.---': 'Й', '-.-': 'К', '.-..': 'Л', '--': 'М', '-.': 'Н', '---': 'О', '.--.': 'П', '.-.': 'Р', '...': 'С', '-': 'Т', '..-': 'У', '..-.': 'Ф', '....': 'Х', '-.-.': 'Ц', '---.': 'Ч', '----': 'Ш', '--.-': 'Щ', '--.--': 'Ъ', '-.--': 'Ы', '-..-': 'Ь', '..-..': 'Э', '..--': 'Ю', '.-.-': 'Я' };
const SIGNS = { '-----': '0', '.----': '1', '..---': '2', '...--': '3', '....-': '4', '.....': '5', '-....': '6', '--...': '7', '---..': '8', '----.': '9', '..--..': '?', '-..-.': '/', '-...-': ' = ', '.-.-.-': '.', '--..--': ',', '-....-': '-', '.-.-.': ' + ', '...-.-': ' <SK> ', '.--.-.': '@', '-.--.': '(', '-.--.-': ')', '---...': ':' };
/** Код знака или ' ' -> буква. Одни и те же знаки читаются латиницей или кириллицей. */
export const letter = (code, rus) => code === ' ' ? ' ' : (rus ? RUS : LAT)[code] ?? SIGNS[code] ?? '□';

const HOP = 60, WIN = 240, LOW = 350, STEP = 50, BINS = 19, KEEP = 600, AHEAD = 160, NEAR = 60; // отсчёт 5 мс; запас вперёд 0,8 с, чтобы не терять начало передачи
export class Morse {
  static T = Array.from({ length: BINS }, (_, b) => { const c = new Float32Array(WIN), s = new Float32Array(WIN); for (let i = 0; i < WIN; i++) { const w = 0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / WIN), a = 2 * Math.PI * (LOW + b * STEP) * i / 12000; c[i] = w * Math.cos(a) / WIN; s[i] = w * Math.sin(a) / WIN; } return [c, s]; });
  buf = new Float32Array(WIN); fill = 0;
  bin = -1; hist = []; low = 0; high = 0; tick = 0;
  runs = []; on = false; len = 0; marks = []; gaps = []; dit = 0; code = ''; spaced = true; wait = [];
  /** Скорость вручную, WPM; 0: определять самим. */
  fixed = 0;
  setSpeed(w) {
    this.fixed = w; this.marks = []; this.gaps = [];
    this.dit = w ? 240 / w : 0; this.edge = this.dit * 2; this.known = w > 0;
  }
  get wpm() { return this.dit ? Math.round(240 / this.dit) : 0; } // точка в шагах по 5 мс
  get tone() { return this.bin < 0 ? 0 : LOW + this.bin * STEP; }

  /** Звук 12 кГц -> новые знаки (коды и пробелы). */
  push(pcm) {
    const out = [];
    for (const v of pcm) {
      this.buf[this.fill++] = v;
      if (this.fill === WIN) { this.hop(out); this.buf.copyWithin(0, HOP); this.fill = WIN - HOP; }
    }
    return out;
  }
  hop(out) {
    const a = new Float32Array(BINS);
    for (let b = 0; b < BINS; b++) { const [c, s] = Morse.T[b]; let x = 0, y = 0; for (let i = 0; i < WIN; i++) { x += this.buf[i] * c[i]; y += this.buf[i] * s[i]; } const p = x * x + y * y; a[b] = Math.sqrt(p); }
    this.hist.push(a); if (this.hist.length > KEEP) this.hist.shift();
    if (this.hist.length <= AHEAD) return;
    if (this.tick++ % 10 === 0) {
      this.pick();
      const up = (x, y) => x - y, all = this.hist.map(h => h[this.bin]), at = all.length - 1 - AHEAD, near = all.slice(Math.max(0, at - NEAR), at + NEAR).sort(up);
      all.sort(up);
      this.low = all[Math.floor(all.length * 0.25)]; const high = all[Math.floor(all.length * 0.92)];
      this.heard = high > this.low * 4 && high > 3;
      this.high = Math.max(near[Math.floor(near.length * 0.9)], this.low * 5, Math.sqrt(this.low * high)); // уровень рядом: сигнал замирает
    }
    // среднее примерно за полточки: шум глаже, а точки ещё целы
    const mid = this.hist.length - 1 - AHEAD, half = this.dit >= 17 ? 4 : this.dit >= 13 ? 3 : this.dit >= 9 ? 2 : this.dit >= 7 ? 1 : 0;
    let v = 0; for (let i = mid - half; i <= mid + half; i++) v += this.hist[Math.max(0, i)][this.bin] / (2 * half + 1);
    const k = (v - this.low) / (this.high - this.low || 1);
    this.key(this.heard && (this.on ? k > 0.4 : k > 0.55), out);
  }
  /** Самый сильный тон рядом с разбираемым местом, с запасом вперёд: новую станцию ловим с первого знака. */
  pick() {
    const at = this.hist.length - 1 - AHEAD, part = this.hist.slice(Math.max(0, at - 60), at + 140), n = Math.floor(part.length * 0.85);
    const power = b => part.map(h => h[b]).sort((x, y) => x - y)[n];
    let top = 0, best = -1;
    for (let b = 0; b < BINS; b++) { const v = power(b); if (v > best) { best = v; top = b; } }
    if (this.bin < 0 || best > power(this.bin) * 1.4) this.bin = top;
  }
  /** Очередной отсчёт: есть тон или нет. */
  key(on, out) {
    if (on !== this.on) {
      const short = Math.max(3, this.dit * 0.4);
      if (this.len < short && this.runs.length) this.len += this.runs.pop(); // щелчок или провал: склеиваем с прежним
      else { this.runs.push(this.len); if (this.runs.length > 1) this.runs.shift(); this.done(this.on, this.len, out); this.len = 0; }
      this.on = on;
    }
    this.len++;
    if (!on) this.pause(this.len, out);
  }
  done(on, len, out) {
    if (!on) { if (len < 200) { this.gaps.push(len); if (this.gaps.length > 12) this.gaps.shift(); } this.seen = false; }
    else { this.marks.push(len); if (this.marks.length > 12) this.marks.shift(); }
    this.speed();
    if (on) this.wait.push(len); else if (!this.known) this.wait.push(-len);
    if (this.known && on) this.flush(out);
  }
  /** Длина точки: та, при которой посылки и паузы лучше всего ложатся в ряд 1, 3, 7. Отдельные щелчки и замирания не мешают. */
  speed() {
    if (this.fixed || this.marks.length < 4) return;
    const { marks, gaps } = this, off = (x, d, set) => Math.min(0.5, ...set.map(k => Math.abs(Math.log(x / d / k))));
    let best = 0.5, dit = 0;
    for (const x of new Set([...marks, ...gaps])) for (const d of [x, x / 3]) {
      if (d < 4 || d > 60) continue;
      let e = 0;
      for (const m of marks) e += off(m, d, [1, 3]);
      for (const g of gaps) e += off(g, d, [1, 3, 7]);
      e /= marks.length + gaps.length;
      if (e < best - 1e-9) { best = e; dit = d; }
    }
    if (best > (this.known ? 0.4 : 0.3)) return;
    let sum = 0, n = 0;
    for (const x of [...marks, ...gaps]) for (const k of [1, 3]) if (Math.abs(Math.log(x / dit / k)) < 0.35) { sum += x / k; n++; }
    this.dit = n ? sum / n : dit; this.edge = this.dit * 1.8; this.known = true;
  }
  flush(out) {
    for (const x of this.wait.splice(0)) if (x > 0) { this.code += x > this.edge ? '-' : '.'; if (this.code.length > 8) this.code = '........'; } else this.pause(-x, out);
  }
  pause(len, out) {
    if (!this.known) {
      if (len === 240 && this.marks.length > 2) { // передача кончилась раньше, чем стала ясна скорость
        const m = Math.min(...this.marks); this.dit = this.dit || m; this.edge = m * 2; this.known = true; this.flush(out);
      } else return;
    }
    if (this.code && len >= this.dit * 2.1) { if (this.code !== '........') out.push(this.code); this.code = ''; this.spaced = false; }
    if (!this.code && !this.spaced && len >= this.dit * 5) { out.push(' '); this.spaced = true; }
    if (len === 1200) { this.known = this.fixed > 0; this.marks = []; this.gaps = []; } // 6 с тишины: дальше может быть другая скорость
  }
}
