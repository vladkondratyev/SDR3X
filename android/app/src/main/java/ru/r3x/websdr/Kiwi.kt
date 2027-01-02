package ru.r3x.websdr

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.roundToLong

/** Соединение с приёмником любого типа. */
interface RxClient {
    val ready: Boolean
    /** Ждём, пока приёмник сменит диапазон. */
    val switching: Boolean
    /** Смена диапазона касается только нас: ни вопросов, ни ограничений. */
    val free: Boolean
    fun close()
    fun sendTuning()
    fun select(id: String, f: Long, m: String?)
    /** Диапазон для частоты вне полосы или null. */
    fun find(f: Long): String?
    /** Полоса приёма вокруг частоты, Гц. */
    fun passband(mod: String): Pair<Int, Int>
    /** Сколько Гц приёмник отдаёт в одну сторону: предел ширины фильтра. */
    val limit: Int
    /** Послать выбранное подавление шума. */
    fun sendNoise()

    interface Callback {
        fun onReady()
        fun onAudio()
        fun onFft(fft: FloatArray)
        fun onBookmarks(json: String)
        /** retry=false: ошибка окончательная; minDelay: не раньше чем через столько мс. */
        fun onLost(reason: String, retry: Boolean, minDelay: Long)
    }
}

/** Правила KiwiSDR без Android; то же в PWA: core.js. Эфир 0-30 МГц общий, «диапазон» здесь только окно водопада. */
object Kiwi {
    private class Band(val name: String, val lo: Int, val hi: Int, val ham: Boolean)
    private val BANDS = listOf(Band(tr("ДВ"), 148, 284, false), Band(tr("СВ"), 526, 1607, false), Band(tr("160 м"), 1800, 2000, true), Band(tr("80 м"), 3500, 3800, true), Band(tr("60 м"), 5250, 5450, true),
        Band(tr("49 м"), 5900, 6200, false), Band(tr("40 м"), 7000, 7200, true), Band(tr("41 м"), 7200, 7450, false), Band(tr("31 м"), 9400, 9900, false), Band(tr("30 м"), 10100, 10150, true), Band(tr("25 м"), 11600, 12100, false),
        Band(tr("22 м"), 13570, 13870, false), Band(tr("20 м"), 14000, 14350, true), Band(tr("19 м"), 15100, 15800, false), Band(tr("16 м"), 17480, 17900, false), Band(tr("17 м"), 18068, 18168, true), Band(tr("15 м"), 21000, 21450, true),
        Band(tr("13 м"), 21450, 21850, false), Band(tr("12 м"), 24890, 24990, true), Band(tr("Си-Би"), 26965, 27405, true), Band(tr("10 м"), 28000, 29700, true))
    const val WINDOW = "win|0"
    const val ALL = "all|0"
    private fun n(khz: Int) = java.math.BigDecimal(khz).movePointLeft(3).stripTrailingZeros().toPlainString()
    val profiles = BANDS.mapIndexed { i, b -> Profile("k$i|0", tr("{}{} · {}–{} МГц", b.name, if (b.ham) "" else tr(" вещание"), n(b.lo), n(b.hi))) } + Profile(WINDOW, tr("Вокруг частоты")) + Profile(ALL, tr("Весь эфир"))

    data class Window(val zoom: Int, val center: Long, val rate: Long)
    private fun band(id: String) = Regex("""k(\d+)\|0""").matchEntire(id)?.let { BANDS.getOrNull(it.groupValues[1].toInt()) }

    fun window(id: String, freq: Long, all: Long = 30_000_000): Window {
        if (id == ALL) return Window(0, all / 2, all)
        val b = band(id)
        val width = if (b != null) (b.hi - b.lo) * 1000L else 400_000L
        var zoom = 0
        while (zoom < 11 && all shr (zoom + 1) >= width) zoom++
        val rate = all shr zoom
        return Window(zoom, (if (b != null) (b.lo + b.hi) * 500L else freq).coerceIn(rate / 2, all - rate / 2), rate)
    }
    fun find(f: Long) = BANDS.indexOfFirst { f in it.lo * 1000L..it.hi * 1000L }.let { if (it < 0) WINDOW else "k$it|0" }
    /** Частота в радиовещательном участке. */
    fun broadcast(f: Long) = BANDS.any { !it.ham && f in it.lo * 1000L..it.hi * 1000L }
    fun startMod(id: String, center: Long) = if (band(id)?.ham == false) "am" else if (center < 10_000_000) "lsb" else "usb"

