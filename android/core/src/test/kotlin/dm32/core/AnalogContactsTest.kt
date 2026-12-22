package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AnalogContactsTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.AC_BLOCK).bytes()
    private fun ff(n: Int) = ByteArray(n) { 0xFF.toByte() }
    private fun contact(n: Any?, i: Any?): Doc = linkedMapOf("name" to n, "id" to i)
    private fun entry(p: ByteArray, i: Int) = p.copyOfRange(Codeplug.AC_BASE + i * Codeplug.AC_SIZE, Codeplug.AC_BASE + (i + 1) * Codeplug.AC_SIZE)

    /** The list as the vendor software creates it: one contact, "AContacts 1" with ID 1, and the rest 0xFF. */
    private fun blank(): Codeplug {
        val c = cp()
        val p = c.img.page(Codeplug.AC_BLOCK)
        p.put(Codeplug.AC_COUNT, ff(0xA00 - Codeplug.AC_COUNT))
        p[Codeplug.AC_COUNT] = 1
        p.put(Codeplug.AC_BASE, "AContacts 1".toByteArray() + byteArrayOf(0, -1, -1, -1, -1, 1) + ff(15))
        return c
    }

    private fun edit(c: Codeplug, rows: List<Any?>): Codeplug { c.applyAnalogContacts(linkedMapOf("contacts" to rows)); return c }
    private fun refused(c: Codeplug, rows: List<Any?>) {
        val before = page(c)
        assertFailsWith<PlanError> { edit(c, rows) }
        assertContentEquals(before, page(c))
    }
    private fun diff(a: ByteArray, b: ByteArray) = a.indices.filter { a[it] != b[it] }.toSet()

    @Test fun defaultDecodesToTheVendorDefault() {
        assertEquals(listOf<Any?>(contact("AContacts 1", 1)), blank().decodeAnalogContacts()["contacts"])
    }

    @Test fun vendorSessionBytesDecode() {
        val c = blank()
        val p = c.img.page(Codeplug.AC_BLOCK)
        p[Codeplug.AC_COUNT] = 6
        val rows = listOf("Zed".toByteArray() + byteArrayOf(0) + "tacts 1".toByteArray() + byteArrayOf(0, -1, -1, -1, -1) to intArrayOf(7, -1, -1, -1, -1),
            "ABCDEFGHIJKLMNOP".toByteArray() to intArrayOf(1, 2, 3, 4, 5), "ZYXWVUTSRQPONMLK".toByteArray() to intArrayOf(9, 8, 7, 6, 5),
            "AContacts 4".toByteArray() + byteArrayOf(0, -1, -1, -1, -1) to intArrayOf(1, -1, -1, -1, -1),
            "AContacts 5".toByteArray() + byteArrayOf(0, -1, -1, -1, -1) to intArrayOf(9, 9, 9, 9, 9),
            "AContacts 6".toByteArray() + byteArrayOf(0, -1, -1, -1, -1) to intArrayOf(6, 5, 5, 3, 5))
        for ((i, r) in rows.withIndex()) {
            val o = Codeplug.AC_BASE + i * Codeplug.AC_SIZE
            p.put(o, r.first); p.put(o + 16, ByteArray(5) { r.second[it].toByte() })
        }
        assertEquals(listOf<Any?>(contact("Zed", 7), contact("ABCDEFGHIJKLMNOP", 12345), contact("ZYXWVUTSRQPONMLK", 98765),
            contact("AContacts 4", 1), contact("AContacts 5", 99999), contact("AContacts 6", 65535)), c.decodeAnalogContacts()["contacts"])
    }

    @Test fun aNewContactWritesTheVendorLayout() {
        val c = blank()
        val before = page(c)
        edit(c, listOf(contact("AContacts 1", 1), contact("Unit 7", 12345)))
        val o = Codeplug.AC_BASE + Codeplug.AC_SIZE
        assertContentEquals("Unit 7".toByteArray() + ByteArray(10) + byteArrayOf(1, 2, 3, 4, 5), page(c).copyOfRange(o, o + 21))
        assertEquals(2, page(c)[Codeplug.AC_COUNT].toInt())
        assertTrue(diff(before, page(c)).all { it == Codeplug.AC_COUNT || it in o until o + 21 })
    }

    @Test fun idLimits() {
        for (good in listOf(1, 99999, 65535, 100)) edit(blank(), listOf(contact("A", good)))
        for (bad in listOf(0, -1, 100000, 1.5, "5", null, true, false)) refused(blank(), listOf(contact("A", bad)))
    }

    @Test fun nameRules() {
        for (good in listOf("A", "x".repeat(16), "A B,-z", " lead")) edit(blank(), listOf(contact(good, 1)))
        for (bad in listOf("", "x".repeat(17), "é", "tab\t", null, 5)) refused(blank(), listOf(contact(bad, 1)))
    }

    @Test fun namesAndIdsMustBeUnique() {
        refused(blank(), listOf(contact("A", 1), contact("A", 2)))
        refused(blank(), listOf(contact("A", 1), contact("B", 1)))
    }

    @Test fun countLimits() {
        edit(blank(), (0 until Codeplug.AC_MAX).map { contact("C$it", it + 1) })
        refused(blank(), emptyList())
        refused(blank(), (0..Codeplug.AC_MAX).map { contact("C$it", it + 1) })
    }

    @Test fun removingShiftsUpAndBlanksTheVacatedEntry() {
        val c = cp()
        val rows = c.decodeAnalogContacts()["contacts"].arr()
        val p = c.img.page(Codeplug.AC_BLOCK)
        p.put(Codeplug.AC_BASE + 4 * Codeplug.AC_SIZE + 21, ByteArray(11))
        val tail = entry(page(c), 3).copyOfRange(21, 32)
        edit(c, listOf(rows[0], rows[2], rows[3]))
        val q = page(c)
        assertEquals(listOf(rows[0], rows[2], rows[3]), c.decodeAnalogContacts()["contacts"])
        assertEquals(3, q[Codeplug.AC_COUNT].toInt())
        assertContentEquals(ff(21), entry(q, 3).copyOfRange(0, 21))
        assertContentEquals(tail, entry(q, 3).copyOfRange(21, 32))
    }

    @Test fun anEditLeavesEveryOtherByteAlone() {
        val c = cp()
        val before = page(c)
        val rows = c.decodeAnalogContacts()["contacts"].arr().toMutableList<Any?>()
        rows[1] = contact("Seven", 700)
        edit(c, rows)
        val o = Codeplug.AC_BASE + Codeplug.AC_SIZE
        assertTrue(diff(before, page(c)).all { it in o until o + 21 })
        assertEquals(contact("Seven", 700), c.decodeAnalogContacts()["contacts"].arr()[1])
    }

    @Test fun unchangedListWritesNothingAndOddIdsSurvive() {
        val c = cp()
        val o = Codeplug.AC_BASE + Codeplug.AC_SIZE
        c.img.page(Codeplug.AC_BLOCK).put(o + 16, ByteArray(5))
        val x = c.decodeAnalogContacts()
        assertEquals("raw:0000000000", x["contacts"].arr()[1].obj()["id"])
        val before = page(c)
        c.applyAnalogContacts(x)
        assertContentEquals(before, page(c))
        val rows = x["contacts"].arr().toMutableList<Any?>()
        rows[0] = contact("Renamed", rows[0].obj()["id"])
        c.applyAnalogContacts(linkedMapOf("contacts" to rows))
        assertContentEquals(ByteArray(5), entry(page(c), 1).copyOfRange(16, 21))
        rows[1] = contact(rows[1].obj()["name"], 8)
        c.applyAnalogContacts(linkedMapOf("contacts" to rows))
        assertContentEquals(byteArrayOf(8, -1, -1, -1, -1), entry(page(c), 1).copyOfRange(16, 21))
    }

    @Test fun unprogrammedCountReadsAsEmpty() {
        val c = blank()
        c.img.page(Codeplug.AC_BLOCK)[Codeplug.AC_COUNT] = 0xFF
        assertEquals(0, c.decodeAnalogContacts()["contacts"].arr().size)
    }

    @Test fun unknownFieldsAreRefusedAndEmptyDocDoesNothing() {
        val c = blank()
        val before = page(c)
        assertFailsWith<PlanError> { c.applyAnalogContacts(linkedMapOf("contacts" to emptyList<Any?>(), "extra" to 1)) }
        assertFailsWith<PlanError> { edit(c, listOf(linkedMapOf("name" to "A", "id" to 1, "x" to 2))) }
        c.applyAnalogContacts(linkedMapOf())
        assertContentEquals(before, page(c))
    }

    @Test fun aRefusedEditPartWayChangesNothing() {
        refused(blank(), listOf(contact("AContacts 1", 1), contact("Good", 2), contact("Bad", 0)))
    }

    @Test fun exportAndApplyRoundTrip() {
        val c = cp()
        val doc = c.export()
        assertEquals(contact("Everyone", Codeplug.AC_ID_MAX), doc["analog_contacts"].obj()["contacts"].arr()[2])
        val before = page(c)
        c.apply(doc)
        assertContentEquals(before, page(c))
    }

    @Test fun compareAndRevert() {
        val left = cp().export()
        val c = cp()
        edit(c, listOf(contact("Dispatch", 101), contact("Unit 7", 7)))
        val right = c.export()
        val d = Diff.docs(left, right).sections.first { it.key == "analog_contacts" }
        assertEquals(1, d.items.size)
        assertTrue(d.items[0].fields.any { it.field.startsWith("contact") })
        Revert.item(right, left, "analog_contacts", d.items[0].key)
        assertEquals(left["analog_contacts"], right["analog_contacts"])
    }
}
