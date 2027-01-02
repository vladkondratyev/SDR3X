package ru.r3x.websdr

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Bookmark(val name: String, val freq: Long, val mod: String, val scan: Boolean, val own: Boolean = false, val alert: Boolean = false)

enum class Status { STOPPED, CONNECTING, PLAYING, WAITING, ERROR }

/** Состояние приёмника, общее для службы и экранов. Меняется только в главном потоке. */
object Radio {
    const val SQL_OFF = -150
    /** Шаги кнопок − и +, Гц. */
    val STEPS = listOf(10, 50, 100, 500, 1000, 5000, 6250, 9000, 10000, 12500, 25000, 50000, 100000)
    val MODES = linkedMapOf("nfm" to "FM", "am" to "AM", "usb" to "USB", "lsb" to "LSB", "cw" to "CW", "wfm" to "WFM")

    var status = Status.STOPPED
    var message = ""
    @Volatile var freq = 0L
    var mod = "nfm"
    @Volatile var squelch = SQL_OFF
    var smeter = Float.NaN
    var clients = 0
    var maxClients = 0
    /** Загрузка (0..1) и температура процессора приёмника, NaN пока неизвестны. */
    var cpu = Float.NaN
    var temp = Float.NaN
    var center = 0L
    var rate = 0L
    var step = 12500L
    /** Приёмник умеет широкую FM. Пока не подключились, неизвестно. */
    var wfm = false
    /** Своя ширина фильтра: вид модуляции -> границы, Гц. */
    @Volatile var cuts: Map<String, Pair<Int, Int>> = emptyMap()
        private set
    /** Подавление шума: 0 выключено, 1 слабое, 2 сильное. */
    @Volatile var nr = 0
        private set
    /** Свой шаг кнопок для этого диапазона, 0: как у приёмника. */
    var ownStep = 0
        private set
    /** Шаг кнопок. Радиостанции УКВ стоят через 100 кГц. */
    val stride get() = if (ownStep > 0) ownStep.toLong() else if (mod == "wfm") 100000L else if (mod == "cw") minOf(100L, step) else step
    fun setStep(c: Context, hz: Int) {
        ownStep = hz
        Memory.edit(c) { put("steps", (optJSONObject("steps") ?: JSONObject()).put(profile, hz)) }
        changed()
    }
    fun loadStep(c: Context) { ownStep = Prefs(c).memory(source.id).let { m -> m.optJSONObject("steps")?.optInt(profile.ifEmpty { m.optString("profile") }) ?: 0 }.let { if (it in STEPS) it else 0 } }

    /** FM на коротких волнах включена кнопкой, сама она там не остаётся. */
    var fmOwn = false
    /** «Без звука» до следующего включения. */
    @Volatile var muted = false
    /** Громкость как множитель и выравнивание. */
    @Volatile var volume = 1f
        private set
    @Volatile var even = false
        private set
    fun loadSound(c: Context) { val p = Prefs(c); volume = (p.vol / 100f).let { it * it }; even = p.even }

    /** Группы закладок; group: выбранная на этом приёмнике, пусто: все. */
    var groups: Map<Long, String> = emptyMap()
        private set
    @Volatile var group = ""
        private set
    val groupNames get() = bookmarks.mapNotNull { groups[it.freq] }.distinct().sorted()
    fun inGroup(b: Bookmark) = group.isEmpty() || groups[b.freq] == group
    fun setGroup(c: Context, f: Long, name: String) {
        Prefs(c).groups = if (name.isEmpty()) groups - f else groups + (f to name)
        loadBookmarks(c); regroup(c)
    }
    fun pickGroup(c: Context, name: String) { Memory.edit(c) { put("group", name) }; loadBookmarks(c); regroup(c) }
    /** Состав каналов сменился: сканер начинает круг заново. */
    private fun regroup(c: Context) { if (Scanner.on && Scanner.gridStep == 0) Scanner.start(c); changed() }

    /** Низ шкалы S-метра и SQ, дБ. У KiwiSDR уровни в дБм. */
    var base = -100
    /** Источник из справочника и его диапазоны. */
    lateinit var source: Source
        private set
    var profiles: List<Profile> = emptyList()
    var profile = ""
    var ranges: Map<String, LongRange> = emptyMap()
    /** Меняется со сменой источника или диапазона: водопад начинается заново. */
    @Volatile var epoch = 0
    @Volatile var bookmarks: List<Bookmark> = emptyList()
    var priority = 0L
    var wfMin = -88f
    var wfMax = -20f
    /** Палитра с приёмника и выбранная в настройках интерфейса (важнее). */
    var colors: IntArray? = null
        set(v) { field = v; mixPalette() }
    var ownColors: IntArray? = null
        set(v) { field = v; mixPalette() }
    /** Инверсия цветов водопада. */
    var invert = false
        set(v) { field = v; mixPalette() }
    /** Готовая палитра с учётом инверсии. */
    var palette: IntArray? = null
        private set
    /** Цвет пустой части водопада. */
    val emptyColor get() = (ownColors?.first() ?: 0xFF000000.toInt()) xor (if (invert) 0xFFFFFF else 0)

