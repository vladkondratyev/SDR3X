package ru.r3x.websdr

import android.app.Activity
import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl
import org.json.JSONObject
import java.io.IOException
import kotlin.concurrent.thread

internal fun host(url: String) = Net.parse(url)?.let { if (it.port == HttpUrl.defaultPort(it.scheme)) it.host else "${it.host}:${it.port}" } ?: url

private fun after(change: () -> Unit) = object : TextWatcher {
    override fun afterTextChanged(e: Editable) = change()
    override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
    override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
}

/** Справочник источников. */
class SourcesActivity : ListScreen<Source>() {
    override val empty = tr("Справочник пуст. Нажмите «Добавить», чтобы ввести адрес, или «База», чтобы найти открытый приёмник.")
    private var where = emptyMap<String, String>()
    override fun load(): List<Source> {
        Radio.load(this)
        val me = Place.parse(Prefs(this).place)
        where = Catalog.saved(this).associate { it.url to it.where(me) }
        return Prefs(this).sources.sortedByDescending { it.fav }
    }
    override fun hold(i: Source) { val p = Prefs(this); p.sources = p.sources.map { if (it.id == i.id) it.copy(fav = !it.fav) else it }; toast(if (i.fav) tr("Убран из избранных") else tr("Избранный: будет первым в списке")); refresh() }
    override fun lines(i: Source) = (if (i.id == Radio.source.id) "✓ " else "") + (if (i.fav) "★ " else "") + i.name to (where[i.url]?.let { "$it · " } ?: "") + host(i.url) + (if (i.kiwi) " · KiwiSDR" else "") + (if (i.user.isNotEmpty()) tr(" · со входом") else "") + tr(" · изменить")
    override fun click(i: Source) = startActivity(Intent(this, SourceActivity::class.java).putExtra(SourceActivity.ID, i.id))

    override fun onCreateOptionsMenu(m: Menu): Boolean {
        m.add(0, 1, 0, tr("Добавить")).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        m.add(0, 2, 0, tr("База")).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        m.add(0, 3, 0, tr("Карта")).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        m.add(0, 4, 0, tr("Экспорт в файл"))
        m.add(0, 5, 0, tr("Импорт из файла"))
        return true
    }
    override fun onOptionsItemSelected(i: MenuItem): Boolean {
        when (i.itemId) {
            1 -> startActivity(Intent(this, SourceActivity::class.java))
            2 -> startActivity(Intent(this, DirectoryActivity::class.java))
            3 -> startActivity(Intent(this, DirectoryActivity::class.java).putExtra(DirectoryActivity.MAP, true))
            4 -> file(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").putExtra(Intent.EXTRA_TITLE, "sdr3x.json"), 4)
            5 -> file(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), 5)
            else -> return super.onOptionsItemSelected(i)
        }
        return true
    }
    private fun file(i: Intent, code: Int) { runCatching { startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), code) }.onFailure { toast(tr("На телефоне нет программы для выбора файлов")) } }

    @Deprecated("Нужен без androidx")
    override fun onActivityResult(code: Int, res: Int, i: Intent?) {
        val u = i?.data
        if (res != RESULT_OK || u == null) return
        val p = Prefs(this)
        if (code == 4) runCatching { contentResolver.openOutputStream(u, "wt")!!.use { it.write(Backup.write(p.sources, p.own).toByteArray()) } }
            .onSuccess { toast(tr("Сохранены источники и закладки. Паролей в файле нет")) }.onFailure { toast(tr("Не удалось сохранить файл")) }
        else {
            val d = runCatching { contentResolver.openInputStream(u)!!.use { s -> okio.Buffer().also { b -> while (b.size < 5_000_000 && b.outputStream().let { o -> val a = ByteArray(65536); val n = s.read(a); if (n > 0) o.write(a, 0, n); n > 0 }) {} }.readUtf8() } }.mapCatching(Backup::read).getOrNull()
            if (d == null) { toast(tr("Это не файл SDR3X")); return }
            val have = p.sources
            val add = d.first.filter { s -> have.none { it.url == s.url } }.distinctBy { it.url }.mapIndexed { n, s -> s.copy(id = "s${System.currentTimeMillis()}-$n") }
            p.sources = have + add
            val own = org.json.JSONArray(p.own)
            val seen = (0 until own.length()).map { own.getJSONObject(it).getLong("frequency") }.toMutableSet()
            var n = 0
            for (b in d.second) if (seen.add(b.getLong("frequency"))) { own.put(b); n++ }
            p.own = own.toString()
            if (add.isNotEmpty()) p.configured = true
            if (have.isEmpty() && add.isNotEmpty()) Radio.setSource(this, add.first().id) else Radio.loadBookmarks(this)
            toast(tr("Добавлено: источников {}, закладок {}", add.size, n))
            refresh()
        }
    }
}

