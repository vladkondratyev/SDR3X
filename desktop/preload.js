// Мостик между страницей и обменом по Wi-Fi. Больше странице ничего не доступно.
const { contextBridge, ipcRenderer } = require('electron');
const ours = location.href.startsWith('https://sdr.qso-log.ru/pwa/');
if (ours) contextBridge.exposeInMainWorld('sdr3xApp', { pi: process.platform === 'linux' && process.arch === 'arm64' });
if (ours) contextBridge.exposeInMainWorld('sdr3xLan', {
  send: (what, arg) => ipcRenderer.invoke('lan', what, arg),
  onState: f => { ipcRenderer.on('lan-state', (e, s) => f(s)); },
  /** f(items | null) -> {items, got, gone, sent} */
  onExchange: f => { ipcRenderer.on('lan-exchange', async (e, id, items) => { let r = null; try { r = await f(items); } catch { /* ответим пустым */ } ipcRenderer.send('lan-result', id, r); }); }
});
