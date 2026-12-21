package dm32.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dm32.core.Codeplug
import dm32.core.arr
import dm32.core.obj

private val FT_HELP = mapOf(
    "self_id" to "This radio's own Five Tone ID: 1 to 5 symbols, 0 to 9 and A to F.",
    "decode_standard" to "The tone set the radio uses to decode incoming Five Tone calls.",
    "decode_response" to "What the radio does when it decodes a call addressed to it: nothing, an alert tone, or an alert tone and an acknowledgement.",
    "pre_carrier" to "How long the radio transmits before it starts the tones, in milliseconds (300 to 5000, in steps of 50).",
    "auto_reset" to "How many seconds the radio waits after the last Five Tone activity before it resets its signalling state (1 to 255).",
    "delay_after_send" to "The pause after the code has been sent, in milliseconds (10 to 2550, in steps of 10).",
    "ptt_id_pause" to "The pause after the PTT ID, in seconds: off, or 5 to 75.",
    "messages" to "Eight function codes. Each has a function (squelch, all call, emergency alarm, stun, kill, wake up or group call), the response when it is received, and a code of 1 to 12 symbols.",
    "message_code" to "1 to 12 symbols, 0 to 9 and A to F.",
    "ptt_id" to "A code the radio sends automatically: at the start (BOT) or at the end (EOT) of every transmission. Up to 16 symbols, empty for none.",
    "encode_standard" to "The tone set used to send the code.",
    "tone_long" to "How long each tone of the code sounds, in milliseconds (30 to 100, in steps of 10).",
    "special_calls" to "Up to 32 calls the radio can send. A call is off, an ANI call or a data transmission, with the other side's code, a delimiter, and a name.",
    "other_side_code" to "The code of the radio being called: up to 5 symbols, 0 to 9 and A to F.",
    "delimiter" to "A symbol sent in the middle of the code, or none.",
    "data_code" to "The code sent for a data transmission: up to 16 symbols, 0 to 9 and A to F.",
    "call_type" to "Off leaves the entry unused. ANI sends the radio's ID with the call. Data transmission sends the data code.",
    "name" to "A label for the call, up to 16 plain characters.")
private val FT_STANDARDS = listOf("zvei1" to "ZVEI1", "zvei2" to "ZVEI2", "zvei3" to "ZVEI3", "ccir1" to "CCIR1", "ccir2" to "CCIR2", "ccir3" to "CCIR3", "eea" to "EEA", "eia" to "EIA")
private val FT_RESPONSES = listOf("none" to "None", "alert_tone" to "Alert tone", "alert_tone_and_ack" to "Alert tone and ack")
private val FT_FUNCS = listOf("squelch" to "Squelch", "all_call" to "All call", "emergency_alarm" to "Emergency alarm", "stun" to "Stun", "kill" to "Kill",
    "wake_up" to "Wake up", "group_call" to "Group call")
private val FT_CALLS = listOf("off" to "Off", "ani" to "ANI", "data" to "Data transmission")
private val FT_DELIMS = listOf("none" to "No pause in the middle") + "ABCDEF".map { it.toString() to it.toString() }
private fun ftRange(lo: Int, hi: Int, by: Int = 1) = (lo..hi step by).map { it.toString() to it.toString() }
private val FT_PRE = ftRange(300, 5000, 50)
private val FT_RESET = ftRange(1, 255)
private val FT_DELAY = ftRange(10, 2550, 10)
private val FT_TONES = ftRange(30, 100, 10)
private val FT_PAUSE = listOf("0" to "Off") + ftRange(5, 75)

private fun ftSymbols(max: Int): (String) -> String = { s -> s.uppercase().filter { it in Codeplug.FT_SYMBOLS }.take(max) }
private fun ftCheck(what: String, lo: Int, hi: Int): (String) -> String? = { s ->
    if (s.length in lo..hi) null else if (lo == hi) "$what must be $lo symbols, 0 to 9 and A to F." else "$what must be $lo to $hi symbols, 0 to 9 and A to F."
}
private fun ftNum(v: String): Any = if (v.startsWith("raw:")) v else v.toInt()

