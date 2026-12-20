package dm32.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DiffTest {
    private fun doc() = Vectors.doc()
    private fun section(r: DiffResult, key: String) = r.sections.first { it.key == key }

    @Test
    fun identicalDocumentsHaveNoDifferences() {
        val r = Diff.docs(doc(), doc())
        assertTrue(r.isEmpty, r.summary())
        assertEquals("No differences.", r.summary())
        assertEquals(0, r.total)
    }

    @Test
    fun aRenamedAndRetunedChannelIsOneChangeWithItsFields() {
        val live = doc(); val app = doc()
        val c = app["channels"].arr()[4].obj()
        val oldName = c["name"] as String
        c["name"] = "RENAMED"; c["rx"] = 146.52
        val ch = section(Diff.docs(live, app), "channels")
        // matched by name: the rename is a removal plus an addition, the retune of an unrenamed channel a field change
        assertEquals(1, ch.removed); assertEquals(1, ch.added)
        assertTrue(ch.items.any { it.kind == "removed" && oldName in it.label })
        val app2 = doc()
        app2["channels"].arr()[4].obj()["rx"] = 146.52
        val ch2 = section(Diff.docs(live, app2), "channels")
        assertEquals(1, ch2.changed)
        assertEquals(listOf("rx"), ch2.items[0].fields.map { it.field })
        assertEquals("146.52", ch2.items[0].fields[0].to)
    }

    @Test
    fun deletingOneChannelDoesNotMakeTheFollowingOnesLookChanged() {
        val live = doc(); val app = doc()
        Ops.removeChannels(app, listOf(3))
        val r = Diff.docs(live, app)
        val ch = section(r, "channels")
        assertEquals(1, ch.removed, ch.items.joinToString { it.label + it.kind })
        // later channels only moved (their number changed), they are reported as a change of "number" and nothing else
        for (i in ch.items.filter { it.kind == "changed" }) assertEquals(listOf("number"), i.fields.map { it.field })
        assertTrue(section(r, "zones").items.all { it.kind == "changed" })        // zones lost the channel, nothing else
    }

    @Test
    fun zoneMembershipIsComparedByChannelName() {
        val live = doc(); val app = doc()
        val z = app["zones"].arr()[0].obj()
        val members = z["channels"].arr()
        val dropped = channelName(live, asInt(members[0])!!)
        members.removeAt(0)
        val zones = section(Diff.docs(live, app), "zones")
        assertEquals(1, zones.changed)
        val f = zones.items[0].fields.single()
        assertEquals("channels (members)", f.field); assertEquals(dropped, f.from); assertEquals("", f.to)
    }

    @Test
    fun talkGroupReferencesCompareByNameNotIndex() {
        val live = doc(); val app = doc()
        // point a digital channel at another talk group
        val ch = app["channels"].arr().map { it.obj() }.first { it["tx_contact"] != null && asInt(it["tx_contact"]) != 0 }
        val tgs = app["talk_groups"].arr().map { it.obj() }
        val other = tgs.first { asInt(it["index"]) != asInt(ch["tx_contact"]) }
        ch["tx_contact"] = other["index"]
        val d = section(Diff.docs(live, app), "channels")
        assertEquals(1, d.changed)
        val f = d.items[0].fields.single { it.field == "tx_contact" }
        assertTrue("(${other["id"]})" in f.to, f.to)
    }

    @Test
    fun settingsShowOnlyTheDifferingFields() {
        val live = doc(); val app = doc()
        app["settings"].obj()["power_on_line1"] = "HELLO"
        val s = section(Diff.docs(live, app), "settings")
        assertEquals(1, s.items.size)
        assertEquals(listOf("power_on_line1"), s.items[0].fields.map { it.field })
        assertEquals("HELLO", s.items[0].fields[0].to)
    }

    @Test
    fun addedTalkGroupsZonesAndRadioIdsAreListed() {
        val live = doc(); val app = doc()
        Ops.findOrAddTalkGroup(app, "NEWTG", 987654, "group")
        Ops.addZone(app, "NEWZONE", listOf(1, 2))
        val r = Diff.docs(live, app)
        assertEquals(1, section(r, "talk_groups").added)
        assertEquals(1, section(r, "zones").added)
        assertTrue(r.summary().contains("talk groups: 1 added") && r.summary().contains("zones: 1 added"), r.summary())
    }

    @Test
    fun contactsAreMatchedByDmrId() {
        val a = listOf(Contact("AD", 1, "W1AW", "Here"), Contact("TT", 2), Contact("GONE", 3))
        val b = listOf(Contact("AD", 1, "W1AW", "There"), Contact("TT", 2), Contact("NEW", 4))
        val s = Diff.contacts(a, b)
        assertEquals(1, s.changed); assertEquals(1, s.added); assertEquals(1, s.removed)
        val ch = s.items.first { it.kind == "changed" }
        assertEquals(listOf("city"), ch.fields.map { it.field })
        assertEquals("Here", ch.fields[0].from); assertEquals("There", ch.fields[0].to)
        assertTrue(Diff.contacts(a, a).items.isEmpty())
        val all = Diff.all(doc(), doc(), a, b)
        assertTrue(all.sections.last().key == "contacts" && !all.isEmpty)
        assertTrue(Diff.all(doc(), doc(), null, b).sections.none { it.key == "contacts" })
    }

    private fun channelName(d: Doc, n: Int) = d["channels"].arr()[n - 1].obj()["name"] as String
}
