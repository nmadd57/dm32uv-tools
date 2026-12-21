package dm32.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dm32.core.Json
import dm32.core.arr
import dm32.core.asInt
import dm32.core.obj

private val APRS_HELP = mapOf(
    "send" to "How often the radio sends its APRS position report, in seconds (30 to 7200, in steps of 30). 0 turns scheduled reports off.",
    "beacon" to "When on, the radio reports the fixed position below instead of a position from a GPS receiver.",
    "lat" to "Fixed latitude in degrees, as text such as 12.345678 (0 to 90, up to six decimals, nine characters at most).",
    "lon" to "Fixed longitude in degrees, as text such as 123.45678 (0 to 180, up to six decimals, nine characters at most).",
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
    var dlg by remember { mutableStateOf(false) }
    val a = m.doc!!["aprs"] as? Map<*, *> ?: return
    if (a.isEmpty()) return
    val ap = a.obj()
    val base = m.baseDoc()?.get("aprs") as? Map<*, *>
    val edited = base != null && Json.write(base.obj(), sortKeys = true) != Json.write(ap, sortKeys = true)
    val chans = m.doc!!["channels"].arr()
    fun name(n: Any?): String { val i = asInt(n) ?: 0; return if (i == 0) "current channel" else chans.getOrNull(i - 1)?.obj()?.get("name")?.toString() ?: "#$i" }
    val send = asInt(ap["send_interval"]) ?: 0
    Group("APRS", if (send > 0) "every $send s" else "reports off") {
        Text("The radio can send its position as an APRS report. Set how often, a fixed position to report, and which channels digital reports use. The bytes this app does not know about are left alone.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Reports: ${if (send > 0) "every $send s" else "off"} · fixed beacon ${if (ap["fixed_beacon"] == true) "on" else "off"}")
                Text("Fixed position: ${ap["latitude"].toString().ifEmpty { "-" }} ${ap["latitude_dir"] ?: "?"}, ${ap["longitude"].toString().ifEmpty { "-" }} ${ap["longitude_dir"] ?: "?"}", style = MaterialTheme.typography.bodySmall)
                Text("Digital: ${ap["call_type"]} call · upload ID ${ap["upload_id"]} · repeater delay ${if ((asInt(ap["repeater_delay"]) ?: 0) > 0) "${ap["repeater_delay"]} ms" else "off"}", style = MaterialTheme.typography.bodySmall)
                Text("Report channels: " + ap["report_channels"].arr().mapIndexed { i, n -> "${i + 1}: ${name(n)}" }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                MarkLabel(if (edited) Mark.EDITED else Mark.NONE)
            }
            if (edited) TextButton(onClick = { m.undoPending("aprs", "aprs") }) { Text("Undo") }
        }
        TextButton(onClick = { dlg = true }) { Text("Edit APRS…") }
        HorizontalDivider()
    }
    if (dlg) AprsDialog(m) { dlg = false }
}

