package ru.r3x.websdr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/** Вывод звука в отдельном потоке: небольшой запас против рывков сети и защита от накопления задержки. */
class AudioSink {
    private class Chunk(val pcm: ShortArray, val rate: Int, val stereo: Boolean) {
        val ms get() = pcm.size * 1000 / rate / (if (stereo) 2 else 1)
    }

    private val queue = LinkedBlockingDeque<Chunk>()
    @Volatile private var running = true
    @Volatile var muted = false
    private val thread = Thread(::loop, "audio").apply { start() }

    fun push(pcm: ShortArray, rate: Int, stereo: Boolean) {
        if (pcm.isEmpty() || !running) return
        queue.add(Chunk(pcm, rate, stereo))
        val keep = (reserve.sec * 1000).toInt()
        if (queuedMs() > keep + EXTRA_MS) while (queuedMs() > keep) queue.pollFirst()
    }

    fun clear() = queue.clear()

    fun release() {
        running = false
        thread.interrupt()
    }

    private fun queuedMs() = queue.sumOf { it.ms }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var track: AudioTrack? = null
        var rate = 0
        var stereo = false
        var dry = true
        val leveler = Leveler()
        try {
            while (running) {
                if (dry) {
                    // шумоподавитель закрыт или сеть отстала: ждём данные и снова набираем запас
                    val first = queue.takeFirst()
                    queue.addFirst(first)
                    var waited = 0
                    while ((reserve.sec * 1000).toInt().let { queuedMs() < it && waited < it }) { Thread.sleep(20); waited += 20 }
                    dry = false
                }
                val c = queue.pollFirst(TRACK_MS.toLong(), TimeUnit.MILLISECONDS)
                if (c == null) { dry = true; continue }
                if (track == null || c.rate != rate || c.stereo != stereo) {
                    track?.release()
                    rate = c.rate; stereo = c.stereo
                    track = build(rate, stereo).apply { play() }
                }
                val v = Radio.volume
                var pcm = if (Radio.even) leveler.run(c.pcm, c.rate * (if (c.stereo) 2 else 1)) else c.pcm
                if (v > 1f) pcm = ShortArray(pcm.size) { i -> (pcm[i] * v).toInt().coerceIn(-32768, 32767).toShort() } // дорожка громче 100 % не умеет
                track.setVolume(if (muted || Radio.muted || Scanner.waiting) 0f else minOf(v, 1f))
                track.write(pcm, 0, pcm.size)
            }
        } catch (_: InterruptedException) {
        } finally {
            track?.release()
        }
    }

    private fun build(rate: Int, stereo: Boolean): AudioTrack {
        val mask = if (stereo) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val want = rate * 2 * (if (stereo) 2 else 1) * TRACK_MS / 1000
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(want, AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)))
            .build()
    }

    companion object {
        const val RATE = 12000
        const val HD_RATE = 48000
        private const val TRACK_MS = 500
        private const val EXTRA_MS = 1600
        /** Общий на все подключения: иначе после обрыва всё измерялось бы заново. */
        @Volatile var reserve = Reserve()
    }
}
