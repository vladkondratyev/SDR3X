package ru.r3x.websdr

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.log10

/** Одно соединение с OpenWebRX. Для переподключения создаётся новый экземпляр. */
class OwrxClient(private val ctx: Context, private val url: HttpUrl, private val source: Source, private val audio: AudioSink, private val cb: RxClient.Callback) : WebSocketListener(), RxClient {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    override var ready = false
        private set
    private var placed = false
    private var sdr = ""
    private var prof = ""
    private class Want(val freq: Long, val mod: String?)
    private var want: Want? = null
    /** Ждём, пока сервер сменит диапазон. */
    override val switching get() = want != null
    override val free = false
    private var streamProfile = "" // только в потоке сокета
    private var gotAudio = false
    private var lastRate = 0 // только в потоке сокета
    private var busy: String? = null
    private var sdrError: String? = null
    @Volatile private var fftAdpcm = true
    @Volatile private var audioAdpcm = true
    private var audioCodec = ImaAdpcm() // только в потоке сокета
    private val fftCodec = ImaAdpcm()
    private val bandpass = HashMap(mapOf(
        "nfm" to (-5000 to 5000), "am" to (-4000 to 4000), "usb" to (150 to 2750), "lsb" to (-2750 to -150), "cw" to (700 to 900), "wfm" to (-75000 to 75000)
    ))
    @Volatile private var lastRx = SystemClock.elapsedRealtime()

    private val watchdog = object : Runnable {
        override fun run() {
            if (closed) return
            if (SystemClock.elapsedRealtime() - lastRx > SILENCE_MS) lost(tr("Нет данных от приёмника"), true)
            else main.postDelayed(this, 2000)
        }
    }

    private val ws: WebSocket = Net.http.newWebSocket(Net.request(url.newBuilder().addPathSegment("ws").addPathSegment("").build(), source.user, source.pass), this)

    init { main.postDelayed(watchdog, 2000); Bands.GUARD.connected(SystemClock.elapsedRealtime()) }

    override fun find(f: Long) = Bands.find(Radio.profiles, Radio.ranges, f)?.takeIf { it != Radio.profile }
    override val limit = 8000
    override fun passband(mod: String) = Radio.digis[Radio.digi].let { d -> if (d == null) Filter.fit(Radio.cuts[mod], mod, limit) ?: bandpass[mod] else if (d.local) Filter.fit(Radio.cuts[mod], mod, limit) ?: (if (mod == d.mod) d.cut else bandpass[mod]) else d.cut ?: bandpass[d.mod] } ?: (-4000 to 4000)
    override fun sendNoise() { ws.send(Filter.nrOwrx(Radio.nr)) }

    override fun close() {
        closed = true
        main.removeCallbacks(watchdog)
        if (!ws.close(1000, null)) ws.cancel()
    }

    private fun lost(reason: String, retry: Boolean, minDelay: Long = 0) {
        main.post {
            if (closed) return@post
            closed = true
            main.removeCallbacks(watchdog)
            ws.cancel()
            cb.onLost(reason, retry, minDelay)
        }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        ws.send("SERVER DE CLIENT client=r3x-android type=receiver")
        ws.send("""{"type":"connectionproperties","params":{"output_rate":${AudioSink.RATE},"hd_output_rate":${AudioSink.HD_RATE}}}""")
        if (Radio.nr > 0) sendNoise()
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        val code = response?.code ?: 0
        if (code >= 300) lost(Net.explain(code, response?.header("Location")), !Net.isFatal(code))
        else lost(tr("Нет связи с сервером"), true)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        main.post { // после ранее поставленных сообщений, чтобы знать причину
            val b = busy
            if (b != null) lost(tr("Приёмник занят: {}", b), true, 16000) else lost(sdrError ?: tr("Сервер закрыл соединение"), true)
        }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (closed || bytes.size < 2) return
        lastRx = SystemClock.elapsedRealtime(); AudioSink.reserve.packet(lastRx)
        val d = bytes.toByteArray()
        when (d[0].toInt()) {
            1 -> {
                val f = if (fftAdpcm) {
                    val s = fftCodec.decodeFrame(d, 1)
                    FloatArray(maxOf(0, s.size - FFT_PAD)) { s[it + FFT_PAD] / 100f }
                } else {
                    val b = bytes.asByteBuffer().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    FloatArray((d.size - 1) / 4) { b.getFloat(1 + it * 4) }
                }
                main.post { if (!closed) { Radio.onFft?.invoke(f); cb.onFft(f) } }
            }
            2 -> play(d, AudioSink.RATE, false)
            4 -> play(d, AudioSink.HD_RATE, false)
            6 -> play(d, AudioSink.HD_RATE, true)
        }
    }

