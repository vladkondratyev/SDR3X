// Синхронизация закладок и источников по Wi-Fi, как в QSO-LOG; то же для Android: LanSync.kt.
// Сеть не сканируется. Открыт один порт TCP на адресе домашней сети, и только пока он нужен. Чужие ключи и адреса отклоняются. Всё внутри TLS.
// Надписи уходят странице как [строка, подстановки...]: переводит она.
const crypto = require('node:crypto'), fs = require('node:fs'), net = require('node:net'), os = require('node:os'), tls = require('node:tls');

const PORT = 7374, VERSION = 1, EVERY = 5 * 60000, PAIR = 5 * 60000, SHORT = 4096, LONG = 5e6;
const sha = (b, as = 'hex') => crypto.createHash('sha256').update(b).digest(as);
const random = () => crypto.randomBytes(16).toString('hex');

// ---------- сеть ----------
const bits = a => { const p = a.split('.').map(Number); if (p.length !== 4 || p.some(x => !(x >= 0 && x <= 255))) throw new Error('address'); return p.reduce((s, x) => s * 256 + x, 0); };
const cut = (a, prefix) => { const k = 2 ** (32 - prefix); return Math.floor(bits(a) / k) * k; };
const inside = (n, a) => { try { return cut(a, n.prefix) === cut(n.address, n.prefix); } catch { return false; } };
const subnet = n => { const b = cut(n.address, n.prefix); return [24, 16, 8, 0].map(s => Math.floor(b / 2 ** s) % 256).join('.') + '/' + n.prefix; };
const NOT_HOME = /^(tun|tap|utun|ppp|ipsec|wg|docker|br-|veth|virbr|vmnet|vboxnet|awdl|llw|bridge|vethernet)/i;
const home = a => /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(a);
function findNet() {
  const l = Object.entries(os.networkInterfaces()).flatMap(([iface, a]) => NOT_HOME.test(iface) ? [] : a.filter(x => (x.family === 'IPv4' || x.family === 4) && !x.internal && home(x.address)).map(x => ({ iface, address: x.address, prefix: +x.cidr.split('/')[1] })));
  return l.filter(n => n.prefix >= 8 && n.prefix <= 30).sort((a, b) => b.address.startsWith('192.168.') - a.address.startsWith('192.168.'))[0] ?? null;
}

// ---------- ключ устройства: пара P-256 и свой сертификат ----------
function der(tag, ...parts) {
  const b = Buffer.concat(parts), n = b.length;
  return Buffer.concat([Buffer.from(n < 0x80 ? [tag, n] : n < 0x100 ? [tag, 0x81, n] : [tag, 0x82, n >> 8, n & 255]), b]);
}
function makeKey() {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const alg = der(0x30, der(6, Buffer.from('2a8648ce3d040302', 'hex'))), name = der(0x30, der(0x31, der(0x30, der(6, Buffer.from('550403', 'hex')), der(0x0c, Buffer.from('SDR3X')))));
  const serial = crypto.randomBytes(12); serial[0] = serial[0] & 0x3f | 0x40;
  const tbs = der(0x30, der(0xa0, der(2, Buffer.from([2]))), der(2, serial), alg, name, der(0x30, der(0x17, Buffer.from('200101000000Z')), der(0x17, Buffer.from('491231235959Z'))), name, publicKey.export({ type: 'spki', format: 'der' }));
  const cert = der(0x30, tbs, alg, der(3, Buffer.from([0]), crypto.sign('sha256', tbs, privateKey)));
  return { key: privateKey.export({ type: 'pkcs8', format: 'pem' }), cert: `-----BEGIN CERTIFICATE-----\n${cert.toString('base64').replace(/.{64}/g, '$&\n')}\n-----END CERTIFICATE-----\n` };
}
const certPrint = pem => sha(Buffer.from(pem.replace(/-----[^-]+-----|\s/g, ''), 'base64'));
/** Шесть цифр на обоих экранах: из обоих ключей и обоих случайных чисел. */
const pairCode = (caller, answerer, a, b) => String(sha(`SDR3X pair|${caller}|${answerer}|${a}|${b}`, null).readUIntBE(0, 6) % 1e6).padStart(6, '0');

