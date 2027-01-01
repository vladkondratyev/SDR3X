package ru.r3x.websdr

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.pow
import kotlin.math.roundToInt

/** Цвета всех элементов. Порядок полей тот же, что в Look.ELEMENTS. */
data class Scheme(val bg: Int, val panel: Int, val button: Int, val text: Int, val accent: Int, val marker: Int) {
    val all get() = listOf(bg, panel, button, text, accent, marker)
    val light get() = Look.luminance(bg) > 0.4
    /** Второстепенный текст. */
    val dim get() = Look.mix(text, bg, 0.35f)

    fun encode() = all.joinToString(" ") { "%06X".format(it and 0xFFFFFF) }
    fun with(i: Int, color: Int) = of(all.mapIndexed { k, c -> if (k == i) color else c })

    companion object {
        fun of(c: List<Int>) = Scheme(c[0], c[1], c[2], c[3], c[4], c[5])
        fun parse(s: String): Scheme? = runCatching { s.split(' ').map { it.toInt(16) or (0xFF shl 24) } }.getOrNull()?.takeIf { it.size == 6 }?.let(::of)
    }
}

/** Оформление: подборки, свои цвета, палитра водопада и текст в верхней строке. */
object Look {
    class Preset(val name: String, colors: String, val palette: Int) { val scheme = Scheme.parse(colors)!! }

    val ELEMENTS = listOf(tr("Фон"), tr("Верхняя панель и виджет"), tr("Кнопки"), tr("Текст"), tr("Выделение"), tr("Линия частоты на водопаде"))

    val PRESETS = listOf(
        Preset(tr("Тёмная"), "10171C 1B262D 33424A FFFFFF 45BDF5 FF0000", 0),
        Preset(tr("Светлая"), "F3F6F7 FFFFFF DDE4E7 10171C 0068A6 FF0000", 0),
        Preset(tr("Чёрная (AMOLED)"), "000000 0A0A0A 262626 E8E8E8 64B5F6 FF5252", 1),
        Preset(tr("Янтарь"), "140D02 241805 4A3208 FFD98A FFB300 FFFFFF", 2),
        Preset(tr("Терминал"), "020A04 06180B 0F3A1B B8F5C2 3DDC6B FFFFFF", 3),
        Preset(tr("Море"), "0A1A2F 10284A 1E4272 E6F1FF 4FC3F7 FFCA28", 1),
        Preset(tr("Закат"), "1D1024 2E1A38 56305F FFE9F0 FF8A65 4DD0E1", 2),
        Preset(tr("Ночная красная"), "0A0000 180404 3D0C0C FF9A8F FF5A4D FFFFFF", 4),
        Preset(tr("Бумага"), "FBF6EA F3EBD8 E3D8BE 3A3020 8A4B00 D32F2F", 6),
        Preset(tr("Контрастная"), "000000 000000 333333 FFFFFF FFEB3B FF40FF", 5),
    )

    /** Палитры водопада: от шума к сильному сигналу. Первая приходит с приёмника. */
    val PALETTES = listOf<Pair<String, IntArray?>>(
        tr("Как на приёмнике") to null,
        tr("Синяя") to intArrayOf(0x000010, 0x0A2A6B, 0x1E88E5, 0x9BE1FF, 0xFFFFFF),
        tr("Огонь") to intArrayOf(0x050008, 0x5A0A3C, 0xD8432B, 0xFFB62E, 0xFFFFE0),
        tr("Зелёная") to intArrayOf(0x000800, 0x0B4020, 0x1FA050, 0x9CF07A, 0xFFFFFF),
        tr("Красная") to intArrayOf(0x050000, 0x400606, 0xA01810, 0xFF5040, 0xFFC0B0),
        tr("Чёрно-белая") to intArrayOf(0x000000, 0xFFFFFF),
        tr("На белом фоне") to intArrayOf(0xFFFFFF, 0xC5DDEB, 0x4A90C2, 0x7A2A8C, 0xB00020),
    )