    private fun mixPalette() {
        val p = ownColors ?: colors ?: if (invert) Look.gradient(intArrayOf(0x000000, 0xFFFFFF)) else null
        val n = if (invert) p?.let { a -> IntArray(a.size) { a[it] xor 0xFFFFFF } } else p
        if (!n.contentEquals(palette)) palette = n // тот же массив = та же палитра, водопад не начинается заново
    }
    var sleepAt = 0L

    /** Цифровой вид (код из Digi.KINDS) или пусто; digis: что умеет приёмник; heard: расшифровки, только в памяти. */
    @Volatile var digi = ""
    var digis: Map<String, Digi.Mode> = emptyMap()
    var dial: List<Digi.Dial> = emptyList()
    var heard: List<Decoded> = emptyList()

    fun setDigi(c: Context, key: String) {
        if (key == digi) return
        val d = digis[key]
        digi = if (d == null) "" else key
        if (d == null) { client?.sendTuning(); changed(); return }
        heard = emptyList()
        if (key == "cw") Telegraph.start(Prefs(c).cwSpeed)
        tune(c, Digi.freq(key, freq, low..high, dial) ?: freq, if (d.mod in MODES) d.mod else "nfm")
    }

    fun usable(m: String) = (if (m == "bcfm") "wfm" else m).let { if (it in MODES && (it != "wfm" || wfm || client?.ready != true && !source.kiwi)) it else "nfm" }

    /** null возвращает обычную ширину приёмника. */
    fun setCut(c: Context, cut: Pair<Int, Int>?) {
        cuts = if (cut == null) cuts - mod else cuts + (mod to cut)
        Prefs(c).cuts = cuts
        client?.sendTuning(); changed()
    }

    fun setNr(c: Context, n: Int) { nr = n; Prefs(c).nr = n; client?.takeIf { it.ready }?.sendNoise(); changed() }

    /** Ширину фильтра задаёт цифровой вид, менять её нельзя. */
    val foreign get() = digi.isNotEmpty() && digis[digi]?.local != true

    var client: RxClient? = null
    var onFft: ((FloatArray) -> Unit)? = null
    val listeners = mutableSetOf<() -> Unit>()

    val active get() = status == Status.CONNECTING || status == Status.PLAYING || status == Status.WAITING
    val low get() = center - rate / 2
    val high get() = center + rate / 2

