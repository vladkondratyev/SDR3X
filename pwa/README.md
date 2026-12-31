# SDR3X PWA
Без сборки и зависимостей: `www/` раздаётся любым веб-сервером по https.

- Свой приёмник («Мой приёмник» в `app.js`) открывается через `/pwa-ws/` на том же сайте. Пример для nginx: `nginx/`. Safari не шлёт basic-авторизацию в WebSocket, поэтому логин уходит в cookie `sdr_pwa`, видимой только этому пути, а отказ всегда 403.
- Чужие приёмники подключаются напрямую: из браузера только по https, из программы для компьютера и по http.
- `tools/receivers.py receivers.json` обновляет список открытых приёмников из каталога receiverbook.de. Рядом создаёт `receivers2.json` для версий от 2.0: KiwiSDR, состояние, диапазоны. Достаточно раза в сутки.
- Тесты: `node --test test/*.test.mjs`. Локальный запуск: `node test/proxy.mjs`, приёмник задаёт `UPSTREAM=адрес:порт`, вход test/test.
- При выпуске менять `VERSION` и `NEWS` в `www/look.js`, `www/version.json` и номер `CACHE` в `www/sw.js`.
