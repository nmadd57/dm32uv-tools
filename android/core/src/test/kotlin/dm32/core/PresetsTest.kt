package dm32.core

import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PresetsTest {
    private fun store() = PresetStore(Files.createTempDirectory("presets").toFile())
    private val img get() = Vectors.image()
    private val contacts get() = java.util.Base64.getDecoder().decode(Vectors.json("contacts.json")["inputs"].obj()["real_style"] as String)

    @Test
    fun blankPresetHasNoPlanAndIsValid() {
        val b = PresetOps.blank(img)
        val cp = Codeplug(b)
        val d = cp.export()
        for (k in PresetOps.PLAN) assertEquals(0, d[k].arr().size, k)
        assertEquals(emptyList(), cp.check())
        assertTrue(d["settings"].obj().isNotEmpty())
        // the template image is untouched
        assertContentEquals(Vectors.image().raw, img.raw)
    }

    @Test
    fun createListLoadRoundTrip() {
        val s = store()
        val p = s.create("Field day", "backup", img, contacts, 0x278000, "notes here", Instant.parse("2026-01-02T03:04:05Z"))
        assertEquals(listOf("Field day"), s.list().map { it.name })
        assertEquals("backup", p.kind); assertEquals("notes here", p.notes); assertEquals("2026-01-02T03:04:05Z", p.created)
        assertTrue("60 channels" in p.summary && "3 contacts" in p.summary, p.summary)
        val b = s.load(p.id)
        assertContentEquals(img.raw, b.image.raw)
        assertContentEquals(contacts, b.contacts)
        assertEquals(0x278000, b.contactsStart)
    }

    @Test
    fun presetsCanBeEditedAndUpdatedWithoutAnyRadio() {
        val s = store()
        val p = s.create("Base", "scratch", PresetOps.blank(img), PresetOps.blankContacts(), 0x278000)
        // edit offline: add a channel and a contact to the stored preset
        val b = s.load(p.id)
        val work = Image(b.image.raw, b.image.meta)
        val cp = Codeplug(work); val d = cp.export()
        Ops.addChannel(d, "NEW FM", 146.52, 146.52)
        cp.apply(d)
        val ct = Contacts.apply(b.contacts!!, Contacts.add(Contacts.decode(b.contacts!!), Contact("PAL", 4242)))
        val u = s.updateContents(p.id, work, ct, b.contactsStart, now = Instant.parse("2026-02-01T00:00:00Z"))
        assertEquals("Base", u.name); assertEquals(p.created, u.created); assertEquals("2026-02-01T00:00:00Z", u.updated)
        assertTrue("1 channels" in u.summary && "1 contacts" in u.summary, u.summary)
        val again = s.load(p.id)
        assertEquals("NEW FM", Codeplug(again.image).export()["channels"].arr()[0].obj()["name"])
        assertEquals(listOf(4242), Contacts.decode(again.contacts!!).map { it.dmrId })
    }

    @Test
    fun renameDuplicateDeleteAndNameRules() {
        val s = store()
        val a = s.create("A", "radio", img, null, null)
        assertFailsWith<PresetError> { s.create("a", "radio", img, null, null) }            // names are unique, ignoring case
        assertFailsWith<PresetError> { s.create("  ", "radio", img, null, null) }
        assertFailsWith<PresetError> { s.create("x".repeat(41), "radio", img, null, null) }
        val r = s.rename(a.id, "Renamed", "n")
        assertEquals("Renamed", r.name); assertEquals("n", r.notes)
        assertEquals("Renamed", s.rename(a.id, "Renamed", "again").name)                    // keeping its own name is fine
        val d = s.duplicate(a.id, "Copy")
        assertEquals(listOf("Copy", "Renamed"), s.list().map { it.name })
        assertContentEquals(s.load(a.id).image.raw, s.load(d.id).image.raw)
        s.delete(a.id)
        assertEquals(listOf("Copy"), s.list().map { it.name })
        assertFailsWith<PresetError> { s.load(a.id) }
    }

    @Test
    fun idsCannotEscapeTheFolderAndDamagedFilesAreSkipped() {
        val dir = Files.createTempDirectory("presets").toFile()
        val s = PresetStore(dir)
        for (bad in listOf("../x", "abc", "ZZZZZZZZZZZZ", "")) assertFailsWith<PresetError> { s.load(bad) }
        val p = s.create("Good", "radio", img, null, null)
        File(dir, "aaaaaaaaaaaa.json").writeText("not json")
        File(dir, "aaaaaaaaaaaa.dm32bak").writeText("x")
        File(dir, "bbbbbbbbbbbb.json").writeText("""{"name":"orphan"}""")                    // no bundle
        assertEquals(listOf(p.id), s.list().map { it.id })
    }

    @Test
    fun applyingAPlanReplacesItConsistentlyAndKeepsTheTargetsRadioIds() {
        val target = Vectors.doc()
        val source = Codeplug(PresetOps.blank(img)).export()
        // give the preset two channels, one referencing a second radio id the target does not have
        Ops.addChannel(source, "ONE", 146.52, 146.52)
        Ops.addDmrChannel(source, "TWO", 441.0, tgName = "Local", tgId = 3100)
        source["channels"].arr()[1].obj()["radio_id_index"] = 3
        Ops.addZone(source, "MYZONE", listOf(1, 2))
        val targetIds = target["radio_ids"].arr().size
        PresetOps.applyPlan(target, source)
        assertEquals(listOf("ONE", "TWO"), target["channels"].arr().map { it.obj()["name"] })
        assertEquals(listOf("MYZONE"), target["zones"].arr().map { it.obj()["name"] })
        assertEquals(0, target["channels"].arr()[1].obj()["radio_id_index"])
        assertEquals(targetIds, target["radio_ids"].arr().size)                                // untouched
        // later edits to the target must not leak back into the preset (deep copy)
        target["channels"].arr()[0].obj()["name"] = "CHANGED"
        assertEquals("ONE", source["channels"].arr()[0].obj()["name"])
        val t = Image(img.raw, img.meta)
        val cp = Codeplug(t); cp.apply(target)
        assertEquals(emptyList(), cp.check())
    }

    @Test
    fun applyingSettingsCopiesOnlyTheSettingsSection() {
        val target = Vectors.doc()
        val source = Vectors.doc()
        source["settings"].obj()["power_on_line1"] = "PRESET"
        val chBefore = target["channels"].arr().size
        PresetOps.applySettings(target, source)
        assertEquals("PRESET", target["settings"].obj()["power_on_line1"])
        assertEquals(chBefore, target["channels"].arr().size)
    }
}
