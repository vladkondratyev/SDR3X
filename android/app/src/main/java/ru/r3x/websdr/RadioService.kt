package ru.r3x.websdr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/** Воспроизведение в фоне: соединение, звук, уведомление, кнопки гарнитуры, переподключение. */
class RadioService : Service(), RxClient.Callback {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var session: MediaSession
    private lateinit var focus: AudioFocusRequest
    private lateinit var wake: PowerManager.WakeLock
    private var audio: AudioSink? = null
    private var attempt = 0
    private var shown = ""
    private val am by lazy { getSystemService(AudioManager::class.java) }
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private val reconnect = Runnable { connect() }
    private val sleep = Runnable { stopRadio() }
    private val onState: () -> Unit = { publish() }

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = stopRadio() // выдернули наушники
    }

    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post { if (Radio.status == Status.WAITING && busyUntil < SystemClock.elapsedRealtime()) { attempt = 0; connect() } }
        }
    }
    private var busyUntil = 0L

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        Radio.load(this)
        AudioSink.reserve = Reserve(Prefs(this).reserve)
        nm.createNotificationChannel(NotificationChannel(CH, tr("Воспроизведение"), NotificationManager.IMPORTANCE_LOW))
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "websdr:play").apply { setReferenceCounted(false) }
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener({
                when (it) {
                    AudioManager.AUDIOFOCUS_LOSS -> stopRadio()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> audio?.muted = true
                    AudioManager.AUDIOFOCUS_GAIN -> audio?.muted = false
                }
            }, main).build()
        session = MediaSession(this, "websdr").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = startRadio()
                override fun onPause() = stopRadio()
                override fun onStop() = stopRadio()
                override fun onSkipToNext() = Radio.skip(this@RadioService, true)
                override fun onSkipToPrevious() = Radio.skip(this@RadioService, false)
                override fun onCustomAction(a: String, e: android.os.Bundle?) { if (a == SCAN) toggleScan() }
            }, main)
            setSessionActivity(open())
        }
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        cm.registerDefaultNetworkCallback(net)
        Radio.listeners += onState
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            PLAY -> startRadio()
            STOP -> stopRadio()
            SOURCE -> if (Radio.active) { attempt = 0; connect() }
            NEXT -> Radio.skip(this, true)
            PREV -> Radio.skip(this, false)
            SCAN -> toggleScan()
            SLEEP -> {
                main.removeCallbacks(sleep)
                val min = i.getIntExtra("min", 0)
                Radio.sleepAt = if (min > 0) System.currentTimeMillis() + min * 60000L else 0
                if (min > 0) main.postDelayed(sleep, min * 60000L)
                Radio.changed()
            }
        }
        return START_NOT_STICKY
    }

    private fun toggleScan() {
        if (Radio.status != Status.PLAYING || Scanner.noise.isNaN()) { // нажали до включения приёмника: включим всё сами
            Scanner.pending = !Scanner.pending
            startRadio()
            Radio.changed()
            return
        }
        Scanner.toggle(this)?.let { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_SHORT).show() } }

    private fun startRadio() {
        // служба, запущенная через startForegroundService, обязана сразу показать уведомление
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(ID, notification())
        }.onFailure { return }
        if (Radio.active) return
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            finish(Status.ERROR, tr("Звук занят другим приложением (например, звонком)"))
            return
        }
        Radio.muted = false
        wake.acquire(12 * 3600 * 1000L)
        session.isActive = true
        attempt = 0
        connect()
    }

    private fun connect() {
        main.removeCallbacks(reconnect)
        val url = Net.parse(Radio.source.url)
        if (url == null) { finish(Status.ERROR, if (Radio.source == Source.NONE) tr("Выберите приёмник") else tr("Неверный адрес приёмника")); return }
        Radio.client?.close()
        audio?.release()
        AudioSink.reserve.reset()
        val sink = AudioSink().also { audio = it }
        Radio.status = Status.CONNECTING
        Radio.message = tr("Подключение…")
        Radio.client = if (Radio.source.kiwi) KiwiClient(applicationContext, url, Radio.source, sink, this) else OwrxClient(applicationContext, url, Radio.source, sink, this)
        Radio.changed()
    }

    override fun onReady() {
        Radio.message = tr("Приёмник запускается…")
        Radio.changed()
        // при закрытом шумоподавителе звука может не быть, это тоже нормальная работа
        val c = Radio.client
        main.postDelayed({ if (Radio.client === c && Radio.status == Status.CONNECTING) onAudio() }, 10000)
    }

    override fun onAudio() {
        attempt = 0
        Radio.status = Status.PLAYING
        Radio.message = ""
        Radio.changed()
    }

    override fun onFft(fft: FloatArray) {
        Scanner.frame(this, fft)
        RadioWidget.frame(this, fft)
        if (Scanner.pending && Radio.status == Status.PLAYING && !Scanner.noise.isNaN()) { Scanner.pending = false; toggleScan() }
    }

    override fun onBookmarks(json: String) {
        Memory.edit(this) { put("bookmarks", org.json.JSONArray(json)) }
        Radio.loadBookmarks(this)
    }

    override fun onLost(reason: String, retry: Boolean, minDelay: Long) {
        Radio.client = null
        Radio.smeter = Float.NaN
        Scanner.disconnected()
        Monitor.flush(this)
        Radio.cpu = Float.NaN; Radio.temp = Float.NaN
        if (!retry) { finish(Status.ERROR, reason); return }
        val delay = maxOf(minDelay, minOf(30000L, 1000L shl minOf(attempt, 5)))
        attempt++
        busyUntil = SystemClock.elapsedRealtime() + minDelay
        Radio.status = Status.WAITING
        Radio.message = tr("{}. Повтор через {} с", reason, delay / 1000)
        main.postDelayed(reconnect, delay)
        Radio.changed()
    }

    private fun stopRadio() = finish(Status.STOPPED, "")

    private fun finish(s: Status, msg: String) {
        main.removeCallbacks(reconnect)
        main.removeCallbacks(sleep)
        Radio.client?.close(); Radio.client = null
        audio?.release(); audio = null
        am.abandonAudioFocusRequest(focus)
        if (wake.isHeld) wake.release()
        Radio.sleepAt = 0
        Scanner.stop()
        Scanner.pending = false
        RadioWidget.clear()
        Scanner.disconnected()
        Monitor.flush(this)
        Radio.cpu = Float.NaN; Radio.temp = Float.NaN
        Radio.smeter = Float.NaN
        Radio.status = s
        Radio.message = msg
        Radio.changed()
        // уведомление остаётся, но его можно смахнуть; кнопка «Слушать» в нём работает
        stopForeground(STOP_FOREGROUND_DETACH)
    }

    /** Система переключилась между тёмной и светлой темой. */
    override fun onConfigurationChanged(n: android.content.res.Configuration) { super.onConfigurationChanged(n); RadioWidget.refresh(this) }

    override fun onTaskRemoved(i: Intent?) {
        if (!Radio.active) { nm.cancel(ID); stopSelf() }
    }

    override fun onDestroy() {
        if (Radio.active) finish(Status.STOPPED, "")
        Radio.listeners -= onState
        main.removeCallbacksAndMessages(null)
        unregisterReceiver(noisy)
        cm.unregisterNetworkCallback(net)
        session.release()
        super.onDestroy()
    }

    private fun text() = Radio.message.ifEmpty { if (Scanner.pending) tr("Включаю сканер…") else if (Radio.active) Radio.source.name else tr("Остановлено") }

    /** Обновляет уведомление и медиасессию, только когда видимый текст изменился (S-метр меняется часто). */
    private fun publish() {
        val key = "${Scanner.on}|${Scanner.pending}|${Radio.status}|${title()}|${text()}"
        if (key == shown) return
        shown = key
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title())
            .putString(MediaMetadata.METADATA_KEY_ARTIST, text())
            .putLong(MediaMetadata.METADATA_KEY_DURATION, -1).build())
        val st = when (Radio.status) {
            Status.PLAYING -> PlaybackState.STATE_PLAYING
            Status.CONNECTING, Status.WAITING -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        session.setPlaybackState(PlaybackState.Builder().setState(st, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .addCustomAction(SCAN, scanLabel(), scanIcon()).build())
        nm.notify(ID, notification())
        RadioWidget.refresh(this)
    }

    private fun scanLabel() = if (Scanner.on) tr("Стоп сканер") else tr("Сканер")
    private fun scanIcon() = if (Scanner.on) R.drawable.ic_scan_off else R.drawable.ic_scan

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun action(icon: Int, label: String, act: String): Notification.Action {
        return Notification.Action.Builder(Icon.createWithResource(this, icon), label, pending(this, act)).build()
    }

    private fun notification(): Notification = Notification.Builder(this, CH)
        .setSmallIcon(R.drawable.ic_radio)
        .setContentTitle(title())
        .setContentText(text())
        .setContentIntent(open())
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .addAction(action(android.R.drawable.ic_media_previous, tr("Предыдущая"), PREV))
        .addAction(if (Radio.active) action(android.R.drawable.ic_media_pause, tr("Стоп"), STOP) else action(android.R.drawable.ic_media_play, tr("Слушать"), PLAY))
        .addAction(action(android.R.drawable.ic_media_next, tr("Следующая"), NEXT))
        .addAction(action(scanIcon(), scanLabel(), SCAN))
        .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        .build()

    companion object {
        const val PLAY = "play"
        const val STOP = "stop"
        const val SOURCE = "source"
        const val NEXT = "next"
        const val PREV = "prev"
        const val SLEEP = "sleep"
        const val SCAN = "scan"
        private const val CH = "play"
        private const val ID = 1

        fun send(c: Context, action: String, min: Int = 0) {
            val i = Intent(c, RadioService::class.java).setAction(action).putExtra("min", min)
            if (action == PLAY || action == SCAN && !Radio.active) c.startForegroundService(i) else c.startService(i)
        }

        fun title() = if (Scanner.on && Scanner.held == null) tr("Сканер: жду сигнал") else mhz(Radio.freq) + " " + Radio.MODES[Radio.mod] + (Radio.current()?.let { " · " + it.name } ?: "")

        fun pending(c: Context, act: String): PendingIntent {
            val i = Intent(c, RadioService::class.java).setAction(act)
            return if (act == PLAY || act == SCAN && !Radio.active) PendingIntent.getForegroundService(c, 1, i, PendingIntent.FLAG_IMMUTABLE) else PendingIntent.getService(c, 1, i, PendingIntent.FLAG_IMMUTABLE)
        }

        fun mhz(f: Long): String = if (f <= 0) "—" else String.format(java.util.Locale.US, if (f % 100 == 0L) "%.4f" else "%.5f", f / 1e6)
    }
}
