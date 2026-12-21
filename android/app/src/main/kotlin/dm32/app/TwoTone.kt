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

private val TT_HELP = mapOf(
    "pre_carrier" to "How long the radio transmits before it starts the tones, in milliseconds. Gives the other radio's receiver time to open.",
    "first_tone" to "How long the first tone of a call sounds, in milliseconds.",
    "second_tone" to "How long the second tone of a call sounds, in milliseconds.",
    "long_tone" to "How long the single long tone of a long-tone call sounds, in milliseconds.",
    "interval" to "The gap between two calls sent one after the other, in milliseconds.",
    "polite_wait" to "How long the radio waits for the channel to be clear before it sends, in milliseconds.",
    "freq" to "One of the four tone frequencies a decode format can use, in hertz (288.5 to 3106.8, in steps of 0.1). A format such as A-B means a first tone at A followed by a second tone at B.",
    "auto_reset" to "How many seconds the radio waits after the last Two Tone activity before it resets its signalling state (1 to 255).",
    "idle_ack" to "Sends an acknowledgement when the radio receives a call while it is idle.",
    "side_tone" to "Plays the tones in the radio's own speaker while it sends them.",
    "decode" to "The four formats the radio listens for. Each row has the tone pair to decode, what the radio does when it hears it, and whether it replies.",
    "encode" to "The calls the radio can send. Each entry has a name, a dual tone (two tones) or single tone, and the frequencies in hertz. The second frequency only matters for a dual tone.")
private val TT_LABEL = mapOf("pre_carrier" to "Pre-carrier time (ms)", "first_tone" to "First tone duration (ms)", "second_tone" to "Second tone duration (ms)",
    "long_tone" to "Long tone duration (ms)", "interval" to "Interval time (ms)", "polite_wait" to "Polite wait time (ms)", "auto_reset" to "Auto reset time (s)")
private val TT_NUM_KEYS = listOf("pre_carrier", "first_tone", "second_tone", "long_tone", "interval", "polite_wait", "auto_reset")
private val TT_LETTERS = listOf("freq_a", "freq_b", "freq_c", "freq_d")
private val TT_FORMAT_NAMES: Map<String, String> = linkedMapOf("none" to "None") +
    "ABCD".flatMap { a -> "ABCD".filter { it != a }.map { b -> "$a-$b" to "$a-$b" } } + ("long_d" to "Long D")
private val TT_CALL_NAMES = linkedMapOf("none" to "None", "call_alert" to "Call alert", "voice_call_alert" to "Voice call alert", "select_call" to "Select call")
private val TT_REPLY_NAMES = linkedMapOf("no" to "No", "yes" to "Yes")
private val TT_TYPE_NAMES = linkedMapOf("dual" to "Dual tone", "single" to "Single tone")

private fun ttTimeOptions(key: String): List<String> =
    if (key == "auto_reset") (1..255).map { it.toString() }
    else Codeplug.TT_TIME.first { it.key == key }.let { t -> (t.lo..t.hi).map { (it * 100).toString() } }
private fun ttNumLabel(v: String) = if (v.startsWith("raw:")) "(radio value ${v.removePrefix("raw:")})" else v
private fun ttFreqText(v: Any?) = if (v is Number) String.format(java.util.Locale.ROOT, "%.1f", v.toDouble()) else v.toString()
private fun ttParseFreq(s: String): Any? = if (s.startsWith("raw:")) s else if (Regex("\\d{1,4}(\\.\\d)?").matches(s)) s.toDouble() else null
private fun ttFreqOk(v: Any?) = v is String || (v is Double && v >= 288.5 && v <= 3106.8)
private fun ttHz(v: Any?) = if (v is Number) "${ttFreqText(v)} Hz" else v.toString()
private fun ttPick(names: Map<String, String>, now: String): Map<String, String> =
    if (now in names) names else names + (now to "(radio value ${now.removePrefix("raw:")})")