/** Five Tone signalling: ID and timing, eight message codes, PTT ID start and end, and 32 special calls (block 0x03, from 0x730). */
@Composable
fun FiveToneGroup(m: AppModel) {
    val raw = m.doc!!["five_tone"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val d = raw.obj()
    val msgs = d["messages"].arr().map { it.obj() }
    val calls = d["special_calls"].arr().map { it.obj() }
    fun set(k: String, v: Any?) { m.edit { x -> x["five_tone"].obj()[k] = v } }
    fun setItem(list: String, i: Int, k: String, v: Any?) {
        m.edit { x -> val l = ArrayList<Any?>(x["five_tone"].obj()[list].arr()); l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it[k] = v }; x["five_tone"].obj()[list] = l }
    }
    fun setPtt(key: String, k: String, v: Any?) {
        m.edit { x -> x["five_tone"].obj()[key] = LinkedHashMap<String, Any?>(x["five_tone"].obj()[key].obj()).also { it[k] = v } }
    }
    val used = calls.count { it["call_type"] != "off" }
    Group("Five Tone", "$used special call${if (used == 1) "" else "s"}") {
        Text("Five Tone signalling for analog channels: this radio's ID and timing, the function codes it understands, the codes it sends at the start and end of a transmission, and up to ${Codeplug.FT_SC_N} special calls. " +
            "Bytes this app does not know about are left as they are. Side tone and first delay time are not editable here: the vendor software stores both in the same byte, so it is not known which is which.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        InlineText(m, "Self ID", FT_HELP["self_id"], d["self_id"].toString(), clean = ftSymbols(5), check = ftCheck("The self ID", 1, 5)) { set("self_id", it) }
        InlineChoice("Decode standard", FT_HELP["decode_standard"], d["decode_standard"].toString(), FT_STANDARDS) { set("decode_standard", it) }
        InlineChoice("Decode response", FT_HELP["decode_response"], d["decode_response"].toString(), FT_RESPONSES) { set("decode_response", it) }
        InlineChoice("Pre-carrier time (ms)", FT_HELP["pre_carrier"], d["pre_carrier"].toString(), FT_PRE) { set("pre_carrier", ftNum(it)) }
        InlineChoice("Auto reset time (s)", FT_HELP["auto_reset"], d["auto_reset"].toString(), FT_RESET) { set("auto_reset", ftNum(it)) }
        InlineChoice("Delay time after send (ms)", FT_HELP["delay_after_send"], d["delay_after_send"].toString(), FT_DELAY) { set("delay_after_send", ftNum(it)) }
        InlineChoice("PTT ID pause (s)", FT_HELP["ptt_id_pause"], d["ptt_id_pause"].toString(), FT_PAUSE) { set("ptt_id_pause", ftNum(it)) }
        Group("Message codes", "8 entries") {
            Text(FT_HELP.getValue("messages"), style = MaterialTheme.typography.bodySmall)
            msgs.forEachIndexed { i, e ->
                Group("Message ${i + 1}", "${e["function"]}${if (e["code"].toString().isNotEmpty()) " · ${e["code"]}" else ""}") {
                    InlineChoice("Function", FT_HELP["messages"], e["function"].toString(), FT_FUNCS) { setItem("messages", i, "function", it) }
                    InlineChoice("Response", FT_HELP["decode_response"], e["response"].toString(), FT_RESPONSES) { setItem("messages", i, "response", it) }
                    InlineText(m, "Code", FT_HELP["message_code"], e["code"].toString(), clean = ftSymbols(12), check = ftCheck("The code", 1, 12)) { setItem("messages", i, "code", it) }
                }
            }
        }
        listOf("bot" to "PTT ID start (BOT)", "eot" to "PTT ID end (EOT)").forEach { (key, title) ->
            val e = d[key].obj()
            Group(title, e["id"].toString().ifEmpty { "none" }) {
                InlineText(m, "ID", FT_HELP["ptt_id"], e["id"].toString(), clean = ftSymbols(16), check = ftCheck("The ID", 0, 16)) { setPtt(key, "id", it) }
                InlineChoice("Encode standard", FT_HELP["encode_standard"], e["standard"].toString(), FT_STANDARDS) { setPtt(key, "standard", it) }
                InlineChoice("Tone length (ms)", FT_HELP["tone_long"], e["tone_long"].toString(), FT_TONES) { setPtt(key, "tone_long", ftNum(it)) }
            }
        }
        Group("Special calls", "$used of ${Codeplug.FT_SC_N} in use") {
            Text(FT_HELP.getValue("special_calls"), style = MaterialTheme.typography.bodySmall)
            calls.forEachIndexed { i, c ->
                Group("Call ${i + 1}", if (c["call_type"] == "off") "off" else "${c["name"].toString().ifEmpty { "-" }} · ${c["call_type"]}") {
                    InlineChoice("Call type", FT_HELP["call_type"], c["call_type"].toString(), FT_CALLS) { setItem("special_calls", i, "call_type", it) }
                    InlineText(m, "Name", FT_HELP["name"], c["name"].toString(), clean = { it.filter { ch -> ch.code in 0x20..0x7E }.take(16) }) { setItem("special_calls", i, "name", it) }
                    InlineText(m, "Other side code", FT_HELP["other_side_code"], c["other_side_code"].toString(), clean = ftSymbols(5), check = ftCheck("The code", 0, 5)) { setItem("special_calls", i, "other_side_code", it) }
                    InlineChoice("Middle delimiter", FT_HELP["delimiter"], c["delimiter"].toString(), FT_DELIMS) { setItem("special_calls", i, "delimiter", it) }
                    InlineChoice("Encode standard", FT_HELP["encode_standard"], c["standard"].toString(), FT_STANDARDS) { setItem("special_calls", i, "standard", it) }
                    InlineChoice("Tone length (ms)", FT_HELP["tone_long"], c["tone_long"].toString(), FT_TONES) { setItem("special_calls", i, "tone_long", ftNum(it)) }
                    InlineText(m, "Data transmission code", FT_HELP["data_code"], c["data_code"].toString(), clean = ftSymbols(16), check = ftCheck("The code", 0, 16)) { setItem("special_calls", i, "data_code", it) }
                }
            }
        }
    }
}
