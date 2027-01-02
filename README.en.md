<p align="center"><a href="https://sdr3x.qso-log.ru/en/"><img src="docs/banner-en.png" alt="SDR3X: listen to the airwaves through receivers all over the world. Android, iPhone, Windows, macOS, Linux, Raspberry Pi" width="100%"></a></p>

<p align="center"><b>Download SDR3X 2.4.2:</b> <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2.apk">Android</a> · <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2-windows-x64-setup.exe">Windows</a> · <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2-mac-arm64.dmg">macOS Apple Silicon</a> · <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2-mac-x64.dmg">macOS Intel</a> · <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2-linux-amd64.deb">Debian, Ubuntu</a> · <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2-linux-x86_64.AppImage">Linux AppImage</a> · <a href="https://github.com/vladkondratyev/SDR3X/releases/download/v2.4.2/SDR3X-2.4.2-raspberry-pi-arm64.deb">Raspberry Pi</a> · <a href="https://sdr.qso-log.ru/pwa/">iPhone and browser</a><br><a href="https://github.com/vladkondratyev/SDR3X/releases">All versions and release notes</a></p>

[Русский](README.md)

SDR3X is a client for [OpenWebRX](https://www.openwebrx.de/), OpenWebRX+ and [KiwiSDR](http://kiwisdr.com/) web receivers. It plays in the background on a phone, finds signals by itself and keeps several receivers at hand.

![SDR3X overview: Android, desktop, Raspberry Pi and PWA](docs/overview-en.png)

## Features

- **Receivers.** Your own list, empty after installation. Add a receiver by address, from the open directory of about 900 receivers ([receiverbook.de](https://www.receiverbook.de/)) or on the map.
- **Bands.** Enter a frequency and the app switches to the band that has it. If the band is shared with other listeners, it asks first.
- **Scanner.** Watches the whole band at once, by bookmarks or with a 1–100 kHz step.
- **Morse.** “Digital/CW”, then “CW, Morse”. The app decodes the sound itself, so it works on any receiver, KiwiSDR included. The speed is detected or set from 5 to 45 WPM, letters are Latin or Cyrillic. One clearly audible signal is needed: expect errors on weak or crowded ones.
- **Digital modes.** FT8, FT4, APRS and DMR are decoded by the OpenWebRX receiver itself. The choice depends on what its owner has installed.
- **Filter width and noise reduction.** Buttons − and +, or drag the band edge on the waterfall (on a touch screen, hold it first). The normal FM width is 10 kHz. NR has two levels and is done by the receiver.
- **Wide FM.** The WFM button appears on OpenWebRX receivers that support it: broadcast stations on 88–108 MHz with 48 kHz sound.
- **Tuning.** Hold − or + next to the frequency to keep tuning. It speeds up after 3 seconds and stops at the band edge.
- **Receiver site.** The link in the status line opens the receiver page on the same frequency.
- **First start.** The app offers the three nearest working receivers and adds nothing on its own.
- **Wi-Fi sync.** Android and desktop, two phones or two computers exchange sources and bookmarks directly on the home network, with no cloud. One device shows its address, you enter it on the other and compare a six-digit code. The connection is encrypted (TLS, TCP port 7374) and only added devices can get in. The port is open only on a network you allowed, and the network is not scanned. Logins and passwords are not sent. Entries deleted by sync can be restored. Not available in the PWA: a browser does not let a page accept connections.
- **Bookmark groups.** Put a bookmark into a group such as “Repeaters”, and the list and scanner show only that group.
- **Log.** Search, period, export to a spreadsheet and activity by hour of day.
- **Sound.** Volume, mute, station levelling and a reserve against network stutter.
- **Tuning step.** Chosen next to the frequency, separately for each band.
- **Also.** Bookmarks, a log of heard transmissions, signal notifications, a sleep timer, share links, export and import, colour presets.
- **Languages.** English and Russian, chosen from the system language.

## Installation

| System | File |
|---|---|
| Android 8.0 or newer | `SDR3X-*.apk` |
| macOS, Apple Silicon | `SDR3X-*-mac-arm64.dmg` |
| macOS, Intel | `SDR3X-*-mac-x64.dmg` |
| Windows 10 and 11 | `SDR3X-*-windows-x64-setup.exe`, or `-portable.exe` without installation |
| Linux | `SDR3X-*-linux-x86_64.AppImage` |
| Debian, Ubuntu | `SDR3X-*-linux-amd64.deb` |
| Raspberry Pi 4 or newer, 64-bit system | `SDR3X-*-raspberry-pi-arm64.deb` |
| iPhone | [PWA](https://sdr.qso-log.ru/pwa/): “Share” → “Add to Home Screen” |

The builds are not signed with Apple or Microsoft certificates, so the system shows a warning at first start. macOS: “System Settings” → “Privacy & Security” → “Open Anyway”. Windows: “More info” → “Run anyway”. The Raspberry Pi package was tested on Debian 13 ARM64 in a container, not yet on a real board.

In a browser the PWA connects to `https` receivers only. The desktop and Android apps also work with `http`.

## Privacy

No statistics are collected. Passwords stay on the device and are sent only to their own receiver. Details: [privacy and cookies](https://sdr.qso-log.ru/pwa/privacy.en.html).

Author: Vlad Kondratyev, R3XED. Receivers belong to their owners. Map: © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, [Leaflet](https://leafletjs.com) (BSD-2).
