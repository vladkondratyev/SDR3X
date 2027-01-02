package ru.r3x.websdr

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import kotlin.concurrent.thread

/** Проверка новой версии: на сервере R3XED (папка /hdr/apk/ под паролем источника), а если его нет в справочнике, в выпусках на GitHub. Подпись APK проверяет сам Android. */
object Updater {
    data class Info(val code: Long, val name: String, val notes: String, val file: String, val sha256: String)

    fun parse(json: String): Info = JSONObject(json).run {
        Info(getLong("versionCode"), getString("versionName"), optString("notes_en").takeIf { Tr.en && it.isNotEmpty() } ?: optString("notes"), getString("file"), getString("sha256").lowercase())
    }.also { require(Regex("[A-Za-z0-9._-]+\\.apk").matches(it.file)) }

    /** Рядом с APK в каждом выпуске GitHub лежит такой же version.json. */
    private fun latest(c: Context): Info = get(Prefs(c), "version.json").decodeToString().let { j -> parse(j).also { Prefs(c).update = j } }

    /** Более новая версия, найденная прошлой проверкой. */
    fun found(c: Context): Info? = runCatching { parse(Prefs(c).update) }.getOrNull()?.takeIf { it.code > current(c) }
    fun update(a: Activity, i: Info) = install(a.applicationContext, a, i)

    /** GitHub отдаёт файлы через перенаправление; паролей в этих запросах нет. */
    private fun release(name: String): ByteArray = Net.http.newBuilder().followRedirects(true).readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
        .newCall(okhttp3.Request.Builder().url("$GITHUB/releases/latest/download/$name").build()).execute().use {
            if (!it.isSuccessful) throw IOException(if (it.code == 404) tr("На GitHub нет выпуска") else tr("GitHub ответил ошибкой {}", it.code))
            it.body!!.bytes()
        }

    private fun home(p: Prefs) = p.sources.firstOrNull { Net.parse(it.url)?.run { isHttps && host.endsWith(".qso-log.ru") } == true }

    private fun get(p: Prefs, name: String): ByteArray {
        val s = home(p) ?: return release(name)
        val u: HttpUrl = Net.parse(s.url)?.resolve("/hdr/apk/$name") ?: throw IOException(tr("Неверный адрес приёмника"))
        return Net.http.newCall(Net.request(u, s.user, s.pass)).execute().use {
            if (!it.isSuccessful) throw IOException(if (it.code == 404) tr("На этом сервере нет обновлений") else Net.explain(it.code, it.header("Location")))
            it.body!!.bytes()
        }
    }

    fun current(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }

    fun name(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?"

    /** Дата выпуска; менять вместе с versionName. */
    private val DATE = java.util.GregorianCalendar(2027, 0, 2).time
    fun version(c: Context) = tr("Версия {} · {}", name(c), java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, if (Tr.en) java.util.Locale.UK else java.util.Locale("ru")).format(DATE))

    /** Страница программы; ниже список изменений, менять при каждом выпуске. */
    const val GITHUB = "https://github.com/vladkondratyev/sdr3x"
    /** По версиям, новые сверху. То же в PWA: look.js. */
    val NEWS = listOf(
        "2.4.2" to listOf(tr("Группы закладок: список и сканер по выбранной группе"), tr("Свой шаг настройки рядом с частотой, для каждого диапазона отдельно"), tr("Громкость, выравнивание станций, запас звука: меню, «Настройки». «Без звука» на главном экране"), tr("Журнал: поиск, период, выгрузка в таблицу и активность по часам"), tr("Экран можно не гасить во время приёма: меню, «Настройки»"), tr("На коротких волнах FM больше не остаётся после УКВ: на 7 МГц сразу LSB")),
        "2.3.3" to listOf(tr("Синхронизация по Wi-Fi: закладки и источники обмениваются между вашими устройствами. Есть в программах для Android и компьютера"), tr("Нижняя панель со значками, версия и дата внизу меню"), tr("Тёмная и светлая темы теперь голубые. Выбранные вами цвета не меняются")),
        "2.3.2" to listOf(tr("В сканере по шагу кнопка «Исключить»: частота больше не мешает, сканер идёт дальше"), tr("В сканере по закладкам «Пропустить» убирает канал на 30 минут"), tr("Исключённые частоты можно вернуть в меню «Приём»"), tr("Настройки и интерфейс вынесены в главное меню")),
        "2.3.1" to listOf(tr("Фильтр не сбивается, когда двигают водопад: край полосы берут удержанием"), tr("Обычная ширина FM теперь 10 кГц"), tr("Морзе читается и в FM: включите CW и нажмите FM"), tr("Меню по разделам, внизу что нового и обновление")),
        "2.3" to listOf(tr("Удержание − или + у частоты: перестройка идёт сама"), tr("Ссылка на сайт приёмника в строке состояния")),
        "2.2" to listOf(tr("Расшифровка морзе: раздел «Цифра/CW», на любом приёмнике"), tr("Ширина фильтра: кнопками или за край полосы на водопаде"), tr("Подавление шума NR: считает сам приёмник"), tr("Широкая FM (WFM): радиостанции 88–108 МГц"), tr("Первый запуск: три ближайших приёмника на выбор")),
        "2.1" to listOf(tr("FT8, FT4, APRS и DMR: расшифровывает сам приёмник OpenWebRX"), tr("Английский язык: выбирается сам, сменить можно в меню")),
        "2.0" to listOf(tr("Приёмники KiwiSDR"), tr("В базе видно, какие приёмники работают и на каких диапазонах"), tr("Избранное, ссылка на приёмник и частоту, экспорт и импорт"), tr("Полноэкранный вид на компьютере и сборка для Raspberry Pi")),
        "1.9" to listOf(tr("Карта приёмников"), tr("Программа для Windows, macOS и Linux")),
        "1.8" to listOf(tr("Своё место и расстояние до приёмников")),
        "1.6" to listOf(tr("Справочник источников и открытая база приёмников"), tr("Переключение диапазонов и сканер по всем частотам")))

