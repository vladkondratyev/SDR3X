// Устройство для проверки обмена: node test/peer.mjs <порт>. Команды построчно на входе: «имя JSON», состояние строками на выходе.
import { createRequire } from 'node:module';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { lanMerge, lanRead, lanTouch } from '../../pwa/www/core.js';
const { LanSync } = createRequire(import.meta.url)('../lan.js');

let now = new Map(), marks = null;
const touch = () => { marks = lanTouch(now, marks, Date.now()); }, line = v => JSON.stringify(v ?? null);
const exchange = async items => {
  touch(); if (!items) return { items: [...marks.values()] };
  const theirs = lanRead(items), seen = new Map(theirs.map(x => [x.k, x])), all = lanMerge(marks, theirs), change = [...all.values()].filter(x => line(x.v) !== line(marks.get(x.k)?.v));
  marks = all; now = new Map([...all.values()].filter(x => x.v).map(x => [x.k, x.v]));
  return { items: [...all.values()], got: change.filter(x => x.v).length, gone: change.filter(x => !x.v).length, sent: [...all.values()].filter(x => line(x.v) !== line(seen.get(x.k)?.v)).length };
};
const lan = new LanSync({ file: path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'lan-')), 'lan.json'), device: 'Node', exchange, port: +process.argv[2], find: () => ({ iface: 'lo0', address: '127.0.0.1', prefix: 8 }), onState: () => say() });
const say = () => console.log(JSON.stringify({ ...lan.state, now: Object.fromEntries(now) }));
lan.start(); lan.setWindow(true); lan.allow(true);
readline.createInterface({ input: process.stdin }).on('line', l => {
  const i = l.indexOf(' '), what = i < 0 ? l : l.slice(0, i), arg = i < 0 ? undefined : JSON.parse(l.slice(i + 1));
  if (what === 'put') { now = new Map(Object.entries(arg)); touch(); say(); }
  else if (what === 'bad') lan.connect(arg.host, arg.port).then(async k => { k.write({ ...lan.hello('sync'), items: [] }); console.log(JSON.stringify({ refused: (await k.read(4096)).error })); }, e => console.log(JSON.stringify({ refused: String(e) })));
  else lan[what](arg);
}).on('close', () => process.exit());
