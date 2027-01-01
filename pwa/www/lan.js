// Окно «Синхронизация по Wi-Fi». Есть только в программе для компьютера: странице в браузере порт не открыть. Сеть: desktop/lan.js.
import { T, lang } from './i18n.js';

/** Готовая строка со сменными частями, как T`...`, но шаблон пришёл из программы. */
const say = t => t ? T({ raw: [], join: () => t[0] }, ...t.slice(1)) : '';
const el = (tag, text, props = {}) => Object.assign(document.createElement(tag), { textContent: text }, props);

/** data: {gone(), restore(), forget()}: удалённое обменом. */
export function lanWindow(box, bridge, data) {
  let s = null, typing = false, seen = 0;
  // ответ на команду может прийти позже свежего состояния: тогда он уже устарел
  const send = async (what, arg) => { const was = seen, n = await bridge.send(what, arg); if (n && was === seen) { s = n; draw(); } };
  const out = [], add = (...e) => out.push(...e), note = t => add(el('p', t, { className: 'note' })), head = t => add(el('h3', t));
  const btn = (t, f, main) => add(el('button', t, { type: 'button', onclick: f, className: main ? 'go' : '' }));
  const time = at => new Date(at).toLocaleString(lang, { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });

  function pair(p) {
    if (p.step === 'wait') { head(T('Адрес этого устройства')); add(el('output', s.port === 7374 ? s.net.address : `${s.net.address}:${s.port}`, { className: 'big' })); note(T('На другом устройстве откройте «Синхронизация по Wi-Fi», нажмите «Ввести адрес» и введите этот адрес. Жду 5 минут.')); btn(T('Отмена'), () => send('cancel')); }
    if (p.step === 'connect') { add(el('p', T('Соединяюсь…'))); btn(T('Отмена'), () => send('cancel')); }
    if (p.step === 'compare') {
      head(T('Это ваше устройство?')); add(el('p', p.name), el('output', p.code.replace(/^(...)/, '$1 '), { className: 'big' }));
      if (p.answered) add(el('p', T('Теперь подтвердите на другом устройстве…')));
      else { note(T('Сравните код с экраном другого устройства. Если цифры разные, нажмите «Нет»: между устройствами кто-то посторонний.')); btn(T('Коды совпадают'), () => send('answer', true), true); btn(T('Нет'), () => send('answer', false)); }
    }
    if (p.step === 'done') add(el('p', T`«${p.name}» добавлено. Первый обмен начнётся сам.`));
    if (p.step === 'fail') { add(el('p', say(p.text), { className: 'err' })); btn(T('Понятно'), () => send('cancel')); }
  }
  function devices() {
    head(T('Мои устройства'));
    if (!s.peers.length) note(T('Пока ни одного. Откройте это окно на обоих устройствах: одно покажет адрес, на другом его введите.'));
    for (const p of s.peers) {
      add(el('b', p.name)); add(el('p', s.busy === p.print ? T('Обмен…') : !p.text ? T('Обмена ещё не было') : (p.ok && p.at ? time(p.at) + ' · ' : '') + say(p.text), { className: p.ok ? 'note' : 'err' }));
      btn(T('Обменяться сейчас'), () => send('sync', p.print), true);
      btn(T('Отозвать доступ'), () => confirm(T`Отозвать доступ у «${p.name}»? Закладки и источники останутся на обоих устройствах.`) && send('revoke', p.print));
    }
    if (s.peers.length) {
      const l = el('label', '', { className: 'check' }), c = el('input', '', { type: 'checkbox', checked: s.auto, onchange: e => send('auto', e.target.checked) });
      l.append(c, ' ' + T('Обмениваться автоматически')); add(l);
      note(T('Работает, пока программа открыта на обоих устройствах. Если выключено, обмен идёт по кнопке, когда это окно открыто на обоих.'));
    }
    head(T('Добавить устройство'));
    if (typing) {
      const i = el('input', '', { id: 'lanAddr', placeholder: '192.168.0.20', autocomplete: 'off', spellcheck: false, ariaLabel: T('Адрес с экрана другого устройства') }), go = () => { typing = false; send('pair', i.value); };
      i.onkeydown = e => { if (e.key === 'Enter') { e.preventDefault(); go(); } };
      add(el('p', T('Адрес с экрана другого устройства'), { className: 'note' }), i); btn(T('Соединиться'), go, true); btn(T('Отмена'), () => { typing = false; draw(); });
    } else { btn(T('Показать адрес'), () => send('wait')); btn(T('Ввести адрес'), () => { typing = true; draw(); box.querySelector('#lanAddr').focus(); }); }
  }
  function draw() {
    if (!s) return;
    const old = box.querySelector('#lanAddr')?.value; // обновление состояния не стирает набранное
    out.length = 0;
    note(T('Закладки и источники ваших устройств обмениваются напрямую, пока они в одной сети. Без интернета и облака. Логины, пароли и ключи не передаются.'));
    if (!s.net) add(el('p', T('Нет домашней сети: подключитесь к Wi-Fi или кабелем к роутеру')));
    else if (!s.allowed) { head(T('Это ваша сеть?')); add(el('output', s.subnet, { className: 'big' })); note(T('Порт закрыт. Разрешайте только домашнюю сеть, а не сеть кафе, гостиницы или работы.')); btn(T('Это моя сеть'), () => send('allow', true), true); }
    else { if (s.pair) pair(s.pair); if (!s.pair || s.pair.step === 'done') devices(); }
    const gone = data.gone();
    if (gone) { head(T`Удалено обменом: ${gone}`); note(T('Эти записи удалили на другом устройстве. Если вернуть, они появятся и там.')); btn(T('Вернуть'), () => { data.restore(); draw(); }); btn(T('Не возвращать'), () => { data.forget(); draw(); }); }
    head(T('Что сейчас открыто'));
    note(s.open ? T`TCP ${s.port} на адресе ${s.net.address}: обмен, зашифрован (TLS)` : say(s.problem) || T('Порт закрыт'));
    note(s.peers.length ? T('Войти могут только ваши устройства, по их ключам') : T('Войти не может никто: нет добавленных устройств'));
    note(T('Сеть не сканируется: программа обращается только к адресам ваших устройств'));
    if (s.net && s.allowed) btn(T('Не включать в этой сети'), () => send('allow', false));
    if (s.visits.length) { head(T('Кого не пустили')); for (const v of s.visits.slice(0, 5)) note([time(v.at), v.address, v.who, say(v.text)].filter(Boolean).join(' · ')); }
    const at = document.activeElement?.id;
    box.replaceChildren(...out);
    const i = box.querySelector('#lanAddr'); if (i && old) i.value = old; if (i && at === 'lanAddr') i.focus();
  }
  bridge.onState(n => { seen++; s = n; if (box.closest('dialog').open) draw(); });
  return { open: () => { typing = false; send('window', true); }, close: () => send('window', false) };
}
