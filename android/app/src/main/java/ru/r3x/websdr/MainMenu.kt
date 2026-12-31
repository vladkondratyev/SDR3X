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

/** Меню ⋮ во всю ширину под заголовком: крупные строки, раздел открывается в том же окне, внизу что нового и обновление. */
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

    /** Найденное обновление и что в нём, иначе что нового в этой версии. Сеть при открытии меню не трогаем. */
    private fun news() {
        val i = Updater.found(a)
        val l = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(6), px(16), 0) }
        l.addView(label(if (i != null) tr("Доступна версия {}", i.name) else tr("Что нового в {}", Updater.name(a)), 16f, accent, true))
        l.addView(label(i?.notes ?: Updater.NEWS.joinToString("\n") { "• $it" }, 14f, text).apply { setPadding(0, px(4), 0, px(8)); setLineSpacing(0f, 1.1f) })
        l.addView(Button(a).apply {
            text = if (i != null) tr("Обновить до {}", i.name) else tr("Проверить обновление")
            isAllCaps = false; textSize = 16f; minimumHeight = px(48)
            backgroundTintList = android.content.res.ColorStateList.valueOf(s.accent); setTextColor(Look.ink(s.accent))
            setOnClickListener { d.dismiss(); if (i != null) Updater.update(a, i) else Updater.show(a) }
        }, MATCH_PARENT, WRAP_CONTENT)
        box.addView(l, MATCH_PARENT, WRAP_CONTENT)
    }
}
