package ru.r3x.websdr

import kotlin.math.sqrt

/**
 * Запас звука против рывков сети, секунды. Сам: растёт после задержки данных, через минуту покоя понемногу уменьшается.
 * При закрытом SQ звука нет, но водопад идёт, поэтому считаются любые данные. То же в PWA: core.js.
 */
class Reserve(mode: Int = AUTO) {
    private val auto = mode == AUTO
    @Volatile var sec = when (mode) { LOW -> 0.25; HIGH -> 2.5; else -> MIN }
        private set
    private var last = -1L
    private var calm = 0L

    /** Новое подключение: пауза между соединениями не в счёт. */
    @Synchronized fun reset() { last = -1 }

    @Synchronized fun packet(now: Long) {
        val gap = if (last < 0) -1.0 else (now - last) / 1000.0
        last = now
        if (!auto || gap < 0) { calm = now; return }
        if (gap > sec * 0.8) { sec = maxOf(sec, gap * 1.3).coerceAtMost(3.0); calm = now }
        else if (now - calm > 60000) { sec = (sec * 0.8).coerceAtLeast(MIN); calm = now }
    }

    companion object {
        const val AUTO = 0
        const val LOW = 1
        const val HIGH = 2
        private const val MIN = 0.4
    }
}

/** Выравнивание громкости: тихих поднимаем не больше чем вчетверо и плавно, громких приглушаем сразу. Тишина громкость не меняет. */
class Leveler {
    private var gain = 1.0
    private var power = 0.0

    fun run(pcm: ShortArray, rate: Int): ShortArray {
        val out = ShortArray(pcm.size)
        val block = (rate / 375).coerceAtLeast(16) // 2,7 мс
        var at = 0
        while (at < pcm.size) {
            val end = minOf(at + block, pcm.size)
            var p = 0.0
            for (i in at until end) { val x = pcm[i] / 32768.0; p += x * x }
            p /= end - at
            if (p > 1e-5) {
                power = if (power == 0.0) p else power + (p - power) * 0.02
                val want = (0.12 / sqrt(power)).coerceIn(0.25, 4.0)
                gain += (want - gain) * if (want < gain) 0.05 else 0.002
            }
            for (i in at until end) out[i] = (pcm[i] * gain).toInt().coerceIn(-32100, 32100).toShort()
            at = end
        }
        return out
    }
}

/** Вид модуляции по частоте: на коротких волнах FM не остаётся после УКВ. То же в PWA: hfMode и modeFor. */
object Modes {
    /** Ниже на FM не работают; 27 МГц уже не трогаем. */
    const val HF_TOP = 25_000_000L

    fun hf(f: Long, start: String? = null) = if (start in listOf("am", "usb", "lsb", "cw")) start!! else if (Kiwi.broadcast(f)) "am" else if (f < 10_000_000) "lsb" else "usb"

    /** Вид при наборе частоты до включения приёмника: прежний годится, пока не перешли между короткими волнами и УКВ. */
    fun pick(f: Long, mod: String, was: Long, ownFm: Boolean) =
        if (f < HF_TOP) { if (mod == "nfm" && !ownFm || mod == "wfm") hf(f) else mod }
        else if (f > 30_000_000 && was in 1 until HF_TOP) "nfm" else mod
}
