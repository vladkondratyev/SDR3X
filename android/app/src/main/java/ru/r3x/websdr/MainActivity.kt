package ru.r3x.websdr

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var freq: TextView
    private lateinit var name: TextView
    private lateinit var modes: RadioGroup
    private lateinit var smeter: ProgressBar
    private lateinit var smeterText: TextView
    private lateinit var sql: SeekBar
    private lateinit var sqlText: TextView
    private lateinit var waterfall: WaterfallView
    private lateinit var play: Button
    private lateinit var scan: Button
    private lateinit var digi: Button
    private lateinit var list: ListView
    private var heard: List<Decoded> = emptyList()
    private val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
    private lateinit var band: Button
    private lateinit var source: TextView
    private var shown: List<Bookmark> = emptyList()
    private var shownFreq = -1L
    private var shownEpoch = -1
    private var look = ""
    private val colors by lazy { Look.scheme(this) }
    private val refresh: () -> Unit = { render() }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, v: View?, p: ViewGroup): View {
            val row = v ?: layoutInflater.inflate(R.layout.bookmark, p, false).also { Look.paint(it, colors) }
            val t = row.findViewById<TextView>(R.id.b_text)
            val b = shown[i]
            row.findViewById<CheckBox>(R.id.b_scan).apply {
                setOnCheckedChangeListener(null)
                isChecked = b.scan
                contentDescription = tr("Сканировать {}", b.name)
                setOnCheckedChangeListener { _, on -> Radio.setScan(this@MainActivity, b, on) }
            }
            val marks = (if (b.freq == Radio.priority) " ★" else "") + (if (b.alert) " 🔔" else "") +
                (Radio.snoozed(b.freq)?.let { tr(" · пропуск до ") + time(it) } ?: "")
            t.text = "${RadioService.mhz(b.freq)}   ${b.name}$marks"
            t.setTextColor(if (b.freq == Radio.freq) colors.accent else if (Radio.rate > 0 && !Radio.inBand(b.freq)) colors.dim else colors.text)
            return row
        }
    }

    /** Пока включён цифровой вид, вместо закладок список расшифровок. */
    private val heardAdapter = object : BaseAdapter() {
        override fun getCount() = heard.size.coerceAtLeast(1)
        override fun getItem(i: Int) = i
        override fun getItemId(i: Int) = i.toLong()
        override fun isEnabled(i: Int) = false
        override fun getView(i: Int, v: View?, p: ViewGroup): View {
            val row = v ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, p, false)
            val h = heard.getOrNull(i)
            val me = Place.parse(Prefs(this@MainActivity).place)
            row.findViewById<TextView>(android.R.id.text1).apply { setTextColor(colors.text); textSize = 16f; text = h?.head ?: tr("Жду сообщения…") }
            row.findViewById<TextView>(android.R.id.text2).apply {
                setTextColor(colors.dim)
                text = if (h == null) tr("FT8 приходит раз в 15 секунд, APRS реже") else (listOf(clock.format(Date(h.time))) + h.info + listOfNotNull(if (me != null && h.at != null) tr("{} км от вас", me.km(h.at)) else null)).joinToString(" · ")
            }
            return row
        }
    }

    private fun digiMenu() {
        val can = Radio.digis.keys.toList()
        when {
            Radio.status != Status.PLAYING -> toast(tr("Сначала включите приёмник"))
            Radio.source.kiwi -> toast(tr("На KiwiSDR расшифровка пока не поддерживается. Выберите приёмник OpenWebRX"))
            can.isEmpty() -> toast(tr("Этот приёмник не умеет FT8, APRS и DMR"))
            else -> {
                val keys = listOf("") + can
                AlertDialog.Builder(this).setTitle(tr("Цифровые виды"))
                    .setSingleChoiceItems(keys.map { Digi.KINDS[it]?.name ?: tr("Выключить") }.toTypedArray(), keys.indexOf(Radio.digi)) { d, i ->
                        d.dismiss()
                        val k = keys[i]
                        Radio.setDigi(this, k)
                        if (k == "dmr") toast(tr("Настройтесь на частоту DMR: звук и позывные появятся, когда кто-то говорит"))
                        else if (k.isNotEmpty() && Digi.KINDS.getValue(k).freqs.none(Radio::inBand)) toast(tr("Обычных частот {} в этой полосе нет, слушаю здесь", Digi.KINDS.getValue(k).name))
                    }.setNegativeButton(tr("Отмена"), null).show()
            }
        }
    }

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        look = Look.key(this)
        super.onCreate(s)
        Radio.load(this)
        setContentView(R.layout.main)
        status = findViewById(R.id.status)
        stats = findViewById(R.id.stats)
        freq = findViewById(R.id.freq)
        name = findViewById(R.id.name)
        modes = findViewById(R.id.modes)
        smeter = findViewById(R.id.smeter)
        smeterText = findViewById(R.id.smeterText)
        sql = findViewById(R.id.sql)
        sqlText = findViewById(R.id.sqlText)
        waterfall = findViewById(R.id.waterfall)
        play = findViewById(R.id.play)
        scan = findViewById(R.id.scan)
        digi = findViewById(R.id.digi)
        digi.setOnClickListener { digiMenu() }
        band = findViewById(R.id.band)
        band.setOnClickListener { bandMenu() }
        topBar()
        scan.setOnClickListener { toggleScan() }
        scan.setOnLongClickListener { if (Scanner.on) Scanner.skip(); Scanner.on }

        Radio.MODES.entries.forEachIndexed { i, (k, label) ->
            modes.addView(RadioButton(this).apply { id = i + 1; text = label; tag = k; setOnClickListener { go(Radio.freq, k) } })
        }
        findViewById<View>(R.id.down).setOnClickListener { go(Radio.nextStep(false)) }
        findViewById<View>(R.id.up).setOnClickListener { go(Radio.nextStep(true)) }
        freq.setOnClickListener { askFreq() }
        waterfall.onTune = { go(it) }
        val zoom = findViewById<SeekBar>(R.id.zoom)
        waterfall.onZoom = { if (zoom.progress != it) zoom.progress = it }
        zoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) { if (user) waterfall.setZoom(v) }
            override fun onStartTrackingTouch(b: SeekBar) {}
            override fun onStopTrackingTouch(b: SeekBar) {}
        })
        // к ближайшему шагу, чтобы после ползунка или щипка кнопки снова попадали на ровные ступени
        findViewById<View>(R.id.zoomIn).setOnClickListener { waterfall.setZoom((zoom.progress / Zoom.STEP + 1) * Zoom.STEP) }
        findViewById<View>(R.id.zoomOut).setOnClickListener { waterfall.setZoom((zoom.progress - 1).coerceAtLeast(0) / Zoom.STEP * Zoom.STEP) }
        findViewById<View>(R.id.zoomAll).setOnClickListener { waterfall.setZoom(0) }
        list = findViewById(R.id.bookmarks)
        list.let {
            it.adapter = adapter
            it.setOnItemLongClickListener { _, _, i, _ -> if (it.adapter === adapter) bookmarkMenu(shown[i]); true }
            it.setOnItemClickListener { _, _, i, _ -> if (it.adapter === adapter) go(shown[i].freq, shown[i].mod) }
        }
        sql.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, v: Int, user: Boolean) { sqlText.text = sqlLabel(toDb(v)) }
            override fun onStartTrackingTouch(b: SeekBar) {}
            override fun onStopTrackingTouch(b: SeekBar) {
                Radio.applySquelch(this@MainActivity, toDb(b.progress))
                if (Radio.squelch != Radio.SQL_OFF && Scanner.belowNoise) toast(tr("Порог ниже шума ({} дБ), шипение останется. Нажмите «Авто»", Scanner.noise.roundToInt()))
            }
        })
        findViewById<View>(R.id.sqlAuto).setOnClickListener {
            if (Scanner.noise.isNaN()) toast(if (Radio.active) tr("Подождите пару секунд, измеряю шум") else tr("Сначала включите приёмник"))
            else Radio.applySquelch(this, Scanner.autoSquelch)
        }
        play.setOnClickListener { if (Radio.source == Source.NONE) pick() else RadioService.send(this, if (Radio.active) RadioService.STOP else RadioService.PLAY) }

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        Look.paint(this)
        val p = Prefs(this)
        if (Radio.source == Source.NONE) {} // справочник пуст: приёмник выбирают кнопкой «Слушать» или в списке
        else if (!p.configured) startActivity(Intent(this, SourceActivity::class.java).putExtra(SourceActivity.ID, Radio.source.id))
        else if (s == null && p.autoplay && !Radio.active) RadioService.send(this, RadioService.PLAY)
        fromAlert(intent)
        if (s == null) Updater.check(this)
    }

    override fun onStart() {
        super.onStart()
        if (look != Look.key(this)) { recreate(); return }
        Radio.listeners += refresh
        Radio.onFft = waterfall::add
        Monitor.screenVisible = true
        render()
    }

    override fun onStop() {
        Radio.listeners -= refresh
        Radio.onFft = null
        Monitor.screenVisible = false
        super.onStop()
    }

    // положение ползунка 0 = выключен, 1..100 = шкала S-метра
    private fun toDb(v: Int) = if (v == 0) Radio.SQL_OFF else v + Radio.base
    private fun sqlLabel(db: Int) = if (db == Radio.SQL_OFF) tr("SQ выкл") else tr("SQ {} дБ", db)

    private fun go(f: Long, m: String? = null) { if (m != null) Radio.digi = ""; Bands.go(this, f, m); render() }

    /** Верхняя строка: логотип и выпадающий список источников. */
    private fun topBar() {
        val dp = resources.displayMetrics.density
        val panel = colors.panel
        val fill = colors.bg
        val line = colors.button
        source = TextView(this).apply {
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            setTextColor(if (Look.contrast(colors.text, panel) >= 3) colors.text else Look.ink(panel))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(fill); cornerRadius = 8 * dp; setStroke(dp.toInt().coerceAtLeast(1), line) }
            if (Look.contrast(colors.text, colors.bg) >= 3) setTextColor(colors.text)
            setCompoundDrawablesWithIntrinsicBounds(null, null, getDrawable(android.R.drawable.arrow_down_float)?.mutate()?.apply { setTint(colors.accent) }, null)
            setOnClickListener { sourceMenu() }
        }
        val row = android.widget.LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(android.widget.ImageView(context).apply { setImageDrawable(Look.logo(context)); contentDescription = getString(R.string.app_name) },
                android.widget.LinearLayout.LayoutParams((109 * dp).toInt(), (22 * dp).toInt()))
            addView(source, android.widget.LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f).apply { marginStart = (14 * dp).toInt() })
        }
        actionBar?.apply {
            setDisplayShowTitleEnabled(false)
            setDisplayShowCustomEnabled(true)
            setCustomView(row, android.app.ActionBar.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun sourceMenu() = android.widget.PopupMenu(this, source).run {
        val all = Prefs(this@MainActivity).sources.sortedByDescending { it.fav }
        all.forEachIndexed { i, s -> menu.add(1, i, i, (if (s.fav) "★ " else "") + s.name).isChecked = s.id == Radio.source.id }
        menu.setGroupCheckable(1, true, true)
        menu.add(2, 1000, 1000, tr("Найти в открытой базе…"))
        menu.add(2, 1001, 1001, tr("Справочник источников…"))
        setOnMenuItemClickListener {
            when (it.itemId) {
                1000 -> startActivity(Intent(this@MainActivity, DirectoryActivity::class.java))
                1001 -> startActivity(Intent(this@MainActivity, SourcesActivity::class.java))
                else -> if (all[it.itemId].id != Radio.source.id) { Radio.setSource(this@MainActivity, all[it.itemId].id); Prefs(this@MainActivity).configured = true }
            }
            true
        }
        show()
    }

    private fun bandMenu() = android.widget.PopupMenu(this, band).run {
        val all = Radio.profiles
        all.forEachIndexed { i, p -> menu.add(1, i, i, p.name).isChecked = p.id == Radio.profile }
        menu.setGroupCheckable(1, true, true)
        setOnMenuItemClickListener { all[it.itemId].let { p -> if (p.id != Radio.profile) Bands.select(this@MainActivity, p.id) }; true }
        show()
    }

    private fun scanMenu() {
        val steps = listOf(0) + Grid.STEPS
        AlertDialog.Builder(this).setTitle(tr("Что проверяет сканер"))
            .setSingleChoiceItems(steps.map { if (it == 0) tr("Отмеченные закладки") else tr("Все частоты, шаг {}", Grid.label(it)) }.toTypedArray(), steps.indexOf(Scanner.gridStep)) { d, i ->
                Prefs(this).scanStep = steps[i]
                Scanner.gridStep = steps[i]
                if (Scanner.on) { Scanner.stop(); Scanner.toggle(this)?.let(::toast) }
                d.dismiss()
            }.setNegativeButton(tr("Отмена"), null).show()
    }

    /** Ссылка открывает этот приёмник в SDR3X. Паролей в ней нет. */
    private fun share() {
        val s = Radio.source
        if (s == Source.NONE) { pick(); return }
        val text = s.name + (if (Radio.freq > 0) tr(", {} МГц {}", RadioService.mhz(Radio.freq), Radio.MODES[Radio.mod]) else "")
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text + "\n" + Bands.share(s, Radio.freq, Radio.mod)), tr("Поделиться")))
    }

    private fun pick() = startActivity(Intent(this, DirectoryActivity::class.java))

    private fun toggleScan() {
        if (Radio.source == Source.NONE) pick() else if (Prefs(this).configured) RadioService.send(this, RadioService.SCAN) else startActivity(Intent(this, SourceActivity::class.java).putExtra(SourceActivity.ID, Radio.source.id))
    }

    private fun time(t: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t))

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun askFreq() {
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "145.500"
        }
        val d = AlertDialog.Builder(this).setTitle(tr("Частота, МГц")).setView(e)
            .setPositiveButton(tr("Настроить")) { _, _ ->
                e.text.toString().replace(',', '.').toDoubleOrNull()?.let { go(Math.round(it * 1e6)) }
            }.setNegativeButton(tr("Отмена"), null).create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        e.requestFocus()
    }

    private fun render() {
        val r = Radio
        status.text = when {
            r.message.isNotEmpty() -> r.message
            Scanner.pending -> tr("Включаю сканер…")
            Scanner.on && Radio.squelch == Radio.SQL_OFF -> tr("Сканер: установите порог SQ")
            Scanner.on && Scanner.held != null -> tr("Сканер: сигнал на канале")
            Scanner.on -> tr("Сканер: слежу за {} ({})", if (Scanner.gridStep > 0) tr("частотами") else tr("каналами"), Scanner.channels().size)
            r.status == Status.PLAYING -> tr("В эфире") +
                if (r.sleepAt > 0) tr(" · до {}", time(r.sleepAt)) else ""
            r.source == Source.NONE -> tr("Нажмите «Слушать», чтобы выбрать приёмник")
            else -> tr("Остановлено")
        }
        status.setTextColor(if (r.status == Status.PLAYING) colors.accent else colors.dim)
        if (r.status == Status.ERROR) status.setTextColor(Look.color(this, R.attr.bad))
        stats.text = if (r.status != Status.PLAYING) "" else listOfNotNull(if (r.source.kiwi) tr("KiwiSDR · мест {}", r.maxClients) else tr("слушателей {} из {}", r.clients, r.maxClients),
            r.cpu.takeIf { !it.isNaN() }?.let { tr("ЦП {}%", (it * 100).roundToInt()) },
            r.temp.takeIf { !it.isNaN() }?.let { "${it.roundToInt()} °C" }).joinToString(" · ")
        // Pi 3 сам снижает частоту при 80 °C
        stats.setTextColor(if (r.cpu >= 0.9f || r.temp >= 75f) Look.color(this, R.attr.warn) else colors.dim)
        source.text = r.source.name
        source.contentDescription = tr("Источник SDR: {}", r.source.name)
        band.visibility = if (r.profiles.size > 1) View.VISIBLE else View.GONE
        band.text = (r.profiles.firstOrNull { it.id == r.profile }?.name ?: tr("Диапазон")) + "  ▾"
        freq.text = RadioService.mhz(r.freq)
        name.text = r.current()?.name ?: tr("МГц")
        modes.check(r.MODES.keys.indexOf(r.mod) + 1)
        smeter.progress = if (r.smeter.isNaN()) 0 else (r.smeter - r.base).toInt().coerceIn(0, 100)
        smeterText.text = if (r.smeter.isNaN()) "—" else tr("{} дБ", r.smeter.roundToInt())
        if (!sql.isPressed) {
            sql.progress = if (r.squelch == Radio.SQL_OFF) 0 else r.squelch - r.base
            sqlText.text = sqlLabel(r.squelch)
        }
        play.text = if (r.active) tr("Стоп") else tr("Слушать")
        digi.text = Digi.KINDS[r.digi]?.name ?: tr("Цифра")
        digi.setTextColor(if (r.digi.isEmpty()) Look.ink(colors.button) else colors.accent)
        val want = if (r.digi.isEmpty()) adapter else heardAdapter
        if (list.adapter !== want) { heard = r.heard; list.adapter = want }
        else if (heard !== r.heard) { heard = r.heard; heardAdapter.notifyDataSetChanged() }
        scan.text = if (Scanner.on) tr("Стоп сканер") else tr("Сканер")
        if (shown !== r.bookmarks || shownFreq != r.freq || shownEpoch != r.epoch) {
            shownEpoch = r.epoch
            if (shownFreq != r.freq) waterfall.follow() else waterfall.invalidate()
            shown = r.bookmarks; shownFreq = r.freq
            adapter.notifyDataSetChanged()
        }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); fromAlert(i) }

    /** Открыли из плитки или из уведомления о сигнале. */
    private fun fromAlert(i: Intent) {
        if (i.getBooleanExtra(START, false)) {
            i.removeExtra(START)
            if (Prefs(this).configured && !Radio.active) RadioService.send(this, RadioService.PLAY)
        }
        val f = i.getLongExtra(TUNE, 0)
        if (f <= 0) return
        i.removeExtra(TUNE)
        Radio.tune(this, f, i.getStringExtra(MOD) ?: "nfm")
        if (!Radio.active) RadioService.send(this, RadioService.PLAY)
    }

    private fun bookmarkMenu(b: Bookmark) {
        val acts = ArrayList<Pair<String, () -> Unit>>()
        if (Radio.snoozed(b.freq) == null) acts += tr("Пропускать в сканере 30 минут") to { Radio.setSnooze(b.freq, 30) }
        else acts += tr("Вернуть в сканер") to { Radio.setSnooze(b.freq, 0) }
        if (Radio.priority == b.freq) acts += tr("Снять приоритет") to { Radio.setPriority(this, 0) }
        else acts += tr("Сделать приоритетным") to { Radio.setPriority(this, b.freq) }
        if (b.alert) acts += tr("Не уведомлять о сигнале") to { Radio.setAlert(this, b, false) }
        else acts += tr("Уведомлять о сигнале") to { Radio.setAlert(this, b, true); toast(tr("Работает, пока приёмник включён")) }
        if (b.own) {
            acts += tr("Изменить закладку") to { editBookmark(b) }
            acts += tr("Удалить закладку") to {
                AlertDialog.Builder(this).setMessage(tr("Удалить закладку «{}»?", b.name)).setNegativeButton(tr("Отмена"), null)
                    .setPositiveButton(tr("Удалить")) { _, _ -> Radio.editOwn(this, b.freq, null, 0, "") }.show()
            }
        }
        AlertDialog.Builder(this).setTitle("${RadioService.mhz(b.freq)} ${b.name}").setItems(acts.map { it.first }.toTypedArray()) { _, k -> acts[k].second() }.show()
    }

    private fun editBookmark(b: Bookmark?) {
        val v = layoutInflater.inflate(R.layout.edit_bookmark, null).also(Look::translate)
        val n = v.findViewById<EditText>(R.id.e_name)
        val f = v.findViewById<EditText>(R.id.e_freq)
        val m = v.findViewById<Spinner>(R.id.e_mod)
        val keys = Radio.MODES.keys.toList()
        m.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Radio.MODES.values.toList())
        n.setText(b?.name ?: "")
        val hz = b?.freq ?: Radio.freq
        f.setText(if (hz > 0) RadioService.mhz(hz) else "")
        m.setSelection(keys.indexOf(b?.mod ?: Radio.mod).coerceAtLeast(0))
        val d = AlertDialog.Builder(this).setTitle(if (b == null) tr("Новая закладка") else tr("Закладка")).setView(v)
            .setPositiveButton(tr("Сохранить"), null).setNegativeButton(tr("Отмена"), null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = n.text.toString().trim()
            val freq = f.text.toString().replace(',', '.').toDoubleOrNull()?.let { Math.round(it * 1e6) } ?: 0
            if (name.isEmpty()) n.error = tr("Введите название")
            else if (freq <= 0) f.error = tr("Введите частоту, например 145.500")
            else { Radio.editOwn(this, b?.freq, name, freq, keys[m.selectedItemPosition]); d.dismiss() }
        }
    }

    override fun onCreateOptionsMenu(m: Menu): Boolean { menuInflater.inflate(R.menu.main, m); for (i in 0 until m.size()) m.getItem(i).let { it.title = tr(it.title.toString()) }; m.findItem(R.id.m_update).title = tr("Обновление · версия {}", Updater.name(this)); return true }

    override fun onOptionsItemSelected(i: MenuItem): Boolean {
        when (i.itemId) {
            R.id.m_sources -> startActivity(Intent(this, SourcesActivity::class.java))
            R.id.m_scan -> scanMenu()
            R.id.m_add -> editBookmark(null)
            R.id.m_share -> share()
            R.id.m_log -> startActivity(Intent(this, LogActivity::class.java))
            R.id.m_update -> Updater.show(this)
            R.id.m_github -> Updater.github(this)
            R.id.m_look -> startActivity(Intent(this, InterfaceActivity::class.java))
            R.id.m_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.m_web -> {
                // у приёмника ограниченное число мест, не занимаем два
                if (Radio.active) RadioService.send(this, RadioService.STOP)
                startActivity(Intent(this, WebActivity::class.java))
            }
            R.id.m_timer -> {
                if (!Radio.active) { toast(tr("Сначала включите приёмник")); return true }
                val v = intArrayOf(0, 15, 30, 60, 90)
                AlertDialog.Builder(this).setTitle(tr("Выключить через"))
                    .setItems(v.map { if (it == 0) tr("Не выключать") else tr("{} минут", it) }.toTypedArray()) { _, k -> RadioService.send(this, RadioService.SLEEP, v[k]) }
                    .show()
            }
            else -> return super.onOptionsItemSelected(i)
        }
        return true
    }

    companion object {
        const val TUNE = "tune"
        const val MOD = "mod"
        const val START = "start"
    }
}
