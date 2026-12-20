package dm32.core

import kotlin.math.floor

/**
 * Advisory check of channel TX frequencies against a band profile (port of dm32/bands.py). The profiles are the
 * vendor software's five model variants; every variant receives anywhere. The radio's own variant is not known
 * to the programming protocol, so the user picks one and the result is only a warning. Frequencies are compared
 * in whole hertz so every implementation agrees exactly.
 */
object Bands {
    class Profile(val id: String, val label: String, val ranges: List<Pair<Int, Int>>)

    val PROFILES = listOf(
        Profile("v1", "Variant 1: 144-148, 222-225, 420-450 MHz", listOf(144 to 148, 222 to 225, 420 to 450)),
        Profile("v2", "Variant 2: 144-148, 430-450 MHz", listOf(144 to 148, 430 to 450)),
        Profile("v3", "Variant 3: 144-146, 430-440 MHz", listOf(144 to 146, 430 to 440)),
        Profile("v4", "Variant 4: 144-148, 430-440 MHz", listOf(144 to 148, 430 to 440)),
        Profile("v5", "Variant 5: 136-174, 400-470 MHz", listOf(136 to 174, 400 to 470)),
    )

    class Outside(val number: Int, val name: String, val tx: Double)

    private fun hz(mhz: Double): Long = floor(mhz * 1e6 + 0.5).toLong()
    private fun profile(id: String) = PROFILES.firstOrNull { it.id == id } ?: throw PlanError("unknown profile '$id'")

    fun inside(txMhz: Double, id: String): Boolean {
        val h = hz(txMhz)
        return profile(id).ranges.any { (lo, hi) -> hz(lo.toDouble()) <= h && h <= hz(hi.toDouble()) }
    }

    /** Channels whose TX frequency is outside the profile (receive-only channels are skipped), in channel order. */
    fun check(doc: Doc, id: String): List<Outside> {
        profile(id)
        return ((doc["channels"] as? List<*>) ?: emptyList<Any?>()).map { it.obj() }
            .filter { c -> c["tx"] != null && c["forbid_tx"] != true && !inside((c["tx"] as Number).toDouble(), id) }
            .map { Outside(asInt(it["number"])!!, it["name"] as String, (it["tx"] as Number).toDouble()) }
    }
}
