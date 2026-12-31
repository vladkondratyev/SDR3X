package ru.r3x.websdr

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Настройки интерфейса. Всё применяется сразу. */
class InterfaceActivity : Activity() {
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()
    private lateinit var p: Prefs

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        super.onCreate(s)
        setContentView(R.layout.look)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        p = Prefs(this)
        val now = Look.scheme(this)

        findViewById<LinearLayout>(R.id.l_presets).run {
            addView(card(tr("Как в системе"), now.takeIf { p.autoTheme } ?: Look.PRESETS[0].scheme, p.autoTheme) { p.autoTheme = true; p.palette = 0; p.invert = false; changed() })
            Look.PRESETS.forEach { x ->
                addView(card(x.name, x.scheme, !p.autoTheme && now == x.scheme && p.palette == x.palette && !p.invert) {
                    p.autoTheme = false; p.colors = x.scheme.encode(); p.palette = x.palette; p.invert = false; changed()
                })
            }
        }

        findViewById<LinearLayout>(R.id.l_colors).run {
            Look.ELEMENTS.forEachIndexed { i, name -> addView(row(name, now.all[i], now) { pick(name, now.all[i]) { save(now.with(i, it)) } }) }
        }

        findViewById<RadioGroup>(R.id.l_palette).run {
            isSaveEnabled = false
            Look.PALETTES.forEachIndexed { i, (n, _) -> addView(RadioButton(context).apply { id = 1000 + i; text = n; isChecked = i == p.palette; isSaveEnabled = false; minHeight = px(44) }) }
            setOnCheckedChangeListener { _, v -> if (v - 1000 in Look.PALETTES.indices) { p.palette = v - 1000; changed() } }
        }
        findViewById<Switch>(R.id.l_invert).apply {
            isSaveEnabled = false
            isChecked = p.invert
            setOnCheckedChangeListener { _, on -> p.invert = on; changed() }
        }
        Look.paint(this)
    }

    private fun round(color: Int, radius: Int, line: Int = 0, width: Int = 1) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp; if (line != 0) setStroke(px(width), line) }

    /** Подборка: образец в её собственных цветах. */
    private fun card(name: String, s: Scheme, on: Boolean, click: () -> Unit) = LinearLayout(this).apply {
        tag = "keep"
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(16), 0, px(12), 0)
        background = round(s.bg, 14, if (on) s.accent else Look.mix(s.text, s.bg, 0.7f), if (on) 3 else 1)
        addView(TextView(context).apply { text = if (on) "✓ $name" else name; textSize = 16f; setTextColor(s.text) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for (c in listOf(s.panel, s.button, s.accent, s.marker)) addView(View(context).apply { background = round(c, 12, Look.mix(s.text, s.bg, 0.6f)) }, LinearLayout.LayoutParams(px(24), px(24)).apply { marginStart = px(6) })
        contentDescription = name + if (on) tr(", выбрана") else ""
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, px(52)).apply { topMargin = px(8) }
    }

    private fun row(name: String, color: Int, s: Scheme, click: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(context).apply { text = name; textSize = 16f }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(View(context).apply { background = round(color, 10, s.dim, 2) }, LinearLayout.LayoutParams(px(56), px(32)))
        contentDescription = tr("{}, изменить цвет", name)
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, px(48))
    }

    /** Любой цвет: быстрые образцы и три ползунка. */
    private fun pick(name: String, start: Int, done: (Int) -> Unit) {
        val hsv = FloatArray(3).also { Color.colorToHSV(start, it) }
        val show = View(this)
        val bars = listOf(tr("Оттенок") to 360, tr("Насыщенность") to 100, tr("Яркость") to 100).map { (n, m) -> n to SeekBar(this).apply { max = m } }
        fun draw() { show.background = round(Color.HSVToColor(hsv), 12, 0xFF888888.toInt()) }
        fun sync() { bars[0].second.progress = hsv[0].toInt(); bars[1].second.progress = (hsv[1] * 100).toInt(); bars[2].second.progress = (hsv[2] * 100).toInt(); draw() }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24), px(16), px(24), 0) }
        box.addView(show, LinearLayout.LayoutParams(MATCH_PARENT, px(48)))
        for (line in QUICK.toList().chunked(8)) box.addView(LinearLayout(this).apply {
            for (c in line) addView(View(context).apply {
                background = round(c or (0xFF shl 24), 8, 0xFF888888.toInt())
                contentDescription = tr("Образец %06X").format(c)
                setOnClickListener { Color.colorToHSV(c or (0xFF shl 24), hsv); sync() }
            }, LinearLayout.LayoutParams(0, px(32), 1f).apply { setMargins(px(3), px(8), px(3), 0) })
        })
        bars.forEachIndexed { i, (n, b) ->
            box.addView(TextView(this).apply { text = n; setPadding(0, px(12), 0, 0) })
            box.addView(b, LinearLayout.LayoutParams(MATCH_PARENT, px(36)))
            b.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(x: SeekBar, v: Int, user: Boolean) { if (user) { hsv[i] = if (i == 0) v.toFloat() else v / 100f; draw() } }
                override fun onStartTrackingTouch(x: SeekBar) {}
                override fun onStopTrackingTouch(x: SeekBar) {}
            })
        }
        sync()
        AlertDialog.Builder(this).setTitle(name).setView(box).setNegativeButton(tr("Отмена"), null).setPositiveButton(tr("Выбрать")) { _, _ -> done(Color.HSVToColor(hsv)) }.show()
    }

    private fun save(s: Scheme) {
        p.autoTheme = false
        p.colors = s.encode()
        if (Look.contrast(s.text, s.bg) < 3) Toast.makeText(this, tr("Текст плохо виден на таком фоне"), Toast.LENGTH_LONG).show()
        changed()
    }

    private fun changed() { Look.loadPalette(this); RadioWidget.refresh(this); recreate() }

    private companion object {
        val QUICK = intArrayOf(0x000000, 0x10171C, 0x33424A, 0x7A8A92, 0xDDE4E7, 0xFFFFFF, 0x3A3020, 0xFBF6EA,
            0xFF0000, 0xFF8A65, 0xFFCA28, 0x3DDC6B, 0x4DD0A5, 0x4FC3F7, 0x7C6CF0, 0xF48FB1)
    }
}