/** Two Tone signalling: timing, the four tone frequencies, the decode table and up to 32 encode entries (block 0x03). */
@Composable
fun TwoToneGroup(m: AppModel) {
    var dlg by remember { mutableStateOf<String?>(null) }
    val raw = m.doc!!["two_tone"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val d = raw.obj()
    val base = m.baseDoc()?.get("two_tone") as? Map<*, *>
    val edited = base != null && Json.write(base.obj(), sortKeys = true) != Json.write(d, sortKeys = true)
    val enc = d["encode"].arr().map { it.obj() }
    val dec = d["decode"].arr().map { it.obj() }
    Group("Two Tone", "${enc.size} encode entr${if (enc.size == 1) "y" else "ies"}") {
        Text("Two Tone signalling for analog channels: the tone timing and frequencies, the call formats the radio decodes, and the calls it can send. Bytes this app does not know about are left as they are.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Timing: pre-carrier ${d["pre_carrier"]} ms · first ${d["first_tone"]} ms · second ${d["second_tone"]} ms · long ${d["long_tone"]} ms · interval ${d["interval"]} ms · polite wait ${d["polite_wait"]} ms", style = MaterialTheme.typography.bodySmall)
                Text("Tones: ${TT_LETTERS.joinToString(" · ") { "${it.last().uppercaseChar()} ${ttHz(d[it])}" }} · idle ack ${if (d["idle_ack"] == true) "on" else "off"} · side tone ${if (d["side_tone"] == true) "on" else "off"} · auto reset ${d["auto_reset"]} s", style = MaterialTheme.typography.bodySmall)
                val used = dec.withIndex().filter { it.value["format"] != "none" }
                Text("Decode: " + (if (used.isEmpty()) "no formats set" else used.joinToString(" · ") { "${it.index + 1}: ${TT_FORMAT_NAMES[it.value["format"]] ?: it.value["format"]} (${it.value["call_type"].toString().replace('_', ' ')})" }), style = MaterialTheme.typography.bodySmall)
                Text("Encode: " + (enc.joinToString(" · ") { "${it["name"]} (${if (it["type"] == "dual") "${ttHz(it["first"])} + ${ttHz(it["second"])}" else ttHz(it["first"])})" }.ifEmpty { "none" }), style = MaterialTheme.typography.bodySmall)
                MarkLabel(if (edited) Mark.EDITED else Mark.NONE)
            }
            if (edited) TextButton(onClick = { m.undoPending("two_tone", "two_tone") }) { Text("Undo") }
        }
        Row { TextButton(onClick = { dlg = "settings" }) { Text("Edit Two Tone…") }; TextButton(onClick = { dlg = "decode" }) { Text("Decode table…") }; TextButton(onClick = { dlg = "encode" }) { Text("Encode entries…") } }
        HorizontalDivider()
    }
    when (dlg) { "settings" -> TwoToneSettingsDialog(m) { dlg = null }; "decode" -> TwoToneDecodeDialog(m) { dlg = null }; "encode" -> TwoToneEncodeDialog(m) { dlg = null } }
}