/** Один источник: адрес, basic-авторизация сайта и вход в OpenWebRX. Без ID: новый. */
class SourceActivity : Activity() {
    private var call: Call? = null

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        super.onCreate(s)
        Radio.load(this)
        setContentView(R.layout.source)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val p = Prefs(this)
        val old = p.sources.firstOrNull { it.id == intent.getStringExtra(ID) }
        fun edit(id: Int) = findViewById<EditText>(id)
        val name = edit(R.id.name); val url = edit(R.id.url)
        val user = edit(R.id.user); val pass = edit(R.id.pass)
        val owrxUser = edit(R.id.owrxUser); val owrxPass = edit(R.id.owrxPass); val key = edit(R.id.key)
        val warn = findViewById<View>(R.id.warn)
        val result = findViewById<TextView>(R.id.result)
        val type = findViewById<android.widget.Spinner>(R.id.type)
        type.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("OpenWebRX", "KiwiSDR"))
        val kiwi = { type.selectedItemPosition == 1 }
        // у KiwiSDR нет ни basic-авторизации, ни учётной записи: только пароль приёмника
        type.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: android.widget.AdapterView<*>?, v: View?, i: Int, l: Long) {
                findViewById<View>(R.id.owrx).visibility = if (i == 1) View.GONE else View.VISIBLE
                findViewById<TextView>(R.id.keyName).text = if (i == 1) tr("Пароль приёмника, если его дал владелец") else tr("Ключ смены диапазона (magic key), если его дал владелец")
            }
            override fun onNothingSelected(a: android.widget.AdapterView<*>?) {}
        }
        val save = findViewById<Button>(R.id.save)
        url.hint = "https://sdr.example.ru"
        url.addTextChangedListener(after {
            val u = Net.parse(url.text.toString())
            Bands.link(url.text.toString())?.let { l -> if (l.name.isNotEmpty()) { type.setSelection(if (l.kiwi) 1 else 0); if (name.text.isEmpty()) name.setText(l.name) } } // вставили ссылку «Поделиться»
            warn.visibility = if (u != null && !u.isHttps && !Net.isLan(u.host)) View.VISIBLE else View.GONE
        })
        if (s == null && old != null) {
            type.setSelection(if (old.kiwi) 1 else 0)
            name.setText(old.name); url.setText(old.url); user.setText(old.user); pass.setText(old.pass)
            owrxUser.setText(old.owrxUser); owrxPass.setText(old.owrxPass); key.setText(old.key)
        }
        findViewById<CheckBox>(R.id.show).setOnCheckedChangeListener { _, on ->
            for (e in listOf(pass, owrxPass)) { e.transformationMethod = if (on) null else PasswordTransformationMethod.getInstance(); e.setSelection(e.text.length) }
        }
        findViewById<View>(R.id.delete).apply {
            visibility = if (old == null) View.GONE else View.VISIBLE
            setOnClickListener {
                AlertDialog.Builder(context).setMessage(tr("Удалить источник «{}»?", old!!.name)).setNegativeButton(tr("Отмена"), null).setPositiveButton(tr("Удалить")) { _, _ ->
                    p.sources = p.sources.filter { it.id != old.id }
                    p.setMemory(old.id, null)
                    if (Radio.source.id == old.id) {
                        RadioService.takeIf { Radio.active }?.send(context, RadioService.STOP)
                        Radio.setSource(context, p.sources.firstOrNull()?.id ?: "")
                    }
                    if (p.sources.isEmpty()) p.configured = false
                    finish()
                }.show()
            }
        }
        Look.paint(this)

        save.setOnClickListener {
            val link = Bands.link(url.text.toString())
            if (link == null) { result.text = tr("Введите адрес, например https://sdr.example.ru"); return@setOnClickListener }
            val new = Source(old?.id ?: "s${System.currentTimeMillis()}", name.text.toString().trim().ifEmpty { host(link.url.toString()) }, link.url.toString(),
                user.text.toString().trim(), pass.text.toString(), owrxUser.text.toString().trim(), owrxPass.text.toString(), key.text.toString().trim(), if (kiwi()) Source.KIWI else Source.OWRX, old?.fav ?: false)
            if (p.sources.any { it.id != new.id && it.url == new.url }) { result.text = tr("Этот адрес уже есть в справочнике"); return@setOnClickListener }
            save.isEnabled = false
            result.text = tr("Проверяю…")
            thread {
                var good = false
                var store = true
                val text = try {
                    val code = ask(if (new.kiwi) Net.request(link.url.newBuilder().addPathSegment("status").build(), "", "") else Net.request(link.url, new.user, new.pass)) { r -> if (r.isSuccessful) 0 else { result(r.code, r.header("Location")) } }
                    if (code != 0) { store = !Net.isFatal(lastCode); lastText + if (store) tr(". Настройки сохранены") else "" }
                    else if (!new.kiwi && new.owrxUser.isNotEmpty() && !login(link.url, new)) tr("Приёмник доступен и сохранён, но OpenWebRX не принял логин или пароль")
                    else { good = true; tr("Готово") }
                } catch (e: IOException) { tr("Нет связи с сервером. Настройки сохранены, проверьте интернет и адрес") }
                runOnUiThread { if (!isDestroyed) { save.isEnabled = true; result.text = text; if (store) keep(p, old, new, link, good); if (good) finish() } }
            }
        }
    }

    private var lastCode = 0
    private var lastText = ""
    private fun result(code: Int, location: String?): Int { lastCode = code; lastText = Net.explain(code, location); return code }

    private fun <T> ask(q: okhttp3.Request, read: (okhttp3.Response) -> T): T = Net.http.newCall(q).also { call = it }.execute().use(read)

    /** Удачный вход OpenWebRX подтверждает cookie сеанса. */
    private fun login(u: HttpUrl, s: Source) = ask(Net.request(u.newBuilder().addPathSegment("login").build(), s.user, s.pass).newBuilder()
        .post(FormBody.Builder().add("user", s.owrxUser).add("password", s.owrxPass).build()).build()) { r -> r.headers("Set-Cookie").any { it.startsWith("owrx-session=") } }

    private fun keep(p: Prefs, old: Source?, new: Source, link: Link, play: Boolean) {
        val all = p.sources
        val exists = all.any { it.id == new.id }
        p.sources = if (exists) all.map { if (it.id == new.id) new else it } else all + new
        if (old != null && (old.url != new.url || old.type != new.type)) p.setMemory(new.id, null)
        if (link.freq > 0) p.setMemory(new.id, p.memory(new.id).put("freq", link.freq).put("mod", link.mod ?: "nfm"))
        if (new.id == Radio.source.id || !exists && play) Radio.setSource(this, new.id)
        if (!play) return
        p.configured = true
        if (new.id == Radio.source.id && !Radio.active) RadioService.send(this, RadioService.PLAY)
    }

    override fun onDestroy() { call?.cancel(); super.onDestroy() }

    companion object { const val ID = "id" }
}