@Composable
private fun AprsDialog(m: AppModel, close: () -> Unit) {
    val cur = (m.doc!!["aprs"] as? Map<*, *>)?.obj() ?: run { close(); return }
    val chans = m.doc!!["channels"].arr().map { it.obj() }
    var send by remember { mutableStateOf(cur["send_interval"].toString()) }
    var beacon by remember { mutableStateOf(cur["fixed_beacon"] == true) }
    var lat by remember { mutableStateOf(cur["latitude"].toString()) }
    var latDir by remember { mutableStateOf(cur["latitude_dir"]?.toString() ?: "") }
    var lon by remember { mutableStateOf(cur["longitude"].toString()) }
    var lonDir by remember { mutableStateOf(cur["longitude_dir"]?.toString() ?: "") }
    var delay by remember { mutableStateOf(cur["repeater_delay"].toString()) }
    var call by remember { mutableStateOf(cur["call_type"].toString()) }
    var upload by remember { mutableStateOf(cur["upload_id"].toString()) }
    val rep = remember { mutableStateListOf<String>().also { l -> cur["report_channels"].arr().forEach { l.add(it.toString()) } } }
    // Digital channels only (as the vendor software lists them), keyed by number; a value the radio already holds stays selectable.
    val digital = chans.filter { it["mode"] == "digital" || it["mode"] == "fixed_digital" }
    fun label(n: String): String = if (n == "0") "Current channel" else chans.getOrNull((n.toIntOrNull() ?: 0) - 1)?.let { "$n  ${it["name"]}" } ?: "#$n"
    val options = (listOf("0") + digital.map { it["number"].toString() }).let { o -> (o + rep.filter { it !in o }).distinct() }
    AlertDialog(onDismissRequest = close, title = { Text("APRS") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Send interval (seconds, 0 = off)", send, { send = it }, KeyboardType.Number, info = APRS_HELP["send"])
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Fixed beacon", Modifier.weight(1f)); Switch(checked = beacon, onCheckedChange = { beacon = it }) }
            Field("Latitude", lat, { lat = it }, info = APRS_HELP["lat"])
            Choice("Latitude hemisphere", latDir.ifEmpty { "(not set)" }, listOf("N", "S"), info = APRS_HELP["lat"]) { latDir = it }
            Field("Longitude", lon, { lon = it }, info = APRS_HELP["lon"])
            Choice("Longitude hemisphere", lonDir.ifEmpty { "(not set)" }, listOf("E", "W"), info = APRS_HELP["lon"]) { lonDir = it }
            Field("Repeater active delay (ms)", delay, { delay = it }, KeyboardType.Number, info = APRS_HELP["delay"])
            Choice("Call type", call, listOf("private", "group"), info = APRS_HELP["call"]) { call = it }
            Field("Upload ID", upload, { upload = it }, KeyboardType.Number, info = APRS_HELP["upload"])
            rep.forEachIndexed { i, v ->
                Choice("Report channel ${i + 1}", label(v), options.map { label(it) }, info = APRS_HELP["report"]) { pick -> rep[i] = options.first { label(it) == pick } }
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            // A value the radio already holds stays acceptable; anything new must be valid.
            val problem = when {
                !(whole(send, 0, 7200, 30) || send == cur["send_interval"].toString()) -> "Send interval must be 0, or 30 to 7200 in steps of 30."
                !((coordOk(lat, 90, 2) && latDir in listOf("N", "S")) || (lat == cur["latitude"].toString() && latDir == (cur["latitude_dir"]?.toString() ?: ""))) -> "Latitude must be 0 to 90 degrees (up to 6 decimals) with a hemisphere."
                !((coordOk(lon, 180, 3) && lonDir in listOf("E", "W")) || (lon == cur["longitude"].toString() && lonDir == (cur["longitude_dir"]?.toString() ?: ""))) -> "Longitude must be 0 to 180 degrees (up to 6 decimals) with a hemisphere."
                !(whole(delay, 0, 1000, 100) || delay == cur["repeater_delay"].toString()) -> "Repeater delay must be 0, or 100 to 1000 in steps of 100."
                !(whole(upload, 0, 16777215) || upload == cur["upload_id"].toString()) -> "Upload ID must be a whole number from 0 to 16777215."
                else -> null
            }
            if (problem != null) { m.notice = problem; return@TextButton }
            val out = linkedMapOf<String, Any?>("send_interval" to send.trim().toInt(), "fixed_beacon" to beacon, "latitude" to lat, "longitude" to lon,
                "repeater_delay" to delay.trim().toInt(), "call_type" to call, "upload_id" to upload.trim().toInt(), "report_channels" to ArrayList<Any?>(rep.map { it.toInt() }))
            if (latDir.isNotEmpty()) out["latitude_dir"] = latDir
            if (lonDir.isNotEmpty()) out["longitude_dir"] = lonDir
            if (m.edit { d -> d["aprs"].obj().putAll(out) }) close()
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
