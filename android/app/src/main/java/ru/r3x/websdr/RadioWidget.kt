package ru.r3x.websdr

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.widget.RemoteViews

/** Виджет: крупная частота, водопад и две кнопки. Сжатый в одну строку остаётся без водопада. */
class RadioWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { Radio.load(c); ids.forEach { m.updateAppWidget(it, views(c, isLarge(m, it))) } }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) = onUpdate(c, m, intArrayOf(id))

    companion object {
        private const val W = 360
        private const val ROWS = 60
        private const val EVERY = 2000L
        private var bmp: Bitmap? = null
        private var drawn: IntArray? = null
        private var row = 0
        private var drawnAt = 0L

        private fun ids(c: Context, m: AppWidgetManager) = m.getAppWidgetIds(ComponentName(c, RadioWidget::class.java))
        // OPTION_APPWIDGET_MAX_HEIGHT: высота в портретной ориентации
        private fun isLarge(m: AppWidgetManager, id: Int) = m.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200) >= 130

        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            ids(c, m).forEach { m.updateAppWidget(it, views(c, isLarge(m, it))) }
        }

        /** Строка водопада. Картинка на виджете меняется раз в 2 с и только при включённом экране. */
        fun frame(c: Context, fft: FloatArray) {
            val m = AppWidgetManager.getInstance(c) ?: return
            if (fft.size < W) return
            if (epoch != Radio.epoch) { epoch = Radio.epoch; clear() }
            if (drawn !== Radio.palette) { drawn = Radio.palette; clear() } // палитру сменили
            val b = bmp ?: Bitmap.createBitmap(W, ROWS, Bitmap.Config.ARGB_8888).also { it.eraseColor(Radio.emptyColor); bmp = it }
            val pal = Radio.palette
            val span = (Radio.wfMax - Radio.wfMin).coerceAtLeast(1f)
            val line = IntArray(W) { x ->
                var v = -999f // максимум, чтобы узкий сигнал не потерялся при сжатии
                for (i in x * fft.size / W until (x + 1) * fft.size / W) v = maxOf(v, fft[i])
                val k = ((v - Radio.wfMin) / span).coerceIn(0f, 1f)
                if (pal != null && pal.isNotEmpty()) pal[(k * (pal.size - 1)).toInt()] else (k * 255).toInt().let { Color.rgb(it, it, it) }
            }
            row = if (row == 0) ROWS - 1 else row - 1
            b.setPixels(line, 0, W, 0, row, W, 1)
            val now = SystemClock.elapsedRealtime()
            if (now - drawnAt < EVERY || !c.getSystemService(PowerManager::class.java).isInteractive) return
            drawnAt = now
            val large = ids(c, m).filter { isLarge(m, it) }
            if (large.isNotEmpty()) m.partiallyUpdateAppWidget(large.toIntArray(), RemoteViews(c.packageName, R.layout.widget_large).apply { setImageViewBitmap(R.id.w_fall, picture(Look.scheme(c).marker)) })
        }

        private var epoch = 0
        fun clear() { bmp = null; row = 0; drawnAt = 0 }

        private fun picture(marker: Int): Bitmap {
            val out = Bitmap.createBitmap(W, ROWS, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(Radio.emptyColor)
            val b = bmp ?: return out
            c.drawBitmap(b, Rect(0, row, W, ROWS), Rect(0, 0, W, ROWS - row), null)
            if (row > 0) c.drawBitmap(b, Rect(0, 0, W, row), Rect(0, ROWS - row, W, ROWS), null)
            if (Radio.rate > 0) {
                val x = ((Radio.freq - Radio.low).toDouble() / Radio.rate * W).toFloat()
                c.drawLine(x, 0f, x, ROWS.toFloat(), Paint().apply { color = marker; strokeWidth = 1.5f })
            }
            return out
        }

        private fun views(c: Context, large: Boolean) = RemoteViews(c.packageName, if (large) R.layout.widget_large else R.layout.widget_small).apply {
            val on = Radio.active
            val s = Look.scheme(c)
            val ink = if (Look.contrast(s.text, s.panel) >= 3) s.text else Look.ink(s.panel)
            val scanOn = Scanner.on || Scanner.pending
            val play = if (on) s.button else s.accent
            val scan = if (scanOn) s.accent else s.button
            setInt(R.id.w_bg, "setColorFilter", s.panel)
            setInt(R.id.w_play_bg, "setColorFilter", play)
            setInt(R.id.w_scan_bg, "setColorFilter", scan)
            setTextColor(R.id.w_freq, ink)
            setTextColor(R.id.w_text, if (Look.contrast(s.accent, s.panel) >= 3) s.accent else ink)
            setTextColor(R.id.w_play, Look.ink(play))
            setTextColor(R.id.w_scan, Look.ink(scan))
            val wait = Scanner.on && Scanner.held == null
            setTextViewText(R.id.w_freq, if (wait) tr("Сканирую…") else RadioService.mhz(Radio.freq))
            setTextViewText(R.id.w_text, when {
                Radio.message.isNotEmpty() -> Radio.message
                !on -> tr("Остановлено")
                wait -> tr("Жду сигнал · каналов {}", Scanner.channels().size)
                else -> Radio.current()?.name ?: tr("В эфире")
            })
            setTextViewText(R.id.w_play, if (on) tr("■ Стоп") else tr("▶ Слушать"))
            setTextViewText(R.id.w_scan, if (Scanner.on || Scanner.pending) tr("■ Сканер") else tr("Сканер"))
            if (large) setImageViewBitmap(R.id.w_fall, picture(s.marker))
            // без настроенного входа слушать нечего: открываем приложение
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val ready = Prefs(c).configured
            setOnClickPendingIntent(R.id.w_info, open)
            if (large) setOnClickPendingIntent(R.id.w_fall, open)
            setOnClickPendingIntent(R.id.w_play, if (ready) RadioService.pending(c, if (on) RadioService.STOP else RadioService.PLAY) else open)
            setOnClickPendingIntent(R.id.w_scan, if (ready) RadioService.pending(c, RadioService.SCAN) else open)
        }
    }
}
