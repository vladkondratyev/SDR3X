package ru.r3x.websdr

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Экран со списком из двух строк. */
abstract class ListScreen<T> : Activity() {
    protected var items: List<T> = emptyList()
    private lateinit var list: ListView
    private val colors by lazy { Look.scheme(this) }
    abstract val empty: String
    abstract fun load(): List<T>
    abstract fun lines(i: T): Pair<String, String>
    abstract fun click(i: T)
    open fun hold(i: T) {}

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        super.onCreate(s)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        list = ListView(this)
        val none = TextView(this).apply { text = empty; setPadding(48, 48, 48, 48); setTextColor(Look.scheme(context).dim) }
        setContentView(FrameLayout(this).apply { addView(list); addView(none) })
        list.emptyView = none
        Look.paint(this)
        list.setOnItemClickListener { _, _, i, _ -> click(items[i]) }
        list.setOnItemLongClickListener { _, _, i, _ -> hold(items[i]); true }
    }

    override fun onStart() { super.onStart(); refresh() }

    fun refresh() {
        items = load()
        val top = list.firstVisiblePosition
        list.adapter = object : ArrayAdapter<T>(this, android.R.layout.simple_list_item_2, android.R.id.text1, items) {
            override fun getView(p: Int, v: View?, g: ViewGroup): View = super.getView(p, v, g).also {
                val (a, b) = lines(items[p])
                it.findViewById<TextView>(android.R.id.text1).text = a
                it.findViewById<TextView>(android.R.id.text2).text = b
                it.findViewById<TextView>(android.R.id.text1).setTextColor(colors.text)
                it.findViewById<TextView>(android.R.id.text2).setTextColor(colors.dim)
            }
        }
        list.setSelection(top)
    }

    protected fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    protected fun length(sec: Int) = if (sec < 60) tr("{} с", sec) else tr("{} мин {} с", sec / 60, sec % 60)
}

class LogActivity : ListScreen<Heard>() {
    private val day = SimpleDateFormat("dd.MM HH:mm:ss", Locale.US)
    override val empty = tr("Пока ничего не услышано. Журнал ведётся по закладкам, пока приёмник включён.")
    override fun load() = Monitor.read(this)
    override fun lines(i: Heard) = "${RadioService.mhz(i.freq)}   ${i.name}" to
        tr("{} · {} · до {} дБ", day.format(Date(i.start)), length(((i.end - i.start) / 1000).toInt().coerceAtLeast(1)), i.peak.toInt())

    override fun click(i: Heard) {
        val mod = Radio.bookmarks.firstOrNull { it.freq == i.freq }?.mod ?: Radio.mod
        Bands.go(this, i.freq, mod) { finish() }
    }

    override fun onCreateOptionsMenu(m: Menu): Boolean { m.add(0, 1, 0, tr("Поделиться")); m.add(0, 2, 0, tr("Очистить")); return true }
    override fun onOptionsItemSelected(i: MenuItem): Boolean {
        when (i.itemId) {
            1 -> if (items.isEmpty()) toast(tr("Журнал пуст")) else startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, items.take(500).joinToString("\n") { lines(it).let { (a, b) -> "$b · $a" } }), tr("Журнал")))
            2 -> AlertDialog.Builder(this).setMessage(tr("Удалить весь журнал?")).setNegativeButton(tr("Отмена"), null)
                .setPositiveButton(tr("Удалить")) { _, _ -> Monitor.clear(this); refresh() }.show()
            else -> return super.onOptionsItemSelected(i)
        }
        return true
    }
}
