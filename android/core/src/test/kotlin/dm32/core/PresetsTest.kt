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

    // ------------------------------------------------------------------ locked (password-protected) presets
    private val pw = "correct horse battery"
    private fun lockedDir() = Files.createTempDirectory("presets").toFile()
    private fun lockedStore(dir: File = lockedDir()) = PresetStore(dir, 1000)      // a low PBKDF2 cost keeps the tests quick

    @Test
    fun aLockedPresetHidesItsContentsOnDiskAndOpensWithThePassword() {
        val dir = lockedDir(); val s = lockedStore(dir)
        val p = s.create("Secret plan", "radio", img, contacts, 0x278000, "my private notes", password = pw)
        assertTrue(p.locked)
        assertEquals("", p.notes); assertEquals("", p.summary); assertEquals(null, p.model); assertEquals(null, p.firmware)
        val json = File(dir, "${p.id}.json").readText()
        for (leak in listOf("my private notes", "channels", "zones", "model", "firmware", "summary", "notes")) assertTrue(leak !in json, "the readable file leaks '$leak'")
        val bytes = File(dir, "${p.id}.dm32bak").readBytes()
        assertTrue(Vault.isEncrypted(bytes) && String(bytes, Charsets.ISO_8859_1).let { "config.img" !in it && "manifest" !in it })
        assertFailsWith<PresetLocked> { s.load(p.id) }
        assertFailsWith<PresetWrongPassword> { s.load(p.id, pw + "x") }
        val b = s.load(p.id, pw)
        assertContentEquals(img.raw, b.image.raw); assertContentEquals(contacts, b.contacts)
        val d = s.details(p.id, pw)
        assertEquals("my private notes", d.notes); assertTrue("channels" in d.summary); assertTrue(d.locked)
        assertFailsWith<PresetLocked> { s.details(p.id) }
    }

    @Test
    fun updatingALockedPresetNeedsThePasswordAndKeepsItLocked() {
        val dir = lockedDir(); val s = lockedStore(dir)
        val p = s.create("Plan", "scratch", img, contacts, 0x278000, "keep these notes", password = pw)
        val before = File(dir, "${p.id}.dm32bak").readBytes()
        assertFailsWith<PresetLocked> { s.updateContents(p.id, PresetOps.blank(img), null, null) }
        assertFailsWith<PresetWrongPassword> { s.updateContents(p.id, PresetOps.blank(img), null, null, password = "not the password") }
        assertContentEquals(before, File(dir, "${p.id}.dm32bak").readBytes(), "a refused update must not touch the file")
        val u = s.updateContents(p.id, PresetOps.blank(img), null, null, kind = "edited", password = pw)
        assertTrue(u.locked); assertEquals("edited", u.kind); assertEquals("", u.notes)
        val d = s.details(p.id, pw)
        assertEquals("keep these notes", d.notes); assertTrue(d.summary.startsWith("0 channels"))
        assertEquals(0, Codeplug(s.load(p.id, pw).image).export()["channels"].arr().size)
    }

    @Test
    fun renamingAndDuplicatingALockedPresetKeepItLocked() {
        val s = lockedStore()
        val p = s.create("Plan", "loaded", img, contacts, 0x278000, "first notes", password = pw)
        assertFailsWith<PresetLocked> { s.rename(p.id, "New name", "x") }
        val r = s.rename(p.id, "New name", "second notes", pw)
        assertEquals("New name", r.name); assertTrue(r.locked); assertEquals("", r.notes)
        assertEquals("second notes", s.details(p.id, pw).notes)
        assertFailsWith<PresetLocked> { s.duplicate(p.id, "Copy") }
        val c = s.duplicate(p.id, "Copy", password = pw)
        assertTrue(c.locked); assertEquals("second notes", s.details(c.id, pw).notes)
        assertContentEquals(img.raw, s.load(c.id, pw).image.raw)
        assertFailsWith<PresetWrongPassword> { s.load(c.id, "another password") }
        assertEquals(2, s.list().size)
    }

    @Test
    fun aPasswordCanBeAddedChangedAndRemoved() {
        val dir = lockedDir(); val s = lockedStore(dir)
        val p = s.create("Plan", "radio", img, contacts, 0x278000, "some notes")
        assertTrue(!p.locked && p.notes == "some notes" && p.summary.isNotEmpty())
        val locked = s.setPassword(p.id, null, pw)
        assertTrue(locked.locked && locked.notes.isEmpty() && locked.summary.isEmpty())
        assertTrue("some notes" !in File(dir, "${p.id}.json").readText())
        assertEquals("some notes", s.details(p.id, pw).notes)
        assertFailsWith<PresetWrongPassword> { s.setPassword(p.id, "not the password", "another long password") }
        assertTrue(s.get(p.id).locked, "a refused change must leave the preset locked")
        s.setPassword(p.id, pw, "another long password")
        assertFailsWith<PresetWrongPassword> { s.load(p.id, pw) }
        assertContentEquals(img.raw, s.load(p.id, "another long password").image.raw)
        val open = s.setPassword(p.id, "another long password", null)
        assertTrue(!open.locked && open.notes == "some notes" && open.summary.isNotEmpty())
        assertTrue(!Vault.isEncrypted(File(dir, "${p.id}.dm32bak").readBytes()))
        assertContentEquals(img.raw, s.load(p.id).image.raw)
    }

    @Test
    fun shortPasswordsAreRefusedWithoutChangingAnything() {
        val dir = lockedDir(); val s = lockedStore(dir)
        for (bad in listOf("", "short", "1234567")) assertFailsWith<PresetError>(bad) { s.create("Plan", "scratch", img, contacts, 0x278000, "", password = bad) }
        assertEquals(0, s.list().size); assertEquals(0, dir.listFiles()!!.size, "a refused create must leave no files behind")
        val p = s.create("Plan", "scratch", img, contacts, 0x278000, "")
        val before = File(dir, "${p.id}.dm32bak").readBytes()
        assertFailsWith<PresetError> { s.setPassword(p.id, null, "short") }
        assertContentEquals(before, File(dir, "${p.id}.dm32bak").readBytes()); assertTrue(!s.get(p.id).locked)
    }

    @Test
    fun anExportedLockedPresetIsAPasswordProtectedBackup() {
        val s = lockedStore()
        val p = s.create("Plan", "radio", img, contacts, 0x278000, "n", password = pw)
        val exported = s.bytes(p.id)
        assertTrue(Vault.isEncrypted(exported))
        assertFailsWith<VaultError> { Vault.decrypt(exported, "wrong password here") }
        val b = Transfer.openBundle(Vault.decrypt(exported, pw))
        assertContentEquals(img.raw, b.image.raw); assertContentEquals(contacts, b.contacts)
    }

    @Test
    fun editingTheReadableFileCannotUnlockAPreset() {
        val dir = lockedDir(); val s = lockedStore(dir)
        val p = s.create("Plan", "radio", img, contacts, 0x278000, "n", password = pw)
        val f = File(dir, "${p.id}.json")
        val m = Json.parse(f.readText()).obj(); m.remove("locked")
        f.writeText(Json.write(m, indent = 1))
        assertTrue(!s.get(p.id).locked, "the flag is only a hint")
        assertFailsWith<PresetLocked> { s.load(p.id) }
        assertFailsWith<PresetLocked> { s.rename(p.id, "Other", "x") }
        assertContentEquals(img.raw, s.load(p.id, pw).image.raw)
    }
}
