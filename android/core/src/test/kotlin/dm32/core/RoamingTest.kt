package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RoamingTest {
    private fun cp() = Codeplug(Vectors.image())
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun raw(c: Codeplug, pid: Int) = c.img.page(pid).bytes()
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun r(d: Doc) = d["roaming"].obj()

    @Test
    fun decodesTheFictionalSetup() {
        val x = cp().decodeRoaming()
        assertEquals(true, x["auto_roaming"]); assertEquals(5, x["timer"]); assertEquals(2, x["zone"])
        assertEquals(listOf("Site North", "Site South", "Site East"), x["channels"].arr().map { it.obj()["name"] })
        val c2 = x["channels"].arr()[1].obj()
        assertEquals(439.7625, c2["rx"]); assertEquals(434.7625, c2["tx"]); assertEquals(2, c2["color_code"]); assertEquals(2, c2["slot"])
        assertEquals(listOf(3, 2, 1), x["zones"].arr()[1].obj()["channels"].arr().map { asInt(it) })
    }

    @Test
    fun theBytesMatchTheMappedLayout() {
        val c = cp(); val z = raw(c, Codeplug.RZ_BLOCK); val ch = raw(c, Codeplug.RC_BLOCK)
        assertContentEquals(byteArrayOf(2, 1, 5, 2), z.copyOfRange(0, 4))
        assertEquals(2, z[0x20].toInt()); assertContentEquals(byteArrayOf(1, 2), z.copyOfRange(0x21, 0x23))
        assertEquals(3, z[0x41].toInt()); assertContentEquals(byteArrayOf(3, 2, 1), z.copyOfRange(0x42, 0x45))
        assertContentEquals(hex("00009543"), ch.copyOfRange(16, 20))                       // 439.50000 MHz, least significant pair first
        assertContentEquals(hex("50629743"), ch.copyOfRange(26 + 16, 26 + 20))             // 439.76250
        assertEquals(1, ch[24].toInt()); assertEquals(0, ch[25].toInt()); assertEquals(2, ch[26 + 24].toInt()); assertEquals(1, ch[26 + 25].toInt())
        assertEquals(3, ch[0xFF0].toInt())
    }

    @Test
    fun aNoOpRoundTripChangesNothing() {
        val c = cp(); c.apply(c.export())
        assertContentEquals(Vectors.image().raw, c.img.raw)
    }

    @Test
    fun anEditTouchesOnlyTheChangedByte() {
        val c = cp(); val before = raw(c, Codeplug.RC_BLOCK)
        val d = copy(c.export()); r(d)["channels"].arr()[0].obj()["color_code"] = 9
        c.apply(d)
        val after = raw(c, Codeplug.RC_BLOCK)
        assertEquals(listOf(24), after.indices.filter { after[it] != before[it] })
    }

    @Test
    fun unknownHeaderBytesSurvive() {
        val c = cp(); val p = c.img.page(Codeplug.RZ_BLOCK); p[5] = 0xAB; p[0x0F] = 0xCD
        val d = copy(c.export()); r(d)["timer"] = 60
        c.apply(d)
        val z = raw(c, Codeplug.RZ_BLOCK)
        assertEquals(0xAB, z[5].toInt() and 0xFF); assertEquals(0xCD, z[0x0F].toInt() and 0xFF); assertEquals(60, z[2].toInt())
    }

    @Test
    fun aRefusedEditChangesNothing() {
        val c = cp(); val before = listOf(raw(c, Codeplug.RZ_BLOCK), raw(c, Codeplug.RC_BLOCK))
        val d = copy(c.export()); r(d)["channels"].arr()[0].obj()["name"] = "Fine"; r(d)["timer"] = 300
        assertFailsWith<PlanError> { c.apply(d) }
        assertContentEquals(before[0], raw(c, Codeplug.RZ_BLOCK)); assertContentEquals(before[1], raw(c, Codeplug.RC_BLOCK))
    }

    @Test
    fun removingAChannelRenumbersTheMembersAndClearsTheEntry() {
        val c = cp(); val d = copy(c.export())
        Ops.removeRoamingChannels(d, listOf(2))
        assertEquals(listOf(1), r(d)["zones"].arr()[0].obj()["channels"].arr().map { asInt(it) })
        assertEquals(listOf(2, 1), r(d)["zones"].arr()[1].obj()["channels"].arr().map { asInt(it) })
        c.apply(d)
        val ch = raw(c, Codeplug.RC_BLOCK)
        assertEquals(2, ch[0xFF0].toInt()); assertContentEquals(ByteArray(26), ch.copyOfRange(52, 78))
    }

    @Test
    fun removingTheSelectedZoneSelectsTheFirst() {
        val d = copy(cp().export()); Ops.removeRoamingZones(d, listOf(2))
        assertEquals(1, r(d)["zone"]); assertEquals(1, r(d)["zones"].arr().size)
    }

    @Test
    fun aNewZoneIsPaddedWithFF() {
        val c = cp(); val d = copy(c.export()); Ops.addRoamingZone(d, "Region C", listOf(1)); c.apply(d)
        val z = raw(c, Codeplug.RZ_BLOCK); val o = 0x10 + 2 * 33
        assertEquals(3, z[0].toInt()); assertEquals("Region C", String(z, o, 8, Charsets.US_ASCII)); assertEquals(1, z[o + 16].toInt())
        assertTrue((o + 18 until o + 33).all { z[it] == 0xFF.toByte() })
    }

    @Test
    fun missingBlocksAreCreatedBlank() {
        val c = cp(); c.img.addr.remove(Codeplug.RZ_BLOCK); c.img.addr.remove(Codeplug.RC_BLOCK)
        val e = c.decodeRoaming()
        assertEquals(false, e["auto_roaming"]); assertEquals(1, e["timer"]); assertEquals(0, e["channels"].arr().size)
        val d = copy(c.export()); Ops.addRoamingChannel(d, "First", 439.0, 434.0); Ops.addRoamingZone(d, "Zone", listOf(1)); c.apply(d)
        assertEquals("First", c.decodeRoaming()["channels"].arr()[0].obj()["name"])
        assertEquals(Codeplug.RZ_BLOCK, raw(c, Codeplug.RZ_BLOCK)[0xFFF].toInt() and 0xFF)
    }

    @Test
    fun checkReportsDanglingMembers() {
        val c = cp(); c.img.page(Codeplug.RC_BLOCK)[0xFF0] = 1
        assertTrue(c.check().any { "roaming zone" in it && "channel 3" in it })
    }

    @Test
    fun theRoamingBlocksAreWritable() {
        assertTrue(0x65 in Writer.WRITABLE && 0x66 in Writer.WRITABLE && 0x02 !in Writer.WRITABLE)
    }
}

