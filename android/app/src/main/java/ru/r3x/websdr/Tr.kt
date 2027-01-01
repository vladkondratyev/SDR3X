package ru.r3x.websdr

import android.app.Application
import android.content.Context
import android.content.Intent

/** Язык интерфейса. Ключ словаря: сама русская строка, {} на месте подстановок. Словарь: i18n/en.tsv, общий с PWA. */
object Tr {
    /** ru, en или пусто: как в системе. */
    var en = false
    private val dict by lazy {
        Tr::class.java.getResourceAsStream("/en.tsv")!!.reader().readLines().filter { it.isNotEmpty() }.associate { l -> l.split('\t').let { it[0].replace("\\n", "\n") to it[1].replace("\\n", "\n") } }
    }
    private val METERS = Regex("(\\d+) (м|см)( вещание)?")

    fun find(k: String): String? = dict[k] ?: METERS.matchEntire(k)?.destructured?.let { (n, u, b) -> n + (if (u == "м") " m" else " cm") + if (b.isEmpty()) "" else " broadcast" }

    fun load(c: Context) {
        val own = Prefs(c).lang
        val l = c.resources.configuration.locales
        en = if (own.isEmpty()) (0 until l.size()).none { l[it].language == "ru" } else own == "en"
    }

    /** Надписи успели попасть в объекты программы, поэтому её проще открыть заново. */
    fun restart(c: Context) {
        c.startActivity(Intent.makeRestartActivityTask(c.packageManager.getLaunchIntentForPackage(c.packageName)!!.component))
        Runtime.getRuntime().exit(0)
    }
}

fun tr(s: String, vararg v: Any?): String {
    val t = if (Tr.en) Tr.find(s) ?: s else s
    if (v.isEmpty()) return t
    val p = t.split("{}")
    return buildString { p.forEachIndexed { i, x -> append(x); if (i < p.size - 1) append(v.getOrNull(i)) } }
}

class App : Application() {
    override fun onCreate() { super.onCreate(); Tr.load(this); Lan.init(this) }
}