    // системные окна (диалоги, меню) умеют только цвета из ресурсов: берётся ближайший к выбранному
    private val OVERLAYS = listOf(
        Triple(0x45BDF5, R.style.DarkSky, false), Triple(0x0068A6, R.style.LightSky, true),
        Triple(0x4DD0A5, R.style.DarkTeal, false), Triple(0x00796B, R.style.LightTeal, true),
        Triple(0x64B5F6, R.style.DarkBlue, false), Triple(0x1565C0, R.style.LightBlue, true),
        Triple(0x81C784, R.style.DarkGreen, false), Triple(0x2E7D32, R.style.LightGreen, true),
        Triple(0xFFCA28, R.style.DarkAmber, false), Triple(0x8A5200, R.style.LightAmber, true),
        Triple(0xFF8A65, R.style.DarkOrange, false), Triple(0xB53A00, R.style.LightOrange, true),
        Triple(0xFF7B72, R.style.DarkRed, false), Triple(0xC62828, R.style.LightRed, true),
        Triple(0xB39DDB, R.style.DarkViolet, false), Triple(0x6A1B9A, R.style.LightViolet, true),
        Triple(0xF48FB1, R.style.DarkPink, false), Triple(0xAD1457, R.style.LightPink, true),
    )

    fun mix(a: Int, b: Int, k: Float): Int {
        var c = 0xFF
        for (s in intArrayOf(16, 8, 0)) { val x = a shr s and 255; c = c shl 8 or (x + ((b shr s and 255) - x) * k).roundToInt() }
        return c
    }

    fun gradient(stops: IntArray, size: Int = 256) = IntArray(size) { i ->
        val p = i.toFloat() / (size - 1) * (stops.size - 1)
        val k = p.toInt().coerceAtMost(stops.size - 2)
        mix(stops[k], stops[k + 1], p - k)
    }

