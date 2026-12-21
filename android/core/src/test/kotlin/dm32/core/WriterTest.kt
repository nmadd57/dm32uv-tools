package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WriterTest {
    private fun edit(f: (Doc) -> Unit): Image {
        val img = Vectors.image()
        val cp = Codeplug(img); val d = cp.export(); f(d); cp.apply(d)
        return img
    }

    private fun radio(sim: SimSerial) = Radio(sim, settle = false)

    @Test
    fun editWriteEndToEnd() {
        val base = Vectors.image()
        val sim = SimSerial(base.raw)
        val work = edit { Ops.addDmrChannel(it, "DMR NEW", 441.0, tgName = "Local", tgId = 3100, colorCode = 3, timeslot = "TS2") }
        val changes = Writer.prepareEdits(work, base)
        val steps = ArrayList<Int>()
        val fw = Writer.writeEdits(radio(sim), changes, base) { steps.add(it.done) }
        assertEquals("DM32.NRF.01.049", fw)
        assertContentEquals(work.raw, sim.mem)
        assertEquals(changes.size, steps.last())
        assertTrue(sim.writes.none { it.second == 0x02 })
    }

    @Test
    fun aQuickMessageEditWritesOnlyItsOwnBlockAndReadsBack() {
        val base = Vectors.image()
        val sim = SimSerial(base.raw)
        val work = edit { Ops.addQuickMessage(it, "On my way"); it["quick_messages"].arr()[0].obj()["text"] = "Edited first one" }
        val changes = Writer.prepareEdits(work, base)
        assertEquals(listOf(0x0A), changes.map { it.id })
        Writer.writeEdits(radio(sim), changes, base)
        val back = Codeplug(Image(sim.mem, base.meta)).decodeQuickMessages().map { it.obj()["text"] }
        assertEquals(listOf("Edited first one", "Copy that", "Call me when you are free", "On my way"), back)
    }

    @Test
    fun nothingToWrite() {
        val base = Vectors.image()
        assertFailsWith<PlanError> { Writer.prepareEdits(Image(base.raw, base.meta), base) }
    }

    @Test
    fun refusesCalibrationAndUnlistedBlocks() {
        val base = Vectors.image()
        for (pid in listOf(0x02, 0x05, 0x70)) {
            val raw = base.raw.copyOf()
            val b = Image(raw)
            val a = b.addr[pid] ?: continue
            raw[a - Image.BASE + 10] = (raw[a - Image.BASE + 10] + 1).toByte()
            val e = assertFailsWith<PlanError>("block $pid") { Writer.prepareEdits(Image(raw, base.meta), base) }
            assertTrue("writable" in e.message!!)
        }
    }

    @Test
    fun crossReferenceProblemsBlockTheWriteUnlessForced() {
        val base = Vectors.image()
        val work = Image(base.raw, base.meta)
        val d = Codeplug(work).export()
        d["zones"].arr()[0].obj()["channels"] = arrayListOf<Any?>(1, 2, 59)          // 59 exists
        Codeplug(work).apply(d)
        Writer.prepareEdits(work, base)                                              // fine: all exist
        // dropping channels without fixing zones is what check() exists for: build it through the low-level doc
        val bad = Image(base.raw, base.meta)
        val dd = Codeplug(bad).export()
        dd["channels"] = ArrayList<Any?>(dd["channels"].arr().take(10))      // zones still point at channels 11..34
        Codeplug(bad).apply(dd)
        assertTrue(Codeplug(bad).check().isNotEmpty())
        assertFailsWith<PlanError> { Writer.prepareEdits(bad, base) }
        assertTrue(Writer.prepareEdits(bad, base, force = true).isNotEmpty())
    }

    @Test
    fun abortsWhenRadioChangedSinceBaseRead() {
        val base = Vectors.image()
        val drifted = edit { it["channels"].arr()[5].obj()["name"] = "DRIFTED" }
        val sim = SimSerial(drifted.raw)                                             // someone edited the radio meanwhile
        val work = edit { it["channels"].arr()[5].obj()["name"] = "MINE" }
        val changes = Writer.prepareEdits(work, base)
        val e = assertFailsWith<PlanError> { Writer.writeEdits(radio(sim), changes, base) }
        assertTrue("differs" in e.message!!)
        assertEquals(0, sim.writes.size)
    }

    @Test
    fun abortsOnFirmwareMismatch() {
        val base = Vectors.image()
        val sim = SimSerial(base.raw, firmware = "DM32.01.01.046")
        val work = edit { it["channels"].arr()[5].obj()["name"] = "MINE" }
        val changes = Writer.prepareEdits(work, base)
        assertFailsWith<PlanError> { Writer.writeEdits(radio(sim), changes, base) }
        assertEquals(0, sim.writes.size)
    }

    @Test
    fun backupAndRestoreThroughWriter() {
        val orig = Vectors.image()
        val bundle = Writer.backup(radio(SimSerial(orig.raw))).let { Transfer.openBundle(Transfer.makeBundle(it.image, it.contacts, it.contactsStart)) }
        assertContentEquals(orig.raw, bundle.image.raw)
        assertNotNull(bundle.contacts)

        val drifted = edit { it["channels"].arr()[5].obj()["name"] = "CHANGED" }
        val sim = SimSerial(drifted.raw, contacts = ByteArray(4096) { 0xFF.toByte() })
        val dry = Writer.restore(radio(sim), bundle, contacts = true, dryRun = true)
        assertEquals(listOf(0x12), dry.changes.map { it.id })
        assertTrue(dry.restoreContacts)
        assertEquals(0, sim.writes.size)                                             // dry run writes nothing

        val done = Writer.restore(radio(sim), bundle, contacts = true, dryRun = false)
        assertEquals(1, done.changes.size)
        assertContentEquals(orig.raw, sim.mem)
        assertContentEquals(bundle.contacts, sim.contacts.copyOf(4096))
        assertTrue(sim.writes.none { it.second == 0x02 })
    }

    @Test
    fun restoreRefusesAnotherModelOrFirmware() {
        val orig = Vectors.image()
        val bundle = Transfer.openBundle(Transfer.makeBundle(orig))
        assertFailsWith<PlanError> { Writer.restore(radio(SimSerial(orig.raw, firmware = "DM32.01.01.046")), bundle) }
        val wrongModel = Transfer.openBundle(Transfer.makeBundle(Image(orig.raw, hashMapOf("model" to "OTHER", "firmware" to "DM32.NRF.01.049"))))
        assertFailsWith<PlanError> { Writer.restore(radio(SimSerial(orig.raw)), wrongModel) }
    }

    @Test
    fun schemaHelpersDescribeFields() {
        assertEquals(listOf("low", "mid", "high"), Codeplug.channelChoices("power"))
        assertEquals(listOf("TS1", "TS2"), Codeplug.channelChoices("timeslot"))
        assertEquals("bool", Codeplug.settingKind("gps_enabled"))
        assertEquals("enum", Codeplug.settingKind("sk1_short"))
        assertEquals("int", Codeplug.settingKind("utc_offset"))
        assertEquals(-12..13, Codeplug.settingRange("utc_offset"))
        assertEquals(null, Codeplug.settingKind("nope"))
        // every setting the codec reports is described, and ints have ranges
        for (k in Vectors.doc()["settings"].obj().keys) {
            val kind = Codeplug.settingKind(k)
            assertNotNull(kind, k)
            if (kind == "int") assertNotNull(Codeplug.settingRange(k), k)
            if (kind == "enum") assertTrue(Codeplug.settingChoices(k)!!.isNotEmpty())
        }
    }
}