    private fun play(d: ByteArray, rate: Int, stereo: Boolean) {
        if (rate != lastRate) { lastRate = rate; audioCodec = ImaAdpcm() } // широкая FM идёт отдельным потоком
        val pcm = if (audioAdpcm) audioCodec.decodeStream(d, 1, stereo)
        else ShortArray((d.size - 1) / 2) { ((d[1 + it * 2].toInt() and 255) or (d[2 + it * 2].toInt() shl 8)).toShort() }
        if (rate == AudioSink.RATE) Telegraph.hear(pcm)
        audio.push(pcm, rate, stereo)
        if (!gotAudio) {
            gotAudio = true
            main.post { if (!closed) cb.onAudio() }
        }
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (closed) return
        lastRx = SystemClock.elapsedRealtime(); AudioSink.reserve.packet(lastRx)
        if (!text.startsWith("{")) return
        val j = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (j.optString("type") == "config") j.optJSONObject("value")?.let { v ->
            // нужно до следующего двоичного сообщения, поэтому здесь, а не в главном потоке
            if (v.has("audio_compression")) audioAdpcm = v.optString("audio_compression") == "adpcm"
            if (v.has("fft_compression")) fftAdpcm = v.optString("fft_compression") == "adpcm"
            if (v.has("profile_id") && !v.isNull("profile_id")) v.optString("profile_id").let { if (it != streamProfile) { streamProfile = it; audioCodec = ImaAdpcm() } }
        }
        main.post { if (!closed) runCatching { handle(j) } }
    }

    private fun handle(j: JSONObject) {
        when (j.optString("type")) {
            "config" -> config(j.getJSONObject("value"))
            "smeter" -> Radio.smeter = (10 * log10(j.getDouble("value").coerceAtLeast(1e-15))).toFloat()
            "cpuusage" -> Radio.cpu = j.getDouble("value").toFloat()
            "temperature" -> Radio.temp = j.getDouble("value").toFloat()
            "clients" -> Radio.clients = j.getInt("value")
            "bookmarks" -> cb.onBookmarks(j.getJSONArray("value").toString())
            "modes" -> {
                // у FM обычная ширина своя, 10 кГц: приёмники присылают 8, для 2 м это узко
                j.getJSONArray("value").objects().filter { it.getString("modulation") != "nfm" }.forEach { m ->
                    m.optJSONObject("bandpass")?.let { bandpass[m.getString("modulation")] = it.getInt("low_cut") to it.getInt("high_cut") }
                }
                val all = j.getJSONArray("value").objects().associateBy { it.optString("modulation") }
                Radio.wfm = "wfm" in all
                Radio.mod = Radio.usable(Radio.mod)
                Radio.digis = (Digi.KINDS.keys - "cw").mapNotNull { k -> all[k]?.let { m ->
                    val cut = m.optJSONObject("bandpass")?.let { it.getInt("low_cut") to it.getInt("high_cut") }
                    k to if (m.optString("type") == "digimode") Digi.Mode(m.optJSONArray("underlying")?.optString(0)?.ifEmpty { null } ?: "usb", k, cut) else Digi.Mode(k, null, cut)
                } }.toMap() + Digi.CW
                if (Radio.digi !in Radio.digis) Radio.digi = ""
                sendTuning()
            }
            "dial_frequencies" -> { Radio.dial = j.getJSONArray("value").objects().map { Digi.Dial(it.optString("mode"), it.optLong("frequency")) }; return }
            "secondary_demod", "metadata" -> {
                if (Radio.digi.isEmpty()) return
                Radio.heard = Digi.add(Radio.heard, Digi.parse(j.getString("type"), plain(j.optJSONObject("value") ?: return)) ?: return, System.currentTimeMillis())
            }
            "profiles" -> {
                Radio.profiles = j.getJSONArray("value").objects().map { Profile(it.getString("id"), it.getString("name")) }
                place()
                if (Radio.profiles.size > 1) loadRanges()
            }
            "backoff" -> busy = j.optString("reason", tr("слишком много слушателей"))
            "sdr_error", "demodulator_error" -> { sdrError = j.optString("value"); Radio.message = sdrError!! }
            else -> return
        }
        Radio.changed()
    }

