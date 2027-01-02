package ru.r3x.websdr

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Отбор, таблица и подсчёт по журналу передач. То же в PWA: core.js. */
object HeardLog {
    /** days: 0 всё, 1 сегодня, 7 последние семь дней вместе с сегодняшним. */
    fun filter(l: List<Heard>, text: String = "", days: Int = 0, now: Long = System.currentTimeMillis()): List<Heard> {
        val q = text.trim().lowercase().replace(',', '.')
        val from = Calendar.getInstance().apply {
            timeInMillis = now
            for (k in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(k, 0)
            add(Calendar.DAY_OF_MONTH, 1 - days)
        }.timeInMillis
        return l.filter { (days == 0 || it.start >= from) && (q.isEmpty() || q in "${RadioService.mhz(it.freq)} ${it.name}".lowercase().replace(',', '.')) }
    }

    /** Для таблиц: точка с запятой и BOM, чтобы Excel понял кириллицу. Имена приходят с приёмников, формулами они стать не должны. */
    fun csv(l: List<Heard>, head: List<String>): String {
        fun cell(s: String) = "\"" + (if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s).replace("\"", "\"\"") + "\""
        val day = SimpleDateFormat("yyyy-MM-dd;HH:mm:ss", Locale.US)
        return "\uFEFF" + head.joinToString(";") { cell(it) } + "\r\n" + l.joinToString("") {
            "${day.format(Date(it.start))};${RadioService.mhz(it.freq)};${cell(it.name)};${Math.round((it.end - it.start) / 1000.0).coerceAtLeast(1)};${it.peak.toInt()}\r\n"
        }
    }

    class Hour(var ms: Long = 0, var count: Int = 0)
    class Channel(val freq: Long, val name: String, val ms: Long, val count: Int)

    /** Время в эфире по часам суток и по частотам. Передача на стыке часов делится между ними. */
    fun activity(l: List<Heard>): Pair<List<Hour>, List<Channel>> {
        val hours = List(24) { Hour() }
        val c = Calendar.getInstance()
        for (h in l) {
            var a = h.start
            val end = maxOf(h.end, a + 1000)
            c.timeInMillis = a
            hours[c.get(Calendar.HOUR_OF_DAY)].count++
            while (a < end) {
                c.timeInMillis = a
                val hour = hours[c.get(Calendar.HOUR_OF_DAY)]
                c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0); c.add(Calendar.HOUR_OF_DAY, 1)
                val b = minOf(end, c.timeInMillis.coerceAtLeast(a + 1))
                hour.ms += b - a
                a = b
            }
        }
        val by = l.groupBy { it.freq }.map { (f, x) -> Channel(f, x.firstOrNull { it.name.isNotEmpty() }?.name ?: "", x.sumOf { (it.end - it.start).coerceAtLeast(1000) }, x.size) }
        return hours to by.sortedByDescending { it.ms }
    }
}