    private var loaded = false
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        Look.loadPalette(c)
        Scanner.gridStep = Prefs(c).scanStep
        cuts = Prefs(c).cuts.filter { (m, cut) -> Filter.fit(cut, m, 8000) != null }; nr = Prefs(c).nr
        loadSound(c)
        loadSource(c)
    }

    private fun loadSource(c: Context) {
        val p = Prefs(c)
        val all = p.sources
        source = all.firstOrNull { it.id == p.sourceId } ?: all.firstOrNull() ?: Source.NONE
        val m = p.memory(source.id)
        freq = m.optLong("freq"); mod = m.optString("mod").takeIf { it in MODES } ?: "nfm"; squelch = m.optInt("squelch", SQL_OFF)
        profiles = emptyList(); profile = ""; ranges = Memory.ranges(m)
        center = 0; rate = 0; step = if (source.kiwi) 500 else 12500; base = if (source.kiwi) -130 else -100; clients = 0; maxClients = 0
        wfMin = -88f; wfMax = -20f; colors = null
        wfm = false; digi = ""; digis = emptyMap(); dial = emptyList(); heard = emptyList()
        epoch++; fmOwn = false; loadStep(c)
        loadBookmarks(c)
    }

    /** Переключиться на источник или перечитать его после правки. Играющий приёмник переподключается. */
    fun setSource(c: Context, id: String) {
        client?.close(); client = null
        Scanner.stop(); Scanner.pending = false; Scanner.disconnected(); Monitor.flush(c)
        smeter = Float.NaN; cpu = Float.NaN; temp = Float.NaN
        Prefs(c).sourceId = id
        loadSource(c)
        if (active) RadioService.send(c, RadioService.SOURCE) else { status = Status.STOPPED; message = "" }
        changed()
    }

    /** После обмена по Wi-Fi: имя и звёздочка могли смениться, настройка и приём прежние. */
    fun renamed(c: Context, s: Source) { source = s; loadBookmarks(c); changed() }

    /** Запомнить настройку источника и отдельно каждого диапазона. */
    fun keep(c: Context) = Memory.edit(c) {
        put("freq", freq); put("mod", mod); put("squelch", squelch)
        if (rate > 0 && profile.isNotEmpty()) {
            put("profile", profile)
            val t = optJSONObject("tunes") ?: JSONObject().also { put("tunes", it) }
            t.put(profile, JSONArray().put(freq).put(mod).put(squelch))
        }
    }

    /** Закладки сервера сохраняются на телефоне, чтобы список был виден и до подключения. Свои важнее серверных на той же частоте. */
    fun loadBookmarks(c: Context) {
        val p = Prefs(c)
        val off = p.noScan
        val bell = p.alerts
        priority = p.priority
        fun list(json: String, own: Boolean) = runCatching {
            val a = JSONArray(json)
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                val f = it.getLong("frequency")
                Bookmark(it.getString("name"), f, it.optString("modulation", "nfm"), it.optBoolean("scannable", true) && f.toString() !in off, own, f.toString() in bell)
            }
        }.getOrDefault(emptyList())
        dropped = p.memory(source.id).optJSONArray("dropped")?.let { a -> List(a.length()) { a.getLong(it) } } ?: emptyList()
        bookmarks = (list(p.own, true) + list(p.memory(source.id).optJSONArray("bookmarks")?.toString() ?: "[]", false)).distinctBy { it.freq }.sortedBy { it.freq }
        groups = p.groups
        group = p.memory(source.id).optString("group").let { if (it in groupNames) it else "" } // на другом приёмнике такой группы может не быть
    }

    fun setScan(c: Context, b: Bookmark, on: Boolean) {
        val p = Prefs(c)
        p.noScan = if (on) p.noScan - b.freq.toString() else p.noScan + b.freq.toString()
        bookmarks = bookmarks.map { if (it.freq == b.freq) it.copy(scan = on) else it }
        changed()
    }

    fun setAlert(c: Context, b: Bookmark, on: Boolean) {
        val p = Prefs(c)
        p.alerts = if (on) p.alerts + b.freq.toString() else p.alerts - b.freq.toString()
        loadBookmarks(c); changed()
    }

    fun setPriority(c: Context, f: Long) { Prefs(c).priority = f; loadBookmarks(c); changed() }

    /** Добавляет или заменяет (old = прежняя частота); name = null удаляет old. */
    fun editOwn(c: Context, old: Long?, name: String?, f: Long, m: String) {
        val p = Prefs(c)
        val a = runCatching { JSONArray(p.own) }.getOrDefault(JSONArray())
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.getLong("frequency") != old && (name == null || it.getLong("frequency") != f)) out.put(it) }
        if (name != null) out.put(JSONObject().put("name", name).put("frequency", f).put("modulation", m))
        p.own = out.toString()
        loadBookmarks(c)
        // группа переезжает вместе с закладкой
        if (old != null && old != f && bookmarks.none { it.freq == old }) groups[old]?.let { g -> p.groups = if (name == null) groups - old else groups - old + (f to g); loadBookmarks(c) }
        changed()
    }

    /** Частоты, которые сканер по шагу обходит на этом приёмнике. */
    @Volatile var dropped: List<Long> = emptyList()
        private set
    fun setDropped(c: Context, l: List<Long>) {
        dropped = l
        Memory.edit(c) { put("dropped", JSONArray(l)) }
        changed()
    }

    private val snooze = HashMap<Long, Long>()
    /** До какого времени сканер пропускает канал, или null. */
    fun snoozed(f: Long): Long? = snooze[f]?.takeIf { it > System.currentTimeMillis() }
    fun setSnooze(f: Long, minutes: Int) {
        if (minutes > 0) snooze[f] = System.currentTimeMillis() + minutes * 60000L else snooze.remove(f)
        bookmarks = bookmarks.toList(); changed()
    }

    fun changed() = listeners.toList().forEach { it() }

    fun inBand(f: Long) = rate > 0 && f in low..high

    fun current() = bookmarks.firstOrNull { it.freq == freq }

    fun tune(c: Context, f: Long, m: String = mod, byScanner: Boolean = false): Boolean {
        if (f <= 0 || (if (rate > 0) !inBand(f) else client != null)) return false
        if (!byScanner) Scanner.stop()
        Scanner.tuned()
        freq = f
        mod = if (m in MODES || m == "bcfm" || f >= Modes.HF_TOP) usable(m) else Modes.hf(f)
        keep(c)
        client?.sendTuning()
        changed()
        return true
    }

    fun applySquelch(c: Context, db: Int) {
        squelch = db
        keep(c)
        client?.sendTuning()
        changed()
    }

    fun nextStep(up: Boolean, times: Int = 1): Long =
        (stride * times).let { s -> if (up) (Math.floorDiv(freq, s) + 1) * s else Math.floorDiv(freq - 1, s) * s }

    /** Соседняя закладка по частоте, по кругу. При сканировании: пропустить текущий канал. */
    fun skip(c: Context, up: Boolean) {
        if (Scanner.on) { Scanner.skip(); return }
        val l = bookmarks.filter { inGroup(it) && (rate == 0L || inBand(it.freq)) }
        if (l.isEmpty()) return
        digi = ""
        val b = if (up) l.firstOrNull { it.freq > freq } ?: l.first() else l.lastOrNull { it.freq < freq } ?: l.last()
        tune(c, b.freq, b.mod)
    }
}
