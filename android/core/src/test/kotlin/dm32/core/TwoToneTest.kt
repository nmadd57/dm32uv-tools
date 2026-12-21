package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TwoToneTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.TT_BLOCK).bytes()
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun doc(vararg kv: Pair<String, Any?>): Doc = linkedMapOf(*kv)
    private fun row(f: String, c: String = "none", r: String = "no"): Doc = doc("format" to f, "call_type" to c, "reply" to r)
    private fun ent(n: String, t: String, a: Double, b: Double): Doc = doc("name" to n, "type" to t, "first" to a, "second" to b)
    private fun slice(b: ByteArray, o: Int, n: Int) = b.copyOfRange(o, o + n)
    private fun utf16(s: String, n: Int = 32) = ByteArray(n).also { for ((i, c) in s.withIndex()) it[2 * i] = c.code.toByte() }

    /** A Two Tone block as the vendor software creates it: the fictional image reset to the default setup. */
    private fun blank(): Codeplug {
        val c = cp()
        val p = c.img.page(Codeplug.TT_BLOCK)
        p.put(0, ByteArray(0xFFF))
        p[1] = 1
        p.put(0x30, hex("05050505 000000")); p.put(0x37, hex("910c 4124 ca17 d64f")); p.put(0x3F, hex("0101"))
        for (r in 0 until 4) p.put(0x41 + r * 4, hex("ff000000"))
        p.put(0x220, utf16("Encode 1")); p.put(0x242, hex("8813 1027"))
        return c
    }

    private val vendor: Doc get() = doc("pre_carrier" to 700, "first_tone" to 800, "second_tone" to 900, "long_tone" to 1000, "interval" to 600, "polite_wait" to 700,
        "freq_a" to 400.5, "freq_b" to 1000.0, "freq_c" to 700.5, "freq_d" to 1500.0, "idle_ack" to false, "side_tone" to true, "auto_reset" to 3,
        "decode" to arrayListOf<Any?>(row("A-B", "select_call", "yes"), row("B-C", "call_alert", "yes"), row("C-A", "voice_call_alert", "no"), row("A-C", "select_call", "yes")),
        "encode" to arrayListOf<Any?>(ent("ToneOnekeyReturn", "dual", 600.1, 1200.0), ent("Beta", "single", 888.8, 1000.0)))

    @Test
    fun decodesTheFictionalSetup() {
        val x = cp().decodeTwoTone()
        assertEquals(listOf<Any?>(700, 400.5, true, false), listOf(x["pre_carrier"], x["freq_a"], x["side_tone"], x["idle_ack"]))
        assertEquals("B-C", x["decode"].arr()[1].obj()["format"])
        assertEquals(listOf("Alpha", "Beta", "Gamma"), x["encode"].arr().map { it.obj()["name"] })
        assertEquals("single", x["encode"].arr()[1].obj()["type"])
    }

    @Test
    fun theDefaultBlockDecodesLikeTheVendorDefault() {
        val x = blank().decodeTwoTone()
        assertEquals(listOf<Any?>(500, 500, 0, 321.7, 2043.8, 1), listOf(x["pre_carrier"], x["first_tone"], x["interval"], x["freq_a"], x["freq_d"], x["auto_reset"]))
        assertEquals(row("none"), x["decode"].arr()[0])
        assertEquals(listOf<Any?>(ent("Encode 1", "dual", 500.0, 1000.0)), x["encode"].arr())
    }

    @Test
    fun theBytesMatchWhatTheVendorSoftwareWrote() {
        val c = blank()
        c.applyTwoTone(vendor)
        val p = page(c)
        assertContentEquals(hex("07 08 09 0a 06 00 07 a5 0f 10 27 5d 1b 98 3a 02 03"), slice(p, 0x30, 17))
        assertContentEquals(hex("01 03 01 00 12 01 01 00 20 02 00 00 02 03 01 00"), slice(p, 0x41, 16))
        assertContentEquals(utf16("ToneOnekeyReturn") + hex("0000 7117 e02e 0000") + utf16("Beta") + hex("0100 b822 1027 0000"), slice(p, 0x220, 80))
        assertEquals(2, p[1].toInt())
        assertTrue(same(vendor, c.decodeTwoTone()))
    }

    @Test
    fun theExtremesMatchTheVendorSoftware() {
        var c = blank()
        c.applyTwoTone(doc("pre_carrier" to 5000, "first_tone" to 4000, "second_tone" to 4000, "long_tone" to 10000, "interval" to 2000, "polite_wait" to 5000,
            "freq_a" to 3106.8, "freq_b" to 3106.8, "freq_c" to 3106.8, "freq_d" to 3106.8, "idle_ack" to true, "side_tone" to false, "auto_reset" to 255))
        assertContentEquals(hex("32 28 28 64 14 00 32 5c 79 5c 79 5c 79 5c 79 01 ff"), slice(page(c), 0x30, 17))
        c = blank()
        c.applyTwoTone(doc("pre_carrier" to 0, "first_tone" to 500, "second_tone" to 500, "long_tone" to 500, "interval" to 0, "polite_wait" to 0,
            "freq_a" to 288.5, "freq_b" to 288.5, "freq_c" to 288.5, "freq_d" to 288.5, "idle_ack" to true, "side_tone" to false, "auto_reset" to 1))
        assertContentEquals(hex("00 05 05 05 00 00 00 45 0b 45 0b 45 0b 45 0b 01 01"), slice(page(c), 0x30, 17))
    }

    @Test
    fun theLastVendorDecodeOptionIsLongD() {
        val c = blank()
        c.applyTwoTone(doc("decode" to arrayListOf<Any?>(row("long_d", "select_call", "yes"), row("long_d", "select_call", "yes"), row("long_d", "select_call", "yes"), row("long_d", "select_call", "yes"))))
        assertContentEquals(hex("3f 03 01 00").let { it + it + it + it }, slice(page(c), 0x41, 16))
    }

    @Test
    fun allTwelveLetterPairsRoundTrip() {
        val c = blank()
        val pairs = "ABCD".flatMap { a -> "ABCD".filter { it != a }.map { b -> "$a-$b" } }
        for (i in 0 until 12 step 4) {
            c.applyTwoTone(doc("decode" to ArrayList<Any?>(pairs.subList(i, i + 4).map { row(it) })))
            assertEquals(pairs.subList(i, i + 4), c.decodeTwoTone()["decode"].arr().map { it.obj()["format"] })
        }
    }

    @Test
    fun aNoOpRoundTripChangesNothing() {
        val c = cp()
        val before = page(c)
        c.applyTwoTone(Json.parse(Json.write(c.decodeTwoTone())).obj())
        assertContentEquals(before, page(c))
    }

    @Test
    fun anEditTouchesOnlyItsBytes() {
        val c = cp()
        val before = page(c)
        val enc = c.decodeTwoTone()["encode"].arr()
        c.applyTwoTone(doc("interval" to 800, "encode" to arrayListOf<Any?>(enc[0], enc[1], ent("Gamma", "single", 321.7, 928.1))))
        val after = page(c)
        assertEquals(listOf(0x34, 0x220 + 2 * 40 + 32), before.indices.filter { before[it] != after[it] })
    }

    @Test
    fun addingAndRemovingEntriesMovesTheCountAndBlanksTheSlot() {
        val c = blank()
        val x = c.decodeTwoTone()
        val enc = x["encode"].arr(); enc.add(ent("Second", "single", 400.0, 500.0))
        c.applyTwoTone(doc("encode" to enc))
        assertEquals(2, page(c)[1].toInt()); assertEquals("Second", c.decodeTwoTone()["encode"].arr()[1].obj()["name"])
        val pad = slice(page(c), 0x220 + 31 * 40, 40)
        c.applyTwoTone(doc("encode" to arrayListOf<Any?>(enc[0])))
        assertEquals(1, page(c)[1].toInt()); assertContentEquals(pad, slice(page(c), 0x220 + 40, 40))
    }

    @Test
    fun aFullListCanBeShrunk() {
        val c = blank()
        val full = ArrayList<Any?>((0 until 32).map { ent("E$it", "dual", 500.0, 1000.0) })
        c.applyTwoTone(doc("encode" to full))
        assertEquals(32, page(c)[1].toInt())
        c.applyTwoTone(doc("encode" to ArrayList(full.take(3))))
        assertEquals(3, page(c)[1].toInt()); assertContentEquals(ByteArray(29 * 40), slice(page(c), 0x220 + 3 * 40, 29 * 40))
    }

    @Test
    fun valuesTheVendorSoftwareCannotProduceSurviveUntouched() {
        val c = cp()
        val p = c.img.page(Codeplug.TT_BLOCK)
        p[0x30] = 0x99; p.put(0x37, byteArrayOf(1, 0)); p[0x43] = 7; p[0x41] = 0x77; p[0x220 + 32] = 5
        val x = c.decodeTwoTone()
        assertEquals(listOf<Any?>("raw:153", "raw:1"), listOf(x["pre_carrier"], x["freq_a"]))
        assertEquals("raw:7", x["decode"].arr()[0].obj()["reply"]); assertEquals("raw:119", x["decode"].arr()[0].obj()["format"])
        assertEquals("raw:5", x["encode"].arr()[0].obj()["type"])
        val before = page(c)
        x["interval"] = 700
        c.applyTwoTone(x)
        val after = page(c)
        assertEquals(listOf(0x34), before.indices.filter { before[it] != after[it] })
    }

    @Test
    fun aRadioThatPadsWithFfReadsAsTheVendorValues() {
        val c = blank()
        val p = c.img.page(Codeplug.TT_BLOCK)
        p[0x43] = 0xFF; p.put(0x220 + 32, hex("feff"))
        val x = c.decodeTwoTone()
        assertEquals("no", x["decode"].arr()[0].obj()["reply"]); assertEquals("dual", x["encode"].arr()[0].obj()["type"])
        val before = page(c)
        c.applyTwoTone(x)
        assertContentEquals(before, page(c))
    }

    @Test
    fun badValuesAreRefusedAndChangeNothing() {
        val badRow = { f: String, c: String, r: String -> arrayListOf<Any?>(row(f, c, r), row("none"), row("none"), row("none")) }
        val cases: List<Pair<String, Any?>> = listOf(
            "pre_carrier" to 750, "pre_carrier" to 5100, "pre_carrier" to -100, "pre_carrier" to true, "pre_carrier" to 800.5, "first_tone" to 400,
            "long_tone" to 10100, "interval" to 2100, "polite_wait" to 5100, "freq_a" to 288.4, "freq_a" to 3106.9, "freq_b" to 400.55, "freq_c" to "400",
            "freq_d" to true, "idle_ack" to 1, "side_tone" to "on", "auto_reset" to 0, "auto_reset" to 256, "auto_reset" to 1.5,
            "decode" to arrayListOf<Any?>(), "decode" to arrayListOf<Any?>(doc(), doc(), doc(), doc()), "decode" to badRow("A-A", "none", "no"),
            "decode" to badRow("A-B", "ring", "no"), "decode" to badRow("A-B", "none", "maybe"), "decode" to badRow("long_a", "none", "no"),
            "encode" to arrayListOf<Any?>(), "encode" to "x", "encode" to ArrayList<Any?>(List(33) { ent("A", "dual", 500.0, 1000.0) }),
            "encode" to arrayListOf<Any?>(ent("", "dual", 500.0, 1000.0)), "encode" to arrayListOf<Any?>(ent("A".repeat(17), "dual", 500.0, 1000.0)),
            "encode" to arrayListOf<Any?>(ent("\u00e9", "dual", 500.0, 1000.0)), "encode" to arrayListOf<Any?>(ent("A", "triple", 500.0, 1000.0)),
            "encode" to arrayListOf<Any?>(ent("A", "dual", 100.0, 1000.0)), "encode" to arrayListOf<Any?>(doc("name" to "A", "type" to "dual", "first" to 500.0)))
        for ((k, v) in cases) {
            val c = cp()
            val before = page(c)
            assertFailsWith<PlanError>("$k = $v") { c.applyTwoTone(doc(k to v)) }
            assertContentEquals(before, page(c), "$k = $v")
        }
    }

    @Test
    fun unknownFieldsAndLateErrorsLeaveTheImageAlone() {
        val c = cp()
        val before = page(c)
        assertFailsWith<PlanError> { c.applyTwoTone(doc("interval" to 800, "bogus" to 1)) }
        assertFailsWith<PlanError> { c.applyTwoTone(doc("interval" to 800, "auto_reset" to 0)) }
        assertContentEquals(before, page(c))
    }

    @Test
    fun theBlockIsWritableAndProtectedBlocksAreNot() {
        assertTrue(Codeplug.TT_BLOCK in Writer.WRITABLE); assertTrue(0x02 !in Writer.WRITABLE)
    }

    @Test
    fun keysAreTheDocumentedSet() {
        assertEquals(Codeplug.TT_KEYS.toSet(), cp().decodeTwoTone().keys)
    }
}
