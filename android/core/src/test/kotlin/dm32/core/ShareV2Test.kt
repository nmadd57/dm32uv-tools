package dm32.core

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ShareV2Test {
    private val v = Vectors.json("share.json")
    private val cases = v["v2_cases"].arr().map { it.obj() }
    private fun codes(x: Any?) = x.arr().map { it as String }

    @Test
    fun decodesEveryV2CaseLikePython() {
        assertEquals(setOf("talk_groups", "zone_with_channels", "mixed", "contacts_only"), cases.map { it["name"] as String }.toSet())
        for (c in cases) for (key in listOf("codes", "codes_chunked")) {
            val got = try { Share.decode(codes(c[key])) } catch (e: PlanError) { throw AssertionError("${c["name"]} $key (${codes(c[key]).size} part(s)): ${e.message}") }
            assertEquals(emptyList(), Vectors.deepEq(got, c["payload"].obj()), "${c["name"]} $key")
        }
    }

    @Test
    fun importingChangesTheDocumentExactlyLikePython() {
        for (c in cases) {
            val name = c["name"] as String
            val doc = Vectors.doc()
            val n0 = doc["channels"].arr().size
            val rep = Share.importAll(doc, Share.decode(codes(c["codes"])))
            val want = c["report"].obj()
            assertEquals(want["channels"].arr().map { asInt(it) }, rep.channels, "$name channels")
            assertEquals(asInt(want["talk_groups_added"]), rep.talkGroupsAdded, "$name tg added")
            assertEquals(asInt(want["talk_groups_existing"]), rep.talkGroupsExisting, "$name tg existing")
            assertEquals(want["zones"].arr().map { it as String }, rep.zones, "$name zones")
            val after = c["after"].obj()
            assertEquals(emptyList(), Vectors.deepEq(after["talk_groups"], doc["talk_groups"], "$name.talk_groups"))
            assertEquals(emptyList(), Vectors.deepEq(after["zones"], doc["zones"], "$name.zones"))
            assertEquals(emptyList(), Vectors.deepEq(after["new_channels"], doc["channels"].arr().drop(n0), "$name.new_channels"))
            // and the result is a valid codeplug
            val img = Vectors.image()
            val cp = Codeplug(img)
            cp.apply(doc)
            assertEquals(emptyList(), cp.check(), name)
        }
    }

    @Test
    fun sharedContactsMergeLikePython() {
        val real = Contacts.decode(Base64.getDecoder().decode(Vectors.json("contacts.json")["inputs"].obj()["real_style"] as String))
        var checked = 0
        for (c in cases.filter { it.containsKey("contacts_after") }) {
            val (merged, rep) = Contacts.mergeShared(real, Share.decode(codes(c["codes"]))["ct"].arr())
            val want = c["contacts_after"].arr().map { it.obj() }
            assertEquals(want.size, merged.size)
            want.zip(merged).forEach { (w, m) ->
                assertEquals(w["dmr_id"], m.dmrId); assertEquals(w["name"], m.name); assertEquals(w["callsign"], m.callsign)
                assertEquals(w["city"], m.city); assertEquals(asInt(w["flag"]), m.flag)
            }
            val wr = c["contacts_report"].obj()
            assertEquals(listOf(asInt(wr["added"]), asInt(wr["updated"]), asInt(wr["unchanged"])), listOf(rep.added, rep.updated, rep.unchanged))
            checked++
        }
        assertEquals(2, checked)
    }

    @Test
    fun kotlinExportBuildsTheSamePayloadAsPython() {
        val doc = Vectors.doc()
        val real = Contacts.decode(Base64.getDecoder().decode(Vectors.json("contacts.json")["inputs"].obj()["real_style"] as String))
        val mixed = cases.first { it["name"] == "mixed" }["payload"].obj()
        val got = Share.export(doc, channels = listOf(1), talkGroups = listOf(asInt(doc["talk_groups"].arr()[0].obj()["index"])!!),
            zones = listOf(doc["zones"].arr()[1].obj()["name"] as String),
            contacts = listOf(real[0], Contact("NEW ONE", 4242, "W1AW", "Newington")))
        assertEquals(emptyList(), Vectors.deepEq(mixed, got, "mixed"))
        val zone = cases.first { it["name"] == "zone_with_channels" }["payload"].obj()
        assertEquals(emptyList(), Vectors.deepEq(zone, Share.export(doc, zones = listOf(doc["zones"].arr()[0].obj()["name"] as String)), "zone"))
        // channel-only stays v1 and identical to the old function
        assertEquals(emptyList(), Vectors.deepEq(Share.exportChannels(doc, listOf(1, 3)), Share.export(doc, channels = listOf(1, 3))))
        assertFailsWith<PlanError> { Share.export(doc) }
    }

    @Test
    fun malformedSharesAreRejected() {
        val bad = v["v2_bad"].arr()
        assertTrue(bad.size >= 10)
        for (b in bad) assertFailsWith<PlanError> { Share.decode(codes(b)) }
        val badImport = v["v2_bad_import"].arr()
        assertTrue(badImport.size >= 12)
        for (b in badImport) {
            val p = Share.decode(codes(b))
            val e = runCatching { Share.importAll(Vectors.doc(), p); Contacts.mergeShared(emptyList(), (p["ct"] as? List<*>) ?: emptyList<Any?>()) }.exceptionOrNull()
            assertTrue(e is PlanError || e is ContactError, "$p -> $e")
        }
    }
}

class ShareChunkingTest {
    @Test
    fun noPartEndsWithASpaceAndEveryChunkSizeRoundTrips() {
        val doc = Vectors.doc()
        val real = Contacts.decode(Base64.getDecoder().decode(Vectors.json("contacts.json")["inputs"].obj()["real_style"] as String))
        val p = Share.export(doc, channels = listOf(1, 2), talkGroups = listOf(asInt(doc["talk_groups"].arr()[0].obj()["index"])!!),
            zones = listOf(doc["zones"].arr()[0].obj()["name"] as String), contacts = real)
        for (size in 40 until 400 step 7) {
            val codes = Share.encode(p, size)
            codes.dropLast(1).forEach { assertTrue(!it.endsWith(" "), "size $size: part ends with a space") }
            assertEquals(emptyList(), Vectors.deepEq(Share.decode(codes), p), "size $size")
            assertEquals(emptyList(), Vectors.deepEq(Share.decode(codes.map { it + "\r\n" }), p), "size $size with line endings")
        }
    }
}