    /** Уровень из звукового кадра, дБм. */
    fun smeter(d: ByteArray) = ((d[8].toInt() and 255 shl 8) or (d[9].toInt() and 255)) / 10f - 127
    /** Строка водопада, дБм. Первые 10 отсчётов декодер разгоняется. */
    fun row(d: ByteArray): FloatArray {
        val s = ImaAdpcm().decodePlain(d, 16)
        return FloatArray(maxOf(0, s.size - 10)) { s[it + 10].toInt().coerceIn(0, 255) - 255f }.also { if (it.size > 2) it.fill(it[2], 0, 2) }
    }
}

/** Пересчёт частоты звука: у части KiwiSDR она 20,25 кГц. */
class Resampler(private val from: Double, private val to: Int) {
    private var pos = 0.0
    private var last = 0
    fun run(pcm: ShortArray): ShortArray {
        val k = from / to
        if (abs(k - 1) < 0.01) return pcm
        val out = ShortArray((pcm.size / k).toInt() + 2)
        var n = 0
        while (pos < pcm.size) {
            val i = pos.toInt()
            val a = if (i > 0) pcm[i - 1].toInt() else last
            out[n++] = (a + (pcm[i] - a) * (pos - i)).toInt().toShort()
            pos += k
        }
        pos -= pcm.size
        if (pcm.isNotEmpty()) last = pcm.last().toInt()
        return out.copyOf(n)
    }
}

/** KiwiSDR: два соединения, звук и водопад. Подключаемся как сторонняя программа, чтобы действовал лимит владельца. */
class KiwiClient(private val ctx: Context, private val url: HttpUrl, private val source: Source, private val audio: AudioSink, private val cb: RxClient.Callback) : RxClient {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    override var ready = false
        private set
    override val switching = false
    override val free = true
    private val passbands = mapOf("nfm" to (-5000 to 5000), "am" to (-4900 to 4900), "usb" to (300 to 2700), "lsb" to (-2700 to -300), "cw" to (600 to 1000))
    override val limit = 6000
    override fun passband(mod: String) = Filter.fit(Radio.cuts[mod], mod, limit) ?: (if (Radio.digi == "cw" && mod == "cw") Digi.CW.second.cut else null) ?: passbands[mod] ?: (-4900 to 4900)
    override fun sendNoise() = tx(0, *Filter.nrKiwi(Radio.nr).toTypedArray())

    private val codec = ImaAdpcm().apply { plainStart() } // только в потоке звукового сокета
    @Volatile private var resampler = Resampler(AudioSink.RATE.toDouble(), AudioSink.RATE)
    private var shift = 0L
    private var all = 30_000_000L
    private var wfOk = false
    private var win: Kiwi.Window? = null
    private var gotAudio = false
    private var opened = false
    private var openUntil = 0L
    @Volatile private var rows = 0
    private var since = 0L
    private var warned = false
    @Volatile private var lastRx = SystemClock.elapsedRealtime()

