package ru.r3x.websdr

import org.json.JSONArray
import org.json.JSONObject
import ru.r3x.websdr.LanKey.Companion.hex
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/** Своё устройство. print: отпечаток его ключа, только по нему и пускаем. */
data class LanPeer(val print: String, val name: String, val host: String, val port: Int, val at: Long = 0, val text: String = "", val ok: Boolean = true)
/** step: wait адрес показан, connect, compare сверка кода, done, fail. */
data class LanPair(val step: String, val name: String = "", val code: String = "", val answered: Boolean = false, val text: String = "")
data class LanVisit(val at: Long, val address: String, val who: String, val text: String)
/** Всё, что показывает экран. allowed null: про эту сеть ещё не спрашивали. */
data class LanState(val auto: Boolean = false, val port: Int = LanSync.PORT, val net: LanNet? = null, val allowed: Boolean = false, val open: Boolean = false, val problem: String = "",
                    val peers: List<LanPeer> = emptyList(), val visits: List<LanVisit> = emptyList(), val pair: LanPair? = null, val busy: String = "")

/**
 * Синхронизация закладок и источников по Wi-Fi, как в QSO-LOG; то же для компьютера: desktop/lan.js.
 * Сеть не сканируется. Открыт один порт TCP на адресе домашней сети, и только пока он нужен: сеть разрешена, есть своё устройство или его добавляют,
 * включён автоматический обмен или открыто окно. Чужие ключи и адреса не из этой сети отклоняются. Всё внутри TLS.
 */
class LanSync(private val file: File, private val device: String, private val exchange: (List<LanItem>?) -> LanResult, private val onState: (LanState) -> Unit = {}, private val findNet: () -> LanNet? = { LanNet.find() }) {
    @Volatile var state = LanState(); private set
    private var me: LanKey? = null
    private val homes = HashSet<String>()
    @Volatile private var window = false
    private var timer: ScheduledExecutorService? = null
    private var server: ServerSocket? = null
    private val workers = Executors.newCachedThreadPool { r -> Thread(r, "lan").apply { isDaemon = true } }
    private val guests = Semaphore(4)
    private val one = ReentrantLock()
    private val due = HashMap<String, Long>()
    private val fails = HashMap<String, Int>()
    private val forced = HashSet<String>()
    private var changedAt = 0L
    private var netAt = 0L
    private var pairSocket: Socket? = null
    private var decision: CompletableFuture<Boolean>? = null

    init { load() }

    // ---------- что делает пользователь ----------
    /** Программа на экране. */
    fun start() = synchronized(this) {
        if (timer != null) return
        netAt = 0; state.peers.forEach { due[it.print] = 0 }
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lan-timer").apply { isDaemon = true } }.also { it.scheduleWithFixedDelay({ runCatching { tick() } }, 0, 1000, TimeUnit.MILLISECONDS) }
    }
    fun stop() {
        synchronized(this) { timer?.shutdownNow(); timer = null }
        cancelPair(); close()
    }
    fun window(on: Boolean) { window = on; if (!on) cancelPair(); soon() }
    fun setAuto(on: Boolean) { set { it.copy(auto = on) }; save(); syncNow() }
    fun allow(on: Boolean) { val n = state.net ?: return; synchronized(this) { if (on) homes += n.subnet else homes -= n.subnet }; set { it.copy(allowed = on) }; save(); soon() }
    fun revoke(print: String) { set { s -> s.copy(peers = s.peers.filter { it.print != print }) }; save(); soon() }
    fun syncNow(print: String? = null) { synchronized(this) { state.peers.filter { print == null || it.print == print }.forEach { due[it.print] = 0; fails.remove(it.print); forced += it.print } }; soon() }
    /** Закладки или источники изменились здесь. */
    fun changed() { changedAt = System.currentTimeMillis() }

    // ---------- добавление устройства ----------
    fun waitDevice() { if (!state.allowed) return; cancelPair(); waitUntil = System.currentTimeMillis() + PAIR; set { it.copy(pair = LanPair("wait")) }; soon() }
    private var waitUntil = 0L

    fun pairWith(address: String) {
        cancelPair(); set { it.copy(pair = LanPair("connect")) }
        workers.execute {
            try {
                val m = Regex("""\s*(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?\s*""").matchEntire(address) ?: throw Told(tr("Введите адрес, например 192.168.0.20"))
                val host = m.groupValues[1]; val port = m.groupValues[2].toIntOrNull() ?: PORT
                connect(host, port).use { s ->
                    pairSocket = s
                    val inp = DataInputStream(s.inputStream.buffered()); val out = DataOutputStream(s.outputStream.buffered())
                    val mine = LanKey.random()
                    write(out, hello("pair").put("commit", LanKey.sha(mine.toByteArray()).hex()))
                    val r = read(inp, SHORT); refused(r)
                    val theirs = r.optString("number"); write(out, JSONObject().put("number", mine))
                    compare(s, inp, out, name(r), host, port, LanKey.code(id().print, print(s), mine, theirs), true)
                }
            } catch (e: Exception) { pairFailed(e) }
        }
    }