class RoamingCompareTest {
    private fun doc() = Vectors.doc()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun roam(d: Doc) = d["roaming"].obj()
    private fun sec(res: DiffResult, key: String) = res.sections.first { it.key == key }

    @Test
    fun identicalDocumentsHaveNoRoamingDifferences() {
        val res = Diff.docs(doc(), copy(doc()))
        for (k in listOf("roaming", "roaming_channels", "roaming_zones")) assertTrue(sec(res, k).items.isEmpty(), k)
    }

    @Test
    fun setupChannelAndZoneChangesAreReportedPerItem() {
        val ref = doc(); val cur = copy(ref)
        roam(cur)["timer"] = 30; roam(cur)["zone"] = 1
        roam(cur)["channels"].arr()[0].obj()["color_code"] = 9
        roam(cur)["zones"].arr()[1].obj()["channels"] = arrayListOf<Any?>(3, 1)
        val res = Diff.docs(ref, cur)
        val setup = sec(res, "roaming").items.single()
        assertEquals(listOf("timer", "zone"), setup.fields.map { it.field })
        assertEquals("Region B" to "Region A", setup.fields.first { it.field == "zone" }.let { it.from to it.to })
        assertEquals("changed", sec(res, "roaming_channels").items.single().kind)
        val z = sec(res, "roaming_zones").items.single()
        assertEquals("channels (members)", z.fields.single().field); assertEquals("Site South", z.fields.single().from)
    }

    @Test
    fun undoingEachRoamingChangeRestoresTheReference() {
        val ref = doc(); val cur = copy(ref)
        roam(cur)["timer"] = 30; roam(cur)["auto_roaming"] = false
        roam(cur)["channels"].arr()[0].obj()["rx"] = 400.0
        Ops.removeRoamingChannels(cur, listOf(3))
        Ops.addRoamingZone(cur, "Extra", listOf(1))
        Ops.removeRoamingZones(cur, listOf(1))
        assertTrue(Revert.all(cur, ref) > 0)
        val res = Diff.docs(ref, cur)
        // members follow channels by name, so numbers may differ but nothing is left to report
        for (k in listOf("roaming", "roaming_channels", "roaming_zones")) assertTrue(sec(res, k).items.isEmpty(), "$k: ${sec(res, k).items.map { it.label + it.fields.map { f -> f.field } }}")
    }
}