// ---------- сообщения: длина и JSON ----------
class Told extends Error { constructor(...text) { super(text[0]); this.text = text; } }
class Refused extends Error {}
class Link {
  constructor(s) {
    this.s = s; this.buf = []; this.size = 0; this.wake = null; this.gone = null;
    s.on('data', d => { this.buf.push(d); this.size += d.length; if (this.size > LONG + 4) s.destroy(); this.wake?.(); });
    for (const e of ['error', 'close', 'end']) s.on(e, x => { this.gone ??= x instanceof Error ? x : new Error('closed'); this.wake?.(); });
  }
  get print() { return sha(this.s.getPeerCertificate().raw ?? random()); }
  write(j) { const b = Buffer.from(JSON.stringify(j)), n = Buffer.alloc(4); n.writeUInt32BE(b.length); this.s.write(Buffer.concat([n, b])); }
  async bytes(n, until) {
    while (this.size < n) {
      if (this.gone) throw this.gone;
      const left = until - Date.now(); if (left <= 0) throw new Told('Другое устройство не ответило вовремя');
      let t; await new Promise(r => { this.wake = r; t = setTimeout(r, left); }); clearTimeout(t); this.wake = null;
    }
    const all = Buffer.concat(this.buf); this.buf = [all.subarray(n)]; this.size = all.length - n;
    return all.subarray(0, n);
  }
  async read(max, wait = 15000) {
    const until = Date.now() + wait, n = (await this.bytes(4, until)).readUInt32BE(0);
    if (n < 2 || n > max) throw new Error('size');
    const j = JSON.parse((await this.bytes(n, until)).toString());
    if (!j || typeof j !== 'object') throw new Error('json');
    return j;
  }
  close() { this.s.end(); setTimeout(() => this.s.destroy(), 1000).unref?.(); }
}
const nameOf = j => String(j.device ?? '').replace(/[\x00-\x1f\x7f]/g, '').trim().slice(0, 40) || '?';
const portOf = j => Number.isInteger(j.port) && j.port > 0 && j.port < 65536 ? j.port : PORT;
const ok = r => { if (r.ok !== true) throw new Refused(String(r.error ?? '')); return r; };
const reason = e => e instanceof Told ? e.text : e instanceof Refused ? [{
  unknown: 'Другое устройство не знает это. Добавьте его заново.', closed: 'На другом устройстве не нажато «Показать адрес»', version: 'Версии SDR3X разные: обновите программу на обоих устройствах'
}[e.message] ?? 'Другое устройство отказало'] : ['Соединение прервалось'];

class LanSync {
  /** exchange(items | null) -> {items, got, gone, sent}: данные хранит страница. */
  constructor({ file, device, exchange, onState = () => {}, find = findNet, port = PORT }) {
    Object.assign(this, { file, device, exchange, onState, find, window: false, timer: null, server: null, guests: 0, busy: false, due: {}, fails: {}, forced: new Set(), changedAt: 0, netAt: 0, waitUntil: 0, pairLink: null, decide: null, homes: [], me: null });
    this.state = { auto: false, port, net: null, subnet: '', allowed: false, open: false, problem: null, peers: [], visits: [], pair: null, busy: '' };
    this.load();
  }

  // ---------- что делает пользователь ----------
  start() { if (this.timer) return; this.netAt = 0; this.due = {}; this.timer = setInterval(() => this.tick(), 1000); this.tick(); }
  stop() { clearInterval(this.timer); this.timer = null; this.window = false; this.cancelPair(); this.close(); }
  setWindow(on) { this.window = !!on; if (!on) this.cancelPair(); this.tick(); }
  setAuto(on) { this.set({ auto: !!on }); this.save(); this.syncNow(); }
  allow(on) { const n = this.state.net; if (!n) return; this.homes = this.homes.filter(x => x !== subnet(n)); if (on) this.homes.push(subnet(n)); this.set({ allowed: !!on }); this.save(); this.tick(); }
  revoke(print) { this.set({ peers: this.state.peers.filter(p => p.print !== print) }); this.save(); this.tick(); }
  syncNow(print) { for (const p of this.state.peers) if (!print || p.print === print) { this.due[p.print] = 0; delete this.fails[p.print]; this.forced.add(p.print); } this.tick(); }
  changed() { this.changedAt = Date.now(); }

