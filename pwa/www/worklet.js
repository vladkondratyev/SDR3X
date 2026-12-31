// Буфер воспроизведения: запас против рывков сети и защита от накопления задержки.
class Player extends AudioWorkletProcessor {
  constructor() {
    super();
    this.q = []; this.pos = 0; this.size = 0; this.dry = true; this.waited = 0;
    this.port.onmessage = e => {
      if (e.data === 'clear') { this.q = []; this.pos = this.size = 0; this.dry = true; return; }
      this.q.push(e.data); this.size += e.data.length;
      if (this.size > sampleRate * 2) while (this.size > sampleRate * 0.5 && this.q.length > 1) this.drop();
    };
  }
  drop() { this.size -= this.q.shift().length - this.pos; this.pos = 0; }
  process(_, [[out]]) {
    if (this.dry) {
      if (!this.size) { this.waited = 0; return true; }
      this.waited += out.length;
      if (this.size < sampleRate * 0.5 && this.waited < sampleRate * 0.5) return true;
      this.dry = false; this.waited = 0;
    }
    for (let i = 0; i < out.length; i++) {
      if (!this.size) { this.dry = true; break; }
      const c = this.q[0];
      out[i] = c[this.pos++] / 32768; this.size--;
      if (this.pos === c.length) { this.q.shift(); this.pos = 0; }
    }
    return true;
  }
}
registerProcessor('player', Player);
