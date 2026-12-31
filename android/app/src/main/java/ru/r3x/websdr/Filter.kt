package ru.r3x.websdr

import kotlin.math.abs
import kotlin.math.roundToInt

/** Ширина фильтра и подавление шума. Правила без Android; то же в PWA: core.js. */
object Filter {
    private val SSB = listOf(1000, 1400, 1800, 2200, 2600, 3000, 3500)
    /** Ступени ширины, Гц. У WFM ширина постоянная. */
    private val WIDTHS = mapOf("nfm" to listOf(5000, 6000, 8000, 10000, 12500, 15000), "am" to listOf(4000, 5000, 6000, 8000, 10000, 12000), "usb" to SSB, "lsb" to SSB, "cw" to listOf(100, 200, 300, 500, 800))
    private fun both(mod: String) = mod == "nfm" || mod == "am"

    /** Уже этого полосу не делаем: FM в 2 кГц неразборчива. */
    private fun least(mod: String) = if (mod == "cw") 100 else if (both(mod)) WIDTHS.getValue(mod).first() else 500

    /** Границы в пределах возможного или null, в том числе для слишком узкой FM и AM: её оставляло случайное касание в 2.2 и 2.3. limit: сколько Гц приёмник отдаёт в одну сторону. */
    fun fit(cut: Pair<Int, Int>?, mod: String, limit: Int): Pair<Int, Int>? {
        if (cut == null || mod !in WIDTHS) return null
        val r = if (both(mod)) -limit..limit else if (mod == "lsb") -6000..0 else 0..6000
        return (cut.first.coerceIn(r) to cut.second.coerceIn(r)).takeIf { it.second - it.first >= if (both(mod)) least(mod) else 50 }
    }

    /** Соседняя ступень: шире или уже, на краю null. SSB держит край у несущей, CW середину. */
    fun step(cut: Pair<Int, Int>, mod: String, wider: Boolean, limit: Int): Pair<Int, Int>? {
        val (lo, hi) = cut
        val all = (WIDTHS[mod] ?: return null).filter { !both(mod) || it <= limit * 2 }
        val n = (if (wider) all.firstOrNull { it > hi - lo + 20 } else all.lastOrNull { it < hi - lo - 20 }) ?: return null
        val mid = (lo + hi) / 2
        return if (both(mod)) -n / 2 to n / 2 else if (mod == "usb") lo to lo + n else if (mod == "lsb") hi - n to hi else mid - n / 2 to mid + n / 2
    }

    /** Край фильтра тянут на водопаде: side 0 нижний, 1 верхний; at: Гц от выбранной частоты. FM и AM остаются симметричными. */
    fun drag(cut: Pair<Int, Int>, mod: String, side: Int, at: Double, limit: Int): Pair<Int, Int> {
        val q = if (mod == "cw") 10 else 50
        val least = least(mod)
        val v = (at / q).roundToInt() * q
        if (both(mod)) return if (if (side == 1) v > 0 else v < 0) abs(v).coerceIn(least / 2, limit).let { -it to it } else cut
        return fit(if (side == 1) cut.first to maxOf(v, cut.first + least) else minOf(v, cut.second - least) to cut.second, mod, limit) ?: cut
    }

    /** 0 выключено, 1 слабое, 2 сильное. Считает сам приёмник. */
    fun nrOwrx(n: Int) = """{"type":"connectionproperties","params":{"nr_enabled":${n > 0},"nr_threshold":${intArrayOf(0, 5, 10)[n]}}}"""
    fun nrKiwi(n: Int): List<String> = if (n == 0) listOf("nr algo=0")
    else listOf("nr algo=3", "nr type=0 param=0 pval=1", "nr type=0 param=1 pval=0.95", "nr type=0 param=2 pval=${if (n > 1) 1000 else 10}", "nr type=0 param=3 pval=0", "nr type=0 en=1", "nr type=1 en=0")
}
