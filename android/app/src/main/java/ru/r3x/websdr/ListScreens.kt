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
    private var find = ""
    private var days = 0
    override fun load() = HeardLog.filter(Monitor.read(this), find, days)
    override fun onCreate(s: Bundle?) { find = s?.getString("find") ?: ""; days = s?.getInt("days") ?: 0; super.onCreate(s) }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("find", find); o.putInt("days", days) }

    /** Место для файла выбирает пользователь, разрешения не нужны. */
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, i: Intent?) {
        val u = i?.data?.takeIf { code == CSV && result == RESULT_OK } ?: return
        val text = HeardLog.csv(load(), listOf(tr("Дата"), tr("Время"), tr("Частота, МГц"), tr("Название"), tr("Длительность, с"), tr("Пик, дБ")))
        toast(if (runCatching { contentResolver.openOutputStream(u, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess) tr("Таблица сохранена") else tr("Не удалось сохранить файл"))
    }
    override fun lines(i: Heard) = "${RadioService.mhz(i.freq)}   ${i.name}" to
        tr("{} · {} · до {} дБ", day.format(Date(i.start)), length(((i.end - i.start) / 1000).toInt().coerceAtLeast(1)), i.peak.toInt())

    override fun click(i: Heard) {
        val mod = Radio.bookmarks.firstOrNull { it.freq == i.freq }?.mod ?: Radio.mod
        Bands.go(this, i.freq, mod) { finish() }
    }

    override fun onCreateOptionsMenu(m: Menu): Boolean {
        val v = android.widget.SearchView(actionBar?.themedContext ?: this).apply {
            queryHint = tr("Поиск"); maxWidth = Int.MAX_VALUE
            if (find.isNotEmpty()) { isIconified = false; setQuery(find, false); clearFocus() }
            setOnQueryTextListener(object : android.widget.SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String?) = false
                override fun onQueryTextChange(q: String?): Boolean { if (find != q.orEmpty()) { find = q.orEmpty(); refresh() }; return true }
            })
        }
        m.add(0, 3, 0, tr("Поиск")).setActionView(v).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        m.add(0, 4, 0, tr("Активность по часам"))
        m.addSubMenu(0, 5, 0, tr("Период")).apply { StatActivity.PERIODS.forEach { (d, n) -> add(1, 100 + d, 0, n()).isChecked = d == days }; setGroupCheckable(1, true, true) }
        m.add(0, 6, 0, tr("Сохранить таблицу (CSV)")); m.add(0, 1, 0, tr("Поделиться")); m.add(0, 2, 0, tr("Очистить"))
        return true
    }
    private companion object { const val CSV = 7 }
    override fun onOptionsItemSelected(i: MenuItem): Boolean {
        when (i.itemId) {
            1 -> if (items.isEmpty()) toast(tr("Журнал пуст")) else startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, items.take(500).joinToString("\n") { lines(it).let { (a, b) -> "$b · $a" } }), tr("Журнал")))
            4 -> startActivity(Intent(this, StatActivity::class.java).putExtra(StatActivity.DAYS, days))
            6 -> if (items.isEmpty()) toast(tr("Журнал пуст")) else @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE, "sdr3x-log.csv"), CSV)
            in 100..107 -> { days = i.itemId - 100; i.isChecked = true; refresh() }
            2 -> AlertDialog.Builder(this).setMessage(tr("Удалить весь журнал?")).setNegativeButton(tr("Отмена"), null)
                .setPositiveButton(tr("Удалить")) { _, _ -> Monitor.clear(this); refresh() }.show()
            else -> return super.onOptionsItemSelected(i)
        }
        return true
    }
}
