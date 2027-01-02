package ru.r3x.websdr

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToLong

/** user/pass: basic-авторизация сайта. owrxUser/owrxPass: учётная запись OpenWebRX. key: magic key для закрытых диапазонов. */
data class Source(val id: String, val name: String, val url: String, val user: String = "", val pass: String = "",
                  val owrxUser: String = "", val owrxPass: String = "", val key: String = "", val type: String = OWRX, val fav: Boolean = false) {
    val kiwi get() = type == KIWI
    companion object { const val OWRX = "owrx"; const val KIWI = "kiwi"; val NONE = Source("", tr("Приёмник не выбран"), "") }
}

/** Диапазон приёмника. id: «приёмник|профиль». */
data class Profile(val id: String, val name: String) { val sdr get() = id.substringBefore('|') }

/** Адрес и, если вставили ссылку вида https://sdr.ru/#freq=7112000,mod=lsb, настройка из неё. */
data class Link(val url: HttpUrl, val freq: Long, val mod: String?, val kiwi: Boolean = false, val name: String = "")

/** Правила без Android; то же в PWA: core.js. */
object Bands {
    fun link(text: String): Link? {
        val own = text.substringAfter('#', "").trim()
        if (own.startsWith("rx=")) { // ссылка «Поделиться» из SDR3X
            val q = own.split('&').associate { it.substringBefore('=') to runCatching { java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("") }
            return Net.parse(q["rx"] ?: "")?.let { Link(it, q["f"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0, q["m"], q["t"] == "kiwi", (q["n"] ?: "").trim().take(60)) }
        }
        val u = Net.parse(text) ?: return null
        val q = text.substringAfter('#', "").trim().split(',').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        return Link(u, q["freq"]?.toLongOrNull() ?: 0, q["mod"])
    }

    /** Всё после # на сервер не уходит. Логинов и паролей в ссылке нет. */
    fun share(s: Source, f: Long, m: String): String {
        fun e(t: String) = java.net.URLEncoder.encode(t, "UTF-8").replace("+", "%20")
        return "https://sdr.qso-log.ru/pwa/#rx=${e(s.url)}${if (s.kiwi) "&t=kiwi" else ""}${if (f > 0) "&f=$f&m=$m" else ""}&n=${e(s.name.take(60))}"
    }

    /** Сайт самого приёмника с той же настройкой. */
    fun site(s: Source, f: Long, m: String) = if (f <= 0) s.url else if (s.kiwi) "${s.url}?f=${String.format(java.util.Locale.US, "%.2f", f / 1000.0)}${if (m == "nfm") "nbfm" else m}" else "${s.url}#freq=$f,mod=$m"

    private val RANGE = Regex("""(\d+(?:[.,]\d+)?)\s*[-–—]\s*(\d+(?:[.,]\d+)?)\s*([kкmмgг])(?:hz|гц)""", RegexOption.IGNORE_CASE)
    /** Границы из названия: «Диапазон 40м / 6.6-7.6 MHz». */
    fun rangeFromName(name: String): LongRange? {
        val m = RANGE.find(name) ?: return null
        val k = when (m.groupValues[3].lowercase()) { "k", "к" -> 1e3; "m", "м" -> 1e6; else -> 1e9 }
        val (a, b) = listOf(1, 2).map { (m.groupValues[it].replace(',', '.').toDouble() * k).roundToLong() }
        return if (b > a) a..b else null
    }

    /** Один приёмник на несколько диапазонов: переключение сменит его у всех слушателей. */
    fun shared(l: List<Profile>, id: String) = l.count { it.sdr == id.substringBefore('|') } > 1

    /** Диапазон, где есть частота. Сначала те, что не мешают другим. */
    fun find(l: List<Profile>, ranges: Map<String, LongRange>, f: Long): String? {
        val ok = l.filter { p -> (ranges[p.id] ?: rangeFromName(p.name))?.contains(f) == true }
        return (ok.firstOrNull { !shared(l, it.id) } ?: ok.firstOrNull())?.id
    }

    /** Границы из status.json: имя профиля там разбито на имя приёмника и имя диапазона. */
    fun fromStatus(json: String): Map<String, LongRange> = buildMap {
        val a = JSONObject(json).getJSONArray("sdrs")
        for (i in 0 until a.length()) a.getJSONObject(i).let { s ->
            val ps = s.getJSONArray("profiles")
            for (k in 0 until ps.length()) ps.getJSONObject(k).let { p ->
                val c = p.optLong("center_freq"); val r = p.optLong("sample_rate")
                if (c > 0 && r > 0) put("${s.optString("name")} ${p.optString("name")}", c - r / 2..c + r / 2)
            }
        }
    }

    /** Настроить частоту; если она вне полосы, перейти на диапазон, где она есть. */
    fun go(a: Activity, f: Long, m: String? = null, done: () -> Unit = {}) {
        if (Radio.tune(a, f, m ?: if (Radio.client == null) Modes.pick(f, Radio.mod, Radio.freq, Radio.fmOwn) else Radio.mod)) { done(); return }
        val id = if (Radio.client?.ready == true) Radio.client?.find(f) else null
        if (id != null) select(a, id, f, m, done)
        else toast(a, if (Radio.rate == 0L) tr("Сначала включите приёмник") else tr("Приёмник принимает {}–{} МГц", RadioService.mhz(Radio.low), RadioService.mhz(Radio.high)))
    }

    fun select(a: Activity, id: String, f: Long = 0, m: String? = null, done: () -> Unit = {}) {
        val c = Radio.client
        val wait = if (c?.free == true) 0 else GUARD.wait(SystemClock.elapsedRealtime())
        fun go() { if (Radio.client === c && c != null) { c.select(id, f, m); done() } }
        when {
            c == null || !c.ready || c.switching -> toast(a, if (c == null) tr("Сначала включите приёмник") else tr("Подождите, приёмник запускается"))
            wait > 0 -> toast(a, tr("Слишком часто: приёмник может заблокировать. Подождите {} с", wait))
            Radio.clients > 1 && shared(Radio.profiles, id) -> AlertDialog.Builder(a)
                .setMessage(tr("Этот диапазон общий: он переключится у всех слушателей (сейчас их {}). Переключить?", Radio.clients))
                .setNegativeButton(tr("Отмена"), null).setPositiveButton(tr("Переключить")) { _, _ -> go() }.show()
            else -> go()
        }
    }

    private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_SHORT).show()

    val GUARD = SwitchGuard()
}

/** OpenWebRX+ банит на 12 часов за частую смену диапазонов (счёт 30). Считаем так же и останавливаемся раньше. */
class SwitchGuard {
    private var score = 0.0
    private var last = Long.MIN_VALUE / 2
    private fun add(now: Long) = 10 - (now - last) / 1000.0
    fun connected(now: Long) { last = now } // сервер отсчитывает первую смену от подключения
    /** 0: можно, иначе сколько секунд подождать. */
    fun wait(now: Long): Int = add(now).let { if (it > 0 && score + it >= 20) ceil(it).toInt() else 0 }
    fun used(now: Long) { add(now).let { score = if (it < 0) 0.0 else score + it }; last = now }
}

/** Сетка частот для сканера. */
object Grid {
    val STEPS = listOf(1000, 2500, 5000, 6250, 8333, 9000, 10000, 12500, 25000, 50000, 100000)
    private const val MAX = 4000
    fun label(step: Int) = java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols(if (Tr.en) java.util.Locale.US else java.util.Locale("ru"))).format(step / 1000.0) + tr(" кГц")

