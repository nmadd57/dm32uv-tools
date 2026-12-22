package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DigitalEmergencyTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.DE_BLOCK).bytes()
    private fun systems(c: Codeplug) = c.decodeDigitalEmergency()["systems"].arr()
    private fun edit(c: Codeplug, rows: List<Any?>): Codeplug { c.applyDigitalEmergency(linkedMapOf("systems" to rows)); return c }
    private fun fresh(name: String): Doc = linkedMapOf("name" to name, "alarm_type" to "none", "alarm_mode" to "emergency_call", "revert_channel" to 0, "retries" to 5,
        "hot_mic" to 10, "alarm_call_number" to 1, "rx_duration" to 10, "auto_emergency_call" to false)
    private fun copyOf(rows: List<Any?>): MutableList<Any?> = rows.map { LinkedHashMap(it.obj()) as Any? }.toMutableList()
    private fun diff(a: ByteArray, b: ByteArray) = a.indices.filter { a[it] != b[it] }.toSet()
    private fun refused(c: Codeplug, rows: List<Any?>) {
        val before = page(c)
        assertFailsWith<PlanError> { edit(c, rows) }
        assertContentEquals(before, page(c))
    }

    @Test fun decodesTheFictionalSystems() {
        val s = systems(cp())
        assertEquals(listOf("Sys 1", "Field team", "Quiet"), s.map { it.obj()["name"] })
        assertEquals(40, s[0].obj()["hot_mic"]); assertEquals(60, s[0].obj()["rx_duration"]); assertEquals(5, s[0].obj()["alarm_call_number"])
        assertEquals(true, s[0].obj()["auto_emergency_call"]); assertEquals(120, s[1].obj()["hot_mic"]); assertEquals(255, s[2].obj()["alarm_call_number"])
    }

    @Test fun vendorBytesForEachField() {
        val p = page(cp())
        assertContentEquals("Sys 1".toByteArray(), p.copyOfRange(0, 5))
        assertEquals(2, p[0x0A].toInt()); assertEquals(2, p[0x0B].toInt()); assertEquals(7, p[0x0E].toInt()); assertEquals(3, p[0x10].toInt())
        assertEquals(1, p[0x11].toInt() and 1); assertEquals(5, p[0x12].toInt()); assertEquals(5, p[0x13].toInt())
    }

    @Test fun roundTripChangesNothing() {
        val c = cp(); val before = page(c)
        c.applyDigitalEmergency(c.decodeDigitalEmergency())
        assertContentEquals(before, page(c))
    }

    @Test fun singleFieldEditTouchesOneByte() {
        val c = cp(); val before = page(c)
        val rows = copyOf(systems(c)); rows[1].obj()["retries"] = 9
        edit(c, rows)
        assertEquals(setOf(Codeplug.DE_SIZE + 0x0E), diff(before, page(c)))
    }

    @Test fun keysAndAnalogRegionAreNeverTouched() {
        val c = cp()
        val p = c.img.page(Codeplug.DE_BLOCK)
        p.put(0x300, ByteArray(48) { it.toByte() }); p.put(0x0AC, ByteArray(36) { it.toByte() })
        val rows = copyOf(systems(c)); rows.add(LinkedHashMap(rows[0].obj())); rows[3].obj()["name"] = "Another"; rows.removeAt(0)
        edit(c, rows)
        val q = page(c)
        assertContentEquals(ByteArray(48) { it.toByte() }, q.copyOfRange(0x300, 0x330)); assertContentEquals(ByteArray(36) { it.toByte() }, q.copyOfRange(0x0AC, 0x0D0))
    }

    @Test fun autoCallKeepsTheOtherFlagBits() {
        val c = cp()
        c.img.page(Codeplug.DE_BLOCK)[0x11] = 0xFE
        val rows = copyOf(systems(c)); assertEquals(false, rows[0].obj()["auto_emergency_call"])
        rows[0].obj()["auto_emergency_call"] = true
        edit(c, rows)
        assertEquals(0xFF, c.img.page(Codeplug.DE_BLOCK)[0x11])
    }

    @Test fun addUsesVendorDefaultsAndRemoveBlanksTheSlot() {
        val c = cp()
        edit(c, copyOf(systems(c)) + fresh("Sys 4"))
        val e = page(c).copyOfRange(3 * Codeplug.DE_SIZE, 4 * Codeplug.DE_SIZE)
        assertContentEquals("Sys 4".toByteArray() + ByteArray(5) + byteArrayOf(0, 3, 0, 0, 5, 5, 0, 0, 1, 0), e)
        val rows = copyOf(systems(c)); rows.removeAt(2)
        edit(c, rows)
        assertEquals(3, systems(c).size)
        assertContentEquals(ByteArray(Codeplug.DE_SIZE) { 0xFF.toByte() }, page(c).copyOfRange(3 * Codeplug.DE_SIZE, 4 * Codeplug.DE_SIZE))
    }

    @Test fun aNinthSystemIsRefused() {
        val c = cp()
        edit(c, copyOf(systems(c)) + (0 until 5).map { fresh("X$it") })
        refused(c, copyOf(systems(c)) + fresh("Nine"))
    }

    @Test fun badValuesAreRefusedAndChangeNothing() {
        val cases = listOf("name" to "", "name" to "ELEVENCHARS", "name" to "Quiet", "name" to "\u00e9", "alarm_type" to "loud", "alarm_mode" to "x",
            "revert_channel" to 999, "revert_channel" to true, "revert_channel" to 40, "retries" to 0, "retries" to 16, "retries" to true,
            "hot_mic" to 5, "hot_mic" to 15, "hot_mic" to 130, "alarm_call_number" to 0, "alarm_call_number" to 256, "rx_duration" to 0, "rx_duration" to 125,
            "auto_emergency_call" to 1)
        for ((f, v) in cases) {
            val c = cp(); val rows = copyOf(systems(c)); rows[0].obj()[f] = v
            refused(c, rows)
        }
    }

    @Test fun revertChannelMustBeDigital() {
        val c = cp()
        val analog = c.decodeChannels().first { it.obj()["mode"] == "analog" }.obj()["number"]
        val rows = copyOf(systems(c)); rows[1].obj()["revert_channel"] = analog
        refused(c, rows)
    }

    @Test fun valuesTheVendorCannotProduceAreKeptUntilChanged() {
        val c = cp()
        c.img.page(Codeplug.DE_BLOCK)[0x0E] = 0
        val rows = copyOf(systems(c)); assertEquals("raw:0", rows[0].obj()["retries"])
        rows[0].obj()["name"] = "Renamed"
        edit(c, rows)
        assertEquals(0, c.img.page(Codeplug.DE_BLOCK)[0x0E])
    }

    @Test fun theUnmappedByteIsNeverWritten() {
        val c = cp()
        c.img.page(Codeplug.DE_BLOCK)[0x0F] = 0x77
        val rows = copyOf(systems(c)); rows[0].obj()["retries"] = 3; rows[0].obj()["hot_mic"] = 90; rows[0].obj()["alarm_call_number"] = 9
        edit(c, rows)
        assertEquals(0x77, c.img.page(Codeplug.DE_BLOCK)[0x0F])
    }

    @Test fun removingAChannelResetsTheRevertChannel() {
        val doc = cp().export()
        val first = asInt(doc["digital_emergency"].obj()["systems"].arr()[0].obj()["revert_channel"])!!
        assertTrue(first > 0)
        Ops.removeChannels(doc, listOf(first))
        val s = doc["digital_emergency"].obj()["systems"].arr()
        assertEquals(0, s[0].obj()["revert_channel"]); assertEquals(1, s[2].obj()["revert_channel"])
    }

    @Test fun compareAndRevert() {
        val left = cp().export()
        val c = cp()
        val rows = copyOf(systems(c)); rows[0].obj()["retries"] = 2
        edit(c, rows)
        val right = c.export()
        val d = Diff.docs(left, right).sections.first { it.key == "digital_emergency" }
        assertEquals(1, d.items.size)
        assertTrue(d.items[0].fields.any { it.field.startsWith("system") })
        Revert.item(right, left, "digital_emergency", d.items[0].key)
        assertEquals(left["digital_emergency"], right["digital_emergency"])
    }
}
