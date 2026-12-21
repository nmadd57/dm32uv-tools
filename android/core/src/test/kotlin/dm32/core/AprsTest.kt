package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AprsTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun raw(c: Codeplug) = c.img.page(Codeplug.SET_BLOCK).bytes()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)
    private fun aprs(d: Doc) = d["aprs"].obj()

    private val vendorDoc: Doc get() = linkedMapOf("send_interval" to 90, "fixed_beacon" to true, "latitude" to "12.345678", "latitude_dir" to "S",
        "longitude" to "123.45678", "longitude_dir" to "W", "repeater_delay" to 700, "call_type" to "group", "upload_id" to 1234567,
        "report_channels" to arrayListOf<Any?>(3, 1, 0, 0, 0, 0, 0, 0))

    @Test
    fun decodesTheFictionalSetup() {
        val a = cp().decodeAprs()
        assertEquals(120, a["send_interval"]); assertEquals(true, a["fixed_beacon"]); assertEquals("group", a["call_type"])
        assertEquals(listOf("10.500000", "N", "20.250000", "E"), listOf(a["latitude"], a["latitude_dir"], a["longitude"], a["longitude_dir"]))
        assertEquals(2400001, a["upload_id"]); assertEquals(300, a["repeater_delay"]); assertEquals(listOf(2, 5, 0, 0, 0, 0, 0, 0), a["report_channels"])
    }

    @Test
    fun theBytesMatchWhatTheVendorSoftwareWrote() {
        val c = cp(); c.apply(linkedMapOf("aprs" to vendorDoc))
        val b = raw(c)
        fun at(o: Int, n: Int) = b.copyOfRange(o, o + n)
        assertEquals(3, b[0x301].toInt()); assertEquals(1, b[0x302].toInt() and 1)
        assertContentEquals(ascii("12.345678"), at(0x306, 9)); assertEquals('S'.code, b[0x30F].toInt())
        assertContentEquals(ascii("123.45678"), at(0x310, 9)); assertEquals('W'.code, b[0x319].toInt())
        assertContentEquals(hex("0300 0100"), at(0x320, 4))
        assertContentEquals(hex("07 01 87d612"), at(0x330, 5))
    }

    @Test
    fun aRadiosFactoryBytesDecode() {
        val c = cp(); val p = c.img.page(Codeplug.SET_BLOCK)
        p.put(0x301, hex("0001")); p.put(0x306, ascii("23.000000") + 0); p.put(0x310, ascii("118.00000") + 0); p.put(0x332, hex("c80100"))
        val a = c.decodeAprs()
        assertEquals(listOf<Any?>(0, true, "23.000000", null, "118.00000", null, 456),
            listOf(a["send_interval"], a["fixed_beacon"], a["latitude"], a["latitude_dir"], a["longitude"], a["longitude_dir"], a["upload_id"]))
    }

    @Test
    fun aNoOpRoundTripChangesNothing() {
        val c = cp(); c.apply(linkedMapOf("aprs" to c.decodeAprs()))
        assertContentEquals(Vectors.image().raw, c.img.raw)
    }

    @Test
    fun anEditTouchesOnlyItsBytesAndKeepsUnknownOnes() {
        val c = cp(); val p = c.img.page(Codeplug.SET_BLOCK)
        p[0x303] = 0xAB; p[0x31A] = 0xCD; p[0x302] = p[0x302] or 0x80
        val before = raw(c)
        val d = c.decodeAprs(); d["fixed_beacon"] = false; d["repeater_delay"] = 500
        c.apply(linkedMapOf("aprs" to d))
        val after = raw(c)
        assertEquals(listOf(0x302, 0x330), after.indices.filter { after[it] != before[it] })
        assertEquals(0x80, after[0x302].toInt() and 0xFF); assertEquals(0xAB, after[0x303].toInt() and 0xFF); assertEquals(0xCD, after[0x31A].toInt() and 0xFF)
    }

    @Test
    fun badValuesAreRefusedAndChangeNothing() {
        val bad = listOf<Pair<String, Any?>>(
            "send_interval" to 15, "send_interval" to 7230, "send_interval" to -30, "send_interval" to true, "send_interval" to "30",
            "fixed_beacon" to 1, "fixed_beacon" to "on",
            "latitude" to "", "latitude" to "91", "latitude" to "90.000001", "latitude" to "12.3456789", "latitude" to "1e5", "latitude" to "-12.5", "latitude" to 12.5,
            "longitude" to "181", "longitude" to "123.456789", "longitude" to "180.5", "longitude" to "12,5", "longitude" to null,
            "latitude_dir" to "E", "latitude_dir" to null, "latitude_dir" to "n", "longitude_dir" to "N", "longitude_dir" to null,
            "repeater_delay" to 50, "repeater_delay" to 1100, "repeater_delay" to 1000.5, "repeater_delay" to false,
            "call_type" to "all", "call_type" to 1, "call_type" to null,
            "upload_id" to -1, "upload_id" to 16777216, "upload_id" to true, "upload_id" to "5", "upload_id" to 1.5,
            "report_channels" to List(7) { 0 }, "report_channels" to List(9) { 0 }, "report_channels" to "x",
            "report_channels" to listOf(999, 0, 0, 0, 0, 0, 0, 0), "report_channels" to listOf(-1, 0, 0, 0, 0, 0, 0, 0),
            "report_channels" to listOf(true, 0, 0, 0, 0, 0, 0, 0), "report_channels" to listOf("1", 0, 0, 0, 0, 0, 0, 0))
        for ((k, v) in bad) {
            val c = cp(); val before = raw(c)
            val d = c.decodeAprs(); d[k] = v
            assertFailsWith<PlanError>("$k = $v") { c.apply(linkedMapOf("aprs" to d)) }
            assertContentEquals(before, raw(c), "$k = $v")
        }
    }

    @Test
    fun unknownFieldsAndLateErrorsLeaveTheImageAlone() {
        val c = cp(); val before = raw(c)
        assertFailsWith<PlanError> { c.apply(linkedMapOf("aprs" to linkedMapOf<String, Any?>("send_interval" to 60, "bogus" to 1))) }
        val d = c.decodeAprs(); d["send_interval"] = 60; d["upload_id"] = -5
        assertFailsWith<PlanError> { c.apply(linkedMapOf("aprs" to d)) }
        assertContentEquals(before, raw(c))
    }

    @Test
    fun removingAChannelUpdatesTheReportChannels() {
        val c = cp(); val d = copy(c.export())
        Ops.removeChannels(d, listOf(3))
        assertEquals(listOf(2, 4, 0), (aprs(d)["report_channels"] as List<*>).take(3))
        Ops.removeChannels(d, listOf(2))
        assertEquals(listOf(0, 3, 0), (aprs(d)["report_channels"] as List<*>).take(3))
        c.apply(d)
        assertEquals(emptyList(), c.check())
    }

    @Test
    fun checkReportsADanglingReportChannel() {
        val c = cp(); val p = c.img.page(Codeplug.SET_BLOCK); p[0x320] = 0xE7; p[0x321] = 0x03
        assertTrue(c.check().any { "APRS report channel 1" in it })
    }

    @Test
    fun compareAndUndoWork() {
        val ref = Vectors.doc(); val cur = copy(ref)
        aprs(cur)["send_interval"] = 600; aprs(cur)["latitude"] = "11.250000"; aprs(cur)["report_channels"] = arrayListOf<Any?>(3, 5, 0, 0, 0, 0, 0, 0)
        val item = Diff.docs(ref, cur).sections.first { it.key == "aprs" }.items.single()
        assertEquals(listOf("send_interval", "latitude", "report_channels"), item.fields.map { it.field })
        assertTrue(Revert.all(cur, ref) > 0)
        assertTrue(Diff.docs(ref, cur).sections.first { it.key == "aprs" }.items.isEmpty())
    }

    @Test
    fun undoFindsReportChannelsAgainByNameAfterARenumbering() {
        val ref = Vectors.doc(); val cur = copy(ref)
        val names = ref["channels"].arr().map { it.obj()["name"] }
        Ops.removeChannels(cur, listOf(1))                       // everything shifts down; report channels 2 and 5 become 1 and 4
        Revert.item(cur, ref, "aprs", "aprs")
        assertEquals(listOf(1, 4), (aprs(cur)["report_channels"] as List<*>).take(2))
        assertEquals(names[1], cur["channels"].arr()[0].obj()["name"])
    }
}