/** Источники и свои закладки в файле. Логины, пароли и ключи не выгружаются. Формат тот же, что в PWA. */
object Backup {
    fun write(sources: List<Source>, own: String): String = JSONObject().put("app", "SDR3X").put("format", 1)
        .put("sources", org.json.JSONArray(sources.map { s -> JSONObject().put("name", s.name).put("url", s.url).apply { if (s.kiwi) put("type", "kiwi"); if (s.fav) put("fav", true) } }))
        .put("bookmarks", org.json.JSONArray(own)).toString(2)

    fun read(text: String): Pair<List<Source>, List<JSONObject>> {
        val j = JSONObject(text)
        require(j.optString("app") == "SDR3X")
        fun list(k: String) = j.getJSONArray(k).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        return list("sources").mapNotNull { s -> Net.parse(s.optString("url"))?.let { u -> Source("", s.optString("name").ifEmpty { u.host }.take(60), u.toString(), type = if (s.optString("type") == "kiwi") Source.KIWI else Source.OWRX, fav = s.optBoolean("fav")) } } to
            list("bookmarks").filter { it.optLong("frequency") > 0 && it.optString("name").isNotEmpty() }.map { JSONObject().put("name", it.getString("name").take(60)).put("frequency", it.getLong("frequency")).put("modulation", it.optString("modulation", "nfm")) }
    }
}