@Composable
private fun TwoToneSettingsDialog(m: AppModel, close: () -> Unit) {
    val cur = (m.doc!!["two_tone"] as? Map<*, *>)?.obj() ?: run { close(); return }
    var idle by remember { mutableStateOf(cur["idle_ack"] == true) }
    var tone by remember { mutableStateOf(cur["side_tone"] == true) }
    val v = remember { mutableStateMapOf<String, String>().also { mm -> TT_NUM_KEYS.forEach { k -> mm[k] = cur[k].toString() }; TT_LETTERS.forEach { k -> mm[k] = ttFreqText(cur[k]) } } }
    fun with(opts: List<String>, now: String) = if (now in opts) opts else opts + now
    AlertDialog(onDismissRequest = close, title = { Text("Two Tone") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TT_NUM_KEYS.filter { it != "auto_reset" }.forEach { k ->
                val opts = with(ttTimeOptions(k), v.getValue(k))
                Choice(TT_LABEL.getValue(k), ttNumLabel(v.getValue(k)), opts.map { ttNumLabel(it) }, info = TT_HELP[k]) { pick -> v[k] = opts.first { ttNumLabel(it) == pick } }
            }
            TT_LETTERS.forEach { k ->
                Field("${k.last().uppercaseChar()} frequency (Hz)", v.getValue(k), { v[k] = it.filter { c -> c in '0'..'9' || c == '.' }.take(6) }, KeyboardType.Decimal, info = TT_HELP["freq"])
            }
            val ar = with(ttTimeOptions("auto_reset"), v.getValue("auto_reset"))
            Choice(TT_LABEL.getValue("auto_reset"), ttNumLabel(v.getValue("auto_reset")), ar.map { ttNumLabel(it) }, info = TT_HELP["auto_reset"]) { pick -> v["auto_reset"] = ar.first { ttNumLabel(it) == pick } }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Idle ack", Modifier.weight(1f)); InfoButton("Idle ack", TT_HELP.getValue("idle_ack")); Switch(checked = idle, onCheckedChange = { idle = it }) }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Side tone", Modifier.weight(1f)); InfoButton("Side tone", TT_HELP.getValue("side_tone")); Switch(checked = tone, onCheckedChange = { tone = it }) }
        }
    }, confirmButton = {
        TextButton(onClick = {
            val freqs = TT_LETTERS.associateWith { ttParseFreq(v.getValue(it)) }
            if (freqs.values.any { !ttFreqOk(it) }) { m.notice = "Tone frequencies must be 288.5 to 3106.8 Hz, one decimal at most."; return@TextButton }
            val out = linkedMapOf<String, Any?>("idle_ack" to idle, "side_tone" to tone)
            TT_NUM_KEYS.forEach { k -> out[k] = v.getValue(k).let { s -> if (s.startsWith("raw:")) s else s.toInt() } }
            out.putAll(freqs)
            if (m.edit { d -> d["two_tone"].obj().putAll(out) }) close()
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
private fun TwoToneDecodeDialog(m: AppModel, close: () -> Unit) {
    val cur = (m.doc!!["two_tone"] as? Map<*, *>)?.obj() ?: run { close(); return }
    val rows = remember { mutableStateListOf<MutableMap<String, String>>().also { l -> cur["decode"].arr().forEach { r -> l.add(r.obj().mapValues { it.value.toString() }.toMutableMap()) } } }
    @Composable
    fun rowChoice(i: Int, key: String, label: String, names: Map<String, String>) {
        val all = ttPick(names, rows[i].getValue(key))
        // a new map per change so the list notices it
        val update = { pick: String -> rows[i] = rows[i].toMutableMap().also { it[key] = all.entries.first { e -> e.value == pick }.key } }
        Choice(label, all.getValue(rows[i].getValue(key)), all.values.toList(), info = TT_HELP["decode"], onPick = update)
    }
    AlertDialog(onDismissRequest = close, title = { Text("Two Tone decode table") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(TT_HELP.getValue("decode"), style = MaterialTheme.typography.bodySmall)
            rows.indices.forEach { i ->
                rowChoice(i, "format", "Row ${i + 1} format", TT_FORMAT_NAMES); rowChoice(i, "call_type", "Call type", TT_CALL_NAMES); rowChoice(i, "reply", "Reply", TT_REPLY_NAMES)
                HorizontalDivider()
            }
        }
    }, confirmButton = {
        TextButton(onClick = { if (m.edit { d -> d["two_tone"].obj()["decode"] = ArrayList<Any?>(rows.map { LinkedHashMap<String, Any?>(it) }) }) close() }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
private fun TwoToneEncodeDialog(m: AppModel, close: () -> Unit) {
    val cur = (m.doc!!["two_tone"] as? Map<*, *>)?.obj() ?: run { close(); return }
    val rows = remember { mutableStateListOf<MutableMap<String, String>>().also { l -> cur["encode"].arr().forEach { e -> l.add(e.obj().let { x -> mutableMapOf("name" to x["name"].toString(), "type" to x["type"].toString(), "first" to ttFreqText(x["first"]), "second" to ttFreqText(x["second"])) }) } } }
    var askRemove by remember { mutableStateOf<Int?>(null) }
    fun set(i: Int, k: String, v: String) { rows[i] = rows[i].toMutableMap().also { it[k] = v } }
    AlertDialog(onDismissRequest = close, title = { Text("Two Tone encode entries") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${TT_HELP.getValue("encode")} There can be 1 to ${Codeplug.TT_ENC_MAX} entries; names are 1 to 16 plain characters.", style = MaterialTheme.typography.bodySmall)
            rows.indices.forEach { i ->
                val r = rows[i]
                Field("Entry ${i + 1} name", r.getValue("name"), { set(i, "name", it.filter { c -> c.code in 0x20..0x7E }.take(16)) }, info = TT_HELP["encode"])
                val types = ttPick(TT_TYPE_NAMES, r.getValue("type"))
                Choice("Type", types.getValue(r.getValue("type")), types.values.toList(), info = TT_HELP["encode"]) { pick -> set(i, "type", types.entries.first { it.value == pick }.key) }
                Field("First tone (Hz)", r.getValue("first"), { set(i, "first", it.filter { c -> c in '0'..'9' || c == '.' }.take(6)) }, KeyboardType.Decimal, info = TT_HELP["freq"])
                Field("Second tone (Hz)", r.getValue("second"), { set(i, "second", it.filter { c -> c in '0'..'9' || c == '.' }.take(6)) }, KeyboardType.Decimal, info = TT_HELP["freq"])
                if (rows.size > 1) TextButton(onClick = { askRemove = i }) { Text("Remove entry ${i + 1}") }
                HorizontalDivider()
            }
            if (rows.size < Codeplug.TT_ENC_MAX) TextButton(onClick = { rows.add(mutableMapOf("name" to "Encode ${rows.size + 1}", "type" to "dual", "first" to "500.0", "second" to "1000.0")) }) { Text("Add entry") }
        }
    }, confirmButton = {
        TextButton(onClick = {
            val out = ArrayList<Any?>()
            for ((i, r) in rows.withIndex()) {
                val a = ttParseFreq(r.getValue("first")); val b = ttParseFreq(r.getValue("second"))
                if (r.getValue("name").isEmpty()) { m.notice = "Entry ${i + 1} needs a name."; return@TextButton }
                if (!ttFreqOk(a) || !ttFreqOk(b)) { m.notice = "Entry ${i + 1}: tone frequencies must be 288.5 to 3106.8 Hz, one decimal at most."; return@TextButton }
                out.add(linkedMapOf<String, Any?>("name" to r.getValue("name"), "type" to r.getValue("type"), "first" to a, "second" to b))
            }
            if (m.edit { d -> d["two_tone"].obj()["encode"] = out }) close()
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
    askRemove?.let { i ->
        AlertDialog(onDismissRequest = { askRemove = null }, title = { Text("Remove entry ${i + 1}?") },
            text = { Text("The entry is removed from the list when you save. Cancel the dialog to keep it.") },
            confirmButton = { TextButton(onClick = { if (i < rows.size) rows.removeAt(i); askRemove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { askRemove = null }) { Text("Cancel") } })
    }
}
