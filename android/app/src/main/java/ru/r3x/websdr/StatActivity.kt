package ru.r3x.websdr

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/** Сколько времени в каждом часу суток был сигнал. Считается по журналу, ничего нового не записывает. */
class StatActivity : Activity() {
    private val s by lazy { Look.scheme(this) }
    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var info: TextView
    private lateinit var top: TextView
    private lateinit var bars: Bars
    private lateinit var freqs: Spinner
    private lateinit var rows: LinearLayout
    private var all: List<Heard> = emptyList()
    private var channels: List<HeardLog.Channel> = emptyList()
    private var hours: List<HeardLog.Hour> = emptyList()
    private var days = 0

    private fun length(ms: Long) = ((ms + 500) / 1000).toInt().coerceAtLeast(1).let { if (it < 60) tr("{} с", it) else tr("{} мин {} с", it / 60, it % 60) }
    private fun say(i: Int) = hours[i].let { if (it.ms == 0L) tr("{}:00–{}:00: тихо", i, i + 1) else tr("{}:00–{}:00: в эфире {}, передач {}", i, i + 1, length(it.ms), it.count) }

    private inner class Bars(c: Context) : View(c) {
        var picked = -1
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * dp; textAlign = Paint.Align.CENTER }
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            val h = height - 20 * dp; val w = width / 24f; val max = hours.maxOfOrNull { it.ms } ?: 0
            paint.color = Look.mix(s.text, s.bg, 0.8f)
            c.drawRect(0f, 0f, width.toFloat(), dp, paint)
            if (picked >= 0) c.drawRect(picked * w, 0f, (picked + 1) * w, h, paint)
            paint.color = s.accent
            hours.forEachIndexed { i, x ->
                if (x.ms == 0L) return@forEachIndexed
                val bar = minOf(w - 2 * dp, 24 * dp); val x0 = i * w + (w - bar) / 2; val y = h - maxOf(2 * dp, (h - dp) * x.ms / max)
                r.set(x0, y, x0 + bar, h + 4 * dp)
                c.save(); c.clipRect(0f, 0f, width.toFloat(), h); c.drawRoundRect(r, 4 * dp, 4 * dp, paint); c.restore()
            }
            paint.color = Look.mix(s.text, s.bg, 0.8f)
            c.drawRect(0f, h, width.toFloat(), h + dp, paint)
            text.color = s.dim
            for (i in 0..24 step 6) c.drawText("$i", (i * w).coerceIn(8 * dp, width - 8 * dp), height - 4 * dp, text)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) return true
            if (e.actionMasked == MotionEvent.ACTION_UP) { val i = (e.x / width * 24).toInt().coerceIn(0, 23); picked = if (picked == i) -1 else i; performClick(); describe() }
            return true
        }
        override fun performClick() = super.performClick()
    }

    override fun onCreate(b: Bundle?) {
        Look.apply(this)
        super.onCreate(b)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        days = b?.getInt("days") ?: intent.getIntExtra(DAYS, 0)
        val pad = (16 * dp).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        fun label(size: Float, color: Int) = TextView(this).apply { textSize = size; setTextColor(color) }
        freqs = Spinner(this)
        val period = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, PERIODS.map { it.second() })
            setSelection(PERIODS.indexOfFirst { it.first == days }.coerceAtLeast(0), false)
            onItemSelectedListener = pick { i -> if (PERIODS[i].first != days) { days = PERIODS[i].first; load() } }
        }
        box.addView(LinearLayout(this).apply { addView(freqs, LinearLayout.LayoutParams(0, (48 * dp).toInt(), 1f)); addView(period, WRAP_CONTENT, (48 * dp).toInt()) })
        top = label(13f, s.dim).also { box.addView(it) }
        bars = Bars(this).also { box.addView(it, MATCH_PARENT, (190 * dp).toInt()) }
        info = label(16f, s.text).also { it.setPadding(0, pad / 2, 0, pad / 2); it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; box.addView(it) }
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { box.addView(it) }
        box.addView(label(13f, s.dim).apply { text = tr("Считается по журналу: только закладки и только то время, когда приёмник был включён."); setPadding(0, pad / 2, 0, 0) })
        setContentView(ScrollView(this).apply { addView(box) })
        Look.paint(this)
        all = Monitor.read(this)
        load()
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("days", days) }

    private fun pick(f: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(a: AdapterView<*>?, v: View?, i: Int, l: Long) = f(i)
        override fun onNothingSelected(a: AdapterView<*>?) {}
    }

    private fun load() {
        val l = HeardLog.filter(all, days = days)
        channels = HeardLog.activity(l).second
        freqs.onItemSelectedListener = null
        freqs.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(tr("Все частоты")) + channels.map { "${RadioService.mhz(it.freq)} ${it.name}" })
        freqs.onItemSelectedListener = pick { i -> show(if (i == 0) l else l.filter { it.freq == channels[i - 1].freq }) }
        rows.removeAllViews()
        channels.take(20).forEachIndexed { i, c ->
            rows.addView(layoutInflater.inflate(android.R.layout.simple_list_item_2, rows, false).apply {
                findViewById<TextView>(android.R.id.text1).apply { text = "${RadioService.mhz(c.freq)}   ${c.name}"; setTextColor(s.text) }
                findViewById<TextView>(android.R.id.text2).apply { text = tr("в эфире {}, передач {}", length(c.ms), c.count); setTextColor(s.dim) }
                setOnClickListener { freqs.setSelection(i + 1) }
            })
        }
        show(l)
    }

    private fun show(l: List<Heard>) { hours = HeardLog.activity(l).first; bars.picked = -1; describe() }

    private fun describe() {
        val max = hours.maxOf { it.ms }
        top.text = if (max > 0) tr("Верх шкалы: {}", length(max)) else ""
        info.text = if (max == 0L) tr("За этот период передач нет") else if (bars.picked >= 0) say(bars.picked) else tr("Чаще всего: ") + say(hours.indexOfFirst { it.ms == max })
        bars.contentDescription = hours.indices.filter { hours[it].ms > 0 }.joinToString(". ") { say(it) }.ifEmpty { info.text }
        bars.invalidate()
    }

    companion object {
        const val DAYS = "days"
        val PERIODS = listOf(0 to { tr("всё время") }, 1 to { tr("сегодня") }, 7 to { tr("7 дней") })
    }
}