/** Приёмник из открытой базы. ok: true отвечает, false нет, null неизвестно; bands: коды диапазонов; seats: мест. */
class Item(val name: String, val url: String, val place: Place, val kiwi: Boolean = false, val ok: Boolean? = null, val bands: List<String> = emptyList(), val seats: Int = 0) {
    val text = "$name $url ${place.locator} ${bandText(bands)} ${if (kiwi) "kiwisdr" else "openwebrx"}".lowercase()
    fun where(me: Place?) = (if (me != null) tr("{} км от вас · ", me.km(place)) else "") + place.locator
    fun about(me: Place?) = listOfNotNull(when (ok) { true -> tr("● работает"); false -> tr("○ не отвечает"); null -> null }, bandText(bands).ifEmpty { null }, if (seats > 0) tr("мест {}", seats) else null, where(me), if (kiwi) "KiwiSDR" else "OpenWebRX", host(url)).joinToString(" · ")

    companion object {
        /** Код в базе -> подпись. То же в PWA: core.js. */
        val BANDS = linkedMapOf("LW/MW" to tr("ДВ и СВ"), "160m" to tr("160 м"), "80m" to tr("80 м"), "60m" to tr("60 м"), "40m" to tr("40 м"), "30m" to tr("30 м"), "20m" to tr("20 м"), "17m" to tr("17 м"), "15m" to tr("15 м"), "12m" to tr("12 м"), "CB" to tr("Си-Би"), "10m" to tr("10 м"),
            "6m" to tr("6 м"), "FM" to tr("УКВ-вещание"), "AIR" to tr("Авиация"), "2m" to tr("2 м"), "70cm" to tr("70 см"), "23cm" to tr("23 см"))
        private val HF = BANDS.keys.drop(1).take(11)
        /** Почти все коротковолновые сразу называем «КВ». */
        fun bandText(b: List<String>): String {
            val all = HF.count { it in b } >= 9
            return ((if (all) listOf(tr("КВ")) else emptyList()) + b.filter { it in BANDS && !(all && it in HF) }.map { BANDS.getValue(it) }).joinToString(", ")
        }
    }
}

/** Список базы, сохранённый на телефоне. */
object Catalog {
    fun file(c: android.content.Context) = java.io.File(c.filesDir, "receivers2.json")
    fun saved(c: android.content.Context) = runCatching { parse(file(c).readText()) }.getOrDefault(emptyList())
    /** Свежий список с сервера; вызывать не из главного потока. null, если не вышло. */
    fun fetch(c: android.content.Context): List<Item>? = runCatching {
        Net.http.newCall(Net.request(Net.parse(LIST)!!.newBuilder().addPathSegment("receivers2.json").build(), "", "")).execute().use { if (it.isSuccessful) it.body!!.string().let { s -> parse(s).also { l -> if (l.isNotEmpty()) file(c).writeText(s) } } else null }
    }.getOrNull()?.ifEmpty { null }

    /** Ближайшие работающие приёмники, по одному с каждого места. */
    fun nearest(all: List<Item>, me: Place, n: Int = 3) = all.filter { it.ok == true }.sortedBy { me.km(it.place) }.distinctBy { "%.1f,%.1f".format(java.util.Locale.US, it.place.lat, it.place.lon) }.take(n)

