package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VfoTest {
    private fun doc() = Vectors.doc()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun vfo(d: Doc, w: String) = d["vfo"].obj()[w].obj()

    @Test
    fun theExportHasBothVfosAndAppliesBackUnchanged() {
        val img = Vectors.image(); val before = img.raw.copyOf()
        val cp = Codeplug(img)
        val d = cp.export()
        assertEquals(setOf("a", "b"), d["vfo"].obj().keys)
        assertTrue("name" !in vfo(d, "a") && "number" !in vfo(d, "a") && "tx_contact" !in vfo(d, "a"))
        cp.apply(d)
        assertContentEquals(before, img.raw)
    }

    @Test
    fun anEditChangesOnlyTheVfoBlock() {
        val img = Vectors.image(); val ref = Image(img.raw.copyOf(), img.meta)
        val d = Codeplug(img).export()
        vfo(d, "a")["rx"] = 147.435; vfo(d, "a")["tx"] = 147.435; vfo(d, "b")["power"] = "low"
        Codeplug(img).apply(d)
        assertEquals(listOf(Codeplug.VFO_PAGE), img.diff(ref).map { it.id })
        val back = Codeplug(img).decodeVfo()
        assertEquals(147.435, (back["a"].obj()["rx"] as Number).toDouble()); assertEquals("low", back["b"].obj()["power"])
    }

    @Test
    fun switchingModeInAFullExportIgnoresTheUnchangedOldFields() {
        val img = Vectors.image(); val cp = Codeplug(img)
        val d = cp.export(); vfo(d, "b")["mode"] = "analog"        // B is digital: its export still carries color_code, timeslot ...
        cp.apply(d)
        assertEquals("analog", cp.decodeVfo()["b"].obj()["mode"]); assertTrue("timeslot" !in cp.decodeVfo()["b"].obj())
        val e = cp.export(); vfo(e, "b")["mode"] = "digital"
        cp.apply(e)
        assertEquals("digital", cp.decodeVfo()["b"].obj()["mode"]); assertEquals(1, asInt(cp.decodeVfo()["b"].obj()["color_code"]))
    }

    @Test
    fun aRealChangeToAFieldTheNewModeLacksIsRefusedAndChangesNothing() {
        val img = Vectors.image(); val before = img.raw.copyOf()
        val d = Codeplug(img).export(); vfo(d, "b")["mode"] = "analog"; vfo(d, "b")["timeslot"] = "TS2"; vfo(d, "a")["rx"] = 146.0
        assertFailsWith<PlanError> { Codeplug(img).apply(d) }
        assertContentEquals(before, img.raw, "a refused edit must not leave part of it applied")
    }

    @Test
    fun theNameAndTheTalkGroupAreRefused() {
        for (k in listOf("name", "tx_contact")) {
            val d = Codeplug(Vectors.image()).export(); vfo(d, "a")[k] = if (k == "name") "X" else 1
            assertFailsWith<PlanError>(k) { Codeplug(Vectors.image()).apply(d) }
        }
    }

    @Test
    fun theTalkGroupSlotsInBlock43AreNeverTouched() {
        val img = Vectors.image(); val tail = img.page(0x43).bytes(0xFF8, 8)
        val d = Codeplug(img).export(); vfo(d, "a")["mode"] = "digital"; vfo(d, "a")["rx"] = 440.0; vfo(d, "b")["mode"] = "analog"
        Codeplug(img).apply(d)
        assertContentEquals(tail, img.page(0x43).bytes(0xFF8, 8))
    }

    @Test
    fun theCompareViewListsVfoChangesAndEachCanBeUndone() {
        val ref = doc(); val t = copy(ref)
        vfo(t, "a")["rx"] = 146.0; vfo(t, "a")["power"] = "low"; vfo(t, "b")["bandwidth"] = "25k"
        val s = Diff.docs(ref, t).sections.first { it.key == "vfo" }
        assertEquals(2, s.changed)
        assertEquals(listOf("power", "rx"), s.items.first { it.key == "a" }.fields.map { it.field }.sorted())
        for (it in s.items) Revert.item(t, ref, "vfo", it.key)
        assertTrue(Diff.docs(ref, t).isEmpty)
        assertEquals(ref["vfo"], t["vfo"])
        val img = Vectors.image(); val cp = Codeplug(img); cp.apply(t); assertEquals(emptyList(), cp.check())
    }

    @Test
    fun undoingAModeSwitchPutsTheOldFieldsBack() {
        val ref = doc(); val t = copy(ref)
        vfo(t, "b")["mode"] = "analog"
        Revert.item(t, ref, "vfo", "b")
        assertEquals(ref["vfo"].obj()["b"], t["vfo"].obj()["b"])
    }
}
