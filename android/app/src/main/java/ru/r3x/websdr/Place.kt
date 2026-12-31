package ru.r3x.websdr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Точка на карте. Правила без Android; то же в PWA: core.js. */
data class Place(val lat: Double, val lon: Double) {
    fun km(o: Place): Int {
        val r = PI / 180
        val h = sin((o.lat - lat) * r / 2).pow(2) + cos(lat * r) * cos(o.lat * r) * sin((o.lon - lon) * r / 2).pow(2)
        return (12742 * asin(sqrt(h))).roundToInt()
    }

    /** QTH-локатор из 6 знаков, квадрат примерно 5 на 5 км. */
    val locator: String get() {
        val v = listOf((lon + 180).coerceIn(0.0, 359.9999) / 2, (lat + 90).coerceIn(0.0, 179.9999))
        return v.joinToString("") { ('A' + (it / 10).toInt()).toString() } + v.joinToString("") { (it % 10).toInt().toString() } + v.joinToString("") { ('a' + (it % 1 * 24).toInt()).toString() }
    }

    companion object {
        private val QTH = Regex("[A-R]{2}\\d{2}([A-X]{2}(\\d{2})?)?")
        private val DOT = Regex("(-?\\d+(?:\\.\\d+)?)[\\s,;]+(-?\\d+(?:\\.\\d+)?)")
        private val COMMA = Regex("(-?\\d+,\\d+)[\\s;]+(-?\\d+,\\d+)")
        private val SIZE = listOf(10.0, 1.0, 1 / 24.0, 1 / 240.0)

        /** Локатор (4, 6 или 8 знаков) либо «широта, долгота». */
        fun parse(text: String): Place? {
            val t = text.trim().uppercase()
            if (QTH.matches(t)) {
                fun at(i: Int) = t[i] - (if (i % 4 < 2) 'A' else '0')
                val n = t.length / 2
                val lon = (0 until n).sumOf { at(it * 2) * SIZE[it] * 2 } + SIZE[n - 1] - 180
                val lat = (0 until n).sumOf { at(it * 2 + 1) * SIZE[it] } + SIZE[n - 1] / 2 - 90
                return Place(lat, lon)
            }
            val m = DOT.matchEntire(t) ?: COMMA.matchEntire(t) ?: return null
            val (a, b) = m.destructured.toList().map { it.replace(',', '.').toDouble() }
            return if (abs(a) <= 90 && abs(b) <= 180) Place(a, b) else null
        }
    }
}
