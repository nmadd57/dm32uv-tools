package dm32.core

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ShareTest {
    private val v = Vectors.json("share.json")

    @Test
    fun decodesCodesProducedByPython() {
        val want = v["payload"].obj()
        for (key in listOf("codes", "codes_chunked")) {
            val codes = v[key].arr().map { it as String }
            val got = Share.decode(codes)
            assertTrue(Vectors.deepEq(got, want).isEmpty(), "$key: " + Vectors.deepEq(got, want))
            assertEquals(want["ch"].arr().size, got["ch"].arr().size)
        }
        assertTrue(v["codes_chunked"].arr().size > 1)
    }

    @Test
    fun partsMayArriveInAnyOrderWithDuplicates() {
        val codes = v["codes_chunked"].arr().map { it as String }
        val a = Share.decode(codes.reversed() + codes.first())
        assertTrue(Vectors.deepEq(a, v["payload"].obj()).isEmpty())
        assertFailsWith<PlanError> { Share.decode(codes.dropLast(1)) }
    }

    @Test
    fun rejectsMalformedCodes() {
        for (bad in v["bad"].arr().map { it as String }) assertFailsWith<PlanError>(bad) { Share.decode(listOf(bad)) }
        assertFailsWith<PlanError> { Share.decode(emptyList()) }
    }

    @Test
    fun kotlinEncodeDecodeRoundTrip() {
        val doc = Vectors.doc()
        val nums = (doc["channels"].arr().map { it.obj() }.filter { it["mode"] == "digital" }.take(2) +
            doc["channels"].arr().map { it.obj() }.filter { it["mode"] == "analog" }.take(2)).map { asInt(it["number"])!! }
        val payload = Share.exportChannels(doc, nums)
        for (chunk in listOf(800, 150)) {
            val back = Share.decode(Share.encode(payload, chunk))
            assertTrue(Vectors.deepEq(back, payload).isEmpty(), Vectors.deepEq(back, payload).toString())
        }
    }

    @Test
    fun importDeduplicatesTalkGroupsAndAppliesCleanly() {
        val img = Vectors.image()
        val doc = Codeplug(img).export()
        val tgBefore = doc["talk_groups"].arr().size
        val nBefore = doc["channels"].arr().size
        val nums = listOf(1, 3, 6, 27)
        val payload = Share.decode(Share.encode(Share.exportChannels(doc, nums)))
        val added = Share.importChannels(doc, payload)
        assertEquals((nBefore + 1..nBefore + nums.size).toList(), added)
        assertEquals(tgBefore, doc["talk_groups"].arr().size, "talk groups must be matched by id/type, not duplicated")
        val cp = Codeplug(img)
        cp.apply(doc)
        assertEquals(emptyList(), cp.check())
        val names = cp.names()
        val chans = cp.decodeChannels(names).map { it.obj() }
        for ((src, dst) in nums.zip(added)) for (k in listOf("name", "mode", "rx", "tx", "rx_tone", "tx_tone", "power", "color_code", "timeslot", "tx_contact"))
            assertEquals(chans[src - 1][k], chans[dst - 1][k], "channel $src -> $dst field $k")
    }

    @Test
    fun exportStripsPerRadioAndSecretFields() {
        val doc = Vectors.doc()
        doc["channels"].arr()[0].obj().putAll(mapOf("encryption" to true, "encryption_key" to 3))
        for (c in Share.exportChannels(doc, listOf(1))["ch"].arr()) for (k in Share.STRIP) assertTrue(k !in c.obj(), k)
    }

    @Test
    fun importRejectsUnknownAndForbiddenFields() {
        for (extra in listOf("encryption_key" to 5, "bogus" to 1, "number" to 3, "radio_id_index" to 0)) {
            val payload = linkedMapOf<String, Any?>("v" to 1, "ch" to arrayListOf<Any?>(linkedMapOf("name" to "x", "rx" to 146.0, extra.first to extra.second)))
            assertFailsWith<PlanError>(extra.first) { Share.importChannels(linkedMapOf("channels" to ArrayList<Any?>()), payload) }
        }
    }

    @Test
    fun importedInvalidValuesStillFailValidationAtApply() {
        val img = Vectors.image()
        val doc = Codeplug(img).export()
        Share.importChannels(doc, linkedMapOf("v" to 1, "ch" to arrayListOf<Any?>(linkedMapOf("name" to "caf\u00e9", "rx" to 146.0, "mode" to "analog"))))
        assertFailsWith<CodecError> { Codeplug(img).apply(doc) }
    }

    @Test
    fun zipBombIsRefused() {
        val raw = ("[" + "0,".repeat(200000) + "0]").toByteArray()
        val def = Deflater(9); def.setInput(raw); def.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (!def.finished()) out.write(buf, 0, def.deflate(buf))
        val code = "${Share.PREFIX}1/1:" + Share.b45encode(out.toByteArray())
        assertFailsWith<PlanError> { Share.decode(listOf(code)) }
    }
}
