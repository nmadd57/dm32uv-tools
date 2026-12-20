package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveTest {
    private fun apply(img: Image, f: (Doc) -> Unit): Image {
        val w = Image(img.raw, img.meta)
        val cp = Codeplug(w); val d = cp.export(); f(d); cp.apply(d)
        return w
    }

    private fun open(sim: SimSerial, base: Image = Vectors.image()) = LiveSession.open(Radio(sim, settle = false), base)

    @Test
    fun consecutiveEditsWriteOnlyWhatChangedAndKeepTrackWithoutRereading() {
        val sim = SimSerial(Vectors.image().raw)
        val s = open(sim)
        val a = apply(s.current) { it["channels"].arr()[5].obj()["name"] = "LIVE ONE" }
        assertEquals(listOf(0x12), s.push(a))
        val b = apply(s.current) { it["settings"].obj()["power_on_line1"] = "HELLO" }
        assertEquals(listOf(0x04), s.push(b))
        assertEquals(emptyList(), s.push(b))                                        // nothing new: nothing written
        assertEquals(listOf(0x12, 0x04), sim.writes.map { it.second })
        assertContentEquals(b.raw, sim.mem)
        assertContentEquals(b.raw, s.current.raw)
        s.close()
    }

    @Test
    fun anEditCanTouchSeveralBlocks() {
        val sim = SimSerial(Vectors.image().raw)
        val s = open(sim)
        val w = apply(s.current) { Ops.addDmrChannel(it, "DMR LIVE", 441.0, tgName = "Local", tgId = 3100) }
        val ids = s.push(w)
        assertTrue(ids.size >= 2)
        assertContentEquals(w.raw, sim.mem)
    }

    @Test
    fun refusesWhenRadioLayoutOrFirmwareDiffersFromTheRead() {
        val base = Vectors.image()
        val moved = base.raw.copyOf()
        val a = base.addr.getValue(0x12) - Image.BASE
        val b = base.addr.getValue(0x13) - Image.BASE
        for (i in 0 until Image.PAGE) { val t = moved[a + i]; moved[a + i] = moved[b + i]; moved[b + i] = t }   // swap two pages
        assertFailsWith<PlanError> { open(SimSerial(moved), base) }
        assertFailsWith<PlanError> { open(SimSerial(base.raw, firmware = "DM32.01.01.046"), base) }
    }

    @Test
    fun detectsTheRadioChangingUnderneath() {
        val base = Vectors.image()
        val drifted = apply(base) { it["channels"].arr()[5].obj()["name"] = "OTHER" }
        val sim = SimSerial(base.raw)
        val s = open(sim)
        System.arraycopy(drifted.raw, 0, sim.mem, 0, drifted.raw.size)               // someone edits the radio itself
        val mine = apply(s.current) { it["channels"].arr()[5].obj()["name"] = "MINE" }
        val e = assertFailsWith<PlanError> { s.push(mine) }
        assertTrue("differs" in e.message!!)
        assertEquals(0, sim.writes.size)
        assertFalse(s.alive)
    }

    @Test
    fun failedWriteEndsTheSessionAndKeepsTheLastKnownState() {
        val sim = SimSerial(Vectors.image().raw, failWriteAt = 1)
        val s = open(sim)
        val first = apply(s.current) { it["channels"].arr()[5].obj()["name"] = "OK ONE" }
        s.push(first)
        val before = s.current.raw.copyOf()
        val second = apply(s.current) { it["channels"].arr()[6].obj()["name"] = "WILL FAIL" }
        assertFailsWith<LinkError> { s.push(second) }
        assertFalse(s.alive)
        assertContentEquals(before, s.current.raw)                                    // still the state of the radio before the failure
        assertFailsWith<PlanError> { s.push(second) }                                 // dead session refuses more
    }

    @Test
    fun refusesCalibrationAndCrossReferenceProblems() {
        val sim = SimSerial(Vectors.image().raw)
        val s = open(sim)
        val bad = Image(s.current.raw, s.current.meta)
        val d = Codeplug(bad).export()
        d["channels"] = ArrayList<Any?>(d["channels"].arr().take(10))               // zones now point past the end
        Codeplug(bad).apply(d)
        assertFailsWith<PlanError> { s.push(bad) }
        assertEquals(0, sim.writes.size)
    }

    @Test
    fun anEditThatNeedsANewBlockIsRefusedForLiveUse() {
        val raw = Vectors.image().raw.copyOf()
        val img0 = Image(raw)
        val tg = img0.addr.getValue(Codeplug.TG_BLOCK) - Image.BASE
        raw.fill(0xFF.toByte(), tg, tg + Image.PAGE)                                  // radio without a talk-group block
        val base = Image(raw, Vectors.image().meta)
        val sim = SimSerial(raw)
        val s = open(sim, base)
        val w = Image(base.raw, base.meta)
        val d = Codeplug(w).export()
        d["talk_groups"] = arrayListOf<Any?>(linkedMapOf("index" to 1, "name" to "NEWTG", "id" to 91, "type" to "group"))
        d["channels"] = ArrayList<Any?>(d["channels"].arr().filter { it.obj()["mode"] == "analog" })
        Ops.renumber(d)
        for (k in listOf("zones", "scan_lists")) d[k] = arrayListOf<Any?>()
        Codeplug(w).apply(d)
        val e = assertFailsWith<PlanError> { s.push(w) }
        assertTrue("Review & write" in e.message!!)
        assertEquals(0, sim.writes.size)
    }
}

class RestoreDiffTest {
    @Test
    fun restorePlanNamesTheBlockAndOffsetsThatDiffer() {
        val a = Vectors.image()
        val b = Image(a.raw, a.meta)
        val off = b.addr.getValue(0x5C) - Image.BASE
        b.raw[off + 1] = (b.raw[off + 1] + 1).toByte()
        val (changes, notes) = Transfer.planRestore(a, b)
        assertEquals(listOf(0x5C), changes.map { it.id })
        assertEquals(listOf("block 0x5C: 1 byte(s) differ (offsets 0x001)"), notes)
    }
}