    private val watchdog = object : Runnable {
        override fun run() {
            if (closed) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastRx > 20000) { lost(tr("Нет данных от приёмника"), true); return }
            for (s in socks) s.send("SET keepalive")
            if (!warned && ready && rows == 0 && now - since > 8000) {
                warned = true
                Scanner.pending = false
                Toast.makeText(ctx, tr("Водопады на этом приёмнике заняты: слушать можно, сканер не работает"), Toast.LENGTH_LONG).show()
            }
            main.postDelayed(this, 2000)
        }
    }

    private val socks: List<WebSocket> = System.currentTimeMillis().div(1000).let { t ->
        listOf("SND", "W/F").mapIndexed { i, kind ->
            val u = url.newBuilder().addPathSegment(t.toString()).addPathSegments(kind).build()
            Net.http.newWebSocket(Net.request(u, "", ""), Ear(i))
        }
    }

    init { main.postDelayed(watchdog, 2000) }

    private inner class Ear(private val i: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            main.post { opened = true }
            val p = if (source.key.isEmpty()) "" else URLEncoder.encode(source.key, "UTF-8").replace("+", "%20")
            webSocket.send("SET auth t=${if (p.isEmpty()) "kiwi" else "prot"} p=$p")
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (closed || bytes.size < 4) return
            lastRx = SystemClock.elapsedRealtime(); AudioSink.reserve.packet(lastRx)
            val d = bytes.toByteArray()
            when (String(d, 0, 3, Charsets.ISO_8859_1)) {
                "MSG" -> String(d, 4, d.size - 4).split(' ').filter { it.isNotEmpty() }.let { l -> main.post { for (p in l) if (!closed) note(p.substringBefore('='), p.substringAfter('=', ""), i) } }
                "SND" -> if (d.size > 10) sound(d)
                "W/F" -> if (d.size > 16) Kiwi.row(d).let { r -> main.post { if (!closed && ready) spectrum(r) } }
            }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { if (i == 0) main.post { lost(tr("Приёмник закрыл соединение"), true, 5000) } }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (i != 0) return
            val code = response?.code ?: 0
            main.post { if (code >= 300) lost(Net.explain(code, response?.header("Location")), !Net.isFatal(code)) else lost(if (opened) tr("Приёмник закрыл соединение") else tr("Нет связи с приёмником"), true, if (opened) 5000 else 0) }
        }
    }

    private fun tx(i: Int, vararg l: String) { for (s in l) socks[i].send("SET $s") }

    override fun close() {
        closed = true
        main.removeCallbacks(watchdog)
        for (s in socks) if (!s.close(1000, null)) s.cancel()
    }

    private fun lost(reason: String, retry: Boolean, minDelay: Long = 0) {
        if (closed) return
        close()
        cb.onLost(reason, retry, minDelay)
    }

    private fun sound(d: ByteArray) {
        val level = Kiwi.smeter(d)
        val raw = if (d[3].toInt() and 0x10 != 0) codec.plain(d, 10) else ShortArray((d.size - 10) / 2) { ((d[10 + it * 2].toInt() shl 8) or (d[11 + it * 2].toInt() and 255)).toShort() }
        val pcm = resampler.run(raw)
        val now = SystemClock.elapsedRealtime()
        if (Radio.digi.isNotEmpty() || Radio.squelch == Radio.SQL_OFF || level >= Radio.squelch) openUntil = now + 300
        Telegraph.hear(pcm)
        if (now < openUntil) audio.push(pcm, AudioSink.RATE, false)
        main.post {
            if (closed) return@post
            Radio.smeter = level
            if (!gotAudio) { gotAudio = true; cb.onAudio() }
            Radio.changed()
        }
    }

    private fun spectrum(r: FloatArray) {
        rows++
        val mid = r.copyOf().apply { sort() }[r.size / 2] // яркость водопада по уровню шума
        Radio.wfMin += (mid - 4 - Radio.wfMin) * if (rows < 5) 1f else 0.05f
        Radio.wfMax = Radio.wfMin + 60
        Radio.onFft?.invoke(r)
        cb.onFft(r)
    }

    private fun note(k: String, v: String, i: Int) {
        fun word() = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
        fun minutes() = word().takeWhile { it.isDigit() }
        when {
            k == "too_busy" -> lost(tr("Приёмник занят: места для сторонних программ кончились"), true, 60000)
            k == "down" -> lost(tr("Владелец временно выключил приёмник"), true, 60000)
            k == "badp" && v == "5" -> lost(tr("Приёмник принимает одно подключение с вашего адреса, а оно уже есть"), false)
            k == "badp" && v != "0" -> lost(if (source.key.isEmpty()) tr("Приёмник просит пароль или свободных мест без пароля нет") else tr("Пароль приёмника не подошёл или свободных мест нет"), false)
            k == "redirect" -> lost(tr("Приёмник занят и предлагает другой адрес: {}", word().take(80)), false)
            k == "ip_limit" -> lost(tr("Владелец ограничил прослушивание: {} мин в сутки. На сегодня время вышло", minutes()), false)
            k == "inactivity_timeout" -> lost(tr("Приёмник отключает через {} мин без действий. Нажмите «Слушать», чтобы продолжить", minutes()), false)
            k == "freq_offset" -> shift = ((v.toDoubleOrNull() ?: 0.0) * 1000).roundToLong()
            k == "bandwidth" -> v.toLongOrNull()?.let { if (it > 0) all = it }
            k == "rx_chans" -> Radio.maxClients = v.toIntOrNull() ?: 0
            i == 0 && k == "audio_rate" -> tx(0, "AR OK in=${v.toIntOrNull() ?: AudioSink.RATE} out=${AudioSink.RATE}")
            i == 0 && k == "sample_rate" && !ready -> begin(v.toDoubleOrNull() ?: AudioSink.RATE.toDouble())
            i == 1 && k == "wf_setup" -> { wfOk = true; tx(1, "ident_user=SDR3X", "maxdb=-10 mindb=-110", "wf_comp=1", "wf_speed=3", "interp=13"); view() }
        }
    }

    private fun begin(rate: Double) {
        resampler = Resampler(rate, AudioSink.RATE)
        since = SystemClock.elapsedRealtime()
        tx(0, "ident_user=SDR3X", "squelch=0 max=0", "genattn=0", "gen=0 mix=-1", "agc=1 hang=0 thresh=-100 slope=6 decay=1000 manGain=50", "compression=1")
        if (Radio.nr > 0) sendNoise()
        Radio.wfm = false; Radio.mod = Radio.usable(Radio.mod)
        Radio.digis = mapOf(Digi.CW)
        Radio.profiles = Kiwi.profiles
        if (Radio.colors == null) Radio.colors = Look.gradient(Look.PALETTES[1].second!!)
        val m = Prefs(ctx).memory(source.id)
        val saved = m.optLong("freq")
        val f = if (saved > 0) saved else shift + 7_100_000
        if (saved <= 0) { Radio.freq = f; Radio.mod = "lsb" }
        val id = m.optString("profile").takeIf { p -> p != Kiwi.WINDOW && Kiwi.profiles.any { it.id == p } && Kiwi.window(p, 0, all).let { abs(f - shift - it.center) <= it.rate / 2 } }
        window(id ?: find(f) ?: Kiwi.find(7_100_000), f, null)
        cb.onReady()
    }

    private fun view() { val w = win; if (wfOk && w != null) tx(1, "zoom=${w.zoom} cf=${khz(w.center)}") }
    private fun khz(hz: Long) = String.format(java.util.Locale.US, "%.3f", hz / 1000.0)

    /** want: перейти именно на f; иначе вернуть частоту, на которой слушали этот диапазон. */
    private fun window(id: String, f: Long, mod: String?, want: Boolean = false) {
        val w = Kiwi.window(id, f - shift, all).also { win = it }
        view()
        Radio.center = w.center + shift; Radio.rate = w.rate; Radio.step = 500
        Radio.profile = id; Radio.loadStep(ctx)
        Radio.ranges = Radio.ranges + (id to Radio.low..Radio.high)
        Radio.epoch++
        Scanner.disconnected()
        val tuned = Prefs(ctx).memory(source.id).optJSONObject("tunes")?.optJSONArray(id)
        if (want && Radio.inBand(f)) { Radio.freq = f; Radio.mod = Radio.usable(mod?.takeIf { it in Radio.MODES } ?: tuned?.optString(1)?.takeIf { it in Radio.MODES } ?: Kiwi.startMod(id, w.center)); Radio.squelch = tuned?.optInt(2, Radio.SQL_OFF) ?: Radio.SQL_OFF }
        else if (!Radio.inBand(Radio.freq)) {
            if (tuned != null && Radio.inBand(tuned.optLong(0))) { Radio.freq = tuned.optLong(0); Radio.mod = tuned.optString(1); Radio.squelch = tuned.optInt(2) }
            else { Radio.freq = if (id == Kiwi.WINDOW) f else Radio.center / 1000 * 1000; Radio.mod = Kiwi.startMod(id, w.center); Radio.squelch = Radio.SQL_OFF }
        }
        if (Radio.mod == "nfm" && Radio.freq < Modes.HF_TOP && !Radio.fmOwn) Radio.mod = Modes.hf(Radio.freq, Kiwi.startMod(id, w.center)) // FM осталась с УКВ
        ready = true
        Radio.keep(ctx)
        sendTuning()
        Radio.changed()
    }

    override fun find(f: Long) = (f - shift).let { if (it in 1..all) Kiwi.find(it) else null }

    override fun select(id: String, f: Long, m: String?) {
        Scanner.stop(); Radio.fmOwn = false
        Monitor.flush(ctx)
        window(id, if (f > 0) f else Radio.freq, m, f > 0)
    }

    override fun sendTuning() {
        if (!ready || closed) return
        val (lo, hi) = passband(Radio.mod)
        tx(0, "mod=${if (Radio.mod == "nfm") "nbfm" else Radio.mod} low_cut=$lo high_cut=$hi freq=${khz(Radio.freq - shift)}")
    }
}
