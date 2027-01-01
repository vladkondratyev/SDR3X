// SDR3X для компьютера: отдельное окно для PWA. Страница работает в песочнице без доступа к системе.
const { app, BrowserWindow, ipcMain, Menu, net, screen, session, shell } = require('electron');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { pathToFileURL } = require('node:url');

const HOME = 'https://sdr.qso-log.ru/pwa/';
const own = u => u.startsWith(HOME);
const outside = u => { if (/^https?:\/\//.test(u)) shell.openExternal(u); };
const saved = path.join(app.getPath('userData'), 'window.json');
let win = null, lan = null;

/** Обмен по Wi-Fi: сеть и ключ здесь, закладки и источники хранит страница. */
function startLan() {
  const { LanSync } = require('./lan.js'), asks = new Map(); let last = 0;
  const test = !app.isPackaged && process.env.SDR3X_LAN_TEST; // проверка с эмулятором через 127.0.0.1
  lan = new LanSync({
    file: path.join(app.getPath('userData'), 'lan.json'), device: os.hostname().replace(/\.(local|lan|home)$/i, ''),
    ...(test ? { find: () => ({ iface: 'lo0', address: '127.0.0.1', prefix: 8 }) } : {}),
    onState: s => win?.webContents.send('lan-state', s),
    exchange: items => new Promise((done, fail) => {
      if (!win) return fail(new Error('window'));
      const id = ++last, t = setTimeout(() => { asks.delete(id); fail(new Error('page')); }, 15000);
      asks.set(id, r => { clearTimeout(t); asks.delete(id); if (r?.items) done(r); else fail(new Error('page')); });
      win.webContents.send('lan-exchange', id, items);
    })
  });
  const page = e => win && e.sender === win.webContents && own(e.senderFrame?.url ?? '');
  const can = { hello: () => lan.start(), window: on => lan.setWindow(on), auto: on => lan.setAuto(on), allow: on => lan.allow(on), revoke: p => lan.revoke(p), sync: p => lan.syncNow(p), changed: () => lan.changed(), wait: () => lan.waitDevice(), pair: a => { lan.pairWith(a); }, answer: y => lan.answerPair(y), cancel: () => lan.cancelPair() };
  ipcMain.handle('lan', (e, what, arg) => { if (!page(e) || !Object.hasOwn(can, what)) return null; can[what](arg); return lan.state; });
  ipcMain.on('lan-result', (e, id, r) => { if (page(e)) asks.get(id)?.(r); });
}

/** Прошлые размер и место окна. В первый раз и после отключения монитора: на весь экран. */
function place() {
  try {
    const { x, y, width, height, max } = JSON.parse(fs.readFileSync(saved, 'utf8'));
    const seen = screen.getAllDisplays().some(({ workArea: a }) => x < a.x + a.width - 100 && x + width > a.x + 100 && y >= a.y - 20 && y < a.y + a.height - 100);
    if (seen && width >= 360 && height >= 560) return [{ x, y, width, height }, max];
  } catch { /* первый запуск */ }
  return [{ width: 1280, height: 800 }, true];
}

function open() {
  const [bounds, max] = place();
  win = new BrowserWindow({
    ...bounds, minWidth: 360, minHeight: 560, show: false, title: 'SDR3X', backgroundColor: '#10171c', autoHideMenuBar: true,
    icon: path.join(__dirname, 'build', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'), sandbox: true, contextIsolation: true, nodeIntegration: false, autoplayPolicy: 'no-user-gesture-required',
      backgroundThrottling: false, // в свёрнутом окне приём и сканер продолжают работать
      allowRunningInsecureContent: true // многие приёмники работают только по http. Скрипты страница берёт лишь со своего сайта: это держит её CSP
    }
  });
  if (max) win.maximize();
  win.show();
  win.on('close', () => { try { fs.writeFileSync(saved, JSON.stringify({ ...win.getNormalBounds(), max: win.isMaximized() || win.isFullScreen() })); } catch { /* не страшно */ } });
  const c = win.webContents;
  c.setWindowOpenHandler(({ url }) => { outside(url); return { action: 'deny' }; });
  c.on('will-navigate', (e, url) => { if (!own(url)) { e.preventDefault(); outside(url); } });
  c.on('did-fail-load', (e, code, text, url, main) => { if (main && code !== -3 && own(url)) win.loadFile(path.join(__dirname, 'offline.html')); });
  c.on('did-start-navigation', e => { if (e.isMainFrame && !e.isSameDocument) lan?.stop(); }); // страница сама скажет, когда снова готова
  win.on('closed', () => { win = null; lan?.stop(); });
  win.loadURL(HOME);
}

if (!app.requestSingleInstanceLock()) app.quit();
else {
  app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });
  app.whenReady().then(() => {
    // разработка: SDR3X_WWW=../pwa/www npm start показывает локальные файлы под настоящим адресом
    const www = !app.isPackaged && process.env.SDR3X_WWW && path.resolve(process.env.SDR3X_WWW);
    if (www) session.defaultSession.protocol.handle('https', r => {
      if (!own(r.url)) return net.fetch(r, { bypassCustomProtocolHandlers: true });
      const f = path.join(www, decodeURIComponent(new URL(r.url).pathname).slice('/pwa/'.length) || 'index.html');
      return f.startsWith(www) ? net.fetch(pathToFileURL(f).href) : new Response(null, { status: 404 });
    });
    const allowed = ['geolocation', 'notifications', 'clipboard-sanitized-write', 'fullscreen', 'local-network-access', 'local-network', 'loopback-network'];
    session.defaultSession.setPermissionRequestHandler((c, what, done, d) => done(allowed.includes(what) && own(d.requestingUrl ?? '')));
    Menu.setApplicationMenu(Menu.buildFromTemplate([...(process.platform === 'darwin' ? [{ role: 'appMenu' }] : []), { role: 'editMenu' }, { role: 'viewMenu' }, { role: 'windowMenu' }]));
    startLan();
    open();
    app.on('activate', () => { if (!win) open(); });
  });
  app.on('window-all-closed', () => app.quit());
}
