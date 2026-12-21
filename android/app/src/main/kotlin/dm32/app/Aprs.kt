package dm32.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.KeyboardType
import dm32.core.arr
import dm32.core.asInt
import dm32.core.obj

private val APRS_HELP = mapOf(
    "send" to "How often the radio sends its APRS position report, in seconds (30 to 7200, in steps of 30). 0 turns scheduled reports off.",
    "beacon" to "When on, the radio reports the fixed position below instead of a position from a GPS receiver.",
    "lat" to "Fixed latitude in degrees, as text such as 12.345678 (0 to 90, up to six decimals, nine characters at most). Choose the hemisphere in the next field.",
    "lon" to "Fixed longitude in degrees, as text such as 123.45678 (0 to 180, up to six decimals, nine characters at most). Choose the hemisphere in the next field.",
    "delay" to "How long the radio waits after reaching a repeater before it sends the report, in milliseconds (0 = off, 100 to 1000 in steps of 100).",
    "call" to "Whether digital APRS reports go out as a group call or a private call.",
    "upload" to "The DMR ID the radio puts on its reports (0 to 16777215).",
    "report" to "The channel the radio uses for each of its eight report slots. Current channel sends on whichever channel is selected.")

private fun coordOk(t: String, max: Int, digits: Int): Boolean {
    if (!Regex("[0-9]{1,$digits}(\\.[0-9]{1,6})?").matches(t) || t.length > 9) return false
    val whole = t.substringBefore('.').toInt()
    val frac = if ('.' in t) t.substringAfter('.') else ""
    return whole < max || (whole == max && frac.trim('0').isEmpty())
}

private fun whole(s: String, lo: Int, hi: Int, step: Int = 1): Boolean = s.trim().toIntOrNull()?.let { it in lo..hi && it % step == 0 } == true

/** APRS beacon, fixed position and digital report settings (inside the settings block 0x04). */
@Composable
fun AprsGroup(m: AppModel) {
    val a = m.doc!!["aprs"] as? Map<*, *> ?: return
    if (a.isEmpty()) return
    val ap = a.obj()
    val chans = m.doc!!["channels"].arr().map { it.obj() }
    val send = asInt(ap["send_interval"]) ?: 0
    fun set(k: String, v: Any?) { m.edit { d -> d["aprs"].obj()[k] = v } }
    // Digital channels only (as the vendor software lists them), keyed by number.
    val digital = chans.filter { it["mode"] == "digital" || it["mode"] == "fixed_digital" }
    val slots = listOf("0" to "Current channel") + digital.map { it["number"].toString() to "${it["number"]}  ${it["name"]}" }
    val latDir = ap["latitude_dir"]?.toString() ?: ""
    val lonDir = ap["longitude_dir"]?.toString() ?: ""
    Group("APRS", if (send > 0) "every $send s" else "reports off") {
        Text("The radio can send its position as an APRS report. Set how often, a fixed position to report, and which channels digital reports use. The bytes this app does not know about are left alone.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        InlineText(m, "Send interval (seconds, 0 = off)", APRS_HELP["send"], ap["send_interval"].toString(), KeyboardType.Number,
            check = { if (whole(it, 0, 7200, 30)) null else "Send interval must be 0, or 30 to 7200 in steps of 30." }) { set("send_interval", it.trim().toInt()) }
        InlineSwitch("Fixed beacon", APRS_HELP["beacon"], ap["fixed_beacon"] == true) { set("fixed_beacon", it) }
        InlineText(m, "Latitude", APRS_HELP["lat"], ap["latitude"].toString(), clean = { it.take(9) },
            check = { if (coordOk(it, 90, 2)) null else "Latitude must be 0 to 90 degrees, up to 6 decimals." }) { set("latitude", it) }
        InlineChoice("Latitude hemisphere", APRS_HELP["lat"], latDir, listOf("N" to "North", "S" to "South")) { set("latitude_dir", it) }
        InlineText(m, "Longitude", APRS_HELP["lon"], ap["longitude"].toString(), clean = { it.take(9) },
            check = { if (coordOk(it, 180, 3)) null else "Longitude must be 0 to 180 degrees, up to 6 decimals." }) { set("longitude", it) }
        InlineChoice("Longitude hemisphere", APRS_HELP["lon"], lonDir, listOf("E" to "East", "W" to "West")) { set("longitude_dir", it) }
        InlineText(m, "Repeater active delay (ms)", APRS_HELP["delay"], ap["repeater_delay"].toString(), KeyboardType.Number,
            check = { if (whole(it, 0, 1000, 100)) null else "Repeater delay must be 0, or 100 to 1000 in steps of 100." }) { set("repeater_delay", it.trim().toInt()) }
        InlineChoice("Call type", APRS_HELP["call"], ap["call_type"].toString(), listOf("private" to "Private", "group" to "Group")) { set("call_type", it) }
        InlineText(m, "Upload ID", APRS_HELP["upload"], ap["upload_id"].toString(), KeyboardType.Number,
            check = { if (whole(it, 0, 16777215)) null else "Upload ID must be a whole number from 0 to 16777215." }) { set("upload_id", it.trim().toInt()) }
        Group("Report channels", "8 slots") {
            ap["report_channels"].arr().forEachIndexed { i, n ->
                val v = n.toString()
                val opts = if (slots.any { it.first == v }) slots else slots + (v to "#$v (not a digital channel)")
                InlineChoice("Report channel ${i + 1}", APRS_HELP["report"], v, opts) { pick ->
                    m.edit { d -> val l = ArrayList<Any?>(d["aprs"].obj()["report_channels"].arr()); l[i] = pick.toInt(); d["aprs"].obj()["report_channels"] = l }
                }
            }
        }
    }
}
