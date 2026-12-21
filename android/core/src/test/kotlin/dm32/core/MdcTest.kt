package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MdcTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.MD_BLOCK).bytes()
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun doc(vararg kv: Pair<String, Any?>): Doc = linkedMapOf(*kv)
    private fun ff(n: Int) = ByteArray(n) { 0xFF.toByte() }
    private fun contact(n: String, t: String, i: String): Doc = doc("name" to n, "type" to t, "id" to i)

    /** The MDC1200 region as the vendor software creates it (the fictional image reset to the default setup). */
    private fun blank(): Codeplug {
        val c = cp()
        val p = c.img.page(Codeplug.MD_BLOCK)
        p.put(0xA20, ff(0xFFF - 0xA20))
        p.put(0xA20, hex("0100 01e0 0f fc 00 01 00"))
        p.put(0xA90, hex("01000100"))
        p.put(0xAA0, "BDC Cotnacts 1".toByteArray() + byteArrayOf(0, -1) + hex("01e0ff01"))
        return c
    }

    private fun edit(c: Codeplug, vararg kv: Pair<String, Any?>): Codeplug {
        val x = c.decodeMdc1200()
        for ((k, v) in kv) x[k] = v
        c.applyMdc1200(x)
        return c
    }

    private fun diff(a: ByteArray, b: ByteArray): Map<Int, Pair<Int, Int>> =
        a.indices.filter { a[it] != b[it] }.associateWith { (a[it].toInt() and 0xFF) to (b[it].toInt() and 0xFF) }

    private fun refused(c: Codeplug, vararg kv: Pair<String, Any?>) {
        assertFailsWith<PlanError> { edit(c, *kv) }
    }

    @Test
    fun decodesTheFictionalSetup() {
        val x = cp().decodeMdc1200()
        assertEquals(listOf<Any?>("1A2B", "3C4", false, true, 450, 12, 20, 15),
            listOf(x["personal_id"], x["group_id"], x["ptt_beep_tone"], x["ptt_id_decode"], x["pre_carrier"], x["bit_sync_length"], x["auto_reset"], x["ptt_id_pause"]))
        assertEquals(listOf(contact("Dispatch", "group", "E010"), contact("Unit 7", "private", "0007"), contact("Everyone", "all", "EFFF"),
            contact("Night shift", "group", "E123")), x["contacts"])
    }

    @Test
    fun theDefaultSetupDecodesToTheVendorDefaults() {
        val x = blank().decodeMdc1200()
        assertEquals(doc("personal_id" to "0001", "group_id" to "001", "ptt_beep_tone" to false, "ptt_id_decode" to false, "pre_carrier" to 300,
            "bit_sync_length" to 0, "auto_reset" to 1, "ptt_id_pause" to 0, "contacts" to listOf<Any?>(contact("BDC Cotnacts 1", "group", "E001"))), x)
    }

    @Test
    fun distinctValuesWriteTheBytesTheVendorSoftwareWrote() {
        val c = blank(); val before = page(c)
        edit(c, "ptt_beep_tone" to true, "ptt_id_decode" to true, "pre_carrier" to 450, "bit_sync_length" to 3, "auto_reset" to 5, "ptt_id_pause" to 6)
        assertEquals(mapOf(0xA24 to (0x0F to 0x12), 0xA25 to (0xFC to 0xFF), 0xA26 to (0x00 to 0x03), 0xA27 to (0x01 to 0x05), 0xA28 to (0x00 to 0x06)), diff(before, page(c)))
        val d = blank(); val b2 = page(d); edit(d, "ptt_beep_tone" to true)
        assertEquals(mapOf(0xA25 to (0xFC to 0xFD)), diff(b2, page(d)))
        val e = blank(); val b3 = page(e); edit(e, "ptt_id_decode" to true)
        assertEquals(mapOf(0xA25 to (0xFC to 0xFE)), diff(b3, page(e)))
    }

    @Test
    fun extremeValuesMatchTheVendorSoftware() {
        val c = blank(); val before = page(c)
        edit(c, "personal_id" to "9999", "group_id" to "999", "pre_carrier" to 5000, "bit_sync_length" to 96, "auto_reset" to 255, "ptt_id_pause" to 75)
        assertEquals(mapOf(0xA20 to (0x01 to 0x99), 0xA21 to (0x00 to 0x99), 0xA22 to (0x01 to 0x99), 0xA23 to (0xE0 to 0xE9), 0xA24 to (0x0F to 0x6D),
            0xA26 to (0x00 to 0x60), 0xA27 to (0x01 to 0xFF), 0xA28 to (0x00 to 0x4B)), diff(before, page(c)))
        val d = blank(); val b2 = page(d); edit(d, "group_id" to "000")
        assertEquals(mapOf(0xA22 to (0x01 to 0x00)), diff(b2, page(d)))
    }

    @Test
    fun personalIdIsLittleEndianAndLimited() {
        val c = blank(); val before = page(c)
        edit(c, "personal_id" to "1234")
        assertEquals(mapOf(0xA20 to (0x01 to 0x34), 0xA21 to (0x00 to 0x12)), diff(before, page(c)))
        edit(c, "personal_id" to "DEEE")
        assertContentEquals(hex("ee de"), page(c).copyOfRange(0xA20, 0xA22))
        for (bad in listOf<Any?>("DEEF", "E000", "FFFF", "0000", "123", "12345", "12G4", 1234, null)) refused(blank(), "personal_id" to bad)
    }

    @Test
    fun groupIdUsesTwelveBitsAndKeepsTheHighNibble() {
        val c = blank(); val before = page(c)
        edit(c, "group_id" to "9FF")
        assertEquals(mapOf(0xA22 to (0x01 to 0xFF), 0xA23 to (0xE0 to 0xE9)), diff(before, page(c)))
        edit(c, "group_id" to "EEE")
        assertContentEquals(hex("ee ee"), page(c).copyOfRange(0xA22, 0xA24))
        for (bad in listOf<Any?>("EEF", "F00", "FFF", "12", "1234", "XYZ")) refused(blank(), "group_id" to bad)
        val d = blank()
        d.img.page(Codeplug.MD_BLOCK)[0xA23] = 0x00            // a radio that holds 0 in the high nibble keeps it
        edit(d, "group_id" to "123")
        assertContentEquals(hex("23 01"), page(d).copyOfRange(0xA22, 0xA24))
    }

    @Test
    fun otherRangesAreRefused() {
        for ((k, bad) in listOf<Pair<String, Any?>>("pre_carrier" to 299, "pre_carrier" to 325, "pre_carrier" to 5050, "pre_carrier" to "300", "bit_sync_length" to 97,
            "bit_sync_length" to -1, "auto_reset" to 0, "auto_reset" to 256, "ptt_id_pause" to 4, "ptt_id_pause" to 76, "ptt_beep_tone" to 1, "ptt_id_decode" to "on"))
            refused(blank(), k to bad)
    }

    @Test
    fun contactsAddEditAndRemoveLikeTheVendorSoftware() {
        val c = blank(); val before = page(c)
        val x = c.decodeMdc1200()
        x["contacts"].arr().add(contact("BDC Cotnacts 2", "group", "E002"))
        c.applyMdc1200(x)
        val want = LinkedHashMap<Int, Pair<Int, Int>>()
        want[0xA90] = 1 to 2
        for ((i, b) in ("BDC Cotnacts 2".toByteArray() + byteArrayOf(0)).withIndex()) want[0xAB4 + i] = 0xFF to (b.toInt() and 0xFF)
        want[0xAC3] = 0xFF to 0x00                              // the vendor software leaves 0xFF after the name's end; we zero-fill the 16 bytes
        want[0xAC4] = 0xFF to 0x02; want[0xAC5] = 0xFF to 0xE0; want[0xAC7] = 0xFF to 0x01
        assertEquals<Map<Int, Pair<Int, Int>>>(want, diff(before, page(c)))
        val cases = listOf(Triple("private", "0001", mapOf(0xAB1 to (0xE0 to 0x00), 0xAB3 to (0x01 to 0x00))),
            Triple("all", "EFFF", mapOf(0xAB0 to (0x01 to 0xFF), 0xAB1 to (0xE0 to 0xEF), 0xAB3 to (0x01 to 0x02))),
            Triple("private", "1234", mapOf(0xAB0 to (0x01 to 0x34), 0xAB1 to (0xE0 to 0x12), 0xAB3 to (0x01 to 0x00))),
            Triple("group", "E123", mapOf(0xAB0 to (0x01 to 0x23), 0xAB1 to (0xE0 to 0xE1))))
        for ((t, i, d) in cases) {
            val e = blank(); val b = page(e)
            edit(e, "contacts" to listOf<Any?>(contact("BDC Cotnacts 1", t, i)))
            assertEquals(d, diff(b, page(e)))
        }
    }

    @Test
    fun namesHold16CharactersAndAreZeroPadded() {
        val c = blank()
        edit(c, "contacts" to listOf<Any?>(contact("ABCDEFGHIJKLMNOP", "group", "E001")))
        assertContentEquals("ABCDEFGHIJKLMNOP".toByteArray(), page(c).copyOfRange(0xAA0, 0xAB0))
        edit(c, "contacts" to listOf<Any?>(contact("Alpha", "group", "E001")))
        assertContentEquals("Alpha".toByteArray() + ByteArray(11), page(c).copyOfRange(0xAA0, 0xAB0))
    }

    @Test
    fun removingAContactShiftsTheRestUpAndBlanksTheVacatedSlot() {
        val c = blank()
        val x = c.decodeMdc1200()
        x["contacts"] = listOf<Any?>(contact("A", "group", "E001"), contact("B", "private", "0002"), contact("C", "all", "EFFF"))
        c.applyMdc1200(x)
        assertEquals(3, page(c)[0xA90].toInt())
        x["contacts"] = listOf<Any?>(x["contacts"].arr()[0], x["contacts"].arr()[2])
        c.applyMdc1200(x)
        val y = c.decodeMdc1200()
        assertEquals(listOf("A", "C"), y["contacts"].arr().map { it.obj()["name"] })
        assertEquals(2, page(c)[0xA90].toInt())
        assertContentEquals(page(c).copyOfRange(0xAA0 + 63 * 20, 0xAA0 + 64 * 20), page(c).copyOfRange(0xAA0 + 40, 0xAA0 + 60))
    }

    @Test
    fun contactRefusals() {
        val ok = contact("X", "group", "E001")
        fun with(vararg kv: Pair<String, Any?>): Doc { val d = LinkedHashMap(ok); for ((k, v) in kv) d[k] = v; return d }
        val bad = listOf<Any?>(with("name" to ""), with("name" to "A".repeat(17)), with("name" to "caf\u00e9"), with("type" to "everyone"),
            with("type" to "private", "id" to "E001"), with("type" to "private", "id" to "0000"), with("type" to "private", "id" to "DEEF"), with("id" to "0001"),
            with("id" to "F000"), with("type" to "all", "id" to "E001"), with("id" to "E00"), with("id" to 1), with("x" to 1), doc("name" to "X", "type" to "group"))
        for (e in bad) refused(blank(), "contacts" to listOf(e))
        for (b in listOf<Any?>(emptyList<Any?>(), List(65) { ok }, "no", null)) refused(blank(), "contacts" to b)
        edit(blank(), "contacts" to listOf<Any?>(with("id" to "E000"), with("type" to "private", "id" to "0001"), with("type" to "all", "id" to "EFFF")) + List(61) { ok })
    }

    @Test
    fun aRefusedEditChangesNothing() {
        val c = blank(); val before = page(c)
        val x = c.decodeMdc1200()
        x["personal_id"] = "1234"; x["contacts"] = listOf<Any?>(contact("X", "group", "F000"))
        assertFailsWith<PlanError> { c.applyMdc1200(x) }
        assertContentEquals(before, page(c))
    }

    @Test
    fun unchangedAndOddValuesSurvive() {
        val c = blank()
        val p = c.img.page(Codeplug.MD_BLOCK)
        p.put(0xA20, hex("ff ff")); p[0xA24] = 0x03; p[0xA26] = 0xC8; p[0xA28] = 0x03; p[0xAB3] = 0x07
        val before = page(c)
        val x = c.decodeMdc1200()
        assertEquals(listOf<Any?>("raw:65535", "raw:3", "raw:200", "raw:3"), listOf(x["personal_id"], x["pre_carrier"], x["bit_sync_length"], x["ptt_id_pause"]))
        assertEquals("raw:7", x["contacts"].arr()[0].obj()["type"])
        c.applyMdc1200(x)
        assertContentEquals(before, page(c))
        c.applyMdc1200(doc("auto_reset" to 33))
        assertEquals(mapOf(0xA27 to (1 to 33)), diff(before, page(c)))
    }

    @Test
    fun anUnprogrammedRegionDecodesWithoutError() {
        val c = blank()
        c.img.page(Codeplug.MD_BLOCK).put(0xA20, ff(0xFFF - 0xA20))
        val x = c.decodeMdc1200()
        assertTrue(x["contacts"].arr().isEmpty() && (x["personal_id"] as String).startsWith("raw:"))
    }

    @Test
    fun unknownBytesAreNeverWritten() {
        val c = blank(); val before = page(c)
        edit(c, "personal_id" to "2222", "group_id" to "333", "ptt_beep_tone" to true, "ptt_id_decode" to true, "pre_carrier" to 1000, "bit_sync_length" to 9,
            "auto_reset" to 9, "ptt_id_pause" to 9)
        for (i in diff(before, page(c)).keys) assertTrue(i in 0xA20..0xA28, "byte $i")
        assertContentEquals(before.copyOfRange(0xA91, 0xA94), page(c).copyOfRange(0xA91, 0xA94))
        assertContentEquals(before.copyOfRange(0xA29, 0xA90), page(c).copyOfRange(0xA29, 0xA90))
        assertEquals(0xFC, page(c)[0xA25].toInt() and 0xFC)
    }

    @Test
    fun exportApplyRoundTripAndKeys() {
        val c = cp()
        val d = c.export()
        assertEquals(Codeplug.MD_KEYS.toSet(), d["mdc1200"].obj().keys)
        val c2 = cp()
        c2.apply(d)
        assertContentEquals(c.img.page(Codeplug.MD_BLOCK).bytes(), c2.img.page(Codeplug.MD_BLOCK).bytes())
        assertFailsWith<PlanError> { c.applyMdc1200(doc("nonsense" to 1)) }
    }

    @Test
    fun theCompareListsTheChangedSettingsAndContactsAndRevertsThem() {
        val left = cp().export()
        val c = cp()
        edit(c, "group_id" to "ABC", "contacts" to c.decodeMdc1200()["contacts"].arr().drop(1))
        val right = c.export()
        val d = Diff.docs(left, right).sections.first { it.key == "mdc1200" }
        assertEquals(1, d.items.size)
        assertTrue(d.items[0].fields.any { it.field == "group_id" } && d.items[0].fields.any { it.field.startsWith("contact") })
        Revert.item(right, left, "mdc1200", d.items[0].key)
        assertEquals(left["mdc1200"], right["mdc1200"])
    }
}
