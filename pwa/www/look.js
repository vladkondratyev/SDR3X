import { T } from './i18n.js';
// Оформление. Подборки и палитры те же, что в приложении для Android.
export const VERSION = '2.3.3';
/** Версия a новее b. */
export const isNewer = (a, b) => { const x = String(a).split('.').map(Number), y = String(b).split('.').map(Number); for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0); return false; };
/** Что нового в этой версии. Менять при каждом выпуске. */
export const NEWS = [
  T('Тёмная и светлая темы теперь голубые. Выбранные вами цвета не меняются'),
  T('В сканере по шагу кнопка «Исключить»: частота больше не мешает, сканер идёт дальше'),
  T('В сканере по закладкам «Пропустить» убирает канал на 30 минут'),
  T('Исключённые частоты можно вернуть в меню «Приём»')
];
export const ELEMENTS = [T('Фон'), T('Верхняя панель'), T('Кнопки'), T('Текст'), T('Выделение'), T('Линия частоты на водопаде')];
/** Название, цвета в порядке ELEMENTS, номер палитры водопада. */
export const PRESETS = [
  [T('Тёмная'), '10171C 1B262D 33424A FFFFFF 45BDF5 FF0000', 0],
  [T('Светлая'), 'F3F6F7 FFFFFF DDE4E7 10171C 0068A6 FF0000', 0],
  [T('Чёрная (AMOLED)'), '000000 0A0A0A 262626 E8E8E8 64B5F6 FF5252', 1],
  [T('Янтарь'), '140D02 241805 4A3208 FFD98A FFB300 FFFFFF', 2],
  [T('Терминал'), '020A04 06180B 0F3A1B B8F5C2 3DDC6B FFFFFF', 3],
  [T('Море'), '0A1A2F 10284A 1E4272 E6F1FF 4FC3F7 FFCA28', 1],
  [T('Закат'), '1D1024 2E1A38 56305F FFE9F0 FF8A65 4DD0E1', 2],
  [T('Ночная красная'), '0A0000 180404 3D0C0C FF9A8F FF5A4D FFFFFF', 4],
  [T('Бумага'), 'FBF6EA F3EBD8 E3D8BE 3A3020 8A4B00 D32F2F', 6],
  [T('Контрастная'), '000000 000000 333333 FFFFFF FFEB3B FF40FF', 5]
].map(([name, colors, palette]) => ({ name, colors: parse(colors), palette }));
/** От шума к сильному сигналу. Первая приходит с приёмника. */
export const PALETTES = [
  [T('Как на приёмнике'), null],
  [T('Синяя'), [0x000010, 0x0A2A6B, 0x1E88E5, 0x9BE1FF, 0xFFFFFF]],
  [T('Огонь'), [0x050008, 0x5A0A3C, 0xD8432B, 0xFFB62E, 0xFFFFE0]],
  [T('Зелёная'), [0x000800, 0x0B4020, 0x1FA050, 0x9CF07A, 0xFFFFFF]],
  [T('Красная'), [0x050000, 0x400606, 0xA01810, 0xFF5040, 0xFFC0B0]],
  [T('Чёрно-белая'), [0x000000, 0xFFFFFF]],
  [T('На белом фоне'), [0xFFFFFF, 0xC5DDEB, 0x4A90C2, 0x7A2A8C, 0xB00020]]
];

export function parse(s) {
  const c = String(s).split(' ');
  return c.length === 6 && c.every(x => /^[0-9a-f]{6}$/i.test(x)) ? c.map(x => parseInt(x, 16)) : null;
}
export const css = c => '#' + c.toString(16).padStart(6, '0');
export const encode = colors => colors.map(c => css(c).slice(1)).join(' ');
export const mix = (a, b, k) => [16, 8, 0].reduce((r, s) => r << 8 | Math.round((a >> s & 255) + ((b >> s & 255) - (a >> s & 255)) * k), 0);
export function gradient(stops, size = 256) {
  return Array.from({ length: size }, (_, i) => {
    const p = i / (size - 1) * (stops.length - 1), n = Math.min(Math.trunc(p), stops.length - 2);
    return mix(stops[n], stops[n + 1], p - n);
  });
}
export function luminance(c) {
  const f = s => { const x = (c >> s & 255) / 255; return x <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4; };
  return 0.2126 * f(16) + 0.7152 * f(8) + 0.0722 * f(0);
}
/** Контраст по WCAG: 1 = не видно, 21 = чёрное на белом. */
export function contrast(a, b) { const x = luminance(a), y = luminance(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); }
/** Чёрный или белый текст, что лучше видно на этом цвете. */
export const ink = on => contrast(0xffffff, on) >= contrast(0x10171c, on) ? 0xffffff : 0x10171c;
/** Готовая палитра водопада и цвет его пустой части. */
export function waterfallColors(index, invert, server) {
  const stops = PALETTES[index]?.[1], base = stops ? gradient(stops) : server?.length ? server : gradient([0, 0xffffff]);
  return { colors: invert ? base.map(c => (c & 0xffffff) ^ 0xffffff) : base, empty: (stops?.[0] ?? 0) ^ (invert ? 0xffffff : 0) };
}
/** Масштаб: четыре нажатия «+» растягивают канал ЧМ на всю ширину. */
export const ZOOM_STEP = 3.6, ZOOM_MAX = ZOOM_STEP ** 4;
export const zoomToSlider = z => Math.log(z) / Math.log(ZOOM_MAX) * 100;
export const sliderToZoom = v => ZOOM_MAX ** (v / 100);
