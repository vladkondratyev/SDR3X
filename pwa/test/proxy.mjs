// Локальная копия схемы nginx: /pwa/ открыт, /pwa-ws/ проверяет cookie sdr_pwa и уходит на приёмник (UPSTREAM).
import http from 'node:http'; import net from 'node:net'; import { readFile } from 'node:fs/promises'; import { extname, join, normalize } from 'node:path';
const [uh, up] = (process.env.UPSTREAM ?? '127.0.0.1:18073').split(':'), www = process.env.WWW ?? new URL('../www/', import.meta.url).pathname;
const good = 'sdr_pwa=' + Buffer.from(process.env.LOGIN ?? 'test:test').toString('base64');
const ok = q => (q.headers.cookie ?? '').split('; ').includes(good);
const T = { '.html': 'text/html', '.js': 'application/javascript', '.css': 'text/css', '.png': 'image/png', '.svg': 'image/svg+xml', '.webmanifest': 'application/manifest+json' };
const s = http.createServer(async (q, r) => {
  const p = new URL(q.url, 'http://x').pathname;
  if (p.startsWith('/pwa/')) {
    const f = normalize(p.slice(5) || 'index.html');
    try { if (f.startsWith('..')) throw 0; const b = await readFile(join(www, f)); r.writeHead(200, { 'content-type': T[extname(f)] ?? 'text/plain' }).end(b); } catch { r.writeHead(404).end(); }
    return;
  }
  if (!ok(q)) return r.writeHead(403).end();
  if (p === '/pwa-ws/check') return r.writeHead(200).end('ok');
  r.writeHead(404).end();
});
s.on('upgrade', (q, c, head) => {
  console.log('upgrade', q.url, ok(q) ? 'auth ok' : 'NO AUTH');
  if (!ok(q)) return c.end('HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n');
  const u = net.connect(+up, uh, () => { u.write(`GET /ws/ HTTP/1.1\r\n` + Object.entries(q.headers).filter(([k]) => k !== 'cookie').map(([k, v]) => `${k}: ${v}\r\n`).join('') + '\r\n'); u.write(head); u.pipe(c).pipe(u); });
  for (const x of [u, c]) x.on('error', () => { u.destroy(); c.destroy(); });
});
const port = +(process.env.PORT ?? 18080);
s.listen(port, '127.0.0.1', () => console.log(`http://localhost:${port}/pwa/`));
