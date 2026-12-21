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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dm32.core.Codeplug
import dm32.core.Json
import dm32.core.arr
import dm32.core.obj

private val DT_HELP = mapOf(
    "side_tone" to "Plays the DTMF tones in the radio's own speaker while it sends them.",
    "pre_carrier" to "How long the radio transmits before it starts sending digits, in milliseconds. Gives the other radio's receiver time to open.",
    "first_digit" to "How long the first digit is held, in milliseconds. A longer first digit helps a receiver that is slow to open.",
    "send_duration" to "How long each digit tone sounds, in milliseconds.",
    "send_interval" to "The gap between digits, in milliseconds.",
    "auto_reset" to "How many seconds the radio waits after the last DTMF activity before it resets its signalling state (1 to 255).",
    "self_id" to "This radio's own DTMF ID: exactly three digits.",
    "ptt_id_up" to "The code sent when you press PTT, up to 16 characters from 0-9, A-D, * and #.",
    "ptt_id_down" to "The code sent when you release PTT, up to 16 characters from 0-9, A-D, * and #.",
    "stun_code" to "The code that makes this radio stop transmitting and receiving when it hears it.",
    "kill_code" to "The code that disables this radio when it hears it.",
    "group_code" to "The character that stands for 'all radios in the group' in a DTMF call. Off means no group code.",
    "interval_sign" to "The character used to separate repeated digits in a code, so 11 can be sent as 1A1.",
    "auto_answer" to "What the radio does when it receives a DTMF call: nothing, play an alert tone, or play an alert tone and send an acknowledgement.",
    "ptt_id_pause" to "How many seconds the radio pauses between sending the PTT ID and the voice (0 = off, otherwise 5 to 75).",
    "dial_min_duration" to "The shortest time, in milliseconds, a dialled key must be held to count as a digit.",
    "encode" to "Sixteen stored DTMF codes, each up to 16 characters from 0-9, A-D, * and #. Choose one on the radio to send it.")
private val DT_LABEL = mapOf("pre_carrier" to "Pre-carrier time (ms)", "first_digit" to "First digit time (ms)", "send_duration" to "Send duration (ms)",
    "send_interval" to "Send interval (ms)", "auto_reset" to "Auto reset time (s)", "dial_min_duration" to "Dial code minimum duration (ms)", "ptt_id_pause" to "PTT ID pause (s)")
private val NUM_KEYS = listOf("pre_carrier", "first_digit", "send_duration", "send_interval", "auto_reset", "dial_min_duration", "ptt_id_pause")
private val CODE_KEYS = listOf("ptt_id_up" to "PTT ID up code", "ptt_id_down" to "PTT ID down code", "stun_code" to "Stun code", "kill_code" to "Kill code")
private val GROUPS = listOf("off", "A", "B", "C", "D", "*", "#")
private val SIGNS = listOf("A", "B", "C", "D", "*", "#")
private val ANSWERS = mapOf("off" to "Off", "alert_tone" to "Alert tone", "alert_tone_and_ack" to "Alert tone and ack")

private fun clean(v: String) = v.uppercase().filter { it in Codeplug.DT_CHARS }.take(16)
private fun numOptions(key: String): List<String> =
    if (key == "ptt_id_pause") listOf("0") + (5..75).map { it.toString() }
    else Codeplug.DT_NUM.first { it.key == key }.let { n -> (n.lo..n.hi).map { (n.base + n.step * it).toString() } }
private fun numLabel(key: String, v: String) = if (key == "ptt_id_pause" && v == "0") "Off" else if (v.startsWith("raw:")) "(radio value ${v.removePrefix("raw:")})" else v

/** DTMF signalling: timing, the self ID and the PTT ID, stun and kill codes, group code and sixteen stored encode entries (block 0x06). */
@Composable
fun DtmfGroup(m: AppModel) {
    var dlg by remember { mutableStateOf<String?>(null) }
    val raw = m.doc!!["dtmf"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val d = raw.obj()
    val base = m.baseDoc()?.get("dtmf") as? Map<*, *>
    val edited = base != null && Json.write(base.obj(), sortKeys = true) != Json.write(d, sortKeys = true)
    val entries = d["encode"].arr().count { it.toString().isNotEmpty() }
    Group("DTMF", "$entries stored code${if (entries == 1) "" else "s"}") {
        Text("DTMF signalling for analog channels: the tone timing, this radio's own ID, the PTT ID, stun and kill codes, and sixteen stored codes you can send. Bytes this app does not know about are left alone. The vendor software's \"Special Call\" code is not supported, because it is not stored in the radio's blocks we know.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Timing: pre-carrier ${d["pre_carrier"]} ms · first digit ${d["first_digit"]} ms · digit ${d["send_duration"]} ms · gap ${d["send_interval"]} ms · reset ${d["auto_reset"]} s · side tone ${if (d["side_tone"] == true) "on" else "off"}", style = MaterialTheme.typography.bodySmall)
                Text("IDs: self ${d["self_id"].toString().ifEmpty { "-" }} · PTT up ${d["ptt_id_up"].toString().ifEmpty { "-" }} · PTT down ${d["ptt_id_down"].toString().ifEmpty { "-" }} · stun ${d["stun_code"].toString().ifEmpty { "-" }} · kill ${d["kill_code"].toString().ifEmpty { "-" }}", style = MaterialTheme.typography.bodySmall)
                Text("Behaviour: group code ${d["group_code"]} · interval sign ${d["interval_sign"]} · auto answer ${d["auto_answer"].toString().replace('_', ' ')} · PTT ID pause ${d["ptt_id_pause"]} · dial minimum ${d["dial_min_duration"]} ms", style = MaterialTheme.typography.bodySmall)
                MarkLabel(if (edited) Mark.EDITED else Mark.NONE)
            }
            if (edited) TextButton(onClick = { m.undoPending("dtmf", "dtmf") }) { Text("Undo") }
        }
        Row { TextButton(onClick = { dlg = "settings" }) { Text("Edit DTMF…") }; TextButton(onClick = { dlg = "encode" }) { Text("Edit stored codes…") } }
        HorizontalDivider()
    }
    when (dlg) { "settings" -> DtmfSettingsDialog(m) { dlg = null }; "encode" -> DtmfEncodeDialog(m) { dlg = null } }
}