  // ---------- добавление устройства ----------
  waitDevice() { if (!this.state.allowed) return; this.cancelPair(); this.waitUntil = Date.now() + PAIR; this.set({ pair: { step: 'wait' } }); this.tick(); }
  async pairWith(address) {
    this.cancelPair(); this.set({ pair: { step: 'connect' } });
    let l = null;
    try {
      const m = /^\s*(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?\s*$/.exec(String(address)); if (!m) throw new Told('Введите адрес, например 192.168.0.20');
      const host = m[1], port = +(m[2] ?? PORT);
      l = this.pairLink = await this.connect(host, port);
      const mine = random();
      l.write({ ...this.hello('pair'), commit: sha(mine) });
      const r = ok(await l.read(SHORT)), theirs = String(r.number);
      l.write({ number: mine });
      await this.compare(l, nameOf(r), host, port, pairCode(this.id().print, l.print, mine, theirs), true);
    } catch (e) { this.pairFailed(e); } finally { l?.close(); }
  }
  /** Звонящий сначала присылает отпечаток своего числа и открывает его после нашего: посредник не может подобрать код. */
  async pairAnswer(l, first, from) {
    this.pairLink = l;
    const mine = random();
    l.write({ ok: true, device: this.device, number: mine });
    const theirs = String((await l.read(SHORT)).number);
    if (sha(theirs) !== first.commit) throw new Told('Другое устройство ответило непонятно');
    await this.compare(l, nameOf(first), from, portOf(first), pairCode(l.print, this.id().print, theirs, mine), false);
  }
  async compare(l, name, host, port, code, calls) {
    let t;
    const yes = await new Promise(r => { this.decide = r; t = setTimeout(() => r(false), PAIR); this.set({ pair: { step: 'compare', name, code } }); });
    clearTimeout(t); this.decide = null;
    l.write({ match: yes });
    if (!yes) { if (this.state.pair) this.set({ pair: { step: 'fail', text: ['Устройство не добавлено. Если коды были разными, проверьте адрес и сеть и попробуйте ещё раз.'] } }); return; }
    if ((await l.read(SHORT, PAIR)).match !== true) throw new Told('На другом устройстве ответили «Нет»: оно не добавлено.');
    const print = l.print;
    this.due[print] = Date.now() + (calls ? 800 : 30000); if (calls) this.forced.add(print);
    this.set({ peers: [...this.state.peers.filter(p => p.print !== print), { print, name, host, port, at: 0, text: null, ok: true }], pair: { step: 'done', name } });
    this.save();
  }
  answerPair(same) { if (this.state.pair?.step !== 'compare') return; if (same) this.set({ pair: { ...this.state.pair, answered: true } }); this.decide?.(!!same); }
  cancelPair() { const l = this.pairLink, d = this.decide; this.pairLink = this.decide = null; if (this.state.pair) this.set({ pair: null }); d?.(false); l?.close(); this.tick(); }
  pairFailed(e) { if (this.state.pair) this.set({ pair: { step: 'fail', text: reason(e) } }); }

  // ---------- часы ----------
  tick() {
    if (!this.timer) return;
    const s = this.state, now = Date.now();
    if (!s.auto && !this.window) return this.close();
    if (now - this.netAt >= 10000) {
      this.netAt = now; const n = this.find();
      if (JSON.stringify(n) !== JSON.stringify(s.net)) { this.close(); this.due = {}; this.fails = {}; this.set({ net: n, subnet: n ? subnet(n) : '', allowed: !!n && this.homes.includes(subnet(n)), problem: null }); }
    }
    if (this.state.pair?.step === 'wait' && now > this.waitUntil) this.set({ pair: null });
    const active = this.state.net && this.state.allowed, step = this.state.pair?.step;
    const wanted = active && (this.state.peers.length > 0 || step === 'wait' || step === 'compare' || step === 'connect' && this.server);
    if (wanted && !this.server) this.open(); else if (!wanted) this.close();
    if (!active || this.busy) return;
    if (this.changedAt && now - this.changedAt > 2000) { this.changedAt = 0; if (this.state.auto) this.due = {}; }
    const p = this.state.peers.find(p => (this.state.auto || this.forced.has(p.print)) && now >= (this.due[p.print] ?? 0));
    if (p) { this.due[p.print] = now + EVERY; this.forced.delete(p.print); this.call(p); }
  }

  // ---------- порт ----------
  open() {
    const n = this.state.net, srv = this.server = net.createServer(s => this.accept(s, n));
    srv.on('error', () => { if (this.server === srv) this.server = null; const problem = ['Порт {} занят другой программой', this.state.port]; if (String(this.state.problem) !== String(problem)) this.set({ open: false, problem }); });
    srv.listen({ host: n.address, port: this.state.port }, () => this.set({ open: true, problem: null })); // только адрес домашней сети: VPN этот порт не видит
  }
  close() { const s = this.server; this.server = null; s?.close(); if (this.state.open) this.set({ open: false }); }
  accept(raw, n) {
    const from = raw.remoteAddress ?? '';
    raw.on('error', () => {});
    if (!inside(n, from)) { raw.destroy(); return this.visit(from, '', 'отклонено: адрес не из вашей сети'); }
    if (this.guests >= 4) return raw.destroy();
    this.guests++; raw.once('close', () => this.guests--);
    const s = new tls.TLSSocket(raw, { isServer: true, ...this.tls(), requestCert: true }), slow = setTimeout(() => raw.destroy(), 10000);
    s.once('error', () => { if (!s.ready) this.visit(from, '', 'отклонено: это не SDR3X'); raw.destroy(); });
    s.once('secure', () => { s.ready = true; clearTimeout(slow); this.serve(new Link(s), from).catch(() => s.destroy()); });
    raw.once('close', () => clearTimeout(slow));
  }
  async serve(l, from) {
    const print = l.print, known = () => this.state.peers.find(p => p.print === print), first = await l.read(known() ? LONG : SHORT);
    const no = error => { l.write({ ok: false, error }); l.close(); };
    if (first.app !== 'SDR3X') return l.close();
    if (first.version !== VERSION) return no('version');
    if (first.do === 'pair') {
      if (this.state.pair?.step !== 'wait') { no('closed'); return this.visit(from, nameOf(first), 'отклонено: добавление устройств закрыто'); }
      this.set({ pair: { step: 'connect' } });
      try { await this.pairAnswer(l, first, from); } catch (e) { this.pairFailed(e); }
    } else if (first.do === 'sync') {
      const p = known();
      if (!p) { no('unknown'); return this.visit(from, nameOf(first), 'отклонено: нет среди ваших устройств'); }
      if (this.busy) return no('busy');
      this.busy = true; this.set({ busy: print });
      try { const r = await this.exchange(first.items); l.write({ ok: true, items: r.items, took: r.got + r.gone }); this.finished(print, r, { host: from, port: portOf(first) }); } finally { this.busy = false; this.set({ busy: '' }); }
    }
    l.close();
  }

  // ---------- звонок своему устройству ----------
  tls() { const { key, cert } = this.id(); return { key, cert, rejectUnauthorized: false, minVersion: 'TLSv1.2' }; }
  connect(host, port) {
    const n = this.state.net;
    if (!n) throw new Told('Нет домашней сети: подключитесь к Wi-Fi');
    if (!this.state.allowed) throw new Told('Сначала разрешите синхронизацию в этой сети');
    if (!inside(n, host)) throw new Told('Адрес {} не из вашей сети ({}). Оба устройства должны быть в одной сети.', host, subnet(n));
    return new Promise((done, fail) => {
      const raw = net.connect({ host, port, localAddress: n.address }), away = () => { raw.destroy(); fail(new Told('Нет соединения с {}:{}. Откройте на другом устройстве SDR3X и это же окно.', host, port)); };
      let t = setTimeout(away, 4000);
      raw.once('error', away);
      raw.once('connect', () => {
        clearTimeout(t); raw.off('error', away); raw.on('error', () => {});
        const other = () => { raw.destroy(); fail(new Told('По адресу {} отвечает не SDR3X', host)); };
        t = setTimeout(other, 10000);
        const s = tls.connect({ socket: raw, ...this.tls() }); s.once('error', other);
        s.once('secureConnect', () => { clearTimeout(t); s.off('error', other); done(new Link(s)); });
      });
    });
  }
  async call(p) {
    this.busy = true; this.set({ busy: p.print });
    let l = null;
    try {
      l = await this.connect(p.host, p.port);
      if (l.print !== p.print) throw new Told('По адресу {} теперь другое устройство', p.host); // ему не говорим ничего
      l.write({ ...this.hello('sync'), items: (await this.exchange(null)).items });
      const r = ok(await l.read(LONG, 30000)), took = Number.isInteger(r.took) && r.took > 0 ? r.took : 0;
      this.finished(p.print, { ...await this.exchange(r.items), sent: took }, {}); // сколько нашего принято, знает ответивший
    } catch (e) {
      if (e instanceof Refused && e.message === 'busy') { this.due[p.print] = Date.now() + 1000 + Math.random() * 4000; this.forced.add(p.print); }
      else { const n = this.fails[p.print] = (this.fails[p.print] ?? 0) + 1; this.due[p.print] = Date.now() + Math.min(EVERY, n * 60000); this.peer(p.print, { ok: false, text: reason(e) }); }
    } finally { l?.close(); this.busy = false; this.set({ busy: '' }); }
  }
  finished(print, r, where) {
    this.due[print] = Date.now() + EVERY; delete this.fails[print];
    this.peer(print, { ...where, at: Date.now(), ok: true, text: r.got + r.gone + r.sent ? ['получено {}, отправлено {}, удалено {}', r.got, r.sent, r.gone] : ['всё одинаково'] }); this.save();
  }

  // ---------- общее ----------
  hello(what) { return { app: 'SDR3X', version: VERSION, do: what, device: this.device, port: this.state.port }; }
  id() { if (!this.me) { this.me = makeKey(); this.me.print = certPrint(this.me.cert); this.save(); } return this.me; }
  set(patch) { this.state = { ...this.state, ...patch }; this.onState(this.state); }
  peer(print, patch) { this.set({ peers: this.state.peers.map(p => p.print === print ? { ...p, ...patch } : p) }); }
  visit(address, who, text) { this.set({ visits: [{ at: Date.now(), address, who, text: [text] }, ...this.state.visits.filter(v => v.address !== address || v.text[0] !== text)].slice(0, 10) }); }
  load() {
    try {
      const j = JSON.parse(fs.readFileSync(this.file, 'utf8')); if (!j.key || !j.cert) return;
      this.me = { key: j.key, cert: j.cert, print: certPrint(j.cert) }; this.homes = j.homes ?? [];
      Object.assign(this.state, { auto: !!j.auto, port: j.port ?? this.state.port, peers: j.peers ?? [] });
    } catch { /* первый раз */ }
  }
  save() {
    const { auto, port, peers } = this.state, t = this.file + '.tmp';
    try { fs.writeFileSync(t, JSON.stringify({ key: this.me?.key, cert: this.me?.cert, auto, port, homes: this.homes, peers }), { mode: 0o600 }); fs.renameSync(t, this.file); } catch { /* не страшно */ }
  }
}
module.exports = { LanSync, findNet, subnet, inside, makeKey, pairCode };