    private fun history() = android.text.SpannableStringBuilder().apply {
        for ((v, l) in NEWS) {
            val at = length; append(tr("Версия {}", v))
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, length, 0); setSpan(android.text.style.RelativeSizeSpan(1.1f), at, length, 0)
            l.forEach { append("\n• ").append(it) }; append("\n\n")
        }
    }.trimEnd()

    /** Что в найденном обновлении, иначе что нового в этой версии. */
    fun news(a: Activity) {
        val i = found(a)
        AlertDialog.Builder(a).setTitle(if (i != null) tr("Доступна версия {}", i.name) else tr("Что нового"))
            .setMessage(i?.notes ?: history()).setPositiveButton(tr("Закрыть"), null).show()
    }

    fun github(a: Activity) { runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(GITHUB))) }.onFailure { toast(a, GITHUB) } }

    /** Версия и список изменений видны сразу, ответ сервера дописывается, когда придёт. */
    fun show(a: Activity) {
        val mine = tr("Что нового в {}:\n", name(a)) + NEWS.joinToString("\n") { "• $it" }
        val d = AlertDialog.Builder(a).setTitle(tr("Версия {}", name(a))).setMessage(tr("Проверяю обновление…\n\n{}", mine))
            .setNegativeButton(tr("Закрыть"), null).setPositiveButton(tr("Обновить"), null)
            .setNeutralButton("GitHub") { _, _ -> github(a) }.show()
        val go = d.getButton(AlertDialog.BUTTON_POSITIVE).apply { visibility = android.view.View.GONE }
        thread {
            val r = runCatching { latest(a) }.recoverCatching { latest(a) } // первое соединение иногда обрывается
            a.runOnUiThread {
                if (a.isDestroyed || !d.isShowing) return@runOnUiThread
                val i = r.getOrNull()
                when {
                    i == null -> d.setMessage(tr("Не удалось проверить: {}\n\n{}", r.exceptionOrNull()?.message ?: tr("нет связи"), mine))
                    i.code <= current(a) -> d.setMessage(tr("Это последняя версия.\n\n{}", mine))
                    else -> {
                        d.setMessage(tr("Доступна версия {}:\n{}\n\n{}", i.name, i.notes, mine))
                        go.visibility = android.view.View.VISIBLE
                        go.setOnClickListener { d.dismiss(); install(a.applicationContext, a, i) }
                    }
                }
            }
        }
    }

    /** Тихая проверка не чаще раза в сутки. */
    fun check(a: Activity) {
        val p = Prefs(a)
        val now = System.currentTimeMillis()
        if (!p.configured || now - p.updateChecked < 86400000L) return
        thread {
            val r = runCatching { latest(a) }
            if (r.isSuccess) p.updateChecked = now
            a.runOnUiThread {
                if (a.isDestroyed || a.isFinishing) return@runOnUiThread
                val i = r.getOrNull() ?: return@runOnUiThread
                if (i.code > current(a)) AlertDialog.Builder(a).setTitle(tr("Доступна версия {}", i.name)).setMessage(tr("У вас {}.\n\n{}", name(a), i.notes)).setNegativeButton(tr("Позже"), null)
                    .setPositiveButton(tr("Обновить")) { _, _ -> install(a.applicationContext, a, i) }.show()
            }
        }
    }

    private fun install(c: Context, a: Activity, i: Info) {
        toast(c, tr("Скачиваю…"))
        thread {
            runCatching {
                val apk = get(Prefs(c), i.file)
                val sum = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
                if (sum != i.sha256) throw IOException(tr("Файл обновления повреждён"))
                val pi = c.packageManager.packageInstaller
                val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(c.packageName) })
                pi.openSession(id).use { s ->
                    s.openWrite("app", 0, apk.size.toLong()).use { it.write(apk); s.fsync(it) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    s.commit(PendingIntent.getBroadcast(c, 0, Intent(c, InstallReceiver::class.java), flags).intentSender)
                }
            }.onFailure { e -> a.runOnUiThread { toast(c, e.message ?: tr("Не удалось обновить")) } }
        }
    }

    fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()
}

/** Ответ установщика: показать системное окно подтверждения или ошибку. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val ask = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_INTENT)
                ask?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> Updater.toast(c, tr("Не удалось установить: {}", i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)))
        }
    }
}
