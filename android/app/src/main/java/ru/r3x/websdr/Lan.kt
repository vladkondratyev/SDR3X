package ru.r3x.websdr

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Обмен по Wi-Fi, пока программа на экране. */
object Lan {
    lateinit var sync: LanSync; private set
    private val ui = Handler(Looper.getMainLooper())
    var screen: (() -> Unit)? = null

    fun init(app: Application) {
        Prefs(app).lanTouch()
        sync = LanSync(File(app.filesDir, "lan.json"), Build.MODEL ?: "Android", { theirs -> exchange(app, theirs) }, { ui.post { screen?.invoke() } })
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var n = 0
            override fun onActivityStarted(a: Activity) { if (n++ == 0) net { sync.start() } }
            override fun onActivityStopped(a: Activity) { if (--n == 0) net { sync.stop() } }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Сеть и файл ключа не в главном потоке, но строго по очереди. */
    fun net(f: () -> Unit) = io.execute { runCatching(f) }

    fun changed() { if (::sync.isInitialized) sync.changed() }

    /** Данные меняет только главный поток, как и весь остальной код программы. */
    private fun exchange(app: Application, theirs: List<LanItem>?): LanResult {
        val done = CompletableFuture<LanResult>()
        ui.post {
            runCatching {
                val p = Prefs(app)
                val (r, src) = p.lanExchange(theirs)
                if (r.got + r.gone > 0) { if (src) apply(app, p) else { Radio.load(app); Radio.loadBookmarks(app); Radio.changed() } }
                r
            }.fold(done::complete, done::completeExceptionally)
        }
        return done.get(20, TimeUnit.SECONDS)
    }

    /** Источники пришли или пропали. Играющий приёмник не трогаем, если он остался. */
    fun apply(app: android.content.Context, p: Prefs) {
        Radio.load(app)
        val all = p.sources
        p.configured = all.isNotEmpty() && (p.configured || Radio.source == Source.NONE)
        val now = all.firstOrNull { it.id == Radio.source.id }
        if (now == null || now.type != Radio.source.type) {
            if (now == null && Radio.active) RadioService.send(app, RadioService.STOP)
            Radio.setSource(app, now?.id ?: all.firstOrNull()?.id ?: "")
        } else Radio.renamed(app, now)
    }
}

/** «Синхронизация по Wi-Fi»: свои устройства, добавление с проверкой кода и что сейчас открыто. */
class LanActivity : Activity() {
    private lateinit var box: LinearLayout
    private val colors by lazy { Look.scheme(this) }
    private val lan get() = Lan.sync
    private val dp get() = resources.displayMetrics.density
    private var shown: Any? = null

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        super.onCreate(s)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = (16 * dp).toInt(); setPadding(p, p / 2, p, p * 2) }
        setContentView(FrameLayout(this).apply { addView(ScrollView(context).apply { addView(box) }) })
        Look.paint(this)
    }
    override fun onStart() { super.onStart(); Lan.screen = ::draw; Lan.net { lan.window(true) }; shown = null; draw() }
    override fun onStop() { Lan.screen = null; Lan.net { lan.window(false) }; super.onStop() }

    private fun add(v: View, top: Int = 0) = box.addView(v, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() })
    private fun text(t: String, size: Float = 16f, color: Int = colors.text, top: Int = 4, bold: Boolean = false) = add(TextView(this).apply { text = t; textSize = size; setTextColor(color); if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD }, top)
    private fun head(t: String) = text(t, 17f, colors.accent, 20, true)
    private fun note(t: String) = text(t, 14f, colors.dim)
    private fun button(t: String, main: Boolean = false, top: Int = 8, click: () -> Unit) = add(Button(this).apply {
        text = t; isAllCaps = false; textSize = 16f; minimumHeight = (52 * dp).toInt(); setOnClickListener { click() }
        backgroundTintList = android.content.res.ColorStateList.valueOf(if (main) colors.accent else colors.button); setTextColor(Look.ink(if (main) colors.accent else colors.button))
    }, top)

    private fun draw() {
        val s = lan.state; val gone = Prefs(this).lanGone
        if (shown == s to gone) return
        shown = s to gone
        box.removeAllViews()
        note(tr("Закладки и источники ваших устройств обмениваются напрямую, пока они в одной сети. Без интернета и облака. Логины, пароли и ключи не передаются."))
        val n = s.net
        if (n == null) text(tr("Нет домашней сети: подключитесь к Wi-Fi или кабелем к роутеру"), top = 16)
        else if (!s.allowed) {
            head(tr("Это ваша сеть?")); text(n.subnet, 20f)
            note(tr("Порт закрыт. Разрешайте только домашнюю сеть, а не сеть кафе, гостиницы или работы."))
            button(tr("Это моя сеть"), true) { Lan.net { lan.allow(true) } }
        } else {
            pair(s, n)
            if (s.pair == null || s.pair.step == "done") {
                devices(s)
                if (s.peers.isNotEmpty()) {
                    add(Switch(this).apply {
                        text = tr("Обмениваться автоматически"); textSize = 17f; minHeight = (48 * dp).toInt(); isChecked = s.auto; setOnCheckedChangeListener { _, on -> Lan.net { lan.setAuto(on) } }
                        setTextColor(colors.text); val c = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(colors.accent, colors.dim)); thumbTintList = c; trackTintList = c
                    }, 16)
                    note(tr("Работает, пока программа открыта на обоих устройствах. Если выключено, обмен идёт по кнопке, когда это окно открыто на обоих."))
                }
            }
        }
        if (gone > 0) {
            head(tr("Удалено обменом: {}", gone)); note(tr("Эти записи удалили на другом устройстве. Если вернуть, они появятся и там."))
            button(tr("Вернуть")) { val p = Prefs(this); val k = p.lanRestore(); Lan.apply(this, p); Toast.makeText(this, tr("Возвращено: {}", k), Toast.LENGTH_SHORT).show(); draw() }
            button(tr("Не возвращать")) { Prefs(this).lanForget(); draw() }
        }
        head(tr("Что сейчас открыто"))
        note(if (s.open && n != null) tr("TCP {} на адресе {}: обмен, зашифрован (TLS)", s.port, n.address) else s.problem.ifEmpty { tr("Порт закрыт") })
        note(if (s.peers.isEmpty()) tr("Войти не может никто: нет добавленных устройств") else tr("Войти могут только ваши устройства, по их ключам"))
        note(tr("Сеть не сканируется: программа обращается только к адресам ваших устройств"))
        if (n != null && s.allowed) button(tr("Не включать в этой сети")) { Lan.net { lan.allow(false) } }
        if (s.visits.isNotEmpty()) { head(tr("Кого не пустили")); val f = SimpleDateFormat("HH:mm", Locale.US); s.visits.take(5).forEach { note("${f.format(Date(it.at))} · ${it.address}${if (it.who.isEmpty()) "" else " · " + it.who} · ${it.text}") } }
    }

    private fun devices(s: LanState) {
        head(tr("Мои устройства"))
        if (s.peers.isEmpty()) note(tr("Пока ни одного. Откройте это окно на обоих устройствах: одно покажет адрес, на другом его введите."))
        val f = SimpleDateFormat("dd.MM HH:mm", Locale.US)
        for (p in s.peers) {
            text(p.name, 18f, top = 10, bold = true)
            text(if (s.busy == p.print) tr("Обмен…") else if (p.text.isEmpty()) tr("Обмена ещё не было") else (if (p.ok && p.at > 0) f.format(Date(p.at)) + " · " else "") + p.text, 14f, if (p.ok) colors.dim else Look.color(this, R.attr.warn))
            button(tr("Обменяться сейчас"), true) { Lan.net { lan.syncNow(p.print) } }
            button(tr("Отозвать доступ")) {
                AlertDialog.Builder(this).setMessage(tr("Отозвать доступ у «{}»? Закладки и источники останутся на обоих устройствах.", p.name)).setNegativeButton(tr("Отмена"), null).setPositiveButton(tr("Отозвать доступ")) { _, _ -> Lan.net { lan.revoke(p.print) } }.show()
            }
        }
        head(tr("Добавить устройство"))
        button(tr("Показать адрес")) { Lan.net { lan.waitDevice() } }
        button(tr("Ввести адрес")) { ask() }
    }

    private fun pair(s: LanState, n: LanNet) {
        val p = s.pair ?: return
        when (p.step) {
            "wait" -> { head(tr("Адрес этого устройства")); text(if (s.port == LanSync.PORT) n.address else "${n.address}:${s.port}", 30f, bold = true); note(tr("На другом устройстве откройте «Синхронизация по Wi-Fi», нажмите «Ввести адрес» и введите этот адрес. Жду 5 минут.")); button(tr("Отмена")) { Lan.net { lan.cancelPair() } } }
            "connect" -> { text(tr("Соединяюсь…"), 18f, top = 20); button(tr("Отмена")) { Lan.net { lan.cancelPair() } } }
            "compare" -> {
                head(tr("Это ваше устройство?")); text(p.name, 18f); text(p.code.take(3) + " " + p.code.drop(3), 42f, bold = true)
                if (p.answered) text(tr("Теперь подтвердите на другом устройстве…"), 18f, top = 12)
                else {
                    note(tr("Сравните код с экраном другого устройства. Если цифры разные, нажмите «Нет»: между устройствами кто-то посторонний."))
                    button(tr("Коды совпадают"), true) { Lan.net { lan.answerPair(true) } }; button(tr("Нет")) { Lan.net { lan.answerPair(false) } }
                }
            }
            "done" -> text(tr("«{}» добавлено. Первый обмен начнётся сам.", p.name), 17f, colors.accent, 16)
            "fail" -> { text(p.text, 17f, Look.color(this, R.attr.warn), 16); button(tr("Понятно")) { Lan.net { lan.cancelPair() } } }
        }
    }

    private fun ask() {
        val e = EditText(this).apply { hint = "192.168.0.20"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_URI; setSingleLine() }
        AlertDialog.Builder(this).setTitle(tr("Адрес с экрана другого устройства")).setView(FrameLayout(this).apply { val p = (20 * dp).toInt(); setPadding(p, 0, p, 0); addView(e) })
            .setNegativeButton(tr("Отмена"), null).setPositiveButton(tr("Соединиться")) { _, _ -> e.text.toString().let { t -> Lan.net { lan.pairWith(t) } } }.show()
        e.requestFocus()
    }
}
