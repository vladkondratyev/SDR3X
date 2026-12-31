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
        if (queuedMs() > MAX_MS) while (queuedMs() > PREBUFFER_MS) queue.pollFirst()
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
        try {
            while (running) {
                if (dry) {
                    // шумоподавитель закрыт или сеть отстала: ждём данные и снова набираем запас
                    val first = queue.takeFirst()
                    queue.addFirst(first)
                    var waited = 0
                    while (queuedMs() < PREBUFFER_MS && waited < PREBUFFER_MS) { Thread.sleep(20); waited += 20 }
                    dry = false
                }
                val c = queue.pollFirst(TRACK_MS.toLong(), TimeUnit.MILLISECONDS)
                if (c == null) { dry = true; continue }
                if (track == null || c.rate != rate || c.stereo != stereo) {
                    track?.release()
                    rate = c.rate; stereo = c.stereo
                    track = build(rate, stereo).apply { play() }
                }
                track.setVolume(if (muted || Scanner.waiting) 0f else 1f)
                track.write(c.pcm, 0, c.pcm.size)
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
        private const val PREBUFFER_MS = 400
        private const val TRACK_MS = 500
        private const val MAX_MS = 2000
    }
}
