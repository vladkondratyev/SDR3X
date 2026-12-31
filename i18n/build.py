#!/usr/bin/env python3
"""Словарь en.tsv (русский, табуляция, английский; {} подстановка) -> pwa/www/en.js и ресурс Android."""
import json, pathlib
R = pathlib.Path(__file__).resolve().parent.parent
rows = [l.split('\t') for l in (R / 'i18n/en.tsv').read_text().splitlines() if l]
assert all(len(r) == 2 for r in rows), 'в строке должно быть ровно две части'
assert len({r[0] for r in rows}) == len(rows), 'повтор ключа'
for r, e in rows: assert r.count('{}') == e.count('{}'), r
(R / 'pwa/www/en.js').write_text('// Создан из i18n/en.tsv скриптом i18n/build.py\nexport const EN = ' + json.dumps({r.replace('\\n', '\n'): e.replace('\\n', '\n') for r, e in rows}, ensure_ascii=False, indent=0) + ';\n')
(R / 'android/app/src/main/resources/en.tsv').write_text((R / 'i18n/en.tsv').read_text())
print('строк', len(rows))
