package ru.r3x.websdr

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Плитка «Слушать / Стоп» в шторке. */
class RadioTile : TileService() {
    private val refresh: () -> Unit = { show() }

    override fun onStartListening() { Radio.load(this); Radio.listeners += refresh; show() }
    override fun onStopListening() { Radio.listeners -= refresh }

    private fun show() {
        val t = qsTile ?: return
        val state = if (Radio.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val sub = if (Radio.active) RadioService.mhz(Radio.freq) else tr("Остановлено")
        if (t.state == state && (Build.VERSION.SDK_INT < 29 || t.subtitle == sub)) return
        t.state = state
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = sub
        t.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (Prefs(this).configured && runCatching { RadioService.send(this, if (Radio.active) RadioService.STOP else RadioService.PLAY) }.isSuccess) return
        // Android не даёт запускать воспроизведение прямо из шторки: открываем приложение, оно сразу включит приёмник
        val i = Intent(this, MainActivity::class.java).putExtra(MainActivity.START, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 2, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
