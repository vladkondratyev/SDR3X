# SDR3X для macOS, Windows, Linux и Raspberry Pi

Отдельное окно для PWA на Electron. Страница работает в песочнице, без доступа к файлам и системе; чужие ссылки открываются в браузере. В свёрнутом окне приём и сканер продолжают работать.

```sh
npm install
npm start                      # запустить
npm run dist -- --mac          # собрать: --mac, --win, --linux
```

Адрес PWA задан в `main.js` (`HOME`). Готовые файлы появятся в `dist/`.
