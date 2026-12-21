package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DtmfTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.DT_BLOCK).bytes()
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun slice(b: ByteArray, o: Int, n: Int) = b.copyOfRange(o, o + n)
    private fun blanks(n: Int) = List(n) { "" }
    private fun doc(vararg kv: Pair<String, Any?>): Doc = linkedMapOf(*kv)

    private val vendor: Doc get() = doc("side_tone" to true, "pre_carrier" to 400, "first_digit" to 250, "send_duration" to 120, "send_interval" to 130, "auto_reset" to 16,
        "self_id" to "123", "ptt_id_up" to "4567", "ptt_id_down" to "89", "stun_code" to "0A", "kill_code" to "B", "group_code" to "C",
        "interval_sign" to "C", "auto_answer" to "alert_tone", "ptt_id_pause" to 8, "dial_min_duration" to 100,
        "encode" to arrayListOf<Any?>("1", "ABCD", *blanks(13).toTypedArray(), "*#0"))
    private val all16 = "0123456789ABCD*#"
    private val maximum: Doc get() = doc("side_tone" to false, "pre_carrier" to 5000, "first_digit" to 1000, "send_duration" to 2000, "send_interval" to 2000, "auto_reset" to 255,
        "self_id" to "987", "ptt_id_up" to all16, "ptt_id_down" to all16, "stun_code" to all16, "kill_code" to all16, "group_code" to "#", "interval_sign" to "#",
        "auto_answer" to "alert_tone_and_ack", "ptt_id_pause" to 75, "dial_min_duration" to 2500, "encode" to arrayListOf<Any?>(all16, *blanks(15).toTypedArray()))
    private val minimum: Doc get() = doc("side_tone" to false, "pre_carrier" to 300, "first_digit" to 100, "send_duration" to 80, "send_interval" to 80, "auto_reset" to 1,
        "self_id" to "000", "ptt_id_up" to "", "ptt_id_down" to "", "stun_code" to "", "kill_code" to "", "group_code" to "off", "interval_sign" to "A",
        "auto_answer" to "off", "ptt_id_pause" to 0, "dial_min_duration" to 25, "encode" to arrayListOf<Any?>("1", *blanks(15).toTypedArray()))

    @Test
    fun decodesTheFictionalSetup() {
        val d = cp().decodeDtmf()
        assertEquals(listOf<Any?>(true, 350, 150, 100, 90, 12, "246", "135*", "79#"),
            listOf(d["side_tone"], d["pre_carrier"], d["first_digit"], d["send_duration"], d["send_interval"], d["auto_reset"], d["self_id"], d["ptt_id_up"], d["ptt_id_down"]))
        assertEquals(listOf<Any?>("A1B2", "0D", "B", "#", "alert_tone", 10, 50),
            listOf(d["stun_code"], d["kill_code"], d["group_code"], d["interval_sign"], d["auto_answer"], d["ptt_id_pause"], d["dial_min_duration"]))
        assertEquals(listOf("1", "ABCD", "5551234", "", "*0#"), d["encode"].arr().take(5)); assertEquals(all16, d["encode"].arr()[15])
    }

    @Test
    fun theBytesMatchWhatTheVendorSoftwareWrote() {
        val c = cp(); c.apply(linkedMapOf("dtmf" to vendor)); val p = page(c)
        assertContentEquals(hex("11 03 04 05 10 ff 01 02 03 0c 0c 01 08 ff 03 ff"), slice(p, 0x100, 16))
        assertContentEquals(hex("01 ff"), slice(p, 0, 2)); assertContentEquals(hex("0a 0b 0c 0d"), slice(p, 0x10, 4)); assertContentEquals(hex("0e 0f 00"), slice(p, 0xF0, 3))
        assertContentEquals(hex("04 05 06 07"), slice(p, 0x110, 4)); assertContentEquals(hex("08 09"), slice(p, 0x120, 2))
        assertContentEquals(hex("00 0a"), slice(p, 0x130, 2)); assertEquals(0x0B, p[0x140].toInt())
        assertContentEquals(ByteArray(12) { 0xFF.toByte() }, slice(p, 0x114, 12))
    }

    @Test
    fun theExtremesMatchTheVendorSoftware() {
        var c = cp(); c.apply(linkedMapOf("dtmf" to maximum)); var p = page(c)
        assertContentEquals(hex("6d 12 c0 c0 ff fe 09 08 07 0f 0f 02 4b ff 63 ff"), slice(p, 0x100, 16))
        assertContentEquals(ByteArray(16) { it.toByte() }, slice(p, 0, 16)); assertContentEquals(ByteArray(16) { it.toByte() }, slice(p, 0x110, 16)); assertContentEquals(ByteArray(16) { it.toByte() }, slice(p, 0x140, 16))
        c = cp(); c.apply(linkedMapOf("dtmf" to minimum)); p = page(c)
        assertContentEquals(hex("0f 00 00 00 01 fe 00 00 00 ff 0a 00 00 ff 00 ff"), slice(p, 0x100, 16))
    }

    @Test
    fun aCodeEndsAtTheFirstByteAbove0f() {
        val c = cp(); val p = c.img.page(Codeplug.DT_BLOCK)
        p.put(0x60, hex("ff 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")); p.put(0x70, hex("01 02 ff 05 06 ff ff ff ff ff ff ff ff ff ff ff"))
        val d = c.decodeDtmf()
        assertEquals("", d["encode"].arr()[6]); assertEquals("12", d["encode"].arr()[7])
    }

    @Test
    fun aNoOpRoundTripChangesNothing() {
        val c = cp(); c.apply(linkedMapOf("dtmf" to c.decodeDtmf()))
        assertContentEquals(Vectors.image().raw, c.img.raw)
    }

    @Test
    fun anEditTouchesOnlyItsBytesAndKeepsUnknownOnes() {
        val c = cp(); val p = c.img.page(Codeplug.DT_BLOCK)
        p[0x10D] = 0xAB; p[0x10F] = 0xCD; p[0x150] = 0xEF; p[0x105] = p[0x105] or 0x80
        val before = page(c)
        val d = c.decodeDtmf(); d["side_tone"] = false; d["kill_code"] = "999"; d["encode"].arr()[3] = "*#"
        c.apply(linkedMapOf("dtmf" to d))
        val after = page(c)
        val changed = after.indices.filter { after[it] != before[it] }.toSet()
        assertTrue(setOf(0x105, 0x140, 0x141, 0x142, 0x143, 0x30, 0x31, 0x32).containsAll(changed) && 0x105 in changed)
        assertEquals(before[0x105].toInt() and 0xFE, after[0x105].toInt() and 0xFE)
        assertEquals(listOf(0xAB, 0xCD, 0xEF), listOf(after[0x10D], after[0x10F], after[0x150]).map { it.toInt() and 0xFF })
    }

    @Test
    fun valuesTheVendorSoftwareCannotProduceSurviveUntouched() {
        val c = cp(); val p = c.img.page(Codeplug.DT_BLOCK); p[0x100] = 0; p[0x109] = 0x33; p[0x10C] = 3
        val d = c.decodeDtmf()
        assertEquals(listOf<Any?>("raw:0", "raw:51", "raw:3"), listOf(d["pre_carrier"], d["group_code"], d["ptt_id_pause"]))
        d["auto_reset"] = 30; c.apply(linkedMapOf("dtmf" to d))
        val a = page(c)
        assertEquals(listOf(0, 0x33, 3, 30), listOf(a[0x100], a[0x109], a[0x10C], a[0x104]).map { it.toInt() and 0xFF })
    }

    @Test
    fun badValuesAreRefusedAndChangeNothing() {
        val long17 = "01234567890123456"
        val bad = listOf<Pair<String, Any?>>(
            "side_tone" to 1, "side_tone" to "on",
            "pre_carrier" to 250, "pre_carrier" to 5050, "pre_carrier" to 310, "pre_carrier" to true, "pre_carrier" to "300", "pre_carrier" to 400.5,
            "first_digit" to 50, "first_digit" to 1050, "first_digit" to 125, "send_duration" to 70, "send_duration" to 2010, "send_duration" to 85,
            "send_interval" to 70, "send_interval" to 2010, "send_interval" to 85, "auto_reset" to 0, "auto_reset" to 256, "auto_reset" to -1, "auto_reset" to false,
            "self_id" to "", "self_id" to "12", "self_id" to "1234", "self_id" to "12A", "self_id" to 123, "self_id" to "١٢٣",
            "ptt_id_up" to long17, "ptt_id_up" to "12E", "ptt_id_up" to "a", "ptt_id_up" to 5, "ptt_id_down" to "x", "stun_code" to "1 2", "kill_code" to null,
            "group_code" to "E", "group_code" to "a", "group_code" to null, "group_code" to 1, "interval_sign" to "off", "interval_sign" to "E", "interval_sign" to null,
            "auto_answer" to "ack", "auto_answer" to 1, "auto_answer" to "Alert Tone", "ptt_id_pause" to 1, "ptt_id_pause" to 4, "ptt_id_pause" to 76, "ptt_id_pause" to true,
            "dial_min_duration" to 0, "dial_min_duration" to 30, "dial_min_duration" to 2525, "encode" to blanks(15), "encode" to blanks(17), "encode" to "x",
            "encode" to listOf("Z") + blanks(15), "encode" to listOf("0123456789ABCD*#0") + blanks(15), "encode" to listOf(5) + blanks(15))
        for ((k, v) in bad) {
            val c = cp(); val before = page(c); val d = c.decodeDtmf(); d[k] = v
            assertFailsWith<PlanError>("$k = $v") { c.apply(linkedMapOf("dtmf" to d)) }
            assertContentEquals(before, page(c), "$k = $v")
        }
    }

    @Test
    fun unknownFieldsAndLateErrorsLeaveTheImageAlone() {
        val c = cp(); val before = page(c)
        assertFailsWith<PlanError> { c.apply(linkedMapOf("dtmf" to linkedMapOf<String, Any?>("auto_reset" to 20, "bogus" to 1))) }
        val d = c.decodeDtmf(); d["auto_reset"] = 20; d["kill_code"] = "Q"
        assertFailsWith<PlanError> { c.apply(linkedMapOf("dtmf" to d)) }
        assertContentEquals(before, page(c))
    }

    @Test
    fun theBlockIsWritableAndCalibrationIsNot() {
        assertTrue(Codeplug.DT_BLOCK in Writer.WRITABLE); assertTrue(0x02 !in Writer.WRITABLE)
    }

    @Test
    fun compareAndUndoWork() {
        val ref = Vectors.doc(); val cur = copy(ref)
        val d = cur["dtmf"].obj(); d["auto_reset"] = 99; d["group_code"] = "D"; d["encode"].arr()[2] = "999"
        val item = Diff.docs(ref, cur).sections.first { it.key == "dtmf" }.items.single()
        assertEquals(listOf("auto_reset", "group_code", "code 3"), item.fields.map { it.field })
        assertTrue(Revert.all(cur, ref) > 0)
        assertTrue(Diff.docs(ref, cur).sections.first { it.key == "dtmf" }.items.isEmpty())
    }
}
