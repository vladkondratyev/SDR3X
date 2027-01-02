// Буфер воспроизведения: запас против рывков сети и защита от накопления задержки. Здесь же выравнивание громкости.
class Player extends AudioWorkletProcessor {
  constructor() {
    super();
    this.q = []; this.pos = 0; this.size = 0; this.dry = true; this.waited = 0;
    this.reserve = 0.5; this.even = false; this.gain = 1; this.power = 0;
    this.port.onmessage = ({ data }) => {
      if (data === 'clear') { this.q = []; this.pos = this.size = 0; this.dry = true; this.waited = 0; return; }
      if (data.reserve) { this.reserve = data.reserve; return; }
      if ('even' in data) { this.even = data.even; this.gain = 1; this.power = 0; return; }
      this.q.push(data); this.size += data.length;
      if (this.size > sampleRate * (this.reserve + 1.5)) while (this.size > sampleRate * this.reserve && this.q.length > 1) this.drop();
    };
  }
  drop() { this.size -= this.q.shift().length - this.pos; this.pos = 0; }
  process(_, [[out]]) {
    if (this.dry) {
      if (!this.size) { this.waited = 0; return true; }
      this.waited += out.length;
      if (this.size < sampleRate * this.reserve && this.waited < sampleRate * this.reserve) return true;
      this.dry = false; this.waited = 0;
    }
    for (let i = 0; i < out.length; i++) {
      if (!this.size) { this.dry = true; break; }
      const c = this.q[0];
      out[i] = c[this.pos++] / 32768; this.size--;
      if (this.pos === c.length) { this.q.shift(); this.pos = 0; }
    }
    this.level(out);
    return true;
  }
  /** Тихих поднимаем не больше чем вчетверо и плавно, громких приглушаем сразу. Тишина громкость не меняет. */
  level(out) {
    if (!this.even) return;
    let p = 0;
    for (const x of out) p += x * x;
    p /= out.length;
    if (p > 1e-5) {
      this.power = this.power ? this.power + (p - this.power) * 0.02 : p;
      const want = Math.min(4, Math.max(0.25, 0.12 / Math.sqrt(this.power)));
      this.gain += (want - this.gain) * (want < this.gain ? 0.05 : 0.002);
    }
    for (let i = 0; i < out.length; i++) out[i] = Math.max(-0.98, Math.min(0.98, out[i] * this.gain));
  }
}
registerProcessor('player', Player);
