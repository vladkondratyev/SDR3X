package ru.r3x.websdr

import java.util.Locale
import kotlin.math.abs

/** Строка расшифровки. key: повтор заменяет прежнюю строку. */
data class Decoded(val key: String, val head: String, val info: List<String>, val at: Place?, val time: Long = 0)

/** Цифровые виды, которые расшифровывает сам приёмник OpenWebRX. Правила без Android; то же в PWA: core.js. */
object Digi {
    class Kind(val name: String, val freqs: List<Long>)
    /** mod и sec: что отправить приёмнику. */
    class Mode(val mod: String, val sec: String?, val cut: Pair<Int, Int>?, val local: Boolean = false)
    /** Телеграф есть всегда. Полоса шире обычной, чтобы не настраиваться до герца; своя ширина фильтра важнее. */
    val CW = "cw" to Mode("cw", null, 400 to 1200, true)
    class Dial(val mode: String, val freq: Long)

    val KINDS = linkedMapOf(
        "ft8" to Kind("FT8", listOf(1840000, 3573000, 5357000, 7074000, 10136000, 14074000, 18100000, 21074000, 24915000, 28074000, 50313000, 144174000)),
        "ft4" to Kind("FT4", listOf(3575000, 7047500, 10140000, 14080000, 18104000, 21140000, 24919000, 28180000, 50318000, 144170000)),
        "packet" to Kind("APRS", listOf(144800000)),
        "dmr" to Kind("DMR", emptyList()),
        "cw" to Kind("CW", emptyList()) // расшифровывает сама программа: Morse.kt
    )

    /** APRS через спутники: сама выбирается, только если другой частоты нет. */
    private const val SPACE = 145_825_000L

    /** Ближайшая рабочая частота в полосе; null: остаёмся, где были. */
    fun freq(key: String, now: Long, band: LongRange, dial: List<Dial>): Long? {
        val l = (dial.filter { it.mode == key }.map { it.freq } + KINDS.getValue(key).freqs).filter { it in band }
        return if (l.any { abs(it - now) < 1500 }) null else l.filter { it != SPACE }.ifEmpty { l }.minByOrNull { abs(it - now) }
    }

    private fun place(v: Map<String, Any?>) = (v["lat"] as? Number)?.toDouble()?.let { a -> (v["lon"] as? Number)?.toDouble()?.let { b -> if (a != 0.0 || b != 0.0) Place(a, b) else null } }
    private fun text(v: Any?) = v?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    @Suppress("UNCHECKED_CAST") private fun map(v: Any?) = v as? Map<String, Any?>
    private fun num(v: Any?, digits: Int) = (v as? Number)?.let { String.format(Locale.US, "%.${digits}f", it.toDouble()) }

    /** Сообщение приёмника -> строка списка или null. */
    fun parse(type: String, m: Map<String, Any?>): Decoded? {
        var v = m
        if (type == "metadata") {
            if (v["protocol"] != "DMR" || v["sync"] != "voice") return null
            val a = map(v["additional"]) ?: emptyMap()
            val who = listOfNotNull(text(a["callsign"]) ?: text(v["talkeralias"]) ?: text(v["source"]), text(a["fname"])).joinToString(" ")
            if (who.isEmpty()) return null
            val to = text(v["target"])
            return Decoded("dmr:${v["slot"]}:${text(v["source"]) ?: who}:${to ?: ""}", who,
                listOfNotNull(tr("слот {}", (text(v["slot"])?.toIntOrNull() ?: 0) + 1), to?.let { if (v["type"] == "direct") tr("вызов {}", it) else tr("группа {}", it) }), place(v))
        }
        if (v["mode"] == "FT8" || v["mode"] == "FT4") {
            val msg = text(v["msg"]) ?: return null
            return Decoded("${v["mode"]}:${v["timestamp"]}:$msg", msg, listOf(tr("{} дБ", num(v["db"], 0)), tr("{} кГц", num((v["freq"] as? Number ?: 0).toDouble() / 1000, 1))), text(v["locator"])?.let(Place::parse))
        }
        if (v["mode"] != "APRS") return null
        if (v["type"] == "thirdparty") map(v["forwarded"])?.let { v = it }
        if (v["type"] == "nmea") return null
        val who = (if (v["type"] == "item") text(v["item"]) else if (v["type"] == "object") text(v["object"]) else null) ?: text(v["source"]) ?: return null
        val w = map(v["weather"]) ?: emptyMap()
        val info = text(v["comment"]) ?: text(v["message"]) ?: listOfNotNull(num(w["temperature"], 1)?.let { "$it °C" }, num(w["humidity"], 0)?.let { tr("влажность {}%", it) }, num(w["barometricpressure"], 0)?.let { tr("{} гПа", it) },
            (v["speed"] as? Number)?.takeIf { it.toDouble() > 0 }?.let { tr("{} км/ч", num(it, 0)) }, num(v["altitude"], 0)?.let { tr("{} м над морем", it) }).joinToString(", ").ifEmpty { null } ?: text(v["data"])
        return Decoded("aprs:$who:${info ?: ""}", who, listOfNotNull(info?.take(200)), place(v))
    }

    /** Новые сверху; повтор обновляет время прежней строки. */
    fun add(l: List<Decoded>, d: Decoded, now: Long) = (listOf(d.copy(time = now)) + l.filter { it.key != d.key }).take(200)
}
