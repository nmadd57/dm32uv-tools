package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OneKeyTest {
    private fun doc() = Vectors.doc()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun rows(d: Doc, t: String) = d["one_key"].obj()[t].arr().map { it.obj() }
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun theSpecsFactoryBytesDecodeToTheDocumentedValues() {
        val img = Vectors.image()
        img.page(Codeplug.SET_BLOCK).put(0x200, hex("0201000200 0202000304 0203000200 0101000000 0103000000"))
        img.page(Codeplug.SET_BLOCK).put(0x230, hex("00000000000000 01010000000000 01020000000000 01030000000000 01040000000000 01050000000000 01060000000000 01070000000000 010c0000000000 010d0000000000"))
        val d = Codeplug(img).decodeOneKey()
        assertEquals(listOf("digital" to "group", "digital" to "message", "digital" to "group", "analog" to "off", "analog" to "off"),
            d["one_touch_call"].arr().map { it.obj()["call_type"] to it.obj()["digital_call_type"] })
        assertEquals(listOf(1, 2, 3, 1, 3), d["one_touch_call"].arr().map { asInt(it.obj()["call_object"]) })
        assertEquals(listOf("off", "sms", "new_sms", "shortcut_text", "inbox", "outbox", "contact_list", "manual_dial", "zone", "radio_setting"),
            d["fun_plus"].arr().map { it.obj()["menu_select"] })
    }

    @Test
    fun anEditTouchesOnlyItsBytesAndTheCallObjectIsLittleEndian() {
        val img = Vectors.image(); val before = img.raw.copyOf()
        val cp = Codeplug(img)
        cp.applyOneKey(cp.decodeOneKey())
        assertContentEquals(before, img.raw)
        val d = cp.decodeOneKey(); d["one_touch_call"].arr()[1].obj()["call_object"] = 0x1234
        cp.applyOneKey(d)
        assertEquals(0x34, img.page(Codeplug.SET_BLOCK)[0x206]); assertEquals(0x12, img.page(Codeplug.SET_BLOCK)[0x207])
        assertTrue(before.indices.count { before[it] != img.raw[it] } in 1..2)
    }

    @Test
    fun paddingAndNeighbouringBytesAreNeverWritten() {
        val img = Vectors.image(); val p = img.page(Codeplug.SET_BLOCK)
        p[0x232] = 0xAB; p[0x219] = 0xCD
        val cp = Codeplug(img); val d = cp.decodeOneKey()
        d["fun_plus"].arr().forEach { it.obj()["menu_select"] = "sms" }; d["one_touch_call"].arr().forEach { it.obj()["sms"] = 9 }
        cp.applyOneKey(d)
        assertEquals(0xAB, p[0x232]); assertEquals(0xCD, p[0x219])
    }

    @Test
    fun aPartlyBadEditChangesNothing() {
        val img = Vectors.image(); val before = img.raw.copyOf()
        val d = Codeplug(img).decodeOneKey()
        d["one_touch_call"].arr()[0].obj()["call_object"] = 77; d["fun_plus"].arr()[9].obj()["menu_select"] = "nonsense"
        assertFailsWith<PlanError> { Codeplug(img).applyOneKey(d) }
        assertContentEquals(before, img.raw)
    }

    @Test
    fun theCompareViewListsOneKeyChangesAndEachCanBeUndone() {
        val ref = doc(); val t = copy(ref)
        rows(t, "one_touch_call")[0]["call_object"] = 9100; rows(t, "fun_plus")[4]["operate_mode"] = "call"; rows(t, "fun_plus")[4]["call_object"] = 200
        val s = Diff.docs(ref, t).sections.first { it.key == "one_key" }
        assertEquals(listOf("fun_plus:5", "one_touch_call:1"), s.items.map { it.key }.sorted())
        for (it in s.items) Revert.item(t, ref, "one_key", it.key)
        assertTrue(Diff.docs(ref, t).isEmpty); assertEquals(ref["one_key"], t["one_key"])
    }

    @Test
    fun blockTransmitSetsOnlyTheFlagAndEachChannelCanBeUndone() {
        val ref = doc(); val t = copy(ref)
        val before = ref["channels"].arr().map { it.obj()["rx"] to it.obj()["tx"] }
        assertEquals(2, Ops.blockTransmit(t, listOf(3, 3, 5)))
        for (n in listOf(3, 5)) assertEquals(true, t["channels"].arr()[n - 1].obj()["forbid_tx"])
        assertEquals(before, t["channels"].arr().map { it.obj()["rx"] to it.obj()["tx"] })     // frequencies kept
        assertEquals(0, Ops.blockTransmit(t, listOf(3)))                                       // already blocked
        val s = Diff.docs(ref, t).sections.first { it.key == "channels" }
        assertEquals(2, s.changed)
        for (it in s.items) Revert.item(t, ref, "channels", it.key)
        assertEquals(ref["channels"], t["channels"])
    }

    @Test
    fun aGlobalBlockCanBeFollowedByManualAllows() {
        val t = doc()
        Ops.blockTransmit(t)
        assertTrue(t["channels"].arr().all { it.obj()["forbid_tx"] == true })
        assertEquals(2, Ops.allowTransmit(t, listOf(2, 7)))
        assertEquals(2, t["channels"].arr().count { it.obj()["forbid_tx"] == false })
        Ops.allowTransmit(t)
        assertTrue(t["channels"].arr().all { it.obj()["forbid_tx"] == false })
        val img = Vectors.image(); val cp = Codeplug(img); Ops.blockTransmit(t, listOf(1)); cp.apply(t)
        assertEquals(true, cp.decodeChannels()[0].obj()["forbid_tx"]); assertEquals(emptyList(), cp.check())
    }

    @Test
    fun blockAndAllowRefuseUnknownChannelsBeforeChangingAnything() {
        val t = doc(); val snap = copy(t)
        for (bad in listOf(listOf<Any?>(1, 9999), listOf<Any?>("x"), listOf<Any?>(true), listOf<Any?>(0)))
            for (fn in listOf(Ops::blockTransmit, Ops::allowTransmit)) assertFailsWith<PlanError> { fn(t, bad) }
        assertEquals(snap["channels"], t["channels"])
    }
}
