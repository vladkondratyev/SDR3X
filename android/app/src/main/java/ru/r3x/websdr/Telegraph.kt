package ru.r3x.websdr

import android.os.Handler
import android.os.Looper

/** Телеграф из эфира: звук приходит в потоке сокета, знаки читает экран. Только в памяти. */
object Telegraph {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var reader = Morse()
    /** Коды знаков, а не буквы: алфавит можно сменить без потери текста. */
    var codes: List<String> = emptyList()
        private set
    var wpm = 0
        private set

    fun start(speed: Int) { codes = emptyList(); setSpeed(speed) }
    fun setSpeed(w: Int) { wpm = w; reader = Morse().apply { setSpeed(w) } }
    fun clear() { codes = emptyList(); Radio.changed() }

    fun hear(pcm: ShortArray) {
        if (Radio.digi != "cw") return
        val r = reader
        val l = r.push(pcm)
        val w = r.wpm
        if (l.isNotEmpty() || w != wpm) main.post { if (r === reader) { codes = (codes + l).takeLast(3000); wpm = w; Radio.changed() } }
    }
}
