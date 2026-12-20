package dm32.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BandsTest {
    private val v = Vectors.json("bands.json").obj()

    @Test
    fun theProfileTableMatchesThePythonReference() {
        val want = v["profiles"].obj()
        assertEquals(want.keys.toList(), Bands.PROFILES.map { it.id })
        for (p in Bands.PROFILES) {
            val w = want[p.id].obj()
            assertEquals(w["label"], p.label, p.id)
            assertEquals(w["ranges"].arr().map { r -> r.arr().map { asInt(it)!! } }, p.ranges.map { listOf(it.first, it.second) }, p.id)
        }
    }

    @Test
    fun everyBoundaryCaseAgrees() {
        val edges = v["edges"].arr()
        assertTrue(edges.size > 100)
        for (e in edges) {
            val o = e.obj()
            assertEquals(o["inside"], Bands.inside((o["tx"] as Number).toDouble(), o["profile"] as String), "${o["profile"]} ${o["tx"]}")
        }
    }

    @Test
    fun theFictionalCodeplugGivesTheSameChannelsOutsideEachProfile() {
        val d = Vectors.doc()
        for ((id, want) in v["outside"].obj()) assertEquals(want.arr().map { asInt(it)!! }, Bands.check(d, id).map { it.number }, id)
    }

    @Test
    fun receiveOnlyChannelsAreSkippedAndUnknownProfilesRefused() {
        val d = Json.parse(Json.write(Vectors.doc())).obj()
        for (c in d["channels"].arr()) c.obj()["forbid_tx"] = true
        assertEquals(emptyList(), Bands.check(d, "v3"))
        assertFailsWith<PlanError> { Bands.check(d, "nope") }
    }
}
