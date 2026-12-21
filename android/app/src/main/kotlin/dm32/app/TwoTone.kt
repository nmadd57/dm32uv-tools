package dm32.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import dm32.core.Codeplug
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
    "long_tone" to "Long tone duration (ms)", "interval" to "Interval time (ms)", "polite_wait" to "Polite wait time (ms)")
private val TT_TIMING = listOf("pre_carrier", "first_tone", "second_tone", "long_tone", "interval", "polite_wait")
private val TT_LETTERS = listOf("freq_a", "freq_b", "freq_c", "freq_d")
private val TT_FORMATS: List<Pair<String, String>> = listOf("none" to "None") +
    "ABCD".flatMap { a -> "ABCD".filter { it != a }.map { b -> "$a-$b" to "$a-$b" } } + listOf("long_d" to "Long D")
private val TT_CALLS = listOf("none" to "None", "call_alert" to "Call alert", "voice_call_alert" to "Voice call alert", "select_call" to "Select call")
private val TT_REPLIES = listOf("no" to "No", "yes" to "Yes")
private val TT_TYPES = listOf("dual" to "Dual tone", "single" to "Single tone")

private fun ttTimeOptions(key: String): List<Pair<String, String>> =
    Codeplug.TT_TIME.first { it.key == key }.let { t -> (t.lo..t.hi).map { (it * 100).toString().let { s -> s to s } } }
private fun ttFreqText(v: Any?) = if (v is Number) String.format(java.util.Locale.ROOT, "%.1f", v.toDouble()) else v.toString()
private fun ttParseFreq(s: String): Any? = if (s.startsWith("raw:")) s else if (Regex("\\d{1,4}(\\.\\d)?").matches(s)) s.toDouble() else null
private fun ttFreqOk(v: Any?) = v is String || (v is Double && v >= 288.5 && v <= 3106.8)
private fun ttFreqCheck(t: String): String? = if (ttFreqOk(ttParseFreq(t))) null else "Tone frequencies must be 288.5 to 3106.8 Hz, one decimal at most."
private fun ttHzClean(s: String) = s.filter { it in '0'..'9' || it == '.' }.take(6)

/** Two Tone signalling: timing, the four tone frequencies, the decode table and up to 32 encode entries (block 0x03). */
@Composable
fun TwoToneGroup(m: AppModel) {
    var askRemove by remember { mutableStateOf<Int?>(null) }
    val raw = m.doc!!["two_tone"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val d = raw.obj()
    val enc = d["encode"].arr().map { it.obj() }
    val dec = d["decode"].arr().map { it.obj() }
    fun set(k: String, v: Any?) { m.edit { x -> x["two_tone"].obj()[k] = v } }
    fun setItem(list: String, i: Int, k: String, v: Any?) {
        m.edit { x -> val l = ArrayList<Any?>(x["two_tone"].obj()[list].arr()); l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it[k] = v }; x["two_tone"].obj()[list] = l }
    }
    Group("Two Tone", "${enc.size} encode entr${if (enc.size == 1) "y" else "ies"}") {
        Text("Two Tone signalling for analog channels: the tone timing and frequencies, the call formats the radio decodes, and the calls it can send. Bytes this app does not know about are left as they are.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TT_TIMING.forEach { k ->
            InlineChoice(TT_LABEL.getValue(k), TT_HELP[k], d[k].toString(), ttTimeOptions(k)) { set(k, if (it.startsWith("raw:")) it else it.toInt()) }
        }
        TT_LETTERS.forEach { k ->
            InlineText(m, "${k.last().uppercaseChar()} frequency (Hz)", TT_HELP["freq"], ttFreqText(d[k]), KeyboardType.Decimal, clean = ::ttHzClean, check = ::ttFreqCheck) { set(k, ttParseFreq(it)) }
        }
        InlineChoice("Auto reset time (s)", TT_HELP["auto_reset"], d["auto_reset"].toString(), (1..255).map { it.toString().let { s -> s to s } }) { set("auto_reset", if (it.startsWith("raw:")) it else it.toInt()) }
        InlineSwitch("Idle ack", TT_HELP["idle_ack"], d["idle_ack"] == true) { set("idle_ack", it) }
        InlineSwitch("Side tone", TT_HELP["side_tone"], d["side_tone"] == true) { set("side_tone", it) }
        Group("Decode table", "4 rows") {
            Text(TT_HELP.getValue("decode"), style = MaterialTheme.typography.bodySmall)
            dec.forEachIndexed { i, r ->
                InlineChoice("Row ${i + 1} format", TT_HELP["decode"], r["format"].toString(), TT_FORMATS) { setItem("decode", i, "format", it) }
                InlineChoice("Row ${i + 1} call type", TT_HELP["decode"], r["call_type"].toString(), TT_CALLS) { setItem("decode", i, "call_type", it) }
                InlineChoice("Row ${i + 1} reply", TT_HELP["decode"], r["reply"].toString(), TT_REPLIES) { setItem("decode", i, "reply", it) }
            }
        }
        Group("Encode entries", "${enc.size} of ${Codeplug.TT_ENC_MAX}") {
            Text("${TT_HELP.getValue("encode")} There can be 1 to ${Codeplug.TT_ENC_MAX} entries; names are 1 to 16 plain characters.", style = MaterialTheme.typography.bodySmall)
            enc.forEachIndexed { i, e ->
                Group("Entry ${i + 1}", e["name"].toString()) {
                    InlineText(m, "Name", TT_HELP["encode"], e["name"].toString(), clean = { it.filter { c -> c.code in 0x20..0x7E }.take(16) },
                        check = { if (it.isNotEmpty()) null else "Entry ${i + 1} needs a name." }) { setItem("encode", i, "name", it) }
                    InlineChoice("Type", TT_HELP["encode"], e["type"].toString(), TT_TYPES) { setItem("encode", i, "type", it) }
                    InlineText(m, "First tone (Hz)", TT_HELP["freq"], ttFreqText(e["first"]), KeyboardType.Decimal, clean = ::ttHzClean, check = ::ttFreqCheck) { setItem("encode", i, "first", ttParseFreq(it)) }
                    InlineText(m, "Second tone (Hz)", TT_HELP["freq"], ttFreqText(e["second"]), KeyboardType.Decimal, clean = ::ttHzClean, check = ::ttFreqCheck) { setItem("encode", i, "second", ttParseFreq(it)) }
                    if (enc.size > 1) TextButton(onClick = { askRemove = i }) { Text("Remove entry ${i + 1}") }
                }
            }
            if (enc.size < Codeplug.TT_ENC_MAX) TextButton(onClick = {
                m.edit { x ->
                    val l = ArrayList<Any?>(x["two_tone"].obj()["encode"].arr())
                    l.add(linkedMapOf<String, Any?>("name" to "Encode ${l.size + 1}", "type" to "dual", "first" to 500.0, "second" to 1000.0))
                    x["two_tone"].obj()["encode"] = l
                }
            }) { Text("Add entry") }
        }
    }
    askRemove?.let { i ->
        AlertDialog(onDismissRequest = { askRemove = null }, title = { Text("Remove entry ${i + 1}?") },
            text = { Text("The entry is removed from the list. Undo it from the review screen until you write.") },
            confirmButton = { TextButton(onClick = {
                m.edit { x -> val l = ArrayList<Any?>(x["two_tone"].obj()["encode"].arr()); if (i < l.size) l.removeAt(i); x["two_tone"].obj()["encode"] = l }
                askRemove = null
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { askRemove = null }) { Text("Cancel") } })
    }
}
