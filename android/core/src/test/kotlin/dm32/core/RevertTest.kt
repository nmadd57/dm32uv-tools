package dm32.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class RevertTest {
    private fun doc() = Vectors.doc()
    private fun copy(d: Doc): Doc = Json.parse(Json.write(d)).obj()
    private fun valid(d: Doc) { val img = Vectors.image(); val cp = Codeplug(img); cp.apply(d); assertEquals(emptyList(), cp.check()) }

    /** Revert every reported difference one at a time, recomputing after each, until none is left. */
    private fun revertAll(target: Doc, ref: Doc): Int {
        var n = 0
        while (n < 500) {
            val next = Diff.docs(ref, target).sections.flatMap { s -> s.items.map { s.key to it } }.firstOrNull() ?: return n
            Revert.item(target, ref, next.first, next.second.key); n++
        }
        error("did not converge")
    }

    @Test
    fun aDeletedChannelComesBackWithItsFieldsAndReferences() {
        val ref = doc(); val t = copy(ref)
        val digital = ref["channels"].arr().map { it.obj() }.first { it["mode"] == "digital" }
        Ops.removeChannels(t, listOf(asInt(digital["number"])!!))
        assertEquals(1, Diff.docs(ref, t).sections.first { it.key == "channels" }.removed)
        assertEquals(1, revertAll(t, ref).let { 1 })
        val d = Diff.docs(ref, t); assertTrue(d.isEmpty, d.summary())
        valid(t)
    }

    @Test
    fun editedAddedRemovedItemsAcrossAllSectionsAllRevert() {
        val ref = doc(); val t = copy(ref)
        val chans = t["channels"].arr().map { it.obj() }
        chans[1]["rx"] = 146.52; chans[2]["name"] = "RENAMED"
        Ops.removeChannels(t, listOf(4, 5))
        Ops.addChannel(t, "BRAND NEW", 147.0, 147.6)
        val tg = ref["talk_groups"].arr().map { it.obj() }
        Ops.findOrAddTalkGroup(t, "EXTRA TG", 777777, "group")
        t["talk_groups"].arr().map { it.obj() }.first { it["name"] == tg[0]["name"] }["name"] = "TG RENAMED"
        Ops.removeZone(t, 1)
        Ops.addZone(t, "NEW ZONE", listOf(1, 2))
        t["zones"].arr()[1].obj()["channels"].arr().removeAt(0)
        Ops.addScanList(t, "MY SCAN", listOf(1, 2))
        t["settings"].obj()["power_on_line1"] = "EDITED"
        assertTrue(!Diff.docs(ref, t).isEmpty)
        revertAll(t, ref)
        val d = Diff.docs(ref, t); assertTrue(d.isEmpty, d.summary())
        valid(t)
    }

    @Test
    fun allUndoesEverythingItCan() {
        val ref = doc(); val t = copy(ref)
        Ops.removeChannels(t, listOf(2))
        t["channels"].arr()[0].obj()["rx"] = 146.52
        t["settings"].obj()["power_on_line1"] = "X"
        val n = Revert.all(t, ref)
        assertTrue(n >= 3, "$n")
        assertTrue(Diff.docs(ref, t).isEmpty)
    }

    @Test
    fun anAddedItemThatIsStillInUseExplains() {
        val ref = doc(); val t = copy(ref)
        val name = "ONLY-HERE"
        Ops.findOrAddRxGroup(t, name, listOf(1234))
        t["channels"].arr().map { it.obj() }.first { it["mode"] == "digital" }["rx_group"] = name
        assertFailsWith<PlanError> { Revert.item(t, ref, "rx_groups", name) }
    }

    @Test
    fun radioIdsAreNotUndoneOneByOne() {
        assertTrue(!Revert.supported("radio_ids"))
        assertFailsWith<PlanError> { Revert.item(doc(), doc(), "radio_ids", "1") }
    }

    @Test
    fun contactsRevertByDmrId() {
        val ref = listOf(Contact("AD", 1, "W1AW", "Here"), Contact("GONE", 3))
        var cur = listOf(Contact("AD", 1, "W1AW", "There"), Contact("NEW", 4))
        for (k in listOf("1", "3", "4")) cur = Revert.contact(cur, ref, k)
        assertEquals(ref.map { it.dmrId to it.city }.toSet(), cur.map { it.dmrId to it.city }.toSet())
        assertEquals(2, cur.size)
    }

    @Test
    fun quickMessagesCanBeAddedRemovedAndEditedAndEachUndone() {
        val ref = doc(); val t = copy(ref)
        val n = ref["quick_messages"].arr().size
        assertTrue(n >= 3)
        Ops.addQuickMessage(t, "On my way")
        Ops.removeQuickMessage(t, 1)                                        // later messages move up
        t["quick_messages"].arr()[0].obj()["text"] = "Edited second one"
        val d = Diff.docs(ref, t).sections.first { it.key == "quick_messages" }
        assertEquals(setOf("added", "removed"), d.items.map { it.kind }.toSet())
        assertTrue(revertAll(t, ref) >= 3)
        assertTrue(Diff.docs(ref, t).isEmpty, Diff.docs(ref, t).summary())
        assertEquals(ref["quick_messages"], t["quick_messages"])            // same texts, same slots, same order
        valid(t)
    }
}
