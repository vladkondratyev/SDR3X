package ru.r3x.websdr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Расшифровка телеграфа по звуку 12 кГц, прямо в программе: приёмник для этого ничего уметь не должен. То же в PWA: morse.js. */
class Morse {
    private val buf = FloatArray(WIN)
    private var fill = 0
    private var bin = -1
    private val hist = ArrayList<FloatArray>()
    private var low = 0f
    private var high = 0f
    private var heard = false
    private var tick = 0
    private var last = -1 // длина прежней посылки или паузы
    private var on = false
    private var len = 0
    private val marks = ArrayList<Int>()
    private val gaps = ArrayList<Int>()
    private var dit = 0.0
    private var edge = 0.0
    private var known = false
    private var fixed = 0
    private var code = ""
    private var spaced = true
    private val wait = ArrayList<Int>()

    /** Скорость, WPM; 0 пока не ясна. */
    val wpm get() = if (dit > 0) (240 / dit).roundToInt() else 0

    /** Скорость вручную, WPM; 0: определять самим. */
    fun setSpeed(w: Int) {
        fixed = w; marks.clear(); gaps.clear()
        dit = if (w > 0) 240.0 / w else 0.0; edge = dit * 2; known = w > 0
    }

    /** Звук -> новые знаки (коды и пробелы). */
    fun push(pcm: ShortArray): List<String> {
        val out = ArrayList<String>()
        for (v in pcm) {
            buf[fill++] = v.toFloat()
            if (fill == WIN) { hop(out); System.arraycopy(buf, HOP, buf, 0, WIN - HOP); fill = WIN - HOP }
        }
        return out
    }

    private fun hop(out: MutableList<String>) {
        val a = FloatArray(BINS)
        for (b in 0 until BINS) {
            val c = COS[b]; val s = SIN[b]
            var x = 0f; var y = 0f
            for (i in 0 until WIN) { x += buf[i] * c[i]; y += buf[i] * s[i] }
            val p = x * x + y * y
            a[b] = sqrt(p)
        }
        hist.add(a); if (hist.size > KEEP) hist.removeAt(0)
        if (hist.size <= AHEAD) return
        val mid = hist.size - 1 - AHEAD
        if (tick++ % 10 == 0) {
            pick(mid)
            val all = FloatArray(hist.size) { hist[it][bin] }
            val near = all.copyOfRange(max(0, mid - NEAR), mid + NEAR).apply { sort() }
            all.sort()
            low = all[(all.size * 0.25).toInt()]
            val h = all[(all.size * 0.92).toInt()]
            heard = h > low * 4 && h > 3
            high = maxOf(near[(near.size * 0.9).toInt()], low * 5, sqrt(low * h)) // уровень рядом: сигнал замирает
        }
        // среднее примерно за полточки: шум глаже, а точки ещё целы
        val half = if (dit >= 17) 4 else if (dit >= 13) 3 else if (dit >= 9) 2 else if (dit >= 7) 1 else 0
        var v = 0f
        for (i in mid - half..mid + half) v += hist[max(0, i)][bin] / (2 * half + 1)
        val k = (v - low) / (high - low).let { if (it == 0f) 1f else it }
        key(heard && (if (on) k > 0.4f else k > 0.55f), out)
    }

    /** Самый сильный тон рядом с разбираемым местом, с запасом вперёд: новую станцию ловим с первого знака. */
    private fun pick(at: Int) {
        val from = max(0, at - 60); val n = min(hist.size, at + 140) - from
        fun power(b: Int) = FloatArray(n) { hist[from + it][b] }.apply { sort() }[(n * 0.85).toInt()]
        var top = 0; var best = -1f
        for (b in 0 until BINS) power(b).let { if (it > best) { best = it; top = b } }
        if (bin < 0 || best > power(bin) * 1.4f) bin = top
    }

    /** Очередной отсчёт: есть тон или нет. */
    private fun key(now: Boolean, out: MutableList<String>) {
        if (now != on) {
            if (len < max(3.0, dit * 0.4) && last >= 0) { len += last; last = -1 } // щелчок или провал: склеиваем с прежним
            else { last = len; done(on, len, out); len = 0 }
            on = now
        }
        len++
        if (!now) pause(len, out)
    }

    private fun done(mark: Boolean, n: Int, out: MutableList<String>) {
        if (mark) { marks.add(n); if (marks.size > 12) marks.removeAt(0) }
        else if (n < 200) { gaps.add(n); if (gaps.size > 12) gaps.removeAt(0) }
        speed()
        if (mark) wait.add(n) else if (!known) wait.add(-n)
        if (known && mark) flush(out)
    }

