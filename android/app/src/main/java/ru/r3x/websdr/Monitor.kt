package ru.r3x.websdr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.io.File
import kotlin.math.roundToInt

/** Передача на канале: время по часам телефона, мс. */
data class Heard(val start: Long, val end: Long, val freq: Long, val peak: Float, val name: String = "")

/** Находит начало и конец передач сразу на всех каналах. */
class ActivityTracker(private val gapMs: Long = 3000) {
    private class Open(val start: Long) { var last = start; var peak = -999f; var frames = 0 }
    private val open = HashMap<Long, Open>()

    fun step(levels: Map<Long, Float>, threshold: Float, now: Long, onStart: (Long, Float) -> Unit, onEnd: (Heard) -> Unit) {
        // почти все каналы разом: это широкополосная помеха, а не передачи
        val wide = levels.size >= 4 && levels.values.count { it >= threshold } > levels.size * 0.6
        if (!wide) for ((f, v) in levels) {
            val o = open[f]
            if (v < threshold - (if (o != null) 2f else 0f)) { if (o != null && o.frames < FRAMES) open.remove(f); continue }
            val e = o ?: Open(now).also { open[f] = it }
            e.last = now
            e.peak = maxOf(e.peak, v)
            if (++e.frames == FRAMES) onStart(f, v)
        }
        for (f in open.filter { now - it.value.last >= gapMs }.keys) end(f, onEnd)
    }

    fun flush(onEnd: (Heard) -> Unit) = open.keys.toList().forEach { end(it, onEnd) }

    private fun end(f: Long, onEnd: (Heard) -> Unit) {
        val o = open.remove(f) ?: return
        if (o.frames >= FRAMES) onEnd(Heard(o.start, o.last, f, o.peak))
    }

    private companion object { const val FRAMES = 2 }
}

/** Журнал передач и уведомления о сигнале на отмеченных каналах. */
object Monitor {
    private const val CH = "signal"
    private const val COOLDOWN = 5 * 60000L
    private const val KEEP = 2000
    private val tracker = ActivityTracker()
    private val alerted = HashMap<Long, Long>()
    var screenVisible = false

    fun frame(c: Context, levels: Map<Long, Float>, threshold: Float) =
        tracker.step(levels, threshold, System.currentTimeMillis(), { f, v -> alert(c, f, v) }, { save(c, it) })

    fun flush(c: Context) = tracker.flush { save(c, it) }

    private fun file(c: Context) = File(c.filesDir, "heard.tsv")

    private fun save(c: Context, h: Heard) {
        val name = (Radio.bookmarks.firstOrNull { it.freq == h.freq }?.name ?: "").replace(Regex("\\s+"), " ")
        runCatching { file(c).appendText("${h.start}\t${h.end}\t${h.freq}\t${h.peak.roundToInt()}\t$name\n") }
    }

    /** Последние передачи, новые сверху. */
    fun read(c: Context): List<Heard> {
        val f = file(c)
        val all = runCatching { f.readLines() }.getOrDefault(emptyList())
        if (all.size > KEEP * 2) runCatching { f.writeText(all.takeLast(KEEP).joinToString("\n", postfix = "\n")) }
        return all.takeLast(KEEP).mapNotNull(::parse).asReversed()
    }

    fun parse(line: String): Heard? = line.split('\t').let { p ->
        if (p.size < 5) null else runCatching { Heard(p[0].toLong(), p[1].toLong(), p[2].toLong(), p[3].toFloat(), p[4]) }.getOrNull()
    }

    fun clear(c: Context) { file(c).delete() }

    private fun alert(c: Context, f: Long, level: Float) {
        val b = Radio.bookmarks.firstOrNull { it.freq == f } ?: return
        val now = System.currentTimeMillis()
        if (!b.alert || Radio.snoozed(f) != null || now - (alerted[f] ?: 0L) < COOLDOWN) return
        if (screenVisible && Radio.freq == f) return // и так на этом канале
        alerted[f] = now
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, tr("Сигнал на канале"), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, (f / 100).toInt(), Intent(c, MainActivity::class.java)
            .putExtra(MainActivity.TUNE, f).putExtra(MainActivity.MOD, b.mod)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify((f / 100).toInt(), Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_radio)
            .setContentTitle(tr("Сигнал: {}", b.name)).setContentText(tr("{} МГц, {} дБ. Нажмите, чтобы слушать", RadioService.mhz(f), level.roundToInt()))
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(30 * 60000L).build())
    }
}
