package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FiveToneTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.TT_BLOCK).bytes()
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun doc(vararg kv: Pair<String, Any?>): Doc = linkedMapOf(*kv)
    private fun slice(b: ByteArray, o: Int, n: Int) = b.copyOfRange(o, o + n)
    private fun ff(n: Int) = ByteArray(n) { 0xFF.toByte() }
    private fun ascii(s: String, n: Int = 16) = ByteArray(n).also { for ((i, c) in s.withIndex()) it[i] = c.code.toByte() }
    private fun msg(f: String, r: String, c: String): Doc = doc("function" to f, "response" to r, "code" to c)
    private fun call(t: String, o: String, d: String, s: String, tone: Int, data: String, name: String): Doc =
        doc("call_type" to t, "other_side_code" to o, "delimiter" to d, "standard" to s, "tone_long" to tone, "data_code" to data, "name" to name)
    private val off = call("off", "1", "none", "zvei1", 30, "1", "1")

    /** The Five Tone region as the vendor software creates it (the fictional image reset to the default setup). */
    private fun blank(): Codeplug {
        val c = cp()
        val p = c.img.page(Codeplug.TT_BLOCK)
        p.put(0x730, ByteArray(0xE20 - 0x730))
        p.put(0x730, hex("01020304 05 00 00 000000 0f 0a 01 00 01 00"))
        for (i in 0 until 8) p.put(0x750 + i * 16, byteArrayOf((i % 7).toByte(), 0, (i + 1).toByte()) + ff(11) + ByteArray(2))
        for (a in intArrayOf(0x7D0, 0x7F0)) { p.put(a, ff(16)); p.put(a + 0x10, byteArrayOf(0, 7)) }
        for (i in 0 until 32) p.put(0x820 + i * 0x30, hex("ff 01ffffffff 00 00 03") + ByteArray(7) + byteArrayOf(1) + ff(15) + ascii("1"))
        return c
    }

    @Test
    fun decodesTheFictionalSetup() {
        val x = cp().decodeFiveTone()
        assertEquals(listOf<Any?>("24680", "ccir1", 500, 15), listOf(x["self_id"], x["decode_standard"], x["pre_carrier"], x["ptt_id_pause"]))
        assertEquals(msg("stun", "alert_tone_and_ack", "ABCDEF123456"), x["messages"].arr()[3])
        assertEquals("02468ACE02468ACE", x["eot"].obj()["id"])
        assertEquals("0123456789ABCDEF", x["special_calls"].arr()[1].obj()["data_code"])
        assertEquals("", x["special_calls"].arr()[2].obj()["name"])
        assertEquals(listOf(8, 32), listOf(x["messages"].arr().size, x["special_calls"].arr().size))
    }

    @Test
    fun theDefaultBlockDecodesLikeTheVendorDefault() {
        val x = blank().decodeFiveTone()
        assertEquals(listOf<Any?>("12345", "zvei1", "none", 300, 10, 10, 0),
            listOf(x["self_id"], x["decode_standard"], x["decode_response"], x["pre_carrier"], x["auto_reset"], x["delay_after_send"], x["ptt_id_pause"]))
        assertEquals(msg("squelch", "none", "1"), x["messages"].arr()[0])
        assertEquals(doc("id" to "", "standard" to "zvei1", "tone_long" to 70), x["bot"])
        assertEquals(off, x["special_calls"].arr()[0])
    }

    @Test
    fun theBytesMatchWhatTheVendorSoftwareWrote() {
        val c = blank()
        val x = c.decodeFiveTone()
        x["self_id"] = "54321"; x["decode_standard"] = "zvei2"; x["decode_response"] = "alert_tone_and_ack"; x["pre_carrier"] = 450; x["auto_reset"] = 14
        x["delay_after_send"] = 60; x["ptt_id_pause"] = 10
        val m = x["messages"].arr()
        m[0] = msg("squelch", "none", "1AB12"); m[1] = msg("all_call", "none", "2"); m[3] = msg("stun", "alert_tone_and_ack", "4")
        m[4] = msg("kill", "alert_tone_and_ack", "5"); m[5] = msg("wake_up", "alert_tone_and_ack", "6"); m[6] = msg("group_call", "none", "7")
        m[7] = msg("squelch", "alert_tone", "8")
        x["bot"] = doc("id" to "9876", "standard" to "zvei2", "tone_long" to 90)
        x["eot"] = doc("id" to "1357", "standard" to "zvei2", "tone_long" to 100)
        x["special_calls"].arr()[0] = call("ani", "11234", "A", "zvei3", 60, "1", "1Alpha")
        x["special_calls"].arr()[1] = call("data", "1", "none", "zvei2", 50, "1", "1Beta")
        c.applyFiveTone(x)
        val p = page(c)
        assertContentEquals(hex("05 04 03 02 01 01 02 00 00 00 12 0e 06 0a"), slice(p, 0x730, 14))
        assertEquals(0, p[0x73F].toInt())
        assertContentEquals(hex("00 00 01 0a 0b 01 02 ff ff ff ff ff ff ff 00 00"), slice(p, 0x750, 16))
        assertContentEquals(hex("03 02 04") + ff(11) + ByteArray(2), slice(p, 0x750 + 3 * 16, 16))
        assertContentEquals(hex("06 00 07") + ff(11) + ByteArray(2), slice(p, 0x750 + 6 * 16, 16))
        assertContentEquals(hex("00 01 08") + ff(11) + ByteArray(2), slice(p, 0x750 + 7 * 16, 16))
        assertContentEquals(hex("09 08 07 06") + ff(12) + hex("01 09"), slice(p, 0x7D0, 18))
        assertContentEquals(hex("01 03 05 07") + ff(12) + hex("01 0a"), slice(p, 0x7F0, 18))
        assertContentEquals(hex("00 01 01 02 03 04 01 02 06") + ByteArray(7) + byteArrayOf(1) + ff(15) + ascii("1Alpha"), slice(p, 0x820, 0x30))
        assertContentEquals(hex("01 01 ff ff ff ff 00 01 05") + ByteArray(7) + byteArrayOf(1) + ff(15) + ascii("1Beta"), slice(p, 0x850, 0x30))
        assertEquals(c.decodeFiveTone(), x)
    }

    @Test
    fun theExtremesMatchTheVendorSoftware() {
        val c = blank()
        c.applyFiveTone(doc("self_id" to "12345", "decode_standard" to "eia", "decode_response" to "alert_tone_and_ack", "pre_carrier" to 5000, "auto_reset" to 255,
            "delay_after_send" to 2550, "ptt_id_pause" to 75))
        assertContentEquals(hex("01 02 03 04 05 07 02 00 00 00 6d ff ff 4b"), slice(page(c), 0x730, 14))
        val d = blank()
        d.applyFiveTone(doc("decode_standard" to "zvei1", "decode_response" to "none", "pre_carrier" to 300, "auto_reset" to 1, "delay_after_send" to 10, "ptt_id_pause" to 0))
        assertContentEquals(hex("01 02 03 04 05 00 00 00 00 00 0f 01 01 00"), slice(page(d), 0x730, 14))
        val e = blank()
        val x = e.decodeFiveTone()
        x["messages"].arr()[0] = msg("squelch", "alert_tone_and_ack", "10123456789A")
        x["bot"] = doc("id" to "9876543210987654", "standard" to "eia", "tone_long" to 100)
        x["eot"] = doc("id" to "1122334455667788", "standard" to "eia", "tone_long" to 100)
        x["special_calls"].arr()[0] = call("ani", "19876", "F", "eia", 100, "1", "1ABCDEFGHIJKLMNO")
        e.applyFiveTone(x)
        val p = page(e)
        assertContentEquals(hex("00 02") + hex("01 00 01 02 03 04 05 06 07 08 09 0a") + ByteArray(2), slice(p, 0x750, 16))
        assertContentEquals(hex("09 08 07 06 05 04 03 02 01 00 09 08 07 06 05 04 07 0a"), slice(p, 0x7D0, 18))
        assertContentEquals(hex("01 01 02 02 03 03 04 04 05 05 06 06 07 07 08 08 07 0a"), slice(p, 0x7F0, 18))
        assertContentEquals(hex("00 01 09 08 07 06 06 07 0a") + ByteArray(7) + byteArrayOf(1) + ff(15) + ascii("1ABCDEFGHIJKLMNO"), slice(p, 0x820, 0x30))
    }

    @Test
    fun everyStandardAndDelimiterRoundTrips() {
        val c = blank()
        for ((n, s) in listOf("zvei1", "zvei2", "zvei3", "ccir1", "ccir2", "ccir3", "eea", "eia").withIndex()) {
            c.applyFiveTone(doc("decode_standard" to s))
            assertEquals(n, page(c)[0x735].toInt()); assertEquals(s, c.decodeFiveTone()["decode_standard"])
        }
        for ((n, d) in listOf("none", "A", "B", "C", "D", "E", "F").withIndex()) {
            val x = c.decodeFiveTone()
            x["special_calls"].arr()[4].obj()["delimiter"] = d
            c.applyFiveTone(doc("special_calls" to x["special_calls"]))
            assertEquals(n, page(c)[0x820 + 4 * 0x30 + 6].toInt())
        }
    }

    @Test
    fun aNoOpRoundTripChangesNothing() {
        val c = cp()
        val before = page(c)
        c.applyFiveTone(c.decodeFiveTone())
        assertContentEquals(before, page(c))
    }

    @Test
    fun anEditTouchesOnlyItsBytesAndNeverTheSharedByte() {
        val c = cp()
        c.img.page(Codeplug.TT_BLOCK)[0x73E] = 0x55
        val before = page(c)
        val x = c.decodeFiveTone()
        x["messages"].arr()[2].obj()["code"] = "7F"
        x["special_calls"].arr()[5].obj()["name"] = "Zed"
        c.applyFiveTone(doc("auto_reset" to 33, "messages" to x["messages"], "special_calls" to x["special_calls"], "pre_carrier" to 5000, "ptt_id_pause" to 75))
        val after = page(c)
        val changed = before.indices.filter { before[it] != after[it] }.toSet()
        val allowed = setOf(0x73A, 0x73B, 0x73D) + (0x750 + 2 * 16 + 2 until 0x750 + 2 * 16 + 14) + (0x820 + 5 * 0x30 + 0x20 until 0x820 + 6 * 0x30)
        assertTrue(0x73B in changed && changed.all { it in allowed })
        assertEquals(0x55, after[0x73E].toInt())
        assertEquals("7F", c.decodeFiveTone()["messages"].arr()[2].obj()["code"])
        assertEquals("Zed", c.decodeFiveTone()["special_calls"].arr()[5].obj()["name"])
    }

    @Test
    fun valuesTheVendorSoftwareCannotProduceSurviveUntouched() {
        val c = blank()
        val p = c.img.page(Codeplug.TT_BLOCK)
        p[0x736] = 0xF1; p[0x73C] = 0; p[0x751] = 0xF1; p.put(0x752, hex("01f0")); p[0x820] = 7; p[0x829] = 0
        val x = c.decodeFiveTone()
        assertEquals(listOf<Any?>("raw:241", "raw:0", "raw:241"), listOf(x["decode_response"], x["delay_after_send"], x["messages"].arr()[0].obj()["response"]))
        assertTrue((x["messages"].arr()[0].obj()["code"] as String).startsWith("raw:"))
        assertEquals("raw:7", x["special_calls"].arr()[0].obj()["call_type"])
        val before = page(c)
        x["auto_reset"] = 11
        c.applyFiveTone(x)
        val after = page(c)
        assertEquals(listOf(0x73B), before.indices.filter { before[it] != after[it] })
    }

    @Test
    fun anUnprogrammedRegionReadsWithoutErrorAndRoundTrips() {
        val c = blank()
        c.img.page(Codeplug.TT_BLOCK).put(0x730, ff(0xE20 - 0x730))
        val x = c.decodeFiveTone()
        assertEquals(listOf<Any?>("", "", "off", "raw:255", "raw:255"), listOf(x["self_id"], x["special_calls"].arr()[0].obj()["name"], x["special_calls"].arr()[0].obj()["call_type"],
            x["decode_standard"], x["pre_carrier"]))
        val before = page(c)
        c.applyFiveTone(x)
        assertContentEquals(before, page(c))
    }

    @Test
    fun badValuesAreRefusedAndChangeNothing() {
        val m8 = { m: Doc -> ArrayList<Any?>(List(8) { LinkedHashMap(m) }) }
        val s32 = { m: Doc -> ArrayList<Any?>(List(32) { LinkedHashMap(m) }) }
        val ptt = { i: String, s: String, t: Int -> doc("id" to i, "standard" to s, "tone_long" to t) }
        val bad = listOf<Pair<String, Any?>>(
            "self_id" to "", "self_id" to "123456", "self_id" to "12G", "self_id" to 12345, "decode_standard" to "zvei4", "decode_standard" to 0, "decode_response" to "ack",
            "pre_carrier" to 250, "pre_carrier" to 5050, "pre_carrier" to 310, "pre_carrier" to true, "pre_carrier" to 450.5, "auto_reset" to 0, "auto_reset" to 256,
            "delay_after_send" to 5, "delay_after_send" to 2560, "delay_after_send" to 15, "ptt_id_pause" to 3, "ptt_id_pause" to 76, "ptt_id_pause" to -1,
            "messages" to arrayListOf<Any?>(), "messages" to m8(doc()), "messages" to "x", "messages" to ArrayList<Any?>(List(7) { msg("squelch", "none", "1") }),
            "messages" to m8(msg("ring", "none", "1")), "messages" to m8(msg("squelch", "yes", "1")), "messages" to m8(msg("squelch", "none", "")),
            "messages" to m8(msg("squelch", "none", "1".repeat(13))), "messages" to m8(msg("squelch", "none", "1a")),
            "bot" to ptt("1".repeat(17), "zvei1", 70), "bot" to ptt("1", "zvei9", 70), "bot" to ptt("1", "zvei1", 20), "bot" to ptt("1", "zvei1", 75), "bot" to doc("id" to "1"),
            "eot" to ptt("1", "zvei1", 110), "eot" to "x",
            "special_calls" to arrayListOf<Any?>(), "special_calls" to s32(doc()), "special_calls" to ArrayList<Any?>(List(31) { LinkedHashMap(off) }),
            "special_calls" to s32(call("ring", "1", "none", "zvei1", 30, "1", "1")), "special_calls" to s32(call("ani", "123456", "none", "zvei1", 30, "1", "1")),
            "special_calls" to s32(call("ani", "1", "G", "zvei1", 30, "1", "1")), "special_calls" to s32(call("ani", "1", "none", "zvei1", 30, "1".repeat(17), "1")),
            "special_calls" to s32(call("ani", "1", "none", "zvei1", 30, "1", "A".repeat(17))), "special_calls" to s32(call("ani", "1", "none", "zvei1", 30, "1", "é")))
        for ((k, v) in bad) {
            val c = cp()
            val before = page(c)
            assertFailsWith<PlanError>("$k = $v") { c.applyFiveTone(doc(k to v)) }
            assertContentEquals(before, page(c), "$k = $v")
        }
    }

    @Test
    fun unknownFieldsAndLateErrorsLeaveTheImageAlone() {
        val c = cp()
        val before = page(c)
        assertFailsWith<PlanError> { c.applyFiveTone(doc("auto_reset" to 33, "bogus" to 1)) }
        val x = c.decodeFiveTone()
        x["special_calls"].arr()[31].obj()["name"] = "A".repeat(17)
        assertFailsWith<PlanError> { c.applyFiveTone(doc("auto_reset" to 33, "special_calls" to x["special_calls"])) }
        assertContentEquals(before, page(c))
    }

    @Test
    fun theSectionIsExportedAndKeysAreTheDocumentedSet() {
        val c = cp()
        assertEquals(Codeplug.FT_KEYS.toSet(), c.decodeFiveTone().keys)
        assertEquals(c.decodeFiveTone(), c.export()["five_tone"])
        assertTrue("five_tone" in Codeplug.SECTIONS)
    }

    @Test
    fun twoToneAndFiveToneDoNotDisturbEachOther() {
        val c = cp()
        val tt = c.decodeTwoTone()
        c.applyFiveTone(doc("auto_reset" to 99))
        assertEquals(tt, c.decodeTwoTone())
        val ft = c.decodeFiveTone()
        c.applyTwoTone(doc("auto_reset" to 77))
        assertEquals(ft, c.decodeFiveTone())
    }

    @Test
    fun compareShowsAndUndoRestoresFiveToneEdits() {
        val left = cp().export()
        val c = cp()
        val x = c.decodeFiveTone()
        x["messages"].arr()[1].obj()["code"] = "FF"
        x["special_calls"].arr()[10].obj()["name"] = "Hidden"
        c.applyFiveTone(doc("self_id" to "11111", "messages" to x["messages"], "special_calls" to x["special_calls"]))
        val right = c.export()
        val d = Diff.docs(left, right).sections.first { it.key == "five_tone" }
        assertEquals(1, d.items.size)
        assertTrue(d.items[0].fields.any { it.field == "self_id" } && d.items[0].fields.any { it.field == "message 2" } && d.items[0].fields.any { it.field == "special call 11" })
        Revert.item(right, left, "five_tone", d.items[0].key)
        assertEquals(left["five_tone"], right["five_tone"])
    }
}