    /** Добавить приёмник в справочник, если его там нет. */
    fun add(c: android.content.Context, i: Item): Source {
        val p = Prefs(c)
        p.configured = true
        return p.sources.firstOrNull { it.url == i.url } ?: Source("s${System.currentTimeMillis()}", i.name.take(60), i.url, type = if (i.kiwi) Source.KIWI else Source.OWRX).also { p.sources = p.sources + it }
    }
    const val LIST = "https://sdr.qso-log.ru/pwa/"

    fun parse(json: String): List<Item> {
        val a = JSONObject(json).getJSONArray("receivers")
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { Net.parse(it.getString("url")) != null }.map { o ->
            Item(o.getString("name"), o.getString("url"), Place(o.getDouble("lat"), o.getDouble("lon")), o.optString("t") == "kiwi", if (o.has("ok")) o.getInt("ok") == 1 else null,
                o.optJSONArray("b")?.let { b -> (0 until b.length()).map { b.getString(it) } } ?: emptyList(), o.optInt("n"))
        }
    }
}

/** Открытые приёмники OpenWebRX и KiwiSDR из каталога receiverbook.de. Список раздаёт сервер R3XED, последняя копия остаётся на телефоне. */
class DirectoryActivity : Activity() {
    private var all = emptyList<Item>()
    private var shown = emptyList<Item>()
    private val colors by lazy { Look.scheme(this) }
    private lateinit var list: ListView
    private lateinit var note: TextView
    private lateinit var find: EditText
    private lateinit var mine: Button
    private lateinit var bandPick: android.widget.Spinner
    private lateinit var typePick: android.widget.Spinner
    private lateinit var live: CheckBox
    private var made = false
    private var field: EditText? = null
    private lateinit var tabs: List<Button>
    private lateinit var box: android.widget.FrameLayout
    private var web: WebView? = null
    private var at: String? = null

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        super.onCreate(s)
        Radio.load(this)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val pad = (12 * resources.displayMetrics.density).toInt()
        find = EditText(this).apply { hint = tr("Город, позывной, QTH"); maxLines = 1; inputType = android.text.InputType.TYPE_CLASS_TEXT; addTextChangedListener(after { draw() }) }
        mine = Button(this).apply { isAllCaps = false; setOnClickListener { askPlace() } }
        note = TextView(this).apply { textSize = 13f }
        fun pick(l: List<String>) = android.widget.Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, l)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: android.widget.AdapterView<*>?, v: View?, i: Int, l: Long) { if (made) showMap(web != null) }
                override fun onNothingSelected(a: android.widget.AdapterView<*>?) {}
            }
        }
        bandPick = pick(listOf(tr("Любой диапазон")) + Item.BANDS.values)
        typePick = pick(listOf(tr("Любой тип"), "OpenWebRX", "KiwiSDR"))
        live = CheckBox(this).apply { text = tr("Только работающие"); isChecked = Prefs(context).liveOnly; setOnCheckedChangeListener { _, on -> Prefs(context).liveOnly = on; if (made) showMap(web != null) } }
        list = ListView(this).apply { setOnItemClickListener { _, _, i, _ -> take(shown[i], true) } }
        tabs = listOf(tr("Список"), tr("На карте")).mapIndexed { i, t -> Button(this).apply { text = t; isAllCaps = false; setOnClickListener { showMap(i == 1) } } }
        box = android.widget.FrameLayout(this).apply { addView(list) }
        val credit = TextView(this).apply {
            text = tr("Данные: receiverbook.de ↗  Приёмники принадлежат их владельцам.")
            textSize = 13f
            setPadding(0, pad, 0, pad)
            setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.receiverbook.de/"))) } }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
            addView(mine)
            addView(LinearLayout(context).apply { for (v in listOf(bandPick, typePick)) addView(v, LinearLayout.LayoutParams(0, (44 * resources.displayMetrics.density).toInt(), 1f)) })
            addView(live)
            addView(LinearLayout(context).apply { for (t in tabs) addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) })
            addView(find); addView(note)
            addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(credit)
        })
        Look.paint(this)
        note.setTextColor(colors.dim); credit.setTextColor(colors.accent)
        all = Catalog.saved(this)
        draw()
        showMap(intent.getBooleanExtra(MAP, false))
        list.post { made = true }
        if (s == null && intent.getBooleanExtra(PLACE, false)) askPlace()
        if (all.isEmpty()) note.text = tr("Загружаю список…")
        thread {
            val fresh = Catalog.fetch(this)
            runOnUiThread { if (!isDestroyed) { if (!fresh.isNullOrEmpty()) { all = fresh; draw() } else if (all.isEmpty()) note.text = tr("Не удалось загрузить список, проверьте интернет") } }
        }
    }

    private fun band() = Item.BANDS.keys.toList().getOrNull(bandPick.selectedItemPosition - 1) ?: ""

    private fun draw() {
        val q = find.text.toString().lowercase().split(' ').filter { it.isNotEmpty() }
        val p = Prefs(this)
        val mineText = p.place
        val me = Place.parse(mineText)
        mine.text = if (me == null) tr("Указать моё место") else tr("Моё место: {}", mineText)
        val have = p.sources.map { it.url }.toSet()
        val b = band(); val t = typePick.selectedItemPosition
        shown = all.filter { i -> (!live.isChecked || i.ok == true) && (b.isEmpty() || b in i.bands) && (t == 0 || i.kiwi == (t == 2)) && q.all { it in i.text } }.let { l -> if (me == null) l else l.sortedBy { me.km(it.place) } }
        note.text = tr("Найдено {}", shown.size) + if (me == null) tr(". Укажите своё место, и ближние будут первыми") else tr(", сначала ближние")
        val top = list.firstVisiblePosition
        list.adapter = object : ArrayAdapter<Item>(this, android.R.layout.simple_list_item_2, android.R.id.text1, shown) {
            override fun getView(p: Int, v: View?, g: ViewGroup): View {
                val row = v as? LinearLayout ?: LinearLayout(context).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(layoutInflater.inflate(android.R.layout.simple_list_item_2, this, false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        val d = resources.displayMetrics.density
                        for (n in listOf(android.R.id.button1, android.R.id.button2)) addView(TextView(context).apply {
                            id = n; textSize = 14f; gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END
                            minHeight = (40 * d).toInt(); setPadding((12 * d).toInt(), 0, (8 * d).toInt(), 0)
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    })
                }
                val i = shown[p]
                row.findViewById<TextView>(android.R.id.text1).apply { text = i.name; setTextColor(colors.text) }
                row.findViewById<TextView>(android.R.id.text2).apply { text = i.about(me); setTextColor(colors.dim) }
                row.findViewById<TextView>(android.R.id.button1).apply {
                    val has = i.url in have
                    text = if (has) tr("✓ Добавлен") else tr("Добавить")
                    setTextColor(if (has) colors.dim else colors.accent)
                    contentDescription = "$text: ${i.name}"
                    setOnClickListener { if (!has) take(i, false) }
                }
                row.findViewById<TextView>(android.R.id.button2).apply { text = tr("Карта"); setTextColor(colors.accent); contentDescription = tr("{} на карте", i.name); setOnClickListener { at = i.url; showMap(true) } }
                return row
            }
        }
        list.setSelection(top)
    }

    /** Карта та же, что в PWA. Загружается, только когда её открыли; своё место уходит в неё после # и на сервер не попадает. */
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun showMap(on: Boolean) {
        tabs.forEachIndexed { i, b ->
            val now = (i == 1) == on
            b.backgroundTintList = android.content.res.ColorStateList.valueOf(if (now) colors.accent else colors.button)
            b.setTextColor(Look.ink(if (now) colors.accent else colors.button))
            b.isSelected = now
        }
        for (v in listOf(find, note, list)) v.visibility = if (on) View.GONE else View.VISIBLE
        web?.let { box.removeView(it); it.destroy() }
        web = null
        if (!on) { draw(); return }
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(find.windowToken, 0)
        val p = Prefs(this)
        val o = JSONObject().put("app", "android").put("lang", if (Tr.en) "en" else "ru").put("http", true).put("kiwi", true).put("f", JSONObject().put("live", live.isChecked).put("band", band()).put("type", listOf("", "owrx", "kiwi")[typePick.selectedItemPosition])).put("added", org.json.JSONArray(p.sources.map { it.url }))
        Place.parse(p.place)?.let { o.put("me", org.json.JSONArray().put(it.lat).put(it.lon)) }
        at?.let { o.put("at", it) }
        at = null
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val u = r.url
                    if (u.scheme == "sdr3x") all.firstOrNull { it.url == u.getQueryParameter("url") }?.let { take(it, u.host == "play") } // только адреса из базы
                    else runCatching { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                    return true
                }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame && v === web) { say(tr("Карта не загрузилась, проверьте интернет")); v.post { if (v === web) showMap(false) } }
                }
            }
            loadUrl(Catalog.LIST + "map.html#" + Uri.encode(o.toString()))
        }
        box.addView(web)
    }

    override fun onDestroy() { web?.destroy(); web = null; super.onDestroy() }

    private fun askPlace() {
        val p = Prefs(this)
        val e = EditText(this).apply { setText(p.place); hint = HINT; maxLines = 1; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        field = e
        val pad = (20 * resources.displayMetrics.density).toInt()
        val d = AlertDialog.Builder(this).setTitle(tr("Моё место")).setMessage(tr("QTH-локатор или координаты. Нужно, чтобы показать расстояние до приёмников. Хранится только на этом телефоне."))
            .setView(LinearLayout(this).apply { setPadding(pad, 0, pad, 0); addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            .setNegativeButton(tr("Отмена"), null).setNeutralButton(tr("Определить"), null).setPositiveButton(tr("Сохранить"), null).show()
        d.setOnDismissListener { field = null; if (intent.getBooleanExtra(PLACE, false)) finish() }
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = e.text.toString().trim()
            if (t.isNotEmpty() && Place.parse(t) == null) e.error = tr("Примеры: KO85ts или 55.75, 37.62") else { p.place = t; d.dismiss(); showMap(web != null) }
        }
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) locate()
            else requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, got: IntArray) {
        if (got.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) locate() else say(tr("Нет разрешения, введите место вручную"))
    }

    /** Хватает приблизительного места: точное не запрашиваем. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun locate() {
        val m = getSystemService(LocationManager::class.java)
        fun show(l: android.location.Location?) {
            if (isDestroyed) return
            if (l == null) { field?.hint = HINT; say(tr("Не удалось определить место, введите его вручную")) }
            else field?.apply { error = null; setText(Place(l.latitude, l.longitude).locator); setSelection(text.length) }
        }
        val on = runCatching { m.getProviders(true) }.getOrDefault(emptyList())
        val last = on.mapNotNull { runCatching { m.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        if (last != null) { show(last); return }
        val from = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { it in on }
        if (from == null) { say(tr("Геолокация на телефоне выключена")); return }
        field?.apply { setText(""); hint = tr("Определяю место…") }
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) m.getCurrentLocation(from, null, mainExecutor) { show(it) }
            else @Suppress("DEPRECATION") m.requestSingleUpdate(from, object : android.location.LocationListener {
                override fun onLocationChanged(l: android.location.Location) = show(l)
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) = show(null)
                @Deprecated("Нужен до Android 10") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
            }, mainLooper)
        }.onFailure { show(null) }
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    /** Добавить приёмник в справочник; play: сразу слушать. */
    private fun take(i: Item, play: Boolean) {
        val s = Catalog.add(this, i)
        if (!play) {
            if (Radio.source == Source.NONE) Radio.setSource(this, s.id)
            say(tr("Добавлен: {}", s.name))
            draw()
            return
        }
        Radio.setSource(this, s.id)
        if (!Radio.active) RadioService.send(this, RadioService.PLAY)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    companion object { const val MAP = "map"; /** Только спросить место и вернуться. */ const val PLACE = "place"; private val HINT = tr("KO85ts или 55.75, 37.62") }
}
