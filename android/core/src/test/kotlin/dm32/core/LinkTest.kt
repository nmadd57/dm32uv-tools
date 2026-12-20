package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LinkTest {
    private fun radio(sim: SimSerial): Radio = Radio(sim, settle = false).also { it.connect(); it.program() }

    private fun edited(sim: SimSerial? = null, f: (Doc) -> Unit): Image {
        val img = Vectors.image()
        val cp = Codeplug(img)
        val d = cp.export(); f(d); cp.apply(d)
        return img
    }

    @Test
    fun connectsAndReadsTheWholeImage() {
        val base = Vectors.image()
        val r = radio(SimSerial(base.raw))
        assertEquals("DP570UV", r.model)
        assertEquals("DM32.NRF.01.049", r.firmware)
        val img = r.readImage()
        assertContentEquals(base.raw, img.raw)
        assertEquals("C1.00.01.001", img.meta["codeplug_version"])
    }

    @Test
    fun unresponsiveRadioGivesActionableError() {
        val dead = object : SerialPort {
            override fun write(data: ByteArray) {}
            override fun read(n: Int, timeoutMs: Int) = ByteArray(0)
            override fun resetInput() {}
            override fun close() {}
        }
        val e = assertFailsWith<LinkError> { Radio(dead, settle = false).connect() }
        assertTrue("power-cycle" in e.message!!)
    }

    @Test
    fun writesOnlyChangedPagesAndVerifies() {
        val sim = SimSerial(Vectors.image().raw)
        val r = radio(sim)
        val live = r.readImage()
        val work = edited { it["channels"].arr()[5].obj()["name"] = "RENAMED CH" }
        val changes = work.diff(live)
        assertEquals(listOf(0x12), changes.map { it.id })
        Transfer.writePages(r, changes)
        assertEquals(listOf(0x12), sim.writes.map { it.second })
        assertContentEquals(work.raw, sim.mem)
    }

    @Test
    fun midWriteFailureIsReportedAndNothingLaterIsWritten() {
        val sim = SimSerial(Vectors.image().raw, failWriteAt = 1)
        val r = radio(sim)
        val live = r.readImage()
        val work = edited { Ops.addChannel(it, "NEW FM", 146.52) }
        val changes = work.diff(live)
        assertTrue(changes.size >= 2)
        assertFailsWith<LinkError> { Transfer.writePages(r, changes) }
        assertEquals(1, sim.writes.size)
    }

    @Test
    fun newBlockIsAllocatedThroughTheSentinelAddress() {
        val raw = Vectors.image().raw.copyOf()
        val img0 = Image(raw)
        val tgPage = img0.addr.getValue(Codeplug.TG_BLOCK) - Image.BASE
        raw.fill(0xFF.toByte(), tgPage, tgPage + Image.PAGE)                 // radio without a talk-group block
        val sim = SimSerial(raw)
        val r = radio(sim)
        val live = r.readImage()
        assertTrue(!live.has(Codeplug.TG_BLOCK))
        val work = Image(live.raw, live.meta)
        val doc = Codeplug(work).export()
        doc["talk_groups"] = arrayListOf<Any?>(linkedMapOf("index" to 1, "name" to "NEWTG", "id" to 91, "type" to "group"))
        doc["channels"] = ArrayList<Any?>(doc["channels"].arr().filter { it.obj()["mode"] == "analog" })
        Ops.renumber(doc)
        for (k in listOf("zones", "scan_lists")) doc[k] = arrayListOf<Any?>()
        Codeplug(work).apply(doc)
        val changes = work.diff(live)
        assertTrue(changes.any { it.addr == Image.SENTINEL && it.id == Codeplug.TG_BLOCK })
        Transfer.writePages(r, changes)
        assertTrue(sim.writes.any { it.second == Codeplug.TG_BLOCK })
    }

    @Test
    fun bundleRoundTripAndCorruptionDetected() {
        val img = Vectors.image()
        val contacts = ByteArray(4096) { 0xFF.toByte() }
        val data = Transfer.makeBundle(img, contacts, 0x278000)
        val b = Transfer.openBundle(data)
        assertContentEquals(img.raw, b.image.raw)
        assertContentEquals(contacts, b.contacts)
        assertEquals(0x278000, b.contactsStart)
        assertEquals("DP570UV", b.manifest["model"])
        assertFailsWith<IllegalArgumentException> { Transfer.openBundle(ByteArray(100)) }
        assertFailsWith<IllegalArgumentException> { Transfer.openBundle(data.copyOfRange(0, data.size / 2)) }

        // rewrite the bundle with one config byte flipped but the original manifest: the hash must catch it
        val files = LinkedHashMap<String, ByteArray>()
        java.util.zip.ZipInputStream(data.inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: break; files[e.name] = z.readBytes() }
        }
        files.getValue("config.img")[0x100] = (files.getValue("config.img")[0x100] + 1).toByte()
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z -> for ((n, b) in files) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b); z.closeEntry() } }
        val e = assertFailsWith<IllegalArgumentException> { Transfer.openBundle(out.toByteArray()) }
        assertTrue("corrupt" in e.message!!)

        // same for the contacts entry
        files.getValue("config.img")[0x100] = (files.getValue("config.img")[0x100] - 1).toByte()
        files.getValue("contacts.bin")[7] = 0
        val out2 = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out2).use { z -> for ((n, b) in files) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b); z.closeEntry() } }
        assertTrue("contacts" in assertFailsWith<IllegalArgumentException> { Transfer.openBundle(out2.toByteArray()) }.message!!)
    }

    @Test
    fun backupThenRestoreRecoversConfigAndContacts() {
        val sim = SimSerial(Vectors.image().raw)
        val r = radio(sim)
        val img = r.readImage()
        val (start, contacts) = Transfer.readContacts(r)
        assertEquals(0x278000, start)
        assertEquals(4096, contacts.size)
        val bundle = Transfer.openBundle(Transfer.makeBundle(img, contacts, start))

        // the radio drifts: a channel is renamed, a setting changed, contacts wiped
        val drifted = edited { d -> d["channels"].arr()[5].obj()["name"] = "CHANGED"; d["settings"].obj()["power_on_line1"] = "OOPS" }
        val sim2 = SimSerial(drifted.raw, contacts = ByteArray(4096) { 0xFF.toByte() })
        val r2 = radio(sim2)
        val live = r2.readImage()
        val (changes, notes) = Transfer.planRestore(bundle.image, live)
        assertEquals(setOf(0x04, 0x12), changes.map { it.id }.toSet())
        assertEquals(changes.size, notes.size)                                   // one "block 0x..: n byte(s) differ" note per change, nothing else
        assertTrue(notes.all { it.startsWith("block 0x") && "differ" in it })
        Transfer.writePages(r2, changes)
        Transfer.writeContacts(r2, bundle.contactsStart!!, bundle.contacts!!)
        assertContentEquals(img.raw, sim2.mem)
        assertContentEquals(contacts, sim2.contacts.copyOf(4096))
    }

    @Test
    fun restoreNeverTouchesCalibrationUnlessAsked() {
        val backup = Vectors.image()
        val liveRaw = backup.raw.copyOf()
        val live0 = Image(liveRaw)
        liveRaw[live0.addr.getValue(Transfer.CAL_BLOCK) - Image.BASE + 5] = (liveRaw[live0.addr.getValue(Transfer.CAL_BLOCK) - Image.BASE + 5] + 1).toByte()
        val live = Image(liveRaw)
        val (c1, n1) = Transfer.planRestore(backup, live)
        assertTrue(Transfer.CAL_BLOCK !in c1.map { it.id })
        assertTrue(n1.any { "calibration" in it })
        val (c2, _) = Transfer.planRestore(backup, live, includeCalibration = true)
        assertTrue(Transfer.CAL_BLOCK in c2.map { it.id })
    }

    @Test
    fun imageRejectsWrongSizeAndDuplicateBlocks() {
        assertFailsWith<ImageError> { Image(ByteArray(10)) }
        val raw = Vectors.image().raw.copyOf()
        val img = Image(raw)
        val ids = img.addr.entries.take(2)
        raw[ids[1].value - Image.BASE + 0xFFF] = ids[0].key.toByte()
        assertFailsWith<ImageError> { Image(raw) }
    }
}

class TraceTest {
    @Test
    fun tracesHandshakeTrafficAndKeepsOnlyTheTail() {
        val sim = SimSerial(Vectors.image().raw)
        val port = TracingPort(sim, keep = 6)
        val r = Radio(port, settle = false)
        r.connect()
        val tail = port.tail(100)
        assertEquals(6, tail.size)
        assertTrue(tail.all { " TX " in it || " RX " in it || it.startsWith("(") })
        // a huge read is summarised, not dumped
        r.program()
        r.read(Image.BASE)
        assertTrue(port.tail(3).any { "4096B" in it && it.endsWith("…") || "4102B" in it })
    }
}
