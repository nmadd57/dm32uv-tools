package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GoldenTest {
    private val expected = Vectors.json("expected.json")
    private val scenarios = Vectors.json("scenarios.json")

    @Test
    fun imageHashMatches() {
        assertEquals(expected["image_sha256"], Vectors.image().sha256())
    }

    @Test
    fun exportMatchesPythonReference() {
        val mine = Vectors.doc()
        val theirs = expected["export_doc"].obj()
        // "radio" carries the image hash and metadata; everything else must be identical
        mine.remove("radio"); theirs.remove("radio")
        val diffs = Vectors.deepEq(mine, theirs)
        assertTrue(diffs.isEmpty(), "export differs from the Python reference:\n" + diffs.joinToString("\n"))
    }

    @Test
    fun unchangedExportAppliesToIdenticalImage() {
        val img = Vectors.image()
        val cp = Codeplug(img)
        cp.apply(cp.export())
        assertEquals(emptyList(), Vectors.changedIds(img))
        assertEquals(expected["image_sha256"], img.sha256())
        assertEquals(emptyList(), cp.check())
    }

    @Test
    fun scenariosMatchPythonByteForByte() {
        val failures = ArrayList<String>()
        val exp = expected["scenarios"].obj()
        for (sc in scenarios["scenarios"].arr().map { it.obj() }) {
            val name = sc["name"] as String
            val want = exp[name]?.obj()
            if (want == null) { failures.add("$name: no expected result"); continue }
            try {
                val img = Vectors.applyScenario(sc["steps"].arr())
                val ids = Vectors.changedIds(img)
                val wantIds = want["changed_pages"].arr().map { asInt(it)!! }
                if (ids != wantIds) failures.add("$name: changed pages $ids, expected $wantIds")
                else if (img.sha256() != want["result_sha256"]) failures.add("$name: image hash differs (same pages changed)")
                else {
                    val problems = Codeplug(img).check()
                    if (problems.isNotEmpty()) failures.add("$name: result fails check(): $problems")
                }
            } catch (e: Exception) {
                failures.add("$name: ${e::class.simpleName}: ${e.message}")
            }
        }
        assertTrue(failures.isEmpty(), "\n" + failures.joinToString("\n"))
    }

    @Test
    fun errorScenariosAreRejected() {
        val failures = ArrayList<String>()
        val rejectedByPython = expected["errors"].arr().map { it as String }.toSet()
        for (sc in scenarios["errors"].arr().map { it.obj() }) {
            val name = sc["name"] as String
            if (name !in rejectedByPython) { failures.add("$name: python did not reject it (vector bug)"); continue }
            val img = Vectors.image()
            val cp = Codeplug(img)
            val d = cp.export()
            try {
                Scenarios.run(d, sc["steps"].arr())
                cp.apply(d)
                failures.add("$name: accepted, must be rejected")
            } catch (e: PlanError) {
            } catch (e: CodecError) {
            } catch (e: Exception) {
                failures.add("$name: wrong exception ${e::class.simpleName}: ${e.message}")
            }
        }
        assertTrue(failures.isEmpty(), "\n" + failures.joinToString("\n"))
    }

    @Test
    fun failedApplyNeverLeavesSilentPartialStateInTheSource() {
        // apply() mutates only the working image; the caller's saved copy is untouched on failure
        val img = Vectors.image()
        val keep = img.raw.copyOf()
        val work = Image(img.raw, img.meta)
        val d = Codeplug(work).export()
        d["channels"].arr()[3].obj()["rx"] = 1000.0
        assertFailsWith<CodecError> { Codeplug(work).apply(d) }
        assertContentEquals(keep, img.raw)
    }

    // ------------------------------------------------------------------ codecs
    @Test
    fun codecVectors() {
        val v = Vectors.json("codecs.json")
        for (p in v["freq"].arr()) {
            val (f, hex) = p.arr()
            assertEquals(hex, Codec.hex(Codec.encodeFreq(f)), "freq $f")
            if (f != 0 || hex != "00000000") assertEquals((f as Number).toDouble(), Codec.decodeFreq(Codec.unhex(hex as String)), "decode $hex")
        }
        assertEquals(v["freq_no_tx"], Codec.hex(Codec.encodeFreq(null)))
        for (p in v["tone"].arr()) {
            val (t, hex) = p.arr()
            assertEquals(hex, Codec.hex(Codec.encodeTone(t)), "tone $t")
            assertEquals(t, Codec.decodeTone(Codec.unhex(hex as String)), "decode tone $hex")
        }
        for (p in v["tone_decode"].arr()) {
            val (hex, t) = p.arr()
            assertEquals(t, Codec.decodeTone(Codec.unhex(hex as String)), "decode tone $hex")
        }
        for (p in v["str16"].arr()) {
            val (s, hex) = p.arr()
            assertEquals(hex, Codec.hex(Codec.encodeStr(s as String, 16, terminate = false)), "str '$s'")
        }
        for (p in v["base45"].arr()) {
            val (text, enc) = p.arr()
            assertEquals(enc, Share.b45encode((text as String).toByteArray()))
            assertEquals(text, String(Share.b45decode(enc as String)))
        }
    }

    @Test
    fun codecRejectsGarbage() {
        assertFailsWith<CodecError> { Codec.encodeFreq(1000.0) }
        assertFailsWith<CodecError> { Codec.encodeFreq(-1.0) }
        assertFailsWith<CodecError> { Codec.encodeTone("D999N") }
        assertFailsWith<CodecError> { Codec.encodeTone("D08N") }
        assertFailsWith<CodecError> { Codec.encodeTone("abc") }
        assertFailsWith<CodecError> { Codec.encodeTone(0.0) }
        assertFailsWith<CodecError> { Codec.encodeStr("é", 16) }
        assertFailsWith<CodecError> { Codec.encodeStr("1234567890123456", 16) }          // terminator needs a byte
        assertEquals("1234567890123456", Codec.decodeStr(Codec.encodeStr("1234567890123456", 16, terminate = false)))
        assertFailsWith<CodecError> { Codec.decodeFreq(Codec.unhex("1a000000")) }
        assertEquals("raw:ff0a", Codec.decodeTone(Codec.unhex("ff0a")))
    }

    @Test
    fun frequencyRoundTripIsExactAtTenHertz() {
        var f = 0
        while (f <= 99999999) {                                    // every 1 kHz step of the 0..1000 MHz range
            val mhz = f / 100000.0
            assertEquals(mhz, Codec.decodeFreq(Codec.encodeFreq(mhz)), "f=$mhz")
            f += 100
        }
        assertEquals(145.455, Codec.decodeFreq(Codec.encodeFreq(145.455)))
        assertEquals(446.00625, Codec.decodeFreq(Codec.encodeFreq(446.00625)))
        assertEquals(146.52, Codec.decodeFreq(Codec.encodeFreq("146.52")))
    }
}