    /** Длина точки: та, при которой посылки и паузы лучше всего ложатся в ряд 1, 3, 7. Отдельные щелчки и замирания не мешают. */
    private fun speed() {
        if (fixed > 0 || marks.size < 4) return
        fun off(x: Int, d: Double, vararg set: Int) = min(0.5, set.minOf { abs(ln(x / d / it)) })
        var best = 0.5; var found = 0.0
        for (x in (marks + gaps).distinct()) for (d in doubleArrayOf(x.toDouble(), x / 3.0)) {
            if (d < 4 || d > 60) continue
            val e = (marks.sumOf { off(it, d, 1, 3) } + gaps.sumOf { off(it, d, 1, 3, 7) }) / (marks.size + gaps.size)
            if (e < best - 1e-9) { best = e; found = d }
        }
        if (best > if (known) 0.4 else 0.3) return
        val fit = (marks + gaps).flatMap { x -> listOf(1, 3).filter { abs(ln(x / found / it)) < 0.35 }.map { x.toDouble() / it } }
        dit = if (fit.isEmpty()) found else fit.average(); edge = dit * 1.8; known = true
    }

    private fun flush(out: MutableList<String>) {
        val l = wait.toList(); wait.clear()
        for (x in l) if (x > 0) { code += if (x > edge) '-' else '.'; if (code.length > 8) code = BAD } else pause(-x, out)
    }

    private fun pause(n: Int, out: MutableList<String>) {
        if (!known) {
            if (n != 240 || marks.size <= 2) return
            val m = marks.min().toDouble() // передача кончилась раньше, чем стала ясна скорость
            if (dit == 0.0) dit = m
            edge = m * 2; known = true; flush(out)
        }
        if (code.isNotEmpty() && n >= dit * 2.1) { if (code != BAD) out.add(code); code = ""; spaced = false }
        if (code.isEmpty() && !spaced && n >= dit * 5) { out.add(" "); spaced = true }
        if (n == 1200) { known = fixed > 0; marks.clear(); gaps.clear() } // 6 с тишины: дальше может быть другая скорость
    }

    companion object {
        private const val HOP = 60; private const val WIN = 240; private const val LOW = 350; private const val STEP = 50; private const val BINS = 19
        /** Отсчёт 5 мс; запас вперёд 0,8 с, чтобы не терять начало передачи. */
        private const val KEEP = 600; private const val AHEAD = 160; private const val NEAR = 60
        private const val BAD = "........"
        private fun table(f: (Double) -> Double) = Array(BINS) { b -> FloatArray(WIN) { i -> ((0.5 - 0.5 * cos(2 * PI * (i + 0.5) / WIN)) * f(2 * PI * (LOW + b * STEP) * i / 12000) / WIN).toFloat() } }
        private val COS = table(::cos)
        private val SIN = table(::sin)
        private val LAT = mapOf(".-" to "A", "-..." to "B", "-.-." to "C", "-.." to "D", "." to "E", "..-." to "F", "--." to "G", "...." to "H", ".." to "I", ".---" to "J", "-.-" to "K", ".-.." to "L", "--" to "M", "-." to "N", "---" to "O", ".--." to "P", "--.-" to "Q", ".-." to "R", "..." to "S", "-" to "T", "..-" to "U", "...-" to "V", ".--" to "W", "-..-" to "X", "-.--" to "Y", "--.." to "Z")
        private val RUS = mapOf(".-" to "А", "-..." to "Б", ".--" to "В", "--." to "Г", "-.." to "Д", "." to "Е", "...-" to "Ж", "--.." to "З", ".." to "И", ".---" to "Й", "-.-" to "К", ".-.." to "Л", "--" to "М", "-." to "Н", "---" to "О", ".--." to "П", ".-." to "Р", "..." to "С", "-" to "Т", "..-" to "У", "..-." to "Ф", "...." to "Х", "-.-." to "Ц", "---." to "Ч", "----" to "Ш", "--.-" to "Щ", "--.--" to "Ъ", "-.--" to "Ы", "-..-" to "Ь", "..-.." to "Э", "..--" to "Ю", ".-.-" to "Я")
        private val SIGNS = mapOf("-----" to "0", ".----" to "1", "..---" to "2", "...--" to "3", "....-" to "4", "....." to "5", "-...." to "6", "--..." to "7", "---.." to "8", "----." to "9", "..--.." to "?", "-..-." to "/", "-...-" to " = ", ".-.-.-" to ".", "--..--" to ",", "-....-" to "-", ".-.-." to " + ", "...-.-" to " <SK> ", ".--.-." to "@", "-.--." to "(", "-.--.-" to ")", "---..." to ":")
        /** Код знака или пробел -> буква. Одни и те же знаки читаются латиницей или кириллицей. */
        fun letter(code: String, rus: Boolean) = if (code == " ") " " else (if (rus) RUS else LAT)[code] ?: SIGNS[code] ?: "□"
    }
}
