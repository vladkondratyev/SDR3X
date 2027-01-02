package ru.r3x.websdr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CoreTest {
    private fun res(n: String) = javaClass.getResourceAsStream("/$n")!!.readBytes()

    /** Запись с приёмника декодируется так же, как родным JS-кодом OpenWebRX. */
    @Test fun adpcmMatchesReference() {
        val b = ByteBuffer.wrap(res("audio.bin")).order(ByteOrder.LITTLE_ENDIAN)
        val c = ImaAdpcm()
        val out = ByteArrayOutputStream()
        while (b.hasRemaining()) {
            val d = ByteArray(b.int).also { b.get(it) }
            c.decodeStream(d, 0, false).forEach { out.write(it.toInt() and 255); out.write(it.toInt() shr 8 and 255) }
        }
        assertTrue(out.size() > 20000)
        assertArrayEquals(res("audio.pcm"), out.toByteArray())
    }

    @Test fun fftFrameSize() = assertEquals(2048 + 10, ImaAdpcm().decodeFrame(ByteArray(1030), 1).size)

    @Test fun urls() {
        assertEquals("https://sdr.example.org/", Net.parse(" sdr.example.org ").toString())
        assertEquals("http://192.168.0.10:8073/", Net.parse("http://192.168.0.10:8073").toString())
        assertEquals("https://h.ru/sdr/", Net.parse("https://u:p@h.ru/sdr?x=1#y").toString())
        assertNull(Net.parse(""))
        assertTrue(Net.isLan("192.168.0.5"))
        assertFalse(Net.isLan("203.0.113.5"))
        assertFalse(Net.isLan("10.1.1.1.evil.ru"))
    }

    @Test fun scannerHoldsAndReleases() {
        val s = ScanLogic(3000)
        fun lv(a: Float, b: Float) = linkedMapOf(1L to a, 2L to b)
        assertNull(s.step(lv(-70f, -70f), -60f, 0))
        assertNull(s.step(lv(-70f, -40f), -60f, 200))          // одиночный всплеск не считается
        assertEquals(2L, s.step(lv(-70f, -40f), -60f, 400))
        assertEquals(2L, s.step(lv(-30f, -40f), -60f, 600))    // не бросает занятый канал
        assertEquals(2L, s.step(lv(-30f, -70f), -60f, 3500))   // ждёт ответа корреспондента
        assertNull(s.step(lv(-30f, -70f), -60f, 3700))
        assertEquals(1L, s.step(lv(-30f, -70f), -60f, 3900))
        s.skip()
        repeat(5) { assertNull(s.step(lv(-30f, -70f), -60f, 4000L + it)) }
        s.step(lv(-70f, -70f), -60f, 5000)                     // передача кончилась, канал снова в работе
        s.step(lv(-30f, -70f), -60f, 5200)
        assertEquals(1L, s.step(lv(-30f, -70f), -60f, 5400))
    }

    @Test fun scannerStayLimitAndPriority() {
        val s = ScanLogic(3000, 10000)
        fun lv(a: Float, b: Float) = linkedMapOf(1L to a, 2L to b)
        s.step(lv(-30f, -70f), -60f, 0)
        assertEquals(1L, s.step(lv(-30f, -70f), -60f, 200))
        assertEquals(1L, s.step(lv(-30f, -70f), -60f, 10000))
        assertNull(s.step(lv(-30f, -70f), -60f, 10300))        // лимит стоянки
        assertNull(s.step(lv(-30f, -70f), -60f, 10500))        // и не возвращается, пока передача идёт
        s.step(lv(-30f, -30f), -60f, 10700)
        assertEquals(2L, s.step(lv(-30f, -30f), -60f, 10900))
        s.step(lv(-70f, -30f), -60f, 11100, 1L)                // пауза снимает запрет
        assertEquals(2L, s.step(lv(-30f, -30f), -60f, 11300, 1L))
        assertEquals(1L, s.step(lv(-30f, -30f), -60f, 11500, 1L)) // приоритет перебивает занятый канал
    }

    @Test fun activityLog() {
        val t = ActivityTracker(3000)
        val started = ArrayList<Long>(); val ended = ArrayList<Heard>()
        fun st(now: Long, vararg v: Float) = t.step(v.mapIndexed { i, x -> i.toLong() to x }.toMap(), -60f, now, { f, _ -> started += f }, { ended += it })
        st(0, -30f, -70f, -70f, -70f); assertTrue(started.isEmpty())
        st(200, -30f, -70f, -70f, -70f); assertEquals(listOf(0L), started)
        st(1000, -25f, -50f, -70f, -70f); st(1200, -70f, -70f, -70f, -70f) // одиночный всплеск на канале 1
        st(5000, -70f, -70f, -70f, -70f)
        assertEquals(listOf(Heard(0, 1000, 0, -25f)), ended)
        st(6000, -30f, -30f, -30f, -30f); st(6200, -30f, -30f, -30f, -30f) // помеха на всём диапазоне
        assertEquals(1, started.size)
        assertEquals(Heard(1, 2, 145500000, -40f, "Вызывная 2 м"), Monitor.parse("1\t2\t145500000\t-40\tВызывная 2 м"))
        assertNull(Monitor.parse("мусор"))
    }

    @Test fun noiseIgnoresSignals() {
        val f = FloatArray(2048) { -100f }
        val a = Scanner.noiseLevel(f, 145010000, 1920000)
        for (i in 900 until 1300) f[i] = -20f
        assertEquals(a, Scanner.noiseLevel(f, 145010000, 1920000), 0.01f)
    }

    @Test fun zoomSteps() {
        val r = 1920000L
        assertEquals(1f, Zoom.fromSlider(0, r), 0.001f)
        assertEquals(10000f, r / Zoom.fromSlider(4 * Zoom.STEP, r), 1f) // 4 нажатия: канал ЧМ по ширине
        for (p in 0..100) assertEquals(p, Zoom.toSlider(Zoom.fromSlider(p, r), r))
        val z = Zoom.fromSlider(100, r)
        assertEquals(0.75f, Zoom.centered(0.75f, z) + 0.5f / z, 0.0001f)
        assertEquals(0f, Zoom.centered(0.001f, 4f), 0f)
        assertEquals(1f, Zoom.max(0), 0f)
    }

    @Test fun palettes() {
        val g = Look.gradient(intArrayOf(0x000000, 0xFF8000), 256)
        assertEquals(256, g.size); assertEquals(0xFF000000.toInt(), g[0]); assertEquals(0xFFFF8000.toInt(), g[255])
        assertEquals(0xFF804000.toInt(), g[128])
        for (p in Look.PRESETS) {
            assertEquals(p.scheme, Scheme.parse(p.scheme.encode()))
            assertTrue(p.name, p.palette in Look.PALETTES.indices)
            for (on in listOf(p.scheme.bg, p.scheme.panel)) {
                assertTrue(p.name, Look.contrast(p.scheme.text, on) >= 7)
                assertTrue(p.name, Look.contrast(p.scheme.accent, on) >= 4.5)
            }
            assertTrue(p.name, Look.contrast(p.scheme.dim, p.scheme.bg) >= 3)
        }
        Radio.colors = intArrayOf(0xFF000000.toInt(), 0xFFFF0000.toInt())
        Radio.invert = true
        assertEquals(listOf(0xFFFFFFFF.toInt(), 0xFF00FFFF.toInt()), Radio.palette!!.toList()); assertEquals(0xFFFFFFFF.toInt(), Radio.emptyColor)
        Radio.invert = false
        assertEquals(0xFFFF0000.toInt(), Radio.palette!![1]); Radio.colors = null
        assertNull(Scheme.parse("")); assertNull(Scheme.parse("1 2 3")); assertNull(Scheme.parse("a b c d e zz"))
        assertEquals(0xFF123456.toInt(), Look.PRESETS[0].scheme.with(2, 0xFF123456.toInt()).button)
    }

    @Test fun channelLevel() {
        val f = FloatArray(2048) { -100f }
        f[1024 + 523] = -40f // 145.500 при центре 145.010 и полосе 1.92 МГц
        assertEquals(-40f, Scanner.level(f, 145500000, 145010000, 1920000), 0.1f)
        assertTrue(Scanner.level(f, 145550000, 145010000, 1920000) < -85f)
    }

    @Test fun steps() {
        Radio.step = 12500; Radio.freq = 145500000
        assertEquals(145512500L, Radio.nextStep(true)); assertEquals(145487500L, Radio.nextStep(false))
        Radio.freq = 145501000
        assertEquals(145512500L, Radio.nextStep(true)); assertEquals(145500000L, Radio.nextStep(false))
    }

    @Test fun linksAndBands() {
        val l = Bands.link(" https://sdr.example.org/#freq=7112000,mod=lsb,sql=-150 ")!!
        assertEquals("https://sdr.example.org/", l.url.toString()); assertEquals(7112000L, l.freq); assertEquals("lsb", l.mod)
        val p = listOf(Profile("a|1", "Диапазон 40м / 6.6-7.6 MHz"), Profile("b|1", "2м 144-146 МГц"), Profile("c|1", "Один 144,5–145 MHz"), Profile("c|2", "70 см"))
        assertEquals(6600000L..7600000L, Bands.rangeFromName(p[0].name)); assertNull(Bands.rangeFromName("70 см"))
        assertEquals("a|1", Bands.find(p, emptyMap(), 7112000))
        assertEquals("b|1", Bands.find(listOf(p[2], p[3], p[1]), emptyMap(), 144800000)) // не мешает другим
        assertEquals("c|2", Bands.find(p, mapOf("c|2" to 430000000L..432000000L), 431000000))
        assertNull(Bands.find(p, emptyMap(), 100000000))
    }

    @Test fun switchGuardStaysBelowServerBan() {
        val g = SwitchGuard()
        var server = 0.0; var last = 0L; var done = 0
        g.connected(0)
        for (now in 0L..100000L step 500) if (g.wait(now) == 0) { // счёт как на сервере
            g.used(now); done++
            val add = 10 - (now - last) / 1000.0; last = now
            server = if (add < 0) 0.0 else server + add
            assertTrue(server < 30)
        }
        assertTrue(done > 5)
    }

    @Test fun droppedFrequencies() {
        val l = listOf(145500000L)
        assertTrue(Grid.isDropped(l, 145500000) && Grid.isDropped(l, 145503000))
        assertTrue(!Grid.isDropped(l, 145512500) && !Grid.isDropped(emptyList(), 145500000))
    }

    @Test fun gridScanner() {
        val c = 145010000L; val r = 1920000L
        val g = Grid.cells(c, r, 12500)
        assertTrue(g.all { it % 12500 == 0L } && 145500000L in g && g.size > 140)
        assertTrue(Grid.cells(100000000, 20000000, 1000).isEmpty())
        val f = FloatArray(2048) { -90f }
        val at = 1024 + ((145500000L - c) / 937.5).toInt()
        for (i in at - 8..at + 8) f[i] = -40f
        val hit = Grid.peaks(g.associateWith { Scanner.level(f, it, c, r) }, 12500, null).filterValues { it > -60 }.keys
        assertEquals(setOf(145500000L), hit)
        val dc = FloatArray(16384) { -90f }.also { it.fill(-30f, 8191, 8194) }
        assertTrue(Scanner.level(Grid.dropCenter(dc, 2048000), c, c, 2048000) < -70)
        assertEquals(-10f, Grid.shrink(FloatArray(16384) { if (it == 9999) -10f else -90f })[2499])
    }

    @Test fun place() {
        assertEquals("KO85ts", Place(55.75, 37.62).locator)
        assertEquals("QF56od", Place(-33.87, 151.21).locator)
        for (t in listOf("KO85ts", "ko85TS", "55.75, 37.62", "55.75 37.62", "55,75 37,62")) Place.parse(t)!!.let { assertEquals(t, 55.75, it.lat, 0.03); assertEquals(t, 37.62, it.lon, 0.05) }
        assertEquals(Place(55.5, 37.0), Place.parse("KO85"))
        for (t in listOf("", "Город", "ZZ99", "KO8", "95, 10", "55.75")) assertEquals(t, null, Place.parse(t))
        assertEquals(93.0, Place(55.75, 37.62).km(Place(54.92, 37.43)).toDouble(), 5.0)
    }

    // ---------- 2.0 ----------
    private fun kiwi(name: String, n: Int): ByteArray { // без org.json: в тестах его нет
        val t = res("kiwi.json").decodeToString()
        val part = if (name == "wf") t.substringAfter("\"wf\":[").substringBefore("]") else t.substringAfter("\"snd\":[").split("],")[n].trim('[', ']')
        return part.split(',').map { it.trim('[', ']', '}').toInt().toByte() }.toByteArray()
    }
    @Test fun kiwiFrames() {
        val s = kiwi("snd", 1)
        assertTrue(Kiwi.smeter(s) in -120f..-60f)
        assertEquals(2048, ImaAdpcm().apply { plainStart() }.plain(s, 10).size)
        val r = Kiwi.row(kiwi("wf", 0))
        assertEquals(1024, r.size)
        assertTrue(r.copyOf().apply { sort() }[512] in -110f..-70f)
        assertTrue(r.max() <= 0f && r[0] > -130f)
    }
    @Test fun kiwiWindows() {
        val w = Kiwi.window(Kiwi.find(7_100_000), 0)
        assertEquals(234375, w.rate); assertEquals(7_100_000, w.center); assertEquals(7, w.zoom)
        assertEquals(Kiwi.WINDOW, Kiwi.find(8_500_000))
        Kiwi.window(Kiwi.WINDOW, 10_000).let { assertEquals(it.rate / 2, it.center) }
        for (p in Kiwi.profiles) {
            val r = Bands.rangeFromName(p.name) ?: continue
            val k = Kiwi.window(p.id, 0)
            assertTrue(p.name, k.center - k.rate / 2 <= r.first && k.center + k.rate / 2 >= r.last)
            assertEquals(p.id, Kiwi.find((r.first + r.last) / 2))
            assertFalse(Bands.shared(Kiwi.profiles, p.id))
        }
        assertEquals("am", Kiwi.startMod("k0|0", 200_000)); assertEquals("lsb", Kiwi.startMod(Kiwi.find(7_100_000), 7_100_000)); assertEquals("usb", Kiwi.startMod(Kiwi.WINDOW, 12_000_000))
    }
    @Test fun resampling() {
        val r = Resampler(20250.0, 12000)
        val src = ShortArray(20250) { (10000 * kotlin.math.sin(it / 20250.0 * 2 * Math.PI * 400)).toInt().toShort() }
        val out = (0 until 20250 step 1000).flatMap { r.run(src.copyOfRange(it, minOf(it + 1000, 20250))).toList() }
        assertTrue(out.size in 11999..12001)
        assertTrue(out.zipWithNext().count { (a, b) -> a < 0 && b >= 0 } in 399..401)
        val same = ShortArray(5); assertTrue(Resampler(11998.97, 12000).run(same) === same)
    }
    @Test fun shareLinks() {
        val s = Source("1", "Приём & Ко", "http://k.example:8073/", pass = "секрет", key = "ключ", type = Source.KIWI)
        val t = Bands.share(s, 7_100_000, "lsb")
        assertFalse(java.net.URLDecoder.decode(t, "UTF-8").let { "секрет" in it || "ключ" in it })
        val l = Bands.link(t)!!
        assertEquals("http://k.example:8073/", l.url.toString()); assertEquals(7_100_000, l.freq); assertEquals("lsb", l.mod); assertTrue(l.kiwi); assertEquals("Приём & Ко", l.name)
        assertNull(Bands.link("https://sdr.qso-log.ru/pwa/#rx=javascript%3Aalert(1)"))
        assertEquals("https://sdr.ru/", Bands.link("https://sdr.ru/#freq=7112000,mod=lsb")!!.url.toString())
    }
    @Test fun bandLabels() {
        assertEquals("2 м, 70 см", Item.bandText(listOf("2m", "70cm")))
        assertEquals("КВ, ДВ и СВ", Item.bandText(Item.BANDS.keys.take(12)))
        assertEquals(listOf(Triple(144.05e6, 145.97e6, "2 м")), Plan.within(144.05e6, 145.97e6))
    }
    @Test fun digital() {
        assertEquals(7074000L, Digi.freq("ft8", 7_100_000, 6_588_000L..7_612_000L, emptyList()))
        assertNull(Digi.freq("ft8", 7_074_500, 6_588_000L..7_612_000L, emptyList()))
        assertEquals(144_390_000L, Digi.freq("packet", 144_500_000, 144_000_000L..146_000_000L, listOf(Digi.Dial("packet", 144_390_000))))
        assertEquals(144_800_000L, Digi.freq("packet", 145_500_000, 144_000_000L..146_000_000L, listOf(Digi.Dial("packet", 145_825_000))))
        val ft = Digi.parse("secondary_demod", mapOf("mode" to "FT8", "msg" to "CQ R4DEMO LN28", "db" to -10, "freq" to 7075289, "timestamp" to 1L, "locator" to "LN28"))!!
        assertEquals("CQ R4DEMO LN28", ft.head); assertEquals(listOf("-10 дБ", "7075.3 кГц"), ft.info); assertEquals(48.5, ft.at!!.lat, 0.1)
        val ap = Digi.parse("secondary_demod", mapOf("mode" to "APRS", "source" to "ON7DEMO-7", "comment" to "ON7DEMO/P", "lat" to 50.96, "lon" to 3.97, "speed" to 0))!!
        assertEquals(listOf("ON7DEMO/P"), ap.info); assertEquals(Place(50.96, 3.97), ap.at)
        assertEquals(listOf("T#011"), Digi.parse("secondary_demod", mapOf("mode" to "APRS", "source" to "A", "data" to "T#011"))!!.info)
        assertNull(Digi.parse("metadata", mapOf("protocol" to "DMR", "slot" to "0", "sync" to "data")))
        val d = Digi.parse("metadata", mapOf("protocol" to "DMR", "slot" to "1", "sync" to "voice", "type" to "group", "source" to 2501234, "target" to 2501, "additional" to mapOf("callsign" to "R3DEMO", "fname" to "Ivan")))!!
        assertEquals("R3DEMO Ivan", d.head); assertEquals(listOf("слот 2", "группа 2501"), d.info)
        val l = Digi.add(Digi.add(Digi.add(emptyList(), ap, 1), ft, 2), ap, 3)
        assertEquals(listOf("ON7DEMO-7" to 3L, "CQ R4DEMO LN28" to 2L), l.map { it.head to it.time })
    }
    private fun send(text: List<String>, wpm: Int, noise: Double, amp: Double = 6000.0): ShortArray {
        val rnd = java.util.Random(3); val out = ArrayList<Short>(); val u = 14400.0 / wpm
        fun put(n: Double, on: Boolean) { val k = n.toInt(); for (i in 0 until k) { val e = minOf(1.0, i / 60.0, (k - i) / 60.0); out += ((if (on) amp * e * kotlin.math.sin(2 * Math.PI * 800 * out.size / 12000) else 0.0) + noise * rnd.nextGaussian()).toInt().coerceIn(-32768, 32767).toShort() } }
        put(18000.0, false)
        for (c in text) { if (c == " ") put(4 * u, false) else { for (x in c) { put(if (x == '-') 3 * u else u, true); put(u, false) }; put(2 * u, false) } }
        put(40000.0, false)
        return out.toShortArray()
    }
    @Test fun morse() {
        val msg = listOf("-.-.", "--.-", " ", "-..", ".", " ", ".-.", "...--", "-..-", ".", "-..", " ", "-.-")
        fun read(pcm: ShortArray, speed: Int = 0, rus: Boolean = false): Pair<String, Int> { val m = Morse(); m.setSpeed(speed); val s = pcm.toList().chunked(700).flatMap { m.push(it.toShortArray()) }.joinToString("") { Morse.letter(it, rus) }.trim(); return s to m.wpm }
        for ((w, n) in listOf(12 to 300.0, 20 to 2500.0, 30 to 1000.0)) read(send(msg, w, n)).let { assertEquals("CQ DE R3XED K", it.first); assertTrue("${it.second}", kotlin.math.abs(it.second - w) <= 3) }
        assertEquals("ЦЩ ДЕ Р3ЬЕД К", read(send(msg, 20, 300.0), rus = true).first)
        assertEquals("CQ DE R3XED K", read(send(msg, 20, 300.0), speed = 22).first)
        assertTrue(read(send(List(120) { " " }, 20, 3000.0)).first.length < 6)
    }
    @Test fun filterWidth() {
        assertEquals(150 to 2350, Filter.step(150 to 2750, "usb", false, 8000)); assertEquals(-2350 to -150, Filter.step(-2750 to -150, "lsb", false, 8000))
        assertEquals(750 to 850, Filter.step(700 to 900, "cw", false, 8000)); assertNull(Filter.step(750 to 850, "cw", false, 8000))
        assertEquals(-5000 to 5000, Filter.step(-4000 to 4000, "nfm", true, 8000)); assertNull(Filter.step(-6000 to 6000, "nfm", true, 6000)); assertNull(Filter.step(-75000 to 75000, "wfm", false, 8000))
        assertEquals(-6000 to 6000, Filter.fit(-7500 to 7500, "nfm", 6000)); assertNull(Filter.fit(null, "usb", 8000))
        assertEquals(150 to 1800, Filter.drag(150 to 2750, "usb", 1, 1810.0, 8000)); assertEquals(150 to 650, Filter.drag(150 to 2750, "usb", 1, -400.0, 8000))
        assertEquals(-2000 to -150, Filter.drag(-2750 to -150, "lsb", 0, -2010.0, 8000)); assertEquals(-3000 to 3000, Filter.drag(-4000 to 4000, "am", 1, 3020.0, 8000))
        assertEquals(-4000 to 4000, Filter.drag(-4000 to 4000, "am", 0, 500.0, 8000))
        assertEquals(-2500 to 2500, Filter.drag(-4000 to 4000, "nfm", 1, 300.0, 8000)); assertNull(Filter.fit(-1000 to 1000, "nfm", 8000)) // FM не уже 5 кГц
        assertTrue("\"nr_enabled\":true,\"nr_threshold\":10" in Filter.nrOwrx(2)); assertEquals(listOf("nr algo=0"), Filter.nrKiwi(0))
    }
    @Test fun nearestReceivers() {
        fun x(n: String, la: Double, lo: Double, ok: Boolean? = true) = Item(n, "https://$n/", Place(la, lo), ok = ok)
        val l = listOf(x("far", 60.0, 30.0), x("a", 55.85, 37.7), x("b", 55.86, 37.71), x("dead", 55.75, 37.6, false), x("c", 57.0, 39.0), x("d", 70.0, 30.0))
        assertEquals(listOf("a", "c", "far"), Catalog.nearest(l, Place(55.75, 37.6)).map { it.name })
    }
    /** Все tr("…") в исходниках и надписи разметки есть в словаре. */
    @Test fun labelsDoNotOverlap() {
        val items = listOf(200f to 60f, 190f to 60f, 210f to 60f, 390f to 60f, 5f to 60f, 202f to 60f); val l = Labels.place(items, 400f, 200f)
        assertEquals(204f, l[0].x, 0f); assertTrue(l.any { it.i == 3 } && l.any { it.i == 4 })
        for (a in l) { val e = a.x + items[a.i].second; assertTrue(a.x >= 0 && e <= 400 && (a.x > 200 || e < 200)); for (b in l) if (a !== b && a.row == b.row) assertTrue(e < b.x || b.x + items[b.i].second < a.x) }
    }
    private fun top(a: ShortArray) = a.maxOf { kotlin.math.abs(it.toInt()) } / 32768.0
    @Test fun levelling() {
        fun end(amp: Double): Double { val l = Leveler(); var m = 0.0; repeat(40) { m = top(l.run(ShortArray(1200) { i -> (kotlin.math.sin(i * 0.3) * amp * 32767).toInt().toShort() }, 12000)) }; return m }
        val quiet = end(0.05); val loud = end(0.9)
        assertTrue("$quiet", quiet > 0.12); assertTrue("$loud", loud < 0.3)
    }
    @Test fun reserveFollowsNetwork() {
        val r = Reserve(); var t = 0L
        repeat(50) { t += 200; r.packet(t) }; assertEquals(0.4, r.sec, 0.0)
        t += 1500; r.packet(t); assertTrue(r.sec in 1.5..3.0)
        repeat(6000) { t += 200; r.packet(t) }; assertEquals(0.4, r.sec, 0.0)
        r.reset(); t += 30000; r.packet(t); assertEquals(0.4, r.sec, 0.0)
        val h = Reserve(Reserve.HIGH); h.packet(0); h.packet(9000); assertEquals(2.5, h.sec, 0.0)
    }
    @Test fun modesOnShortWaves() {
        assertEquals("lsb", Modes.hf(7_100_000, "lsb")); assertEquals("lsb", Modes.hf(7_100_000, "nfm")); assertEquals("usb", Modes.hf(14_200_000)); assertEquals("am", Modes.hf(9_600_000))
        assertEquals("lsb", Modes.pick(7_100_000, "nfm", 145_500_000, false)); assertEquals("nfm", Modes.pick(7_100_000, "nfm", 7_000_000, true))
        assertEquals("nfm", Modes.pick(145_500_000, "lsb", 7_100_000, false)); assertEquals("usb", Modes.pick(144_300_000, "usb", 145_500_000, false)); assertEquals("nfm", Modes.pick(145_500_000, "nfm", 0, false))
    }
    @Test fun heardLog() {
        fun at(d: Int, h: Int, m: Int, s: Int = 0) = java.util.GregorianCalendar(2027, 0, d, h, m, s).timeInMillis
        fun rec(start: Long, sec: Int, f: Long = 145_500_000, n: String = "Вызывная") = Heard(start, start + sec * 1000, f, -60f, n)
        val l = listOf(rec(at(2, 10, 0), 5), rec(at(1, 23, 0), 5, 145_600_000, "=1+1;\"x\""), rec(at(-10, 9, 0), 5)); val now = at(2, 12, 0)
        assertEquals(listOf(3, 1, 2), listOf(0, 1, 7).map { HeardLog.filter(l, "", it, now).size })
        assertEquals(1, HeardLog.filter(l, "145,6").size); assertEquals(2, HeardLog.filter(l, "ВЫЗЫВ").size)
        val c = HeardLog.csv(l, listOf("a")).split("\r\n")
        assertEquals("2027-01-02;10:00:00;145.5000;\"Вызывная\";5;-60", c[1]); assertTrue(c[2], "\"'=1+1;\"\"x\"\"\"" in c[2])
        val (h, ch) = HeardLog.activity(listOf(rec(at(1, 9, 59, 30), 60), rec(at(1, 23, 59, 50), 20, 145_600_000)))
        assertEquals(listOf(30000L, 30000L, 10000L, 10000L), listOf(9, 10, 23, 0).map { h[it].ms }); assertEquals(1, h[9].count); assertEquals(0, h[10].count)
        assertEquals(listOf(145_500_000L, 145_600_000L), ch.map { it.freq })
    }
    @Test fun englishIsComplete() {
        val root = java.io.File("src/main")
        val ru = Regex("[а-яёА-ЯЁ]")
        val miss = java.util.TreeSet<String>()
        fun need(k: String) { if (ru.containsMatchIn(k) && Tr.find(k) == null) miss += k }
        for (f in java.io.File(root, "java").walk().filter { it.extension == "kt" })
            for (m in Regex("""\btr\("((?:[^"\\]|\\.)*)"""").findAll(f.readText())) need(m.groupValues[1].replace("\\n", "\n").replace("\\\"", "\""))
        for (f in java.io.File(root, "res").walk().filter { it.extension == "xml" })
            for (m in Regex("""android:(?:text|hint|title|contentDescription)="([^"]*)"|<string[^>]*>([^<]*)<""").findAll(f.readText())) need(m.groupValues[1] + m.groupValues[2])
        miss -= setOf("Язык / Language")
        assertEquals(emptySet<String>(), miss.toSet())
        Tr.en = true
        try {
            assertEquals("listeners 3 of 10", tr("слушателей {} из {}", 3, 10)); assertEquals("70 cm", tr("70 см")); assertEquals("49 m broadcast", tr("49 м вещание"))
        } finally { Tr.en = false }
        assertEquals("слушателей 3 из 10", tr("слушателей {} из {}", 3, 10))
    }
}
