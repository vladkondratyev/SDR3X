package ru.r3x.websdr

import org.json.JSONArray
import org.json.JSONObject

/** Запись для обмена по Wi-Fi. key: «s:адрес» источник, «b:частота» закладка. value: источник [имя, вид, избранный], закладка [имя, модуляция]; null: удалена в момент at. */
data class LanItem(val key: String, val at: Long, val value: List<String>?)

/** Итог обмена: items отправить другой стороне. */
class LanResult(val items: List<LanItem>, val got: Int = 0, val gone: Int = 0, val sent: Int = 0)

/** Слияние без Android и без сети; то же в PWA: core.js. Побеждает более поздняя правка, удаление помнится полгода. */
object LanData {
    private const val KEEP = 180L * 24 * 3600 * 1000
    private const val NAME = 60

    fun source(name: String, kiwi: Boolean, fav: Boolean) = listOf(name.take(NAME), if (kiwi) "kiwi" else "", if (fav) "1" else "")
    fun mark(name: String, mod: String) = listOf(name.take(NAME), mod.take(12))

    /** Отметить, что изменилось с прошлого раза. old null: первый раз, всё считается давним. */
    fun touch(now: Map<String, List<String>>, old: Map<String, LanItem>?, time: Long): Map<String, LanItem> = LinkedHashMap<String, LanItem>().apply {
        for ((k, v) in now) { val o = old?.get(k); put(k, if (o != null && o.value == v) o else LanItem(k, if (old == null) 1 else maxOf(time, (o?.at ?: 0) + 1), v)) }
        old?.forEach { (k, o) -> if (k !in now) { if (o.value != null) put(k, LanItem(k, maxOf(time, o.at + 1), null)) else if (time - o.at < KEEP) put(k, o) } }
    }

    /** Обе стороны выбирают одно и то же, в каком бы порядке ни сравнивали. */
    fun pick(a: LanItem, b: LanItem?): LanItem = when {
        b == null || a.value == b.value && a.at >= b.at -> a
        a.at != b.at -> if (a.at > b.at) a else b
        a.value == null -> b
        b.value == null -> a
        else -> if (a.value.joinToString("\n") >= b.value.joinToString("\n")) a else b
    }

    fun merge(mine: Map<String, LanItem>, theirs: List<LanItem>): Map<String, LanItem> = LinkedHashMap(mine).apply { for (t in theirs) put(t.key, pick(t, get(t.key))) }

    fun encode(l: Collection<LanItem>) = JSONArray(l.map { JSONObject().put("k", it.key).put("t", it.at).put("v", it.value?.let { v -> JSONArray(v) } ?: JSONObject.NULL) })

    /** Из сети берём только то, что программа умеет хранить. */
    fun decode(a: JSONArray): List<LanItem> = (0 until minOf(a.length(), 20000)).mapNotNull { a.optJSONObject(it) }.mapNotNull { j ->
        val k = j.optString("k"); val at = j.optLong("t"); val v = j.optJSONArray("v")
        val src = k.startsWith("s:")
        if (at <= 0 || k.length > 500 || !(if (src) Net.parse(k.drop(2))?.toString() == k.drop(2) else k.startsWith("b:") && (k.drop(2).toLongOrNull() ?: 0) > 0)) return@mapNotNull null
        if (v == null) return@mapNotNull if (j.has("v") && j.isNull("v")) LanItem(k, at, null) else null
        val name = v.optString(0); if (name.isBlank()) return@mapNotNull null
        LanItem(k, at, if (src) source(name, v.optString(1) == "kiwi", v.optString(2) == "1") else mark(name, v.optString(1).ifEmpty { "nfm" }))
    }
}
