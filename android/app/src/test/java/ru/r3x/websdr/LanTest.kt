package ru.r3x.websdr

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class LanTest {
    private val a = listOf("DEMO", "", ""); private val b = listOf("DEMO 2", "kiwi", "1"); private val k = "s:https://sdr.example.org/"

    @Test fun touchAndMerge() {
        val first = LanData.touch(mapOf(k to a), null, 1000); assertEquals(1, first[k]!!.at)
        assertEquals(first, LanData.touch(mapOf(k to a), first, 2000))
        assertEquals(LanItem(k, 3000, b), LanData.touch(mapOf(k to b), first, 3000)[k])
        val gone = LanData.touch(emptyMap(), first, 4000); assertEquals(LanItem(k, 4000, null), gone[k])
        assertEquals(null, LanData.merge(first, gone.values.toList())[k]!!.value) // удаление доходит
        assertEquals(b, LanData.merge(gone, listOf(LanItem(k, 5000, b)))[k]!!.value) // более поздняя правка возвращает
        assertEquals(9001, LanData.touch(mapOf(k to b), mapOf(k to LanItem(k, 9000, a)), 10)[k]!!.at) // часы отстают, но правка новее
        assertTrue(LanData.touch(emptyMap(), gone, 4000 + 200L * 24 * 3600 * 1000).isEmpty())
        val x = LanItem(k, 7, a); val y = LanItem(k, 7, b); assertEquals(LanData.pick(x, y), LanData.pick(y, x)) // порядок не важен
        assertEquals(a, LanData.pick(LanItem(k, 7, null), x).value)
    }

    @Test fun strangeDataIsDropped() {
        val good = """{"k":"b:145500000","t":5,"v":["DEMO","nfm"]}"""
        val bad = listOf("{}", "1", """{"k":"s:javascript:1","t":5,"v":["x","",""]}""", """{"k":"b:-5","t":5,"v":["x","nfm"]}""", """{"k":"b:145500000","t":0,"v":["x","nfm"]}""", """{"k":"b:145500000","t":5,"v":[" "]}""", """{"k":"b:145500000","t":5}""", """{"k":"$k#x","t":5,"v":null}""", """{"k":"z:1","t":5,"v":null}""")
        assertEquals(listOf(LanItem("b:145500000", 5, listOf("DEMO", "nfm"))), LanData.decode(JSONArray("[" + (bad.dropLast(2) + bad.last() + good).joinToString(",") + "]")))
        val l = listOf(LanItem(k, 5, a), LanItem("b:7074000", 6, null)); assertEquals(l, LanData.decode(JSONArray(LanData.encode(l).toString())))
    }

    @Test fun network() {
        val n = LanNet("wlan0", "192.168.0.40", 24); assertEquals("192.168.0.0/24", n.subnet)
        assertTrue("192.168.0.7" in n); assertFalse("192.168.2.7" in n); assertFalse("8.8.8.8" in n); assertFalse("::1" in n)
        assertEquals("172.16.0.0/12", LanNet("eth0", "172.20.1.1", 12).subnet)
    }

    /** Данные устройства в памяти. */
    private class Store(vararg p: Pair<String, List<String>>) {
        @Volatile var now = mapOf(*p); var marks: Map<String, LanItem>? = null
        @Synchronized fun exchange(t: List<LanItem>?): LanResult {
            val m = LanData.touch(now, marks, System.currentTimeMillis()); marks = m
            if (t == null) return LanResult(m.values.toList())
            val all = LanData.merge(m, t); marks = all; now = all.filter { it.value.value != null }.mapValues { it.value.value!! }
            return LanResult(all.values.toList(), 0, 0, 0)
        }
        @Synchronized fun set(m: Map<String, List<String>>) { marks = LanData.touch(now, marks, System.currentTimeMillis()); now = m; marks = LanData.touch(now, marks, System.currentTimeMillis()) }
    }
    private fun device(name: String, port: Int, s: Store): LanSync {
        val f = File.createTempFile("lan", ".json").apply { deleteOnExit() }
        val key = LanKey.create().encode(); f.writeText(JSONObject().put("key", key.first).put("cert", key.second).put("port", port).toString())
        return LanSync(f, name, s::exchange, {}) { LanNet("lo0", "127.0.0.1", 8) }.apply { start(); window(true); until { state.net != null }; allow(true) }
    }
    private fun until(what: String = "", f: () -> Boolean) { val t = System.currentTimeMillis() + 15000; while (!f()) { assertTrue("не дождались $what", System.currentTimeMillis() < t); Thread.sleep(20) } }

    @Test fun twoPhones() {
        val s1 = Store(k to a, "b:145500000" to listOf("DEMO", "nfm")); val s2 = Store("b:7074000" to listOf("FT8", "usb"))
        val x = device("X", 17391, s1); val y = device("Y", 17392, s2)
        x.pairWith("127.0.0.1:17392"); until("отказ") { x.state.pair?.step == "fail" } // там не нажато «Показать адрес»
        y.waitDevice(); until("порт") { y.state.open }
        x.pairWith("127.0.0.1:17392"); until("код") { x.state.pair?.step == "compare" && y.state.pair?.step == "compare" }
        assertEquals(x.state.pair!!.code, y.state.pair!!.code); assertTrue(Regex("\\d{6}").matches(x.state.pair!!.code))
        x.answerPair(true); Thread.sleep(100); assertTrue(x.state.peers.isEmpty()); y.answerPair(true)
        until("обмен") { s1.now.size == 3 && s2.now == s1.now }
        s2.set(s2.now - k); y.syncNow(); until("удаление") { s1.now.size == 2 }
        y.revoke(y.state.peers[0].print); x.syncNow(); until("доступ отозван") { x.state.peers[0].let { !it.ok && it.text.isNotEmpty() } }
        x.stop(); y.stop()
    }

    @Test fun codesDiffer() {
        val x = device("X", 17393, Store()); val y = device("Y", 17394, Store(k to a))
        y.waitDevice(); until { y.state.open }; x.pairWith("127.0.0.1:17394"); until { x.state.pair?.step == "compare" && y.state.pair?.step == "compare" }
        y.answerPair(false); x.answerPair(true); until { x.state.pair?.step == "fail" }
        assertTrue(x.state.peers.isEmpty() && y.state.peers.isEmpty()); x.stop(); y.stop()
        assertNotEquals(LanKey.code("a", "b", "1", "2"), LanKey.code("a", "c", "1", "2"))
    }

    /** Телефон и настоящая половина для компьютера: desktop/lan.js. */
    @Test fun phoneAndComputer() {
        val js = File("../../desktop/test/peer.mjs"); assumeTrue(js.exists())
        val node = listOf("/opt/homebrew/bin/node", "/usr/local/bin/node", "/usr/bin/node").firstOrNull { File(it).exists() }; assumeTrue(node != null)
        for (phoneCalls in listOf(true, false)) {
            val port = if (phoneCalls) 17395 else 17397
            val p = ProcessBuilder(node, js.path, "${port + 1}").redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val last = java.util.concurrent.atomic.AtomicReference(JSONObject()); val refused = java.util.concurrent.atomic.AtomicReference("")
            Thread { p.inputStream.bufferedReader().forEachLine { l -> JSONObject(l).let { if (it.has("refused")) refused.set(it.getString("refused")) else last.set(it) } } }.apply { isDaemon = true }.start()
            fun tell(s: String) { p.outputStream.write((s + "\n").toByteArray()); p.outputStream.flush() }
            fun step() = last.get().optJSONObject("pair")?.optString("step")
            val s = Store(k to b, "b:145500000" to listOf("Репитер DEMO", "nfm")); val x = device("Телефон", port, s)
            try {
                tell("""put {"b:7074000":["FT8","usb"]}"""); until("put") { last.get().optJSONObject("now")?.length() == 1 }
                if (phoneCalls) { tell("waitDevice"); until("порт") { last.get().optBoolean("open") }; x.pairWith("127.0.0.1:${port + 1}") }
                else { x.waitDevice(); until("порт") { x.state.open }; tell("""bad {"host":"127.0.0.1","port":$port}"""); until("чужой") { refused.get() == "unknown" }; tell("pairWith \"127.0.0.1:$port\"") }
                until("код") { x.state.pair?.step == "compare" && step() == "compare" }
                assertEquals(x.state.pair!!.code, last.get().getJSONObject("pair").getString("code"))
                x.answerPair(true); tell("answerPair true")
                until("обмен") { s.now.size == 3 && last.get().getJSONObject("now").length() == 3 }
                assertEquals("Репитер DEMO", last.get().getJSONObject("now").getJSONArray("b:145500000").getString(0)); assertEquals(listOf("FT8", "usb"), s.now["b:7074000"])
                s.set(s.now - k); x.syncNow(); until("удаление на компьютере") { last.get().getJSONObject("now").length() == 2 }
                tell("""put {"b:145500000":["Репитер DEMO","nfm"]}"""); tell("syncNow"); until("удаление на телефоне") { s.now.size == 1 }
            } finally { x.stop(); p.destroy() }
        }
    }
}