    /** Звонящий сначала присылает отпечаток своего числа и открывает его после нашего: посредник не может подобрать код. */
    private fun pairAnswer(s: SSLSocket, first: JSONObject, inp: DataInputStream, out: DataOutputStream) {
        pairSocket = s
        val mine = LanKey.random()
        write(out, JSONObject().put("ok", true).put("device", device).put("number", mine))
        val theirs = read(inp, SHORT).optString("number")
        if (LanKey.sha(theirs.toByteArray()).hex() != first.optString("commit")) throw Told(tr("Другое устройство ответило непонятно"))
        compare(s, inp, out, name(first), s.inetAddress.hostAddress!!, port(first), LanKey.code(print(s), id().print, theirs, mine), false)
    }

    private fun compare(s: SSLSocket, inp: DataInputStream, out: DataOutputStream, name: String, host: String, port: Int, code: String, calls: Boolean) {
        val d = CompletableFuture<Boolean>(); decision = d
        set { it.copy(pair = LanPair("compare", name, code)) }
        val yes = runCatching { d.get(PAIR, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        write(out, JSONObject().put("match", yes))
        if (!yes) { if (state.pair != null) set { it.copy(pair = LanPair("fail", text = tr("Устройство не добавлено. Если коды были разными, проверьте адрес и сеть и попробуйте ещё раз."))) }; return }
        s.soTimeout = PAIR.toInt()
        if (!read(inp, SHORT).optBoolean("match")) throw Told(tr("На другом устройстве ответили «Нет»: оно не добавлено."))
        val them = print(s)
        synchronized(this) { due[them] = System.currentTimeMillis() + if (calls) 800 else 30_000; if (calls) forced += them }
        set { st -> st.copy(peers = st.peers.filter { it.print != them } + LanPeer(them, name, host, port), pair = LanPair("done", name)) }
        save()
    }

    fun answerPair(same: Boolean) { val c = state.pair?.takeIf { it.step == "compare" } ?: return; if (same) set { it.copy(pair = c.copy(answered = true)) }; decision?.complete(same) }
    fun cancelPair() { decision?.complete(false); runCatching { pairSocket?.close() }; pairSocket = null; if (state.pair != null) set { it.copy(pair = null) }; soon() }
    private fun pairFailed(e: Exception) { if (state.pair != null) set { it.copy(pair = LanPair("fail", text = reason(e))) } }

    // ---------- часы ----------
    private fun soon() { synchronized(this) { timer }?.let { runCatching { it.execute { runCatching { tick() } } } } }

    private fun tick() {
        if (!state.auto && !window) { if (server != null) close(); return }
        val now = System.currentTimeMillis()
        if (now - netAt >= 10_000) { netAt = now; val n = findNet(); if (n != state.net) { close(); set { it.copy(net = n, allowed = n != null && synchronized(this) { n.subnet in homes }, problem = "") }; synchronized(this) { state.peers.forEach { due[it.print] = 0 }; fails.clear() } } }
        if (state.pair?.step == "wait" && now > waitUntil) set { it.copy(pair = null) }
        val active = state.net != null && state.allowed
        val wanted = active && (state.peers.isNotEmpty() || state.pair?.step.let { it == "wait" || it == "compare" || it == "connect" && server != null })
        if (wanted && server == null) open() else if (!wanted && server != null) close()
        if (!active || one.isLocked) return
        if (changedAt != 0L && now - changedAt > 2000) { changedAt = 0; if (state.auto) synchronized(this) { state.peers.forEach { due[it.print] = 0 } } }
        val p = synchronized(this) { state.peers.firstOrNull { (state.auto || it.print in forced) && now >= (due[it.print] ?: 0) }?.also { due[it.print] = now + EVERY; forced -= it.print } } ?: return
        workers.execute { call(p) }
    }

    // ---------- порт ----------
    private fun open() {
        val n = state.net ?: return
        try {
            val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName(n.address), state.port), 8) } // только адрес домашней сети: VPN этот порт не видит
            server = s
            Thread({ accept(s, n) }, "lan-port").apply { isDaemon = true }.start()
            set { it.copy(open = true, problem = "") }
        } catch (e: IOException) { runCatching { server?.close() }; server = null; val t = tr("Порт {} занят другой программой", state.port); if (state.problem != t) set { it.copy(open = false, problem = t) } }
    }
    private fun close() { runCatching { server?.close() }; server = null; if (state.open) set { it.copy(open = false) } }

    private fun accept(srv: ServerSocket, n: LanNet) {
        while (!srv.isClosed) {
            val s = try { srv.accept() } catch (e: IOException) { return }
            val from = s.inetAddress.hostAddress!!
            if (from !in n) { runCatching { s.close() }; visit(from, "", tr("отклонено: адрес не из вашей сети")); continue }
            if (!guests.tryAcquire()) { runCatching { s.close() }; continue }
            workers.execute { try { s.use { serve(it, from) } } catch (e: Exception) { runCatching { s.close() } } finally { guests.release() } }
        }
    }

    private fun serve(raw: Socket, from: String) {
        raw.soTimeout = 10_000
        val s = try { id().secure(raw, false) } catch (e: IOException) { visit(from, "", tr("отклонено: это не SDR3X")); return }
        val inp = DataInputStream(s.inputStream.buffered()); val out = DataOutputStream(s.outputStream.buffered())
        val p = state.peers.firstOrNull { it.print == print(s) }
        val first = read(inp, if (p == null) SHORT else LONG)
        fun no(why: String) = write(out, JSONObject().put("ok", false).put("error", why))
        if (first.optString("app") != "SDR3X") return
        if (first.optInt("version") != VERSION) return no("version")
        when (first.optString("do")) {
            "pair" -> {
                val free = synchronized(this) { (state.pair?.step == "wait").also { if (it) state = state.copy(pair = LanPair("connect")) } }
                if (!free) { no("closed"); visit(from, name(first), tr("отклонено: добавление устройств закрыто")); return }
                try { pairAnswer(s, first, inp, out) } catch (e: Exception) { pairFailed(e) }
            }
            "sync" -> {
                if (p == null) { no("unknown"); visit(from, name(first), tr("отклонено: нет среди ваших устройств")); return }
                if (!one.tryLock()) return no("busy")
                try {
                    set { it.copy(busy = p.print) }
                    val r = exchange(LanData.decode(first.getJSONArray("items")))
                    write(out, JSONObject().put("ok", true).put("items", LanData.encode(r.items)).put("took", r.got + r.gone))
                    finished(p.copy(host = from, port = port(first)), r)
                } finally { one.unlock(); set { it.copy(busy = "") } }
            }
        }
    }

    // ---------- звонок своему устройству ----------
    private fun connect(host: String, port: Int): SSLSocket {
        val n = state.net ?: throw Told(tr("Нет домашней сети: подключитесь к Wi-Fi"))
        if (!state.allowed) throw Told(tr("Сначала разрешите синхронизацию в этой сети"))
        if (host !in n) throw Told(tr("Адрес {} не из вашей сети ({}). Оба устройства должны быть в одной сети.", host, n.subnet))
        val s = Socket()
        try {
            s.bind(InetSocketAddress(InetAddress.getByName(n.address), 0)) // не через VPN
            s.connect(InetSocketAddress(InetAddress.getByName(host), port), 4000); s.soTimeout = 15_000
        } catch (e: IOException) { runCatching { s.close() }; throw Away(tr("Нет соединения с {}:{}. Откройте на другом устройстве SDR3X и это же окно.", host, port)) }
        return try { id().secure(s, true) } catch (e: IOException) { runCatching { s.close() }; throw if (e is SSLException || e is SocketTimeoutException) Told(tr("По адресу {} отвечает не SDR3X", host)) else e }
    }

    private fun call(p: LanPeer) {
        if (!one.tryLock()) return again(p)
        try {
            set { it.copy(busy = p.print) }
            connect(p.host, p.port).use { s ->
                if (print(s) != p.print) throw Away(tr("По адресу {} теперь другое устройство", p.host)) // ему не говорим ничего
                val inp = DataInputStream(s.inputStream.buffered()); val out = DataOutputStream(s.outputStream.buffered())
                write(out, hello("sync").put("items", LanData.encode(exchange(null).items)))
                val r = read(inp, LONG); refused(r)
                val mine = exchange(LanData.decode(r.getJSONArray("items")))
                finished(p, LanResult(mine.items, mine.got, mine.gone, r.optInt("took").coerceAtLeast(0))) // сколько нашего принято, знает ответивший
            }
        } catch (e: Refused) { if (e.why == "busy") again(p) else failed(p, e) } catch (e: Exception) { failed(p, e) } finally { one.unlock(); set { it.copy(busy = "") } }
    }
    private fun again(p: LanPeer) = synchronized(this) { due[p.print] = System.currentTimeMillis() + 1000 + (Math.random() * 4000).toLong(); forced += p.print; Unit }

    private fun finished(p: LanPeer, r: LanResult) {
        val t = if (r.got + r.gone + r.sent == 0) tr("всё одинаково") else tr("получено {}, отправлено {}, удалено {}", r.got, r.sent, r.gone)
        synchronized(this) { due[p.print] = System.currentTimeMillis() + EVERY; fails.remove(p.print) }
        peer(p.print) { it.copy(host = p.host, port = p.port, at = System.currentTimeMillis(), text = t, ok = true) }; save()
    }
    private fun failed(p: LanPeer, e: Exception) {
        synchronized(this) { val n = (fails[p.print] ?: 0) + 1; fails[p.print] = n; due[p.print] = System.currentTimeMillis() + minOf(EVERY, n * 60_000L) }
        peer(p.print) { it.copy(ok = false, text = reason(e)) }
    }

    // ---------- общее ----------
    private open class Told(m: String) : Exception(m)
    private class Away(m: String) : Told(m)
    private class Refused(val why: String) : Exception(why)
    private fun refused(r: JSONObject) { if (!r.optBoolean("ok")) throw Refused(r.optString("error")) }
    private fun reason(e: Exception) = when {
        e is Refused -> when (e.why) {
            "unknown" -> tr("Другое устройство не знает это. Добавьте его заново.")
            "closed" -> tr("На другом устройстве не нажато «Показать адрес»")
            "version" -> tr("Версии SDR3X разные: обновите программу на обоих устройствах")
            else -> tr("Другое устройство отказало")
        }
        e is Told -> e.message!!
        e is SocketTimeoutException -> tr("Другое устройство не ответило вовремя")
        else -> tr("Соединение прервалось")
    }
    private fun hello(what: String) = JSONObject().put("app", "SDR3X").put("version", VERSION).put("do", what).put("device", device).put("port", state.port)
    private fun id(): LanKey = synchronized(this) { me ?: LanKey.create().also { me = it; save() } }
    private fun print(s: SSLSocket) = LanKey.print(s.session.peerCertificates.first())
    private fun name(j: JSONObject) = j.optString("device").filter { !it.isISOControl() }.trim().take(40).ifEmpty { tr("Устройство без имени") }
    private fun port(j: JSONObject) = j.optInt("port").takeIf { it in 1..65535 } ?: PORT
    private fun set(f: (LanState) -> LanState) { onState(synchronized(this) { f(state).also { state = it } }) }
    private fun peer(print: String, f: (LanPeer) -> LanPeer) = set { s -> s.copy(peers = s.peers.map { if (it.print == print) f(it) else it }) }
    private fun visit(a: String, who: String, text: String) = set { s -> s.copy(visits = (listOf(LanVisit(System.currentTimeMillis(), a, who, text)) + s.visits.filter { it.address != a || it.text != text }).take(10)) }

    private fun write(out: DataOutputStream, j: JSONObject) { val b = j.toString().toByteArray(); out.writeInt(b.size); out.write(b); out.flush() }
    private fun read(inp: DataInputStream, max: Int): JSONObject {
        val n = inp.readInt(); if (n !in 2..max) throw IOException("size")
        return try { JSONObject(String(ByteArray(n).also(inp::readFully))) } catch (e: org.json.JSONException) { throw IOException("json") }
    }

    private fun load() {
        val j = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        me = LanKey.decode(j.optString("key"), j.optString("cert")) ?: return // без своего ключа остальные это устройство не узнают
        j.optJSONArray("homes")?.let { a -> for (i in 0 until a.length()) homes += a.getString(i) }
        val a = j.optJSONArray("peers") ?: JSONArray()
        state = LanState(auto = j.optBoolean("auto"), port = j.optInt("port", PORT), peers = (0 until a.length()).map { a.getJSONObject(it) }.map { LanPeer(it.getString("print"), it.getString("name"), it.getString("host"), it.getInt("port"), it.optLong("at"), it.optString("text")) })
    }
    private fun save() = synchronized(this) {
        val s = state; val k = me?.encode()
        val j = JSONObject().put("key", k?.first ?: "").put("cert", k?.second ?: "").put("auto", s.auto).put("port", s.port).put("homes", JSONArray(homes))
            .put("peers", JSONArray(s.peers.map { JSONObject().put("print", it.print).put("name", it.name).put("host", it.host).put("port", it.port).put("at", it.at).put("text", it.text) }))
        runCatching { val t = File(file.path + ".tmp"); t.writeText(j.toString()); t.renameTo(file) }
        Unit
    }

    companion object {
        const val PORT = 7374
        const val VERSION = 1
        private const val EVERY = 5 * 60_000L
        private const val PAIR = 5 * 60_000L
        private const val SHORT = 4096
        private const val LONG = 5_000_000
    }
}
