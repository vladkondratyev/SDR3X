package ru.r3x.websdr

/** Декодер IMA ADPCM в варианте OpenWebRX: в звуковой поток каждые 1001 байт вставлено "SYNC" + состояние. */
class ImaAdpcm {
    private class Ch { var index = 0; var predictor = 0; var step = 0 }

    private val a = Ch()
    private val b = Ch()
    private var phase = 0
    private var matched = 0
    private var counter = 0
    private var right = false
    private val head = IntArray(8)
    private var headLen = 0

    /** Декодирование без синхронизации, каждый кадр с нуля (данные водопада). */
    fun decodeFrame(data: ByteArray, from: Int): ShortArray {
        a.index = 0; a.predictor = 0; a.step = 0
        val out = ShortArray((data.size - from) * 2)
        var o = 0
        for (i in from until data.size) {
            val v = data[i].toInt()
            out[o++] = nibble(v and 15, a)
            out[o++] = nibble((v shr 4) and 15, a)
        }
        return out
    }

    /** KiwiSDR: тот же код, но без вставок SYNC и с начальным шагом 7. */
    fun plainStart() { a.index = 0; a.predictor = 0; a.step = STEP[0] }
    /** Непрерывный звук KiwiSDR; перед первым кадром нужен plainStart. */
    fun plain(data: ByteArray, from: Int): ShortArray {
        val out = ShortArray((data.size - from) * 2)
        var o = 0
        for (i in from until data.size) { val v = data[i].toInt(); out[o++] = nibble(v and 15, a); out[o++] = nibble((v shr 4) and 15, a) }
        return out
    }
    /** Один отдельный кадр. */
    fun decodePlain(data: ByteArray, from: Int): ShortArray { plainStart(); return plain(data, from) }

    /** Непрерывный звуковой поток. Для стерео результат чередуется: L R L R. */
    fun decodeStream(data: ByteArray, from: Int, stereo: Boolean): ShortArray {
        val out = ShortArray((data.size - from) * 2 + 4)
        var o = 0
        val need = if (stereo) 8 else 4
        for (i in from until data.size) {
            val v = data[i].toInt() and 255
            when (phase) {
                0 -> {
                    matched = if (v == SYNC[matched].code) matched + 1 else if (v == 'S'.code) 1 else 0
                    if (matched == 4) { matched = 0; headLen = 0; phase = 1 }
                }
                1 -> {
                    head[headLen++] = v
                    if (headLen == need) {
                        load(a, 0)
                        if (stereo) load(b, 4)
                        counter = 1000; right = false; phase = 2
                    }
                }
                else -> {
                    if (!stereo) {
                        out[o++] = nibble(v and 15, a)
                        out[o++] = nibble(v shr 4, a)
                    } else if (!right) {
                        out[o] = nibble(v and 15, a)
                        out[o + 2] = nibble(v shr 4, a)
                        right = true
                        continue
                    } else {
                        out[o + 1] = nibble(v and 15, b)
                        out[o + 3] = nibble(v shr 4, b)
                        o += 4
                        right = false
                    }
                    if (counter-- == 0) phase = 0
                }
            }
        }
        return out.copyOf(o)
    }

    private fun load(c: Ch, at: Int) {
        c.index = (head[at] or (head[at + 1] shl 8)).toShort().toInt().coerceIn(0, 88)
        c.predictor = (head[at + 2] or (head[at + 3] shl 8)).toShort().toInt()
    }

    private fun nibble(n: Int, c: Ch): Short {
        c.index = (c.index + INDEX[n and 7]).coerceIn(0, 88)
        var d = c.step shr 3
        if (n and 1 != 0) d += c.step shr 2
        if (n and 2 != 0) d += c.step shr 1
        if (n and 4 != 0) d += c.step
        c.predictor = (if (n and 8 != 0) c.predictor - d else c.predictor + d).coerceIn(-32768, 32767)
        c.step = STEP[c.index]
        return c.predictor.toShort()
    }

    private companion object {
        const val SYNC = "SYNC"
        val INDEX = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
        val STEP = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
        )
    }
}
