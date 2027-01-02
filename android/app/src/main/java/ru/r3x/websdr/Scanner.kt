package ru.r3x.websdr

import android.content.Context
import android.os.SystemClock
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Логика выбора канала без Android: на входе уровни каналов, на выходе занятый канал. stayMs = 0: без лимита стоянки. */
class ScanLogic(private val hangMs: Long = 3000, private val stayMs: Long = 0) {
    @Volatile var held: Long? = null
        private set
    private var heldAt = 0L
    private var lastBusy = 0L
    private var last = 0L
    private var priorityStreak = 0
    private val streak = HashMap<Long, Int>()
    private val skipped = HashSet<Long>()

    /** levels: частота -> уровень, дБ, по возрастанию частоты. Возвращает частоту, на которой надо стоять, или null. */
    fun step(levels: Map<Long, Float>, threshold: Float, now: Long, priority: Long? = null): Long? {
        skipped.removeAll { f -> (levels[f] ?: -999f) < threshold - HYST }
        priorityStreak = if (priority != null && priority !in skipped && (levels[priority] ?: -999f) >= threshold) priorityStreak + 1 else 0
        if (priority != null && held != priority && priorityStreak >= FRAMES) return hold(priority, now)
        held?.let { h ->
            val v = levels[h]
            if (v != null && v >= threshold - HYST) lastBusy = now
            if (stayMs > 0 && now - heldAt >= stayMs) skipped += h // дальше только после паузы на этом канале
            else if (v != null && now - lastBusy < hangMs) return h
            held = null
        }
        for ((f, v) in levels) streak[f] = if (v >= threshold && f !in skipped) (streak[f] ?: 0) + 1 else 0
        val busy = levels.keys.filter { (streak[it] ?: 0) >= FRAMES }
        // по кругу от прошлого канала, чтобы один занятый канал не заслонял остальные
        return hold(busy.firstOrNull { it > last } ?: busy.firstOrNull() ?: return null, now)
    }

    private fun hold(f: Long, now: Long): Long { held = f; last = f; heldAt = now; lastBusy = now; return f }

    /** Уйти с текущего канала и не возвращаться, пока на нём не закончится передача. */
    fun skip() { held?.let { skipped += it }; held = null }

    private companion object {
        const val FRAMES = 2
        const val HYST = 2f
    }
}

/** Сканер закладок: следит за всеми каналами сразу по спектру и включает тот, где сигнал выше порога SQ. */
object Scanner {
    @Volatile var on = false
        private set
    val held get() = logic.held
    /** Сканер ждёт сигнал. Звук заглушён, иначе был бы слышен канал, с которого он ушёл. */
    val waiting get() = on && held == null
    /** Включить, как только приёмник заработает и измерит шум. */
    var pending = false
    @Volatile private var logic = ScanLogic()
    private var offset = Float.NaN // разница между S-метром и спектром, дБ
    private var floor = Float.NaN // шум в шкале спектра
    private var tunedAt = 0L

    /** Уровень шума в шкале S-метра, NaN пока не измерен. */
    val noise get() = floor + offset
    /** Порог SQ, при котором шумоподавитель держит шум закрытым. */
    val autoSquelch get() = (noise + 10).roundToInt().coerceIn(Radio.base + 1, Radio.base + 100)
    /** Шум будет открывать шумоподавитель. false, пока шум не измерен. */
    val belowNoise get() = Radio.squelch < noise + 5

    /** 0 = по закладкам, иначе шаг сетки, Гц. */
    var gridStep = 0
    private var cells: List<Bookmark> = emptyList()
    private var cellsKey = ""
    private fun grid(): List<Bookmark> {
        val key = "${Radio.center} ${Radio.rate} $gridStep"
        if (key != cellsKey) { cellsKey = key; cells = Grid.cells(Radio.center, Radio.rate, gridStep).map { Bookmark("", it, "", true) } }
        return cells
    }

    fun channels(): List<Bookmark> = if (gridStep > 0) grid().filter { Radio.snoozed(it.freq) == null } else Radio.bookmarks.filter { it.scan && Radio.inGroup(it) && Radio.inBand(it.freq) && Radio.snoozed(it.freq) == null }

