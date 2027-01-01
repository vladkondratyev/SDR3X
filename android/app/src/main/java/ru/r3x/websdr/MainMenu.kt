package ru.r3x.websdr

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Меню ⋮ во всю ширину под заголовком: крупные строки, раздел открывается в том же окне, внизу «Что нового» и обновление. */
class MainMenu(private val a: Activity, private val rows: List<Row>) {
    /** items: это раздел; about: что внутри. */
    class Row(val icon: Int, val title: String, val about: String = "", val items: List<Row>? = null, val run: () -> Unit = {})

    private val s = Look.scheme(a)
    private val text = if (Look.contrast(s.text, s.panel) >= 3) s.text else Look.ink(s.panel)
    private val dim = Look.mix(text, s.panel, 0.35f)
    private val accent = if (Look.contrast(s.accent, s.panel) >= 3) s.accent else text
    private val dp = a.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4), 0, px(12)) }
    private var open: Row? = null
    private val d = Dialog(a)

    fun show() {
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setContentView(ScrollView(a).apply { addView(box) })
        d.setCanceledOnTouchOutside(true)
        d.setOnKeyListener { _, k, e ->
            (k == KeyEvent.KEYCODE_BACK && open != null).also { if (it && e.action == KeyEvent.ACTION_UP) { open = null; fill() } }
        }
        d.window!!.apply {
            setBackgroundDrawable(ColorDrawable(s.panel))
            setGravity(Gravity.TOP)
            attributes = attributes.apply { y = a.actionBar?.height ?: 0 }
            setLayout(MATCH_PARENT, WRAP_CONTENT)
        }
        fill()
        d.show()
    }

    private fun fill() {
        box.removeAllViews()
        val g = open
        if (g != null) { line(null, g.title, "", "‹") { open = null; fill() }; rule() }
        for (r in g?.items ?: rows) line(r.icon, r.title, r.about, if (r.items != null) "›" else "") { if (r.items != null) { open = r; fill() } else { d.dismiss(); r.run() } }
        if (g == null) { rule(); news() }
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(a).apply { text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD }
    private fun rule() = box.addView(View(a).apply { setBackgroundColor(Look.mix(text, s.panel, 0.8f)) }, LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, px(1))).apply { setMargins(0, px(4), 0, px(4)) })

    /** icon null: первая строка раздела, назад. */
    private fun line(icon: Int?, title: String, about: String, arrow: String, click: () -> Unit) {
        val l = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(56); setPadding(px(16), px(6), px(16), px(6))
            setBackgroundResource(android.util.TypedValue().also { a.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
            setOnClickListener { click() }
        }
        if (icon != null) l.addView(ImageView(a).apply { setImageResource(icon); setColorFilter(dim) }, px(26), px(26))
        else l.addView(label(arrow, 26f, dim).apply { gravity = Gravity.CENTER; contentDescription = tr("Назад") }, px(26), WRAP_CONTENT)
        l.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16), 0, px(8), 0)
            addView(label(title, 19f, this@MainMenu.text, icon == null))
            if (about.isNotEmpty()) addView(label(about, 14f, dim))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (icon != null && arrow.isNotEmpty()) l.addView(label(arrow, 26f, dim).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        box.addView(l, MATCH_PARENT, WRAP_CONTENT)
    }

    /** Внизу рядом «Что нового» и обновление. Заливка только у найденного обновления. Сеть при открытии меню не трогаем. */
    private fun news() {
        val i = Updater.found(a)
        val l = LinearLayout(a).apply { setPadding(px(16), px(8), px(16), 0) }
        l.addView(button(tr("Что нового"), false) { Updater.news(a) }, LinearLayout.LayoutParams(0, MATCH_PARENT, 2f).apply { marginEnd = px(8) })
        l.addView(button(if (i != null) tr("Обновить до {}", i.name) else tr("Проверить обновление"), i != null) { if (i != null) Updater.update(a, i) else Updater.show(a) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 3f))
        box.addView(l, MATCH_PARENT, WRAP_CONTENT)
        box.addView(label(Updater.version(a), 16f, text).apply { gravity = Gravity.CENTER; setPadding(px(16), px(12), px(16), px(4)) }, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun button(title: String, filled: Boolean, click: () -> Unit) = Button(a).apply {
        text = title; isAllCaps = false; textSize = 15f; minimumHeight = px(48); setPadding(px(8), 0, px(8), 0); stateListAnimator = null
        setTextColor(if (filled) Look.ink(s.accent) else this@MainMenu.text)
        val shape = android.graphics.drawable.GradientDrawable().apply { setColor(if (filled) s.accent else s.panel); cornerRadius = 10 * dp; if (!filled) setStroke(maxOf(1, px(1)), Look.mix(this@MainMenu.text, s.panel, 0.65f)) }
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Look.mix(this@MainMenu.text, s.panel, 0.7f)), shape, null)
        setOnClickListener { d.dismiss(); click() }
    }
}
