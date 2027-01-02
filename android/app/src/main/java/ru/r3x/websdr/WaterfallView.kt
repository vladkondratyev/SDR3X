package ru.r3x.websdr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Масштаб водопада. Ползунок 0..100 логарифмический: одинаковый сдвиг увеличивает в одинаковое число раз. */
object Zoom {
    /** Самый крупный вид, Гц по ширине экрана: канал ЧМ (8 кГц) занимает почти всю ширину. */
    const val MIN_SPAN = 10000f
    /** Шаг кнопок: от всей полосы до одного канала за 4 нажатия. */
    const val STEP = 25

    fun max(rate: Long) = (rate / MIN_SPAN).coerceAtLeast(1f)
    fun fromSlider(p: Int, rate: Long) = max(rate).pow(p / 100f)
    fun toSlider(zoom: Float, rate: Long) = if (max(rate) <= 1f) 0 else (100 * ln(zoom) / ln(max(rate))).roundToInt().coerceIn(0, 100)
    /** Левый край видимой области (доля полосы), при котором точка at окажется в центре. У края полосы центр недостижим. */
    fun centered(at: Float, zoom: Float) = (at - 0.5f / zoom).coerceIn(0f, 1 - 1 / zoom)
}

/** Подписи закладок в два ряда: без наездов друг на друга, на линию частоты и за край. Первая важнее. То же в PWA: placeLabels. */
object Labels {
    class Spot(val i: Int, val x: Float, val row: Int)
    /** items: точка и ширина текста; line: где линия частоты. */
    fun place(items: List<Pair<Float, Float>>, width: Float, line: Float, dp: Float = 1f, rows: Int = 2): List<Spot> {
        val busy = List(rows) { ArrayList<Pair<Float, Float>>() }
        val out = ArrayList<Spot>()
        items.forEachIndexed { i, (x, w) ->
            for (row in 0 until rows) for (at in floatArrayOf(x + 4 * dp, x - 4 * dp - w)) {
                if (w <= 0f || at < 2 * dp || at + w > width - 2 * dp || at < line + 3 * dp && at + w > line - 3 * dp) continue
                if (busy[row].any { (a, b) -> at < b + 6 * dp && at + w > a - 6 * dp }) continue
                busy[row] += at to at + w; out += Spot(i, at, row)
                return@forEachIndexed
            }
        }
        return out
    }
}

/** Водопад: касание настраивает на частоту, щипок меняет масштаб, протяжка сдвигает, удержание на краю фильтра берёт этот край. */
class WaterfallView(c: Context, a: AttributeSet?) : View(c, a) {
    var onTune: ((Long) -> Unit)? = null
    /** Масштаб изменился: положение ползунка 0..100. */
    var onZoom: ((Int) -> Unit)? = null
    /** Край фильтра потянули: новые границы, Гц от выбранной частоты. */
    var onCut: ((Pair<Int, Int>) -> Unit)? = null
    private var side = -1 // край, взятый удержанием; простая протяжка фильтр не трогает

    private val colors = Look.scheme(c)
    private val dp = resources.displayMetrics.density
    private val planH = 13 * dp
    private val scaleH = 22 * dp + planH
    private var bmp: Bitmap? = null
    private var drawn: IntArray? = null
    private var row = 0
    private var line = IntArray(0)
    private var zoom = 1f
    private var pos = 0f // левый край видимой области, доля полосы 0..1
    private val src = Rect()
    private val dst = RectF()
    private val img = Paint(Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.dim; textSize = 11 * dp; textAlign = Paint.Align.CENTER }
    private val label = Paint(text).apply { textAlign = Paint.Align.LEFT }
    private val mark = Paint().apply { strokeWidth = 1.5f * dp }

    private fun clamp() {
        zoom = zoom.coerceIn(1f, Zoom.max(Radio.rate))
        pos = pos.coerceIn(0f, 1 - 1 / zoom)
        invalidate()
    }

    /** Масштаб с выбранной частотой в центре. */
    fun setZoom(slider: Int) {
        if (Radio.rate == 0L) { onZoom?.invoke(0); return }
        zoom = Zoom.fromSlider(slider.coerceIn(0, 100), Radio.rate)
        follow()
        onZoom?.invoke(slider.coerceIn(0, 100))
    }