    fun luminance(c: Int): Double {
        fun ch(s: Int): Double { val x = (c shr s and 255) / 255.0; return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }
    /** Контраст по WCAG: 1 = не видно, 21 = чёрное на белом. */
    fun contrast(a: Int, b: Int): Double { val x = luminance(a); val y = luminance(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }
    /** Чёрный или белый текст, что лучше видно на этом цвете. */
    fun ink(on: Int) = if (contrast(0xFFFFFFFF.toInt(), on) >= contrast(0xFF10171C.toInt(), on)) 0xFFFFFFFF.toInt() else 0xFF10171C.toInt()

    fun scheme(c: Context): Scheme {
        val p = Prefs(c)
        if (p.autoTheme) {
            val night = c.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            return PRESETS[if (night) 0 else 1].scheme
        }
        return Scheme.parse(p.colors) ?: PRESETS[0].scheme
    }

    /** Логотип в цветах оформления: SDR цветом текста, 3X цветом выделения. */
    fun logo(c: Context): android.graphics.drawable.Drawable {
        val s = scheme(c)
        fun part(id: Int, color: Int) = c.getDrawable(id)!!.mutate().apply { setTint(if (contrast(color, s.panel) >= 3) color else ink(s.panel)) }
        return android.graphics.drawable.LayerDrawable(arrayOf(part(R.drawable.logo_sdr, s.text), part(R.drawable.logo_3x, s.accent)))
    }
    /** Меняется, когда экран надо пересоздать. */
    fun key(c: Context) = scheme(c).encode()
    fun loadPalette(c: Context) { Radio.invert = Prefs(c).invert; Radio.ownColors = PALETTES.getOrNull(Prefs(c).palette)?.second?.let { gradient(it) } }

    /** Вызывать в onCreate до super.onCreate. */
    fun apply(a: Activity) {
        val s = scheme(a)
        a.setTheme(if (s.light) R.style.AppLight else R.style.App)
        fun far(c: Int) = intArrayOf(16, 8, 0).sumOf { val d = (c shr it and 255) - (s.accent shr it and 255); d * d }
        a.theme.applyStyle(OVERLAYS.filter { it.third == s.light }.minBy { far(it.first) }.second, true)
    }

    /** Красит экран целиком. Вызывать, когда все элементы уже созданы. */
    fun paint(a: Activity) {
        val s = scheme(a)
        a.window.apply {
            setBackgroundDrawable(ColorDrawable(s.bg))
            statusBarColor = s.bg
            navigationBarColor = s.bg
            @Suppress("DEPRECATION")
            if (s.light) decorView.systemUiVisibility = decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        a.actionBar?.setBackgroundDrawable(ColorDrawable(s.panel))
        title(a, tr(a.title.toString()))
        paint(a.findViewById<View>(android.R.id.content), s)
    }

    fun title(a: Activity, text: CharSequence) {
        val s = scheme(a)
        a.actionBar?.title = SpannableString(text.toString()).apply { setSpan(ForegroundColorSpan(if (contrast(s.text, s.panel) >= 3) s.text else ink(s.panel)), 0, length, 0) }
    }

    /** Роль текста определяется по цвету из темы: выделение, второстепенный или обычный. */
    fun paint(v: View, s: Scheme) {
        translate(v)
        color(v, s)
    }

    /** Надписи из разметки. */
    fun translate(v: View) {
        if (!Tr.en) return
        v.contentDescription?.let { d -> Tr.find(d.toString())?.let { v.contentDescription = it } }
        if (v is EditText) v.hint?.let { h -> Tr.find(h.toString())?.let { v.hint = it } }
        else if (v is TextView) Tr.find(v.text.toString())?.let { v.text = it }
        if (v is ViewGroup) for (i in 0 until v.childCount) translate(v.getChildAt(i))
    }

    private fun color(v: View, s: Scheme) {
        val accent = ColorStateList.valueOf(s.accent)
        when (v) {
            is SeekBar -> { v.progressTintList = accent; v.thumbTintList = accent; v.progressBackgroundTintList = ColorStateList.valueOf(s.dim) }
            is ProgressBar -> { v.progressTintList = accent; v.progressBackgroundTintList = ColorStateList.valueOf(s.dim) }
            is TextView -> {
                val color = v.currentTextColor
                val themeAccent = color(v.context, android.R.attr.colorAccent)
                when {
                    v is CompoundButton -> {
                        v.setTextColor(s.text)
                        val states = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(s.accent, s.dim))
                        if (v is Switch) { v.thumbTintList = states; v.trackTintList = states } else v.buttonTintList = states
                    }
                    v is Button && v.tag == "nav" -> nav(v, v.isSelected, s)
                    v is Button && v.tag == "accent" -> { v.backgroundTintList = accent; v.setTextColor(ink(s.accent)) }
                    color == themeAccent -> v.setTextColor(s.accent)
                    v is Button -> { v.backgroundTintList = ColorStateList.valueOf(s.button); v.setTextColor(ink(s.button)) }
                    v is EditText -> { v.setTextColor(s.text); v.setHintTextColor(s.dim); v.backgroundTintList = accent }
                    color == color(v.context, R.attr.dim) -> v.setTextColor(s.dim)
                    color == color(v.context, R.attr.warn) -> {}
                    else -> v.setTextColor(s.text)
                }
            }
            is ViewGroup -> { if (v.tag == "bar") v.setBackgroundColor(s.panel); if (v.tag != "keep") for (i in 0 until v.childCount) color(v.getChildAt(i), s) }
        }
    }

    /** Кнопка нижней панели: значок над подписью, включённая выделена. */
    fun nav(b: Button, on: Boolean, s: Scheme) {
        b.isSelected = on
        val text = if (contrast(s.text, s.panel) >= 3) s.text else ink(s.panel)
        val c = if (!on) mix(text, s.panel, 0.25f) else if (contrast(s.accent, s.panel) >= 3) s.accent else text
        b.setTextColor(c); b.compoundDrawableTintList = ColorStateList.valueOf(c)
        b.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
    }

    fun color(c: Context, attr: Int): Int = TypedValue().let { c.theme.resolveAttribute(attr, it, true); if (it.resourceId != 0) c.getColor(it.resourceId) else it.data }
}