    /** Каналы, кратные шагу. Края полосы (по 2%) не берём: там спад фильтра приёмника. */
    fun cells(center: Long, rate: Long, step: Int): List<Long> {
        val s = if (step == 8333) 25000 / 3.0 else step.toDouble()
        if (rate <= 0 || rate / s > MAX) return emptyList()
        val hi = center + rate * 0.48
        return generateSequence(ceil((center - rate * 0.48) / s)) { it + 1 }.map { it * s }.takeWhile { it <= hi }.map { it.roundToLong() }.toList()
    }

    /** Один сигнал задевает соседние каналы: оставляем только самый сильный. Канал held не трогаем. */
    fun peaks(levels: Map<Long, Float>, step: Int, held: Long?): Map<Long, Float> {
        val f = levels.keys.toList(); val v = levels.values.toList()
        val n = ceil(8000.0 / step).toInt().coerceAtLeast(1)
        return LinkedHashMap<Long, Float>().apply {
            for (i in f.indices) {
                val top = f[i] == held || (maxOf(0, i - n)..minOf(f.size - 1, i + n)).none { v[it] > v[i] || v[it] == v[i] && it < i }
                put(f[i], if (top) v[i] else -999f)
            }
        }
    }

    /** Частоту исключили из сканера. Допуск 3 кГц: на мелком шаге пик того же сигнала гуляет по соседним каналам. */
    fun isDropped(list: List<Long>, f: Long) = list.any { Math.abs(it - f) <= 3000 }

    /** RTL-приёмники дают ложный пик ровно в центре полосы: заменяем его соседним шумом, широкий сигнал при этом виден. */
    fun dropCenter(fft: FloatArray, rate: Long): FloatArray {
        val mid = fft.size / 2
        val n = ceil(300.0 * fft.size / rate).toInt().coerceAtLeast(2)
        if (mid <= n + 1) return fft
        return fft.copyOf().also { it.fill((fft[mid - n - 1] + fft[mid + n + 1]) / 2, mid - n, mid + n + 1) }
    }

    /** Водопаду хватает 4096 точек, у широких приёмников их до 65536. */
    fun shrink(f: FloatArray, max: Int = 4096): FloatArray {
        if (f.size <= max) return f
        return FloatArray(max) { i -> var v = -999f; for (j in (i.toLong() * f.size / max).toInt() until ((i + 1L) * f.size / max).toInt()) v = maxOf(v, f[j]); v }
    }
}

/** Чтение и запись памяти текущего источника. */
object Memory {
    fun edit(c: Context, change: JSONObject.() -> Unit) = if (Radio.source.id.isEmpty()) Unit else Prefs(c).let { p -> p.setMemory(Radio.source.id, p.memory(Radio.source.id).apply(change)) }
    fun ranges(j: JSONObject): Map<String, LongRange> = j.optJSONObject("ranges")?.let { r -> r.keys().asSequence().associateWith { k -> r.getJSONArray(k).let { it.getLong(0)..it.getLong(1) } } } ?: emptyMap()
    fun putRanges(c: Context, m: Map<String, LongRange>) = edit(c) {
        val r = optJSONObject("ranges") ?: JSONObject().also { put("ranges", it) }
        for ((k, v) in m) r.put(k, JSONArray().put(v.first).put(v.last))
    }
}
