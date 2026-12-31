#!/usr/bin/env python3
"""Список открытых приёмников из каталога receiverbook.de с проверкой, кто работает и какие у него диапазоны.
Запуск: receivers.py КУДА.json [сохранённая_страница.html]. Рядом появится receivers2.json.
receivers.json: только OpenWebRX, для версий до 2.0. receivers2.json: OpenWebRX и KiwiSDR, поля:
  t тип (kiwi, иначе OpenWebRX), ok (1 отвечает, 0 нет, без поля: неизвестно), b диапазоны, n мест.
У каждого приёмника один раз спрашиваем его открытую страницу состояния. KiwiSDR берём, только если владелец
оставил места для сторонних программ (ext_api больше нуля)."""
import concurrent.futures as cf, html, json, os, re, sys, time, urllib.error, urllib.request
from urllib.parse import urlsplit

SOURCE = "https://www.receiverbook.de/map"
UA = {"User-Agent": "SDR3X receiver list"}
# название: границы, МГц. Тот же порядок показывают программы
BANDS = {"LW/MW": (.15, 1.6), "160m": (1.81, 2), "80m": (3.5, 3.8), "60m": (5.35, 5.37), "40m": (7, 7.2), "30m": (10.1, 10.15), "20m": (14, 14.35), "17m": (18.07, 18.17),
         "15m": (21, 21.45), "12m": (24.89, 24.99), "CB": (26.96, 27.41), "10m": (28, 29.7), "6m": (50, 52), "FM": (87.5, 108), "AIR": (118, 137), "2m": (144, 146), "70cm": (430, 440), "23cm": (1240, 1300)}

def clean(s, n):
    s = html.unescape(re.sub(r"<[^>]*>", " ", str(s or "")))
    s = re.sub(r"[\w.+-]+@[\w-]+\.[\w.]+", "", s)  # почта владельцев в списке не нужна
    return re.sub(r"\s+", " ", s).strip()[:n]

def convert(page):
    m = re.search(r"var receivers = (\[.*\]);", page)
    if not m:
        raise SystemExit("На странице каталога нет списка приёмников")
    out = {}
    for site in json.loads(m[1]):
        lon, lat = site["location"]["coordinates"]
        for r in site["receivers"]:
            u = str(r.get("url", ""))
            if r.get("type") not in ("OpenWebRX", "KiwiSDR") or urlsplit(u).scheme not in ("http", "https") or not urlsplit(u).hostname:
                continue
            u = u.split("#")[0].split("?")[0]
            u += "" if u.endswith("/") else "/"
            out[u] = {"name": clean(r.get("label"), 120) or urlsplit(u).hostname, "url": u, "lat": round(lat, 2), "lon": round(lon, 2)}
            if r["type"] == "KiwiSDR":
                out[u]["t"] = "kiwi"
    if sum("t" not in r for r in out.values()) < 50:
        raise SystemExit("Подозрительно мало приёмников, старый список не тронут")
    return sorted(out.values(), key=lambda r: r["name"].lower())

def covers(lo, hi):
    """Диапазоны, которые полоса lo..hi (МГц) накрывает хотя бы на треть или в которых она лежит сама."""
    for name, (a, b) in BANDS.items():
        both = min(hi, b) - max(lo, a)
        if both > 0 and (both >= (b - a) / 3 or both >= (hi - lo) / 2):
            yield name

def number(s):
    return int(s) if re.fullmatch(r"\d{1,6}", str(s or "")) else 0

def ask(r):
    kiwi = r.get("t") == "kiwi"
    for attempt in (0, 1):
        try:
            with urllib.request.urlopen(urllib.request.Request(r["url"] + ("status" if kiwi else "status.json"), headers=UA), timeout=8) as f:
                body = f.read(500_000).decode("utf-8", "replace")
        except urllib.error.HTTPError:
            return r, None  # сервер есть, но состояние не показывает
        except Exception:
            time.sleep(1)
            continue
        found = set()
        try:
            if kiwi:
                s = dict(l.split("=", 1) for l in body.splitlines() if "=" in l)
                if "users_max" not in s:
                    return r, None
                shift = float(s.get("freq_offset") or 0) / 1000  # кГц, у приёмников с конвертером
                m = re.fullmatch(r"(\d+)-(\d+)", s.get("bands", ""))
                if m:
                    found.update(covers(int(m[1]) / 1e6 + shift, int(m[2]) / 1e6 + shift))
                return r, {"ok": int(s.get("offline") != "yes"), "n": number(s["users_max"]), "api": number(s.get("ext_api")), "found": found}
            s = json.loads(body)
            for p in (p for d in s["sdrs"] for p in d["profiles"]):
                c, w = float(p["center_freq"]) / 1e6, float(p["sample_rate"]) / 2e6
                found.update(covers(c - w, c + w))
            return r, {"ok": 1, "n": number(s.get("max_clients")), "found": found}
        except (ValueError, KeyError, TypeError):
            return r, None
    return r, {"ok": 0}

def check(all_):
    out = []
    with cf.ThreadPoolExecutor(48) as pool:
        for r, s in pool.map(ask, all_):
            r = dict(r)
            if r.get("t") == "kiwi" and not (s and s.get("api")):
                continue  # не отвечает или владелец не пускает сторонние программы
            if s:
                r["ok"] = s["ok"]
                if s.get("n"):
                    r["n"] = s["n"]
                if s.get("found"):
                    r["b"] = [b for b in BANDS if b in s["found"]]
            out.append(r)
    if sum(r.get("ok") == 1 for r in out) < 100:
        raise SystemExit("Почти никто не ответил, похоже на сбой связи. Старый список не тронут")
    return out

def save(path, data):
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    os.chmod(tmp, 0o644)
    os.replace(tmp, path)

if __name__ == "__main__":
    if len(sys.argv) > 2:
        page = open(sys.argv[2], encoding="utf-8").read()
    else:
        page = urllib.request.urlopen(urllib.request.Request(SOURCE, headers=UA), timeout=60).read().decode("utf-8")
    all_ = convert(page)
    full = check(all_)
    save(sys.argv[1], {"source": "https://www.receiverbook.de/", "receivers": [r for r in all_ if "t" not in r]})
    save(os.path.join(os.path.dirname(os.path.abspath(sys.argv[1])), "receivers2.json"),
         {"source": "https://www.receiverbook.de/", "checked": time.strftime("%Y-%m-%d"), "receivers": full})
    print(f"OpenWebRX {sum('t' not in r for r in full)}, KiwiSDR {sum('t' in r for r in full)}, работают {sum(r.get('ok') == 1 for r in full)}, не отвечают {sum(r.get('ok') == 0 for r in full)}")