    private fun config(v: JSONObject) {
        if (v.has("max_clients")) Radio.maxClients = v.getInt("max_clients")
        if (v.has("tuning_step")) v.optLong("tuning_step").let { if (it > 0) Radio.step = it }
        v.optJSONArray("waterfall_colors")?.let { a -> Radio.colors = IntArray(a.length()) { a.getInt(it) or (0xFF shl 24) } }
        v.optJSONObject("waterfall_levels")?.let { Radio.wfMin = it.getDouble("min").toFloat(); Radio.wfMax = it.getDouble("max").toFloat() }
        // center_freq и samp_rate приходят отдельным config при выборе профиля
        if (v.has("sdr_id") && !v.isNull("sdr_id")) sdr = v.getString("sdr_id")
        if (v.has("profile_id") && !v.isNull("profile_id")) prof = v.getString("profile_id")
        if (v.has("center_freq")) Radio.center = v.optLong("center_freq") // null, пока сервер меняет диапазон
        if (v.has("samp_rate")) Radio.rate = v.optLong("samp_rate")
        if ((v.has("center_freq") || v.has("samp_rate")) && Radio.rate > 0 && Radio.center > 0) {
            val id = "$sdr|$prof"
            val first = !ready
            val fresh = first || id != Radio.profile
            Radio.profile = id; Radio.loadStep(ctx)
            if (fresh) {
                Memory.putRanges(ctx, mapOf(id to Radio.low..Radio.high))
                Radio.ranges = Radio.ranges + (id to Radio.low..Radio.high)
                Scanner.disconnected()
                if (!first) { Radio.digi = ""; Radio.fmOwn = false }
                Radio.epoch++
            }
            val tuned = Prefs(ctx).memory(source.id).optJSONObject("tunes")?.optJSONArray(id)
            val startMod = v.optString("start_mod").takeIf { it in Radio.MODES }
            val w = want
            if (w != null && Radio.inBand(w.freq)) {
                Radio.freq = w.freq
                Radio.mod = (w.mod ?: tuned?.getString(1) ?: startMod)?.takeIf { it in Radio.MODES } ?: Radio.mod
                Radio.squelch = tuned?.getInt(2) ?: Radio.SQL_OFF
            } else if (!Radio.inBand(Radio.freq)) {
                if (tuned != null && Radio.inBand(tuned.getLong(0))) { Radio.freq = tuned.getLong(0); Radio.mod = tuned.getString(1); Radio.squelch = tuned.getInt(2) }
                else {
                    Radio.freq = v.optLong("start_freq").takeIf { Radio.inBand(it) } ?: Radio.center
                    if (startMod != null) Radio.mod = startMod
                    if (!first) Radio.squelch = Radio.SQL_OFF // шум на другом диапазоне другой
                }
            }
            if (fresh && Radio.mod == "nfm" && Radio.freq < Modes.HF_TOP && !Radio.fmOwn) Radio.mod = Modes.hf(Radio.freq, startMod) // FM осталась с УКВ
            if (w != null) {
                want = null
                Radio.message = if (Radio.status == Status.PLAYING) "" else tr("Приёмник запускается…")
                Radio.keep(ctx)
            }
            ready = true
            sendTuning()
            // демодулятор запускаем только после config с samp_rate и заново на каждом диапазоне, иначе звука нет
            if (fresh) ws.send("""{"type":"dspcontrol","action":"start"}""")
            if (first) cb.onReady()
            if (Radio.profiles.isNotEmpty()) place()
        }
    }

