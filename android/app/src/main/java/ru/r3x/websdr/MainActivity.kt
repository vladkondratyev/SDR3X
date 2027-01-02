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
    private lateinit var flt: Button
    private lateinit var nr: Button
    private lateinit var first: View
    private lateinit var step: TextView
    private lateinit var mute: android.widget.ImageView
    private lateinit var group: Button
    private var awake = false
    private var all: List<Bookmark>? = null
    private var offered: String? = null
    private var cwShown: List<String>? = null
    private var catalog: List<Item> = emptyList()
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
            can.isEmpty() -> toast(tr("Подождите, приёмник запускается"))
            else -> {
                val keys = listOf("") + can
                AlertDialog.Builder(this).setTitle(tr("Цифра и CW"))
                    .setSingleChoiceItems(keys.map { if (it == "cw") tr("CW, морзе") else Digi.KINDS[it]?.name ?: tr("Выключить") }.toTypedArray(), keys.indexOf(Radio.digi)) { d, i ->
                        d.dismiss()
                        val k = keys[i]
                        Radio.setDigi(this, k)
                        if (k == "cw") toast(tr("Настройтесь на телеграфный сигнал. Если морзе передают тоном в FM, нажмите FM"))
                        else if (k == "dmr") toast(tr("Настройтесь на частоту DMR: звук и позывные появятся, когда кто-то говорит"))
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
        findViewById<View>(R.id.drop).setOnClickListener { Scanner.drop(this)?.let { toast(if (Scanner.gridStep > 0) tr("{} МГц исключена. Вернуть: меню, «Приём»", RadioService.mhz(it)) else tr("{} МГц: пропуск 30 минут. Вернуть: удерживайте закладку", RadioService.mhz(it))) } }
        band = findViewById(R.id.band)
        band.setOnClickListener { bandMenu() }
        topBar()
        scan.setOnClickListener { toggleScan() }
        scan.setOnLongClickListener { if (Scanner.on) Scanner.skip(); Scanner.on }

        Radio.MODES.entries.forEachIndexed { i, (k, label) ->
            val h = (44 * dp).toInt(); val gap = (3 * dp).toInt()
            modes.addView(RadioButton(this).apply {
                id = i + 1; text = label; tag = k; buttonDrawable = null; gravity = android.view.Gravity.CENTER; minWidth = 0; minimumWidth = 0; setPadding(0, 0, 0, 0); textSize = 16f
                background = pill(); setOnClickListener { mode(k) }
            }, RadioGroup.LayoutParams(0, h, 1f).apply { setMargins(gap, gap, gap, gap) })
        }
        findViewById<View>(R.id.down).setOnClickListener { go(Radio.nextStep(false)) }
        findViewById<View>(R.id.up).setOnClickListener { go(Radio.nextStep(true)) }
        hold(findViewById(R.id.down), false)
        hold(findViewById(R.id.up), true)
        freq.setOnClickListener { askFreq() }
        step = findViewById(R.id.step); mute = findViewById(R.id.mute); group = findViewById(R.id.group)
        step.setOnClickListener {
            val l = listOf(0) + Radio.STEPS
            AlertDialog.Builder(this).setTitle(tr("Шаг настройки"))
                .setSingleChoiceItems(l.map { if (it == 0) tr("Как у приёмника") else hz(it.toLong()) }.toTypedArray(), l.indexOf(Radio.ownStep)) { d, i -> d.dismiss(); Radio.setStep(this, l[i]) }
                .setNegativeButton(tr("Отмена"), null).show()
        }
        mute.setOnClickListener { if (Radio.active) { Radio.muted = !Radio.muted; render() } else toast(tr("Сначала включите приёмник")) }
        group.setOnClickListener {
            val l = listOf("") + Radio.groupNames
            AlertDialog.Builder(this).setTitle(tr("Группа закладок"))
                .setSingleChoiceItems(l.map { it.ifEmpty { tr("Все закладки") } }.toTypedArray(), l.indexOf(Radio.group)) { d, i -> d.dismiss(); Radio.pickGroup(this, l[i]) }
                .setNegativeButton(tr("Отмена"), null).show()
        }
        waterfall.onTune = { go(it) }
        findViewById<View>(R.id.cwSpeed).setOnClickListener {
            val all = listOf(0) + (5..30) + listOf(35, 40, 45)
            AlertDialog.Builder(this).setTitle(tr("Скорость телеграфа"))
                .setSingleChoiceItems(all.map { if (it == 0) tr("Определять автоматически") else "$it WPM" }.toTypedArray(), all.indexOf(Prefs(this).cwSpeed)) { d, i -> d.dismiss(); Prefs(this).cwSpeed = all[i]; Telegraph.setSpeed(all[i]); render() }
                .setNegativeButton(tr("Отмена"), null).show()
        }
        findViewById<View>(R.id.cwRus).setOnClickListener { Prefs(this).let { it.cwRus = !it.cwRus }; cwShown = null; render() }
        findViewById<View>(R.id.cwClear).setOnClickListener { Telegraph.clear() }
        findViewById<View>(R.id.site).setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Bands.site(Radio.source, Radio.freq, Radio.mod)))) } }
        waterfall.onCut = { Radio.setCut(this, it) }
        flt = findViewById(R.id.flt); nr = findViewById(R.id.nr); first = findViewById(R.id.start)
        findViewById<View>(R.id.fltDown).setOnClickListener { widen(false) }
        findViewById<View>(R.id.fltUp).setOnClickListener { widen(true) }
        flt.setOnClickListener { if (Radio.mod in Radio.cuts) { Radio.setCut(this, null); toast(tr("Обычная ширина фильтра")) } else toast(tr("Ширину меняют − и + или край полосы на водопаде: удержать и тянуть")) }
        nr.setOnClickListener { Radio.setNr(this, (Radio.nr + 1) % 3); toast(tr("Подавление шума: {}", listOf(tr("выключено"), tr("слабое"), tr("сильное"))[Radio.nr])) }
        findViewById<View>(R.id.stPlace).setOnClickListener { startActivity(Intent(this, DirectoryActivity::class.java).putExtra(DirectoryActivity.PLACE, true)) }
        findViewById<View>(R.id.stAll).setOnClickListener { pick() }
        findViewById<View>(R.id.stMap).setOnClickListener { startActivity(Intent(this, DirectoryActivity::class.java).putExtra(DirectoryActivity.MAP, true)) }
        findViewById<View>(R.id.stAdd).setOnClickListener { startActivity(Intent(this, SourceActivity::class.java)) }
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
        val onOff = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        for (i in 0 until modes.childCount) (modes.getChildAt(i) as RadioButton).setTextColor(android.content.res.ColorStateList(onOff, intArrayOf(Look.ink(colors.accent), Look.ink(colors.button))))
        step.background = box(colors.button); step.setTextColor(Look.ink(colors.button))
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
        awake = Prefs(this).awake
        render()
    }

    override fun onStop() {
        Radio.listeners -= refresh
        Radio.onFft = null
        Monitor.screenVisible = false
        super.onStop()
    }

    private fun widen(wider: Boolean) {
        val c = Radio.client?.takeIf { it.ready }
        val cut = c?.let { Filter.step(it.passband(Radio.mod), Radio.mod, wider, it.limit) }
        if (cut != null) Radio.setCut(this, cut) else toast(if (c == null) tr("Сначала включите приёмник") else if (wider) tr("Шире некуда") else tr("Уже некуда"))
    }

    /** Справочник пуст: вместо пустого экрана три ближайших приёмника на выбор. Сами ничего не добавляем. */
    private fun offer() {
        val empty = Radio.source == Source.NONE
        val root = first.parent as ViewGroup
        if (empty != (first.visibility == View.VISIBLE)) {
            for (i in 0 until root.childCount) root.getChildAt(i).let { if (it.id != R.id.head && it.id != R.id.band && it !== root.getChildAt(root.childCount - 1)) it.visibility = if (it === first == empty) View.VISIBLE else View.GONE }
            root.getChildAt(root.childCount - 1).visibility = if (empty) View.GONE else View.VISIBLE
        }
        if (!empty) { offered = null; return }
        val text = Prefs(this).place
        if (offered == text) return
        offered = text
        val me = Place.parse(text)
        findViewById<Button>(R.id.stPlace).text = if (me == null) tr("Указать моё место") else tr("Моё место: {}", text)
        val note = findViewById<TextView>(R.id.stNote)
        val box = findViewById<android.widget.LinearLayout>(R.id.stList)
        box.removeAllViews()
        note.text = if (me == null) tr("Укажите своё место, и здесь появятся три ближайших приёмника.") else tr("Загружаю список…")
        if (me == null) return
        fun show(l: List<Item>) {
            if (isDestroyed || offered != text) return
            note.text = if (l.isEmpty()) tr("Не удалось загрузить список, проверьте интернет") else tr("Ближайшие работающие приёмники:")
            if (l.isEmpty()) offered = null // при возврате на экран попробуем ещё раз
            for (x in Catalog.nearest(l, me)) box.addView(layoutInflater.inflate(android.R.layout.simple_list_item_2, box, false).apply {
                findViewById<TextView>(android.R.id.text1).apply { this.text = x.name; setTextColor(colors.accent) }
                findViewById<TextView>(android.R.id.text2).apply { this.text = listOf(tr("{} км от вас", me.km(x.place)), Item.bandText(x.bands), if (x.kiwi) "KiwiSDR" else "OpenWebRX").filter { it.isNotEmpty() }.joinToString(" · "); setTextColor(colors.dim) }
                setBackgroundResource(android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
                setOnClickListener { Radio.setSource(this@MainActivity, Catalog.add(this@MainActivity, x).id); RadioService.send(this@MainActivity, RadioService.PLAY) }
            })
        }
        if (catalog.isNotEmpty()) show(catalog)
        else kotlin.concurrent.thread { val l = Catalog.fetch(this) ?: Catalog.saved(this); runOnUiThread { catalog = l; show(l) } }
    }

    // положение ползунка 0 = выключен, 1..100 = шкала S-метра
    private fun toDb(v: Int) = if (v == 0) Radio.SQL_OFF else v + Radio.base
    private fun sqlLabel(db: Int) = if (db == Radio.SQL_OFF) tr("SQ выкл") else tr("SQ {} дБ", db)

    /** Морзе расшифровывает сама программа, поэтому вид можно менять, не выключая её: на FM маяки и репитеры передают телеграф тоном. */
    private fun mode(k: String) { Radio.fmOwn = k == "nfm"; if (Radio.digi == "cw" && k != "wfm") { Bands.go(this, Radio.freq, k); render() } else go(Radio.freq, k) }
    private fun go(f: Long, m: String? = null) { if (m != null) Radio.digi = ""; Bands.go(this, f, m); render() }

    /** Удержание − и +: частота идёт сама, через 3 с впятеро крупнее. На краю полосы стоп: диапазон удержанием не переключаем. */
    private fun hold(b: View, up: Boolean) = b.setOnLongClickListener {
        var n = 0
        b.post(object : Runnable {
            override fun run() {
                if (!b.isPressed || !hasWindowFocus() || !Radio.tune(this@MainActivity, Radio.nextStep(up, if (++n > 30) 5 else 1))) return
                render()
                b.postDelayed(this, 100)
            }
        })
        true
    }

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

    private fun droppedMenu() {
        val l = Radio.dropped
        if (l.isEmpty()) { toast(tr("Исключённых частот нет")); return }
        AlertDialog.Builder(this).setTitle(tr("Исключённые частоты"))
            .setItems(l.map { tr("Вернуть {} МГц", RadioService.mhz(it)) }.toTypedArray()) { _, i -> Radio.setDropped(this, l - l[i]); if (l.size > 1) droppedMenu() }
            .setNeutralButton(tr("Вернуть все")) { _, _ -> Radio.setDropped(this, emptyList()) }
            .setNegativeButton(tr("Закрыть"), null).show()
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
            Scanner.on -> tr("Сканер: слежу за {} ({})", if (Scanner.gridStep > 0) tr("частотами") else tr("каналами"), Scanner.watched())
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
        step.text = tr("шаг {}", hz(r.stride)) + " ▾"
        mute.setImageResource(if (r.muted) R.drawable.ic_mute else R.drawable.ic_sound)
        mute.setColorFilter(if (r.muted) Look.color(this, R.attr.warn) else colors.text)
        mute.isSelected = r.muted
        window.run { val f = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON; if (awake && r.active) addFlags(f) else clearFlags(f) }
        modes.check(r.MODES.keys.indexOf(r.mod) + 1)
        modes.getChildAt(r.MODES.size - 1).visibility = if (r.wfm || r.mod == "wfm") View.VISIBLE else View.GONE
        val fixed = r.mod == "wfm" || r.foreign
        val cut = r.client?.takeIf { it.ready }?.passband(r.mod) ?: r.cuts[r.mod]
        flt.text = if (cut == null) tr("Фильтр") else tr("Фильтр {}", Grid.label(cut.second - cut.first))
        flt.setTextColor(if (r.mod in r.cuts && !fixed) colors.accent else Look.ink(colors.button))
        for (i in listOf(R.id.flt, R.id.fltDown, R.id.fltUp)) findViewById<View>(i).let { it.isEnabled = !fixed; it.alpha = if (fixed) 0.45f else 1f }
        nr.text = if (r.nr == 0) tr("NR выкл") else "NR ${r.nr}"
        nr.contentDescription = tr("Подавление шума: {}", listOf(tr("выключено"), tr("слабое"), tr("сильное"))[r.nr])
        nr.setTextColor(if (r.nr == 0) Look.ink(colors.button) else colors.accent)
        offer()
        smeter.progress = if (r.smeter.isNaN()) 0 else (r.smeter - r.base).toInt().coerceIn(0, 100)
        smeterText.text = if (r.smeter.isNaN()) "—" else tr("{} дБ", r.smeter.roundToInt())
        if (!sql.isPressed) {
            sql.progress = if (r.squelch == Radio.SQL_OFF) 0 else r.squelch - r.base
            sqlText.text = sqlLabel(r.squelch)
        }
        bar(play, if (r.active) tr("Стоп") else tr("Слушать"), if (r.active) R.drawable.ic_stop else R.drawable.ic_play, true)
        bar(digi, Digi.KINDS[r.digi]?.name ?: tr("Цифра/CW"), R.drawable.ic_digi, r.digi.isNotEmpty())
        findViewById<TextView>(R.id.site).apply {
            visibility = if (r.source == Source.NONE) View.GONE else View.VISIBLE
            if (r.source != Source.NONE) text = tr("Сайт: {} ↗", host(r.source.url))
        }
        val cw = r.digi == "cw"
        findViewById<View>(R.id.cwBox).visibility = if (cw) View.VISIBLE else View.GONE
        if (r.source != Source.NONE) list.visibility = if (cw) View.GONE else View.VISIBLE
        if (cw) {
            val p = Prefs(this)
            findViewById<Button>(R.id.cwSpeed).text = if (p.cwSpeed > 0) "${p.cwSpeed} WPM" else if (Telegraph.wpm > 0) tr("Авто: {} WPM", Telegraph.wpm) else tr("Скорость: {}", tr("Авто"))
            if (cwShown !== Telegraph.codes) {
                cwShown = Telegraph.codes
                findViewById<Button>(R.id.cwRus).text = if (p.cwRus) tr("Кириллица") else tr("Латиница")
                findViewById<TextView>(R.id.cwText).text = Telegraph.codes.joinToString("") { Morse.letter(it, p.cwRus) }.trimStart().ifEmpty { tr("Жду телеграф. Нужен один ясно слышный сигнал.") }
                findViewById<android.widget.ScrollView>(R.id.cwScroll).let { it.post { it.fullScroll(View.FOCUS_DOWN) } }
            }
        }
        val want = if (r.digi.isEmpty()) adapter else heardAdapter
        if (list.adapter !== want) { heard = r.heard; list.adapter = want }
        else if (heard !== r.heard) { heard = r.heard; heardAdapter.notifyDataSetChanged() }
        group.visibility = if (r.digi.isEmpty() && r.source != Source.NONE && r.groupNames.isNotEmpty()) View.VISIBLE else View.GONE
        group.text = r.group.ifEmpty { tr("Все закладки") } + "  ▾"
        digi.visibility = if (Scanner.on) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.drop).let { it.visibility = if (Scanner.on) View.VISIBLE else View.GONE; bar(it, if (Scanner.gridStep > 0) tr("Исключить") else tr("Пропустить"), R.drawable.ic_skip, false); it.contentDescription = if (Scanner.gridStep > 0) tr("Исключить частоту и искать дальше") else tr("Пропускать в сканере 30 минут"); it.isEnabled = Scanner.held != null; it.alpha = if (Scanner.held != null) 1f else 0.45f }
        bar(scan, if (Scanner.on) tr("Стоп сканер") else tr("Сканер"), R.drawable.ic_scan, Scanner.on)
        if (all !== r.bookmarks || shownFreq != r.freq || shownEpoch != r.epoch) {
            shownEpoch = r.epoch
            if (shownFreq != r.freq) waterfall.follow() else waterfall.invalidate()
            all = r.bookmarks; shown = r.bookmarks.filter(r::inGroup); shownFreq = r.freq
            adapter.notifyDataSetChanged()
        }
    }

    private val dp by lazy { resources.displayMetrics.density }
    private fun box(color: Int, r: Float = 8f) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = r * dp }
    /** Кнопка вида модуляции: выбранная залита цветом выделения. */
    private fun pill() = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40808080), android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), box(colors.accent)); addState(intArrayOf(), box(colors.button))
    }, null)

    private fun hz(f: Long) = if (f < 1000) tr("{} Гц", f) else Grid.label(f.toInt())

    private val icons = HashMap<Int, Int>()
    private fun bar(b: Button, text: String, icon: Int, on: Boolean) {
        if (b.text.toString() != text) b.text = text
        if (icons.put(b.id, icon) != icon) b.setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0)
        Look.nav(b, on, colors)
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
        acts += (Radio.groups[b.freq]?.let { tr("Группа: {}", it) } ?: tr("Добавить в группу")) to { groupMenu(b) }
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

    private fun groupMenu(b: Bookmark) {
        val now = Radio.groups[b.freq] ?: ""
        val l = (Radio.groups.values + listOf(tr("Репитеры"), tr("Вызывные"))).distinct().filter { it != now }.sorted()
        val acts = l.map { n -> n to { Radio.setGroup(this, b.freq, n) } } + (tr("Новая группа…") to { newGroup(b) }) + (if (now.isEmpty()) emptyList() else listOf(tr("Убрать из группы") to { Radio.setGroup(this, b.freq, "") }))
        AlertDialog.Builder(this).setTitle(tr("Группа закладки")).setItems(acts.map { it.first }.toTypedArray()) { _, k -> acts[k].second() }.setNegativeButton(tr("Отмена"), null).show()
    }

    private fun newGroup(b: Bookmark) {
        val e = EditText(this).apply { hint = tr("Название группы"); isSingleLine = true; filters = arrayOf(android.text.InputFilter.LengthFilter(30)) }
        AlertDialog.Builder(this).setTitle(tr("Группа закладки")).setView(e).setNegativeButton(tr("Отмена"), null)
            .setPositiveButton(tr("Сохранить")) { _, _ -> e.text.toString().trim().let { if (it.isNotEmpty()) Radio.setGroup(this, b.freq, it) } }.show()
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

    override fun onCreateOptionsMenu(m: Menu): Boolean {
        menuInflater.inflate(R.menu.main, m)
        m.findItem(R.id.m_menu).apply { title = tr(title.toString()); icon?.mutate()?.setTint(Look.scheme(this@MainActivity).let { if (Look.contrast(it.text, it.panel) >= 3) it.text else Look.ink(it.panel) }) }
        return true
    }

    override fun onOptionsItemSelected(i: MenuItem): Boolean { if (i.itemId == R.id.m_menu) menu() else return super.onOptionsItemSelected(i); return true }

    private fun menu() {
        fun go(c: Class<*>) = startActivity(Intent(this, c))
        MainMenu(this, listOf(
            MainMenu.Row(R.drawable.ic_radio, tr("Источники SDR"), tr("Справочник, открытая база, карта")) { go(SourcesActivity::class.java) },
            MainMenu.Row(R.drawable.ic_scan, tr("Приём"), tr("Сканер, таймер сна, сайт приёмника"), listOf(
                MainMenu.Row(R.drawable.ic_scan, tr("Режим сканера")) { scanMenu() },
                MainMenu.Row(R.drawable.ic_scan, tr("Исключённые частоты: {}", Radio.dropped.size)) { droppedMenu() },
                MainMenu.Row(R.drawable.ic_radio, tr("Таймер сна")) { timer() },
                MainMenu.Row(R.drawable.ic_info, tr("Веб-интерфейс")) {
                    // у приёмника ограниченное число мест, не занимаем два
                    if (Radio.active) RadioService.send(this, RadioService.STOP)
                    go(WebActivity::class.java)
                })),
            MainMenu.Row(R.drawable.ic_mark, tr("Закладки и журнал"), tr("Добавить закладку, журнал передач"), listOf(
                MainMenu.Row(R.drawable.ic_mark, tr("Добавить закладку")) { editBookmark(null) },
                MainMenu.Row(R.drawable.ic_info, tr("Журнал")) { go(LogActivity::class.java) })),
            MainMenu.Row(R.drawable.ic_wifi, tr("Синхронизация по Wi-Fi"), tr("Закладки и источники между вашими устройствами")) { go(LanActivity::class.java) },
            MainMenu.Row(R.drawable.ic_share, tr("Поделиться"), tr("Ссылка на приёмник и частоту")) { share() },
            MainMenu.Row(R.drawable.ic_tune, tr("Настройки"), tr("Звук, сканер, экран, язык")) { go(SettingsActivity::class.java) },
            MainMenu.Row(R.drawable.ic_tune, tr("Интерфейс"), tr("Цвета и палитра водопада")) { go(InterfaceActivity::class.java) },
            MainMenu.Row(R.drawable.ic_info, tr("SDR3X на GitHub"), tr("Описание и исходный код")) { Updater.github(this) },
        )).show()
    }

    private fun timer() {
        if (!Radio.active) { toast(tr("Сначала включите приёмник")); return }
        val v = intArrayOf(0, 15, 30, 60, 90)
        AlertDialog.Builder(this).setTitle(tr("Выключить через"))
            .setItems(v.map { if (it == 0) tr("Не выключать") else tr("{} минут", it) }.toTypedArray()) { _, k -> RadioService.send(this, RadioService.SLEEP, v[k]) }
            .show()
    }

    companion object {
        const val TUNE = "tune"
        const val MOD = "mod"
        const val START = "start"
    }
}
