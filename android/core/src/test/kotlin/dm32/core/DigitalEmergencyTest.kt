package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

class ChannelEmergencyTest {
    private fun doc() = Codeplug(Vectors.image()).export()
    private fun chan(d: Doc, n: Int): MutableMap<String, Any?> = d["channels"].arr()[n - 1].obj()
    private fun applied(d: Doc): Codeplug { val c = Codeplug(Vectors.image()); c.apply(d); return c }
    private fun refused(d: Doc) { assertFailsWith<PlanError> { applied(d) } }

    @Test fun fictionalChannelsCarryTheirSettings() {
        val d = doc()
        assertEquals(true, chan(d, 1)["emergency_indicator"]); assertEquals(true, chan(d, 1)["emergency_ack"]); assertEquals(1, chan(d, 1)["emergency_system"])
        assertEquals(3, chan(d, 2)["emergency_system"]); assertEquals(0, chan(d, 3)["emergency_system"])
    }

    @Test fun aSystemNumberInRangeIsStoredInTheLowFiveBits() {
        val d = doc(); chan(d, 3)["emergency_system"] = 2; chan(d, 3)["emergency_indicator"] = true
        val c = applied(d)
        assertEquals(2, asInt(chan(c.export(), 3)["emergency_system"]))
    }

    @Test fun anUnknownBitInTheFlagByteIsKept() {
        val c = Codeplug(Vectors.image())
        val rec = c.chRec(3)
        rec[0x1B] = rec[0x1B] or 0x20
        val d = c.export(); chan(d, 3)["emergency_system"] = 2
        c.apply(d)
        assertEquals(0x20, c.chRec(3)[0x1B] and 0x20)
    }

    @Test fun badSystemsAreRefused() {
        for (v in listOf<Any?>(4, -1, 32, true, 1.5, "1", null)) { val d = doc(); chan(d, 3)["emergency_system"] = v; refused(d) }
        val d = doc(); chan(d, 5)["emergency_system"] = 1; refused(d)            // channel 5 is analog
        val e = doc(); chan(e, 3)["emergency_indicator"] = 1; refused(e)
    }

    @Test fun aSystemAndItsChannelsCanBeAddedTogether() {
        val d = doc()
        val sys = d["digital_emergency"].obj()["systems"].arr()
        sys.add(LinkedHashMap(sys[0].obj()).also { it["name"] = "Added" })
        chan(d, 3)["emergency_system"] = 4
        assertEquals(4, asInt(chan(applied(d).export(), 3)["emergency_system"]))
    }

    @Test fun removingASystemRenumbersTheChannels() {
        val d = doc()
        Ops.removeEmergencySystems(d, listOf(1))
        assertEquals(0, asInt(chan(d, 1)["emergency_system"])); assertEquals(2, asInt(chan(d, 2)["emergency_system"]))
        assertFailsWith<PlanError> { Ops.removeEmergencySystems(d, listOf(9)) }
    }

    @Test fun checkReportsAChannelOnAMissingSystem() {
        val c = Codeplug(Vectors.image())
        assertTrue(c.check().none { "emergency system" in it })
        c.chRec(3)[0x1B] = 7
        assertTrue(c.check().any { "emergency system 7 does not exist" in it })
    }
}

class ChannelAprsReportChannelTest {
    private fun doc() = Codeplug(Vectors.image()).export()
    private fun chan(d: Doc, n: Int): MutableMap<String, Any?> = d["channels"].arr()[n - 1].obj()
    private fun applied(d: Doc): Codeplug { val c = Codeplug(Vectors.image()); c.apply(d); return c }

    @Test fun decodesAndStoresRaw() {
        val d = doc()
        assertEquals(2, chan(d, 1)["aprs_report_channel"]); assertEquals(7, chan(d, 2)["aprs_report_channel"]); assertEquals(0, chan(d, 3)["aprs_report_channel"])
        assertFalse(chan(d, 5).containsKey("aprs_report_channel"))
        chan(d, 3)["aprs_report_channel"] = 5
        val c = applied(d)
        assertEquals(5, c.chRec(3)[0x20]); assertEquals(5, asInt(chan(c.export(), 3)["aprs_report_channel"]))
    }

    @Test fun badValuesAreRefused() {
        for (v in listOf<Any?>(8, -1, 255, true, 1.5, "1", null)) { val d = doc(); chan(d, 3)["aprs_report_channel"] = v; assertFailsWith<PlanError> { applied(d) } }
        val a = doc(); chan(a, 5)["aprs_report_channel"] = 1; assertFailsWith<PlanError> { applied(a) }
    }

    @Test fun anUnreachableValueSurvivesUnrelatedEdits() {
        val c = Codeplug(Vectors.image()); c.chRec(3)[0x20] = 200
        val d = c.export(); chan(d, 3)["name"] = "Renamed"
        c.apply(d)
        assertEquals(200, c.chRec(3)[0x20])
    }
}

class AnalogCallTest {
    private fun doc() = Codeplug(Vectors.image()).export()
    private fun rows(d: Doc) = d["one_key"].obj()["analog_call"].arr()
    private fun applied(d: Doc): Codeplug { val c = Codeplug(Vectors.image()); c.apply(d); return c }
    private fun pair(r: Any?) = asStr(r.obj()["call_type"]) to asInt(r.obj()["call_id"])
    private fun asStr(v: Any?) = v.toString()

    @Test fun decodesTheFictionalEntries() {
        assertEquals(listOf("dtmf" to 3, "two_tone" to 1, "five_tone" to 32, "off" to 0), rows(doc()).map { pair(it) })
    }

    @Test fun storesTypesAndRefusesIdsPastTheLimit() {
        for ((typ, raw, mx) in listOf(Triple("dtmf", 1, 16), Triple("two_tone", 2, 32), Triple("five_tone", 3, 32))) {
            val d = doc(); rows(d)[3].obj().also { it["call_type"] = typ; it["call_id"] = mx }
            val c = applied(d); val p = c.img.page(0x04)
            assertEquals(listOf(raw, mx), listOf(p[0x126], p[0x127]))
            val bad = c.export(); rows(bad)[3].obj()["call_id"] = mx + 1
            assertFailsWith<PlanError> { c.apply(bad) }
            assertEquals(listOf(raw, mx), listOf(p[0x126], p[0x127]))
        }
    }

    @Test fun anOffRowNeedsIdZeroAndOnlyChangedRowsAreChecked() {
        val d = doc(); rows(d)[3].obj()["call_id"] = 1
        assertFailsWith<PlanError> { applied(d) }
        val c = Codeplug(Vectors.image()); val p = c.img.page(0x04); p[0x126] = 0; p[0x127] = 9
        val e = c.export(); rows(e)[0].obj()["call_id"] = 4; c.apply(e)
        assertEquals(listOf(0, 9), listOf(p[0x126], p[0x127]))
    }

    @Test fun badIdsAreRefused() {
        for (v in listOf<Any?>(-1, 256, true, "1", 1.5, null)) { val d = doc(); rows(d)[0].obj()["call_id"] = v; assertFailsWith<PlanError> { applied(d) } }
    }
}