    /** Один раз после подключения: вернуться на диапазон, где слушали в прошлый раз. */
    private fun place() {
        if (placed || !ready) return
        placed = true
        val m = Prefs(ctx).memory(source.id)
        val f = m.optLong("freq")
        val known = Radio.profiles.firstOrNull { it.id == m.optString("profile") }
        val range = known?.let { Radio.ranges[it.id] ?: Bands.rangeFromName(it.name) }
        val id = if (known != null && (range == null || f <= 0 || f in range)) known.id else if (f > 0) Bands.find(Radio.profiles, Radio.ranges, f) else null
        if (id == null || id == Radio.profile) return
        if (Radio.clients > 1 && Bands.shared(Radio.profiles, id)) android.widget.Toast.makeText(ctx, tr("Диапазон не переключён: он общий, а на приёмнике есть другие слушатели"), android.widget.Toast.LENGTH_LONG).show()
        else select(id, f, m.optString("mod").ifEmpty { null })
    }

    /** f = 0: частота, на которой слушали этот диапазон раньше. Проверки и вопросы пользователю: Bands.select. */
    override fun select(id: String, f: Long, m: String?) {
        val w = Want(f, m)
        want = w
        Bands.GUARD.used(SystemClock.elapsedRealtime())
        Scanner.stop()
        Monitor.flush(ctx)
        Radio.message = tr("Переключаю диапазон…")
        ws.send(JSONObject().put("type", "selectprofile").put("params", JSONObject().put("profile", id).apply { if (source.key.isNotEmpty()) put("key", source.key) }).toString())
        main.postDelayed({
            if (!closed && want === w) {
                want = null
                Radio.message = ""
                android.widget.Toast.makeText(ctx, tr("Приёмник не переключил диапазон, возможно, он закрыт ключом"), android.widget.Toast.LENGTH_LONG).show()
                Radio.changed()
            }
        }, 8000)
        Radio.changed()
    }

    /** Точные границы диапазонов, чтобы переходить на них по введённой частоте. */
    private fun loadRanges() {
        val u = url.resolve("status.json") ?: return
        Net.http.newCall(Net.request(u, source.user, source.pass)).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: Response) {
                val m = response.use { r -> if (r.isSuccessful) runCatching { Bands.fromStatus(r.body!!.string()) }.getOrNull() else null } ?: return
                main.post {
                    if (closed) return@post
                    val add = Radio.profiles.mapNotNull { p -> m[p.name]?.let { p.id to it } }.toMap()
                    Radio.ranges = Radio.ranges + add
                    Memory.putRanges(ctx, add)
                }
            }
        })
    }

    override fun sendTuning() {
        if (!ready || closed) return
        val (lo, hi) = passband(Radio.mod)
        val d = Radio.digis[Radio.digi]
        ws.send(JSONObject().put("type", "dspcontrol").put("params", JSONObject()
            .put("low_cut", lo).put("high_cut", hi)
            .put("offset_freq", Radio.freq - Radio.center)
            .put("mod", d?.takeIf { !it.local }?.mod ?: Radio.mod)
            .put("squelch_level", if (d == null) Radio.squelch else Radio.SQL_OFF)
            .put("secondary_mod", d?.sec ?: false)
            .apply { if (d?.sec != null) put("secondary_offset_freq", 0); if (d?.mod == "dmr") put("dmr_filter", 3) }).toString())
    }

    private fun plain(o: JSONObject): Map<String, Any?> = o.keys().asSequence().associateWith { k -> o.get(k).let { if (it is JSONObject) plain(it) else if (it == JSONObject.NULL) null else it } }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private companion object {
        const val SILENCE_MS = 20000L
        const val FFT_PAD = 10
    }
}
