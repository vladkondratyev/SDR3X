// Язык интерфейса. Ключ словаря: сама русская строка, {} на месте подстановок. Словарь: i18n/en.tsv.
import { EN } from './en.js';

function pick() {
  if (typeof document === 'undefined') return 'ru'; // тесты
  let own = null;
  try { own = /"lang":"(ru|en)"/.exec(decodeURIComponent(location.hash))?.[1] ?? JSON.parse(localStorage.getItem('pwa.lang')); } catch { /* приватный режим */ }
  return ['ru', 'en'].includes(own) ? own : (navigator.languages ?? [navigator.language]).some(l => /^ru/i.test(l)) ? 'ru' : 'en';
}
export let lang = pick();
export const setLang = l => { lang = l; }; // только для тестов
export const find = k => EN[k] ?? (/^\d+ (м|см)( вещание)?$/.test(k) ? k.replace('см', 'cm').replace('м', 'm').replace('вещание', 'broadcast') : undefined);
/** T('строка') или T`строка ${x}`. */
export function T(s, ...v) {
  const key = typeof s === 'string' ? s : s.join('{}'), t = lang === 'en' ? find(key) ?? key : key;
  let i = 0;
  return typeof s === 'string' ? t : t.replace(/\{\}/g, () => v[i++]);
}
/** Готовая разметка страницы. */
export function translatePage() {
  document.documentElement.lang = lang;
  if (lang !== 'en') return;
  const w = document.createTreeWalker(document, NodeFilter.SHOW_TEXT), one = s => { const k = s.replace(/\s+/g, ' ').trim(), t = find(k); return t === undefined ? s : s.replace(/^(\s*)[\s\S]*?(\s*)$/, (_, a, b) => a + t + b); };
  while (w.nextNode()) if (/[а-яё]/i.test(w.currentNode.data)) w.currentNode.data = one(w.currentNode.data);
  for (const e of document.querySelectorAll('[aria-label],[placeholder],[title]')) for (const a of ['aria-label', 'placeholder', 'title']) if (e.hasAttribute(a)) e.setAttribute(a, one(e.getAttribute(a)));
  for (const e of document.querySelectorAll('a[href="privacy.html"]')) e.href = 'privacy.en.html';
}