    fun start(c: Context) {
        val p = Prefs(c)
        logic = ScanLogic(p.hang * 1000L, p.stay * 1000L)
        on = true
        if (Radio.digi.isNotEmpty()) { Radio.digi = ""; Radio.client?.sendTuning() }
        Radio.changed()
    }
    fun stop() { if (on) { on = false; Radio.changed() } }
    fun skip() { logic.skip(); Radio.changed() }
    /** Убрать частоту, на которой стоит сканер, и искать дальше: по шагу исключить совсем, закладку пропустить на 30 минут. Возвращает её или null. */
    fun drop(c: Context): Long? {
        val f = logic.held
        if (!on || f == null) return null
        logic.skip()
        if (gridStep == 0) Radio.setSnooze(f, 30) else Radio.setDropped(c, (Radio.dropped + f).sorted())
        return f
    }
    /** За сколькими каналами следит сканер. */
    fun watched() = channels().let { l -> if (gridStep > 0 && Radio.dropped.isNotEmpty()) l.count { !Grid.isDropped(Radio.dropped, it.freq) } else l.size }
    fun tuned() { tunedAt = SystemClock.elapsedRealtime() }
    fun disconnected() { offset = Float.NaN; floor = Float.NaN }

    /** Включает или выключает. Возвращает текст для пользователя или null. */
    fun toggle(c: Context): String? {
        if (on) { stop(); return null }
        if (Radio.status != Status.PLAYING) return tr("Сначала включите приёмник")
        if (channels().isEmpty()) return if (gridStep > 0) tr("Шаг слишком мелкий для такой широкой полосы, выберите крупнее") else tr("Отметьте каналы для сканера в списке")
        if (noise.isNaN()) return tr("Подождите пару секунд, измеряю шум")
        var msg: String? = null
        if (belowNoise) { // иначе все каналы выглядели бы занятыми
            Radio.applySquelch(c, autoSquelch)
            msg = tr("Порог SQ был ниже шума, поставлен {} дБ", Radio.squelch)
        }
        start(c)
        return msg
    }

    /** Мощность в полосе канала по спектру, дБ. */
    fun level(fft: FloatArray, freq: Long, center: Long, rate: Long, half: Double = HALF): Float {
        val hz = rate.toDouble() / fft.size
        val mid = fft.size / 2 + (freq - center) / hz
        val a = (mid - half / hz).toInt().coerceIn(0, fft.size - 1)
        val b = (mid + half / hz).toInt().coerceIn(a, fft.size - 1)
        var sum = 0.0
        for (i in a..b) sum += 10.0.pow(fft[i] / 10.0)
        return (10 * log10(sum)).toFloat()
    }

    /** Шум в полосе канала: медиана по диапазону, поэтому отдельные сигналы на него не влияют. */
    fun noiseLevel(fft: FloatArray, center: Long, rate: Long): Float =
        FloatArray(81) { level(fft, center + (rate * (it / 100.0 - 0.4)).toLong(), center, rate) }.apply { sort() }[40]

    fun frame(c: Context, fft: FloatArray) {
        if (fft.isEmpty() || Radio.rate == 0L) return
        val now = SystemClock.elapsedRealtime()
        // порог SQ задан в шкале S-метра, поэтому спектр постоянно калибруется по нему
        if (!Radio.smeter.isNaN() && now - tunedAt > 1500) {
            val d = Radio.smeter - level(fft, Radio.freq, Radio.center, Radio.rate)
            offset = if (offset.isNaN()) d else offset + (d - offset) * 0.05f
        }
        val n = noiseLevel(fft, Radio.center, Radio.rate)
        floor = if (floor.isNaN()) n else floor + (n - floor) * 0.1f
        if (offset.isNaN()) return
        val levels = Radio.bookmarks.filter { Radio.inBand(it.freq) }.associate { it.freq to level(fft, it.freq, Radio.center, Radio.rate) + offset }
        Monitor.frame(c, levels, (if (belowNoise) autoSquelch else Radio.squelch).toFloat())
        if (!on || Radio.squelch == Radio.SQL_OFF) return
        val before = logic.held
        val list = channels()
        val seen = if (gridStep > 0) {
            val clean = Grid.dropCenter(fft, Radio.rate)
            val half = minOf(HALF, gridStep / 2.0)
            Grid.peaks(list.associate { it.freq to level(clean, it.freq, Radio.center, Radio.rate, half) + offset }, gridStep, before)
                .filterKeys { !Grid.isDropped(Radio.dropped, it) } // после отбора пиков, иначе сканер встал бы рядом с исключённым сигналом
        } else list.associate { it.freq to levels.getValue(it.freq) }
        val f = logic.step(seen, Radio.squelch.toFloat(), now,
            Radio.priority.takeIf { p -> gridStep == 0 && list.any { it.freq == p } })
        if (f != null && f != before) Radio.tune(c, f, list.first { it.freq == f }.mod.ifEmpty { Radio.mod }, byScanner = true)
        else if (f != before) Radio.changed()
    }

    private const val HALF = 4000.0
}