    /** Держит выбранную частоту в центре: после смены закладки, шага или канала сканером. */
    fun follow() {
        if (Radio.rate > 0) pos = Zoom.centered(((Radio.freq - Radio.low).toDouble() / Radio.rate).toFloat(), zoom)
        clamp()
    }

    private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val x = d.focusX / width
            val at = pos + x / zoom
            zoom = (zoom * d.scaleFactor).coerceIn(1f, Zoom.max(Radio.rate))
            pos = at - x / zoom
            clamp()
            onZoom?.invoke(Zoom.toSlider(zoom, Radio.rate))
            return true
        }
    })
    private val touch = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { side = -1; return true }
        // после удержания GestureDetector протяжку не присылает, край ведёт onTouchEvent
        override fun onLongPress(e: MotionEvent) {
            side = edge(e.x)
            if (side < 0) return
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            pos += dx / width / zoom
            clamp()
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (Radio.rate == 0L) return false
            val q = if (Radio.ownStep > 0) Radio.ownStep.toLong() else if (Radio.mod == "wfm") 50000L else if (Radio.mod == "cw") minOf(50L, Radio.step) else Radio.step
            val f = Radio.low + ((pos + e.x / width / zoom) * Radio.rate).toDouble()
            onTune?.invoke((f / q).roundToInt() * q)
            performClick()
            return true
        }
    })

    /** Край фильтра под пальцем: 0 нижний, 1 верхний, -1 нет. Только когда канал виден крупно. */
    private fun edge(px: Float): Int {
        val c = Radio.client
        if (c?.ready != true || Radio.rate == 0L || Radio.foreign || Radio.mod == "wfm") return -1
        val near = 18 * dp
        val (lo, hi) = c.passband(Radio.mod)
        val k = width.toDouble() * zoom / Radio.rate
        fun x(f: Int) = (Radio.freq + f - Radio.low) * k - pos * zoom * width
        return if ((hi - lo) * k < near * 3) -1 else if (kotlin.math.abs(px - x(hi)) <= near) 1 else if (kotlin.math.abs(px - x(lo)) <= near) 0 else -1
    }

    private fun pull(px: Float) {
        val cl = Radio.client
        if (cl?.ready != true || Radio.rate == 0L || Radio.foreign || Radio.mod == "wfm") return
        val at = Radio.low + (pos + px.toDouble() / width / zoom) * Radio.rate - Radio.freq
        val old = cl.passband(Radio.mod)
        val cut = Filter.drag(old, Radio.mod, side, at, cl.limit)
        if (cut != old) onCut?.invoke(cut)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.pointerCount > 1) side = -1
        if (side >= 0) when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> pull(e.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> side = -1
        }
        pinch.onTouchEvent(e)
        if (!pinch.isInProgress) touch.onTouchEvent(e)
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private var epoch = 0
    fun add(fft: FloatArray) {
        if (fft.isEmpty()) return
        val f = Grid.shrink(fft)
        if (epoch != Radio.epoch) { epoch = Radio.epoch; bmp = null; follow() }
        if (drawn !== Radio.palette) { drawn = Radio.palette; bmp = null } // палитру сменили
        val b = bmp?.takeIf { it.width == f.size } ?: Bitmap.createBitmap(f.size, ROWS, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Radio.emptyColor); bmp = it; line = IntArray(f.size); row = 0
        }
        val pal = Radio.palette
        val lo = Radio.wfMin
        val span = (Radio.wfMax - lo).coerceAtLeast(1f)
        for (i in f.indices) {
            val v = ((f[i] - lo) / span).coerceIn(0f, 1f)
            line[i] = if (pal != null && pal.isNotEmpty()) pal[(v * (pal.size - 1)).toInt()] else Color.HSVToColor(floatArrayOf(240 * (1 - v), 1f, 0.2f + 0.8f * v))
        }
        row = if (row == 0) ROWS - 1 else row - 1
        b.setPixels(line, 0, f.size, 0, row, f.size, 1)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Radio.emptyColor)
        val w = width
        val top = scaleH.toInt()
        mark.color = colors.bg
        c.drawRect(0f, 0f, w.toFloat(), scaleH, mark)
        val h = height - top
        bmp?.let { b ->
            // целые столбцы с запасом, а точное положение задаёт dst: при крупном масштабе важна доля столбца
            val left = pos * b.width
            val px = w * zoom / b.width
            val l = (left.toInt() - 1).coerceAtLeast(0)
            val r = ((pos + 1 / zoom) * b.width).toInt().plus(2).coerceAtMost(b.width)
            val x0 = (l - left) * px
            val x1 = (r - left) * px
            val split = (top + h * (ROWS - row) / ROWS).toFloat()
            src.set(l, row, r, ROWS); dst.set(x0, top.toFloat(), x1, split); c.drawBitmap(b, src, dst, img)
            if (row > 0) { src.set(l, 0, r, row); dst.set(x0, split, x1, height.toFloat()); c.drawBitmap(b, src, dst, img) }
        }
        if (Radio.rate == 0L) return
        val lo = Radio.low + (pos * Radio.rate).toDouble()
        val vis = Radio.rate / zoom.toDouble()
        fun x(f: Double) = ((f - lo) / vis * w).toFloat()
        val tick = longArrayOf(1000, 2000, 5000, 12500, 25000, 50000, 100000, 200000, 500000, 1000000, 2000000, 5000000).first { it / vis * w > 58 * dp || it == 5000000L }
        var t = (Math.floorDiv(lo.toLong(), tick) + 1) * tick
        while (t < lo + vis) {
            c.drawText(String.format(java.util.Locale.US, if (tick == 12500L) "%.4f" else if (tick < 100000) "%.3f" else "%.1f", t / 1e6), x(t.toDouble()), 14 * dp, text)
            t += tick
        }
        for ((a, z, name) in Plan.within(lo, lo + vis)) {
            val l = x(a); val r = x(z)
            mark.color = colors.accent and 0xFFFFFF or (0x40 shl 24)
            c.drawRect(l, 20 * dp, r - dp, 20 * dp + planH, mark)
            if (r - l > text.measureText(name) + 6 * dp) c.drawText(name, (l + r) / 2, 30 * dp, text)
        }
        mark.color = colors.accent
        Radio.bookmarks.forEach { b -> x(b.freq.toDouble()).let { c.drawLine(it, scaleH - 5 * dp, it, scaleH, mark) } }
        val fx = x(Radio.freq.toDouble())
        val (low, high) = Radio.client?.passband(Radio.mod) ?: (-4000 to 4000)
        val from = x(Radio.freq + low.toDouble()); val to = maxOf(x(Radio.freq + high.toDouble()), from + 2 * dp)
        val edge = Look.ink(Radio.emptyColor) and 0xFFFFFF
        val wide = to - from > 24 * dp // крупно: не заслонять сигнал заливкой, показать границы канала
        mark.color = (if (wide) 0x14 else 0x55) shl 24 or edge
        c.drawRect(from, scaleH, to, height.toFloat(), mark)
        if (wide) {
            mark.color = 0xAA shl 24 or edge
            for (e in floatArrayOf(from, to)) c.drawLine(e, scaleH, e, height.toFloat(), mark)
        }
        mark.color = colors.marker
        c.drawLine(fx, scaleH, fx, height.toFloat(), mark)
        // подписи закладок поверх водопада, выбранная важнее
        val seen = Radio.bookmarks.filter { Radio.inGroup(it) && x(it.freq.toDouble()) in 0f..w.toFloat() }.sortedByDescending { it.freq == Radio.freq }.take(60)
        val names = seen.map { if (it.name.length > 18) it.name.take(17) + "…" else it.name }
        val rowH = 15 * dp
        for (l in Labels.place(seen.indices.map { x(seen[it].freq.toDouble()) to text.measureText(names[it]) }, w.toFloat(), fx, dp)) {
            val y = scaleH + 2 * dp + l.row * rowH
            mark.color = colors.panel and 0xFFFFFF or (0xCC shl 24)
            c.drawRect(l.x - 2 * dp, y, l.x + text.measureText(names[l.i]) + 2 * dp, y + rowH - dp, mark)
            label.color = if (seen[l.i].freq == Radio.freq) colors.accent else if (Look.contrast(colors.text, colors.panel) >= 3) colors.text else Look.ink(colors.panel)
            c.drawText(names[l.i], l.x, y + 11 * dp, label)
        }
    }

    private companion object { const val ROWS = 160 }
}
