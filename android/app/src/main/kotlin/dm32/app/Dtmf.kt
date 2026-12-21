package dm32.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.KeyboardType
import dm32.core.Codeplug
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
    val raw = m.doc!!["dtmf"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val d = raw.obj()
    val entries = d["encode"].arr().count { it.toString().isNotEmpty() }
    fun set(k: String, v: Any?) { m.edit { x -> x["dtmf"].obj()[k] = v } }
    Group("DTMF", "$entries stored code${if (entries == 1) "" else "s"}") {
        Text("DTMF signalling for analog channels: the tone timing, this radio's own ID, the PTT ID, stun and kill codes, and sixteen stored codes you can send. Bytes this app does not know about are left alone. The vendor software's \"Special Call\" code is not supported, because it is not stored in the radio's blocks we know.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        InlineSwitch("Side tone", DT_HELP["side_tone"], d["side_tone"] == true) { set("side_tone", it) }
        NUM_KEYS.forEach { k ->
            InlineChoice(DT_LABEL.getValue(k), DT_HELP[k], d[k].toString(), numOptions(k).map { it to numLabel(k, it) }) { set(k, if (it.startsWith("raw:")) it else it.toInt()) }
        }
        InlineText(m, "Self ID (3 digits)", DT_HELP["self_id"], d["self_id"].toString(), KeyboardType.Number, clean = { it.filter { c -> c in '0'..'9' }.take(3) },
            check = { if (Regex("[0-9]{3}").matches(it)) null else "Self ID must be exactly three digits." }) { set("self_id", it) }
        CODE_KEYS.forEach { (k, label) -> InlineText(m, label, DT_HELP[k], d[k].toString(), clean = ::clean) { set(k, it) } }
        InlineChoice("Group code", DT_HELP["group_code"], d["group_code"].toString(), GROUPS.map { it to it }) { set("group_code", it) }
        InlineChoice("Interval sign", DT_HELP["interval_sign"], d["interval_sign"].toString(), SIGNS.map { it to it }) { set("interval_sign", it) }
        InlineChoice("Auto answer", DT_HELP["auto_answer"], d["auto_answer"].toString(), ANSWERS.map { it.key to it.value }) { set("auto_answer", it) }
        Group("Stored codes", "16 entries") {
            Text("${DT_HELP.getValue("encode")} Leave an entry empty to clear it. Allowed characters: ${Codeplug.DT_CHARS}", style = MaterialTheme.typography.bodySmall)
            d["encode"].arr().forEachIndexed { i, r ->
                InlineText(m, "Code ${i + 1}", DT_HELP["encode"], r.toString(), clean = ::clean) { v ->
                    m.edit { x -> val l = ArrayList<Any?>(x["dtmf"].obj()["encode"].arr()); l[i] = v; x["dtmf"].obj()["encode"] = l }
                }
            }
        }
    }
}