@Composable
private fun DtmfSettingsDialog(m: AppModel, close: () -> Unit) {
    val cur = (m.doc!!["dtmf"] as? Map<*, *>)?.obj() ?: run { close(); return }
    var tone by remember { mutableStateOf(cur["side_tone"] == true) }
    val v = remember { mutableStateMapOf<String, String>().also { mm -> (NUM_KEYS + listOf("self_id", "ptt_id_up", "ptt_id_down", "stun_code", "kill_code", "group_code", "interval_sign", "auto_answer")).forEach { k -> mm[k] = cur[k].toString() } } }
    fun with(opts: List<String>, now: String) = if (now in opts) opts else opts + now
    AlertDialog(onDismissRequest = close, title = { Text("DTMF") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Side tone", Modifier.weight(1f)); InfoButton("Side tone", DT_HELP.getValue("side_tone")); Switch(checked = tone, onCheckedChange = { tone = it }) }
            NUM_KEYS.forEach { k ->
                val opts = with(numOptions(k), v.getValue(k))
                Choice(DT_LABEL.getValue(k), numLabel(k, v.getValue(k)), opts.map { numLabel(k, it) }, info = DT_HELP[k]) { pick -> v[k] = opts.first { numLabel(k, it) == pick } }
            }
            Field("Self ID (3 digits)", v.getValue("self_id"), { v["self_id"] = it.filter { c -> c in '0'..'9' }.take(3) }, KeyboardType.Number, info = DT_HELP["self_id"])
            CODE_KEYS.forEach { (k, label) -> Field(label, v.getValue(k), { v[k] = clean(it) }, info = DT_HELP[k]) }
            Choice("Group code", v.getValue("group_code"), with(GROUPS, v.getValue("group_code")), info = DT_HELP["group_code"]) { v["group_code"] = it }
            Choice("Interval sign", v.getValue("interval_sign"), with(SIGNS, v.getValue("interval_sign")), info = DT_HELP["interval_sign"]) { v["interval_sign"] = it }
            val ansOpts = with(ANSWERS.keys.toList(), v.getValue("auto_answer")).map { ANSWERS[it] ?: "(radio value ${it.removePrefix("raw:")})" }
            Choice("Auto answer", ANSWERS[v.getValue("auto_answer")] ?: "(radio value ${v.getValue("auto_answer").removePrefix("raw:")})", ansOpts, info = DT_HELP["auto_answer"]) { pick ->
                v["auto_answer"] = ANSWERS.entries.firstOrNull { it.value == pick }?.key ?: v.getValue("auto_answer")
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            if (!(Regex("[0-9]{3}").matches(v.getValue("self_id")) || v.getValue("self_id") == cur["self_id"].toString())) { m.notice = "Self ID must be exactly three digits."; return@TextButton }
            val out = linkedMapOf<String, Any?>("side_tone" to tone, "self_id" to v.getValue("self_id"))
            NUM_KEYS.forEach { k -> out[k] = v.getValue(k).let { s -> if (s.startsWith("raw:")) s else s.toInt() } }
            (CODE_KEYS.map { it.first } + listOf("group_code", "interval_sign", "auto_answer")).forEach { k -> out[k] = v.getValue(k) }
            if (m.edit { d -> d["dtmf"].obj().putAll(out) }) close()
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
private fun DtmfEncodeDialog(m: AppModel, close: () -> Unit) {
    val cur = (m.doc!!["dtmf"] as? Map<*, *>)?.obj() ?: run { close(); return }
    val rows = remember { mutableStateListOf<String>().also { l -> cur["encode"].arr().forEach { l.add(it.toString()) } } }
    AlertDialog(onDismissRequest = close, title = { Text("DTMF stored codes") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${DT_HELP.getValue("encode")} Leave an entry empty to clear it. Allowed characters: ${Codeplug.DT_CHARS}", style = MaterialTheme.typography.bodySmall)
            rows.forEachIndexed { i, r -> Field("Code ${i + 1}", r, { rows[i] = clean(it) }, info = DT_HELP["encode"]) }
        }
    }, confirmButton = {
        TextButton(onClick = { if (m.edit { d -> d["dtmf"].obj()["encode"] = ArrayList<Any?>(rows) }) close() }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
