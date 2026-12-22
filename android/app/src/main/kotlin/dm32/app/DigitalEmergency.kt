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

private val DE_HELP = mapOf(
    "systems" to "Digital emergency systems: what the radio does when its emergency button is pressed on a digital channel. There can be up to 8. Each channel chooses one of them in its own settings.",
    "name" to "The name of this emergency system, 1 to 10 plain characters. No two systems can share a name.",
    "type" to "What the radio does on the air and on its speaker. None turns the system off; the other choices set whether the alarm is audible, silent, or sent with voice.",
    "mode" to "Emergency Alarm only sends an alarm, Alarm Call sends an alarm and then lets you talk, and Emergency Call goes straight to a call.",
    "revert" to "The digital channel the radio switches to when the alarm is sent. None keeps the current channel.",
    "retries" to "How many times the radio repeats the alarm if nobody answers (1 to 15). Used by the Emergency Alarm and Alarm Call modes.",
    "hot" to "How long the microphone stays open after the alarm, in seconds (10 to 120, in steps of 10).",
    "calls" to "The alarm call number: how many alarm calls the radio makes (1 to 255).",
    "rx" to "How long the radio listens for a reply after an alarm, in seconds (10 to 120, in steps of 10).",
    "auto" to "When on, the radio keeps making emergency calls by itself after the alarm.")

private fun pretty(v: String) = v.replace('_', ' ').replaceFirstChar { it.uppercase() }
private val SECONDS = (1..12).map { (it * 10).toString() to "${it * 10} s" }

/** Digital emergency systems: up to 8 alarm setups (block 0x10; the encryption keys in the same block are never touched). */
@Composable
fun DigitalEmergencyGroup(m: AppModel) {
    var askRemove by remember { mutableStateOf<Int?>(null) }
    val raw = m.doc!!["digital_emergency"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val systems = raw.obj()["systems"].arr().map { it.obj() }
    val chans = m.doc!!["channels"].arr().map { it.obj() }
    fun setSys(i: Int, k: String, v: Any?) {
        m.edit { x ->
            val l = ArrayList<Any?>(x["digital_emergency"].obj()["systems"].arr())
            l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it[k] = v }
            x["digital_emergency"].obj()["systems"] = l
        }
    }
    val digital = chans.filter { it["mode"] == "digital" || it["mode"] == "fixed_digital" }
    val reverts = listOf("0" to "None") + digital.map { it["number"].toString() to "${it["number"]}  ${it["name"]}" }
    Group("Digital Emergency", "${systems.size} system${if (systems.size == 1) "" else "s"}") {
        Text("${DE_HELP["systems"]} Values the radio holds that this app does not recognise are shown as they are and kept unless you change that field. The encryption keys stored beside these are never touched.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Group("Systems", "${systems.size} of ${Codeplug.DE_MAX}") {
            systems.forEachIndexed { i, s ->
                Group("System ${i + 1}", if (s["slot"] == "unused") "unused slot" else s["name"].toString()) {
                    InlineText(m, "Name", DE_HELP["name"], s["name"].toString(), clean = { it.filter { ch -> ch.code in 0x20..0x7E }.take(Codeplug.DE_NAME) },
                        check = {
                            if (it.isEmpty()) "System ${i + 1} needs a name."
                            else if (systems.withIndex().any { (j, o) -> j != i && o["name"] == it }) "Another system already has this name." else null
                        }) { setSys(i, "name", it) }
                    InlineChoice("Alarm type", DE_HELP["type"], s["alarm_type"].toString(), Codeplug.DE_ALARM_TYPES.values.map { it to pretty(it) }) { setSys(i, "alarm_type", it) }
                    InlineChoice("Alarm mode", DE_HELP["mode"], s["alarm_mode"].toString(), Codeplug.DE_ALARM_MODES.values.map { it to pretty(it) }) { setSys(i, "alarm_mode", it) }
                    val rv = s["revert_channel"].toString()
                    InlineChoice("Revert channel", DE_HELP["revert"], rv, if (reverts.any { it.first == rv }) reverts else reverts + (rv to "#$rv (not a digital channel)")) { setSys(i, "revert_channel", it.toInt()) }
                    InlineText(m, "Retries", DE_HELP["retries"], s["retries"].toString(), KeyboardType.Number,
                        check = { val n = it.trim().toIntOrNull(); if (n != null && n in 1..15) null else "Retries must be a whole number from 1 to 15." }) { setSys(i, "retries", it.trim().toInt()) }
                    InlineChoice("Hot mic duration", DE_HELP["hot"], s["hot_mic"].toString(), SECONDS) { setSys(i, "hot_mic", it.toInt()) }
                    InlineText(m, "Alarm call number", DE_HELP["calls"], s["alarm_call_number"].toString(), KeyboardType.Number,
                        check = { val n = it.trim().toIntOrNull(); if (n != null && n in 1..255) null else "The alarm call number must be a whole number from 1 to 255." }) { setSys(i, "alarm_call_number", it.trim().toInt()) }
                    InlineChoice("RX duration", DE_HELP["rx"], s["rx_duration"].toString(), SECONDS) { setSys(i, "rx_duration", it.toInt()) }
                    InlineSwitch("Auto emergency call", DE_HELP["auto"], s["auto_emergency_call"] == true) { setSys(i, "auto_emergency_call", it) }
                    TextButton(onClick = { askRemove = i }) { Text("Remove system ${i + 1}") }
                }
            }
            if (systems.size < Codeplug.DE_MAX) TextButton(onClick = {
                m.edit { x ->
                    val l = ArrayList<Any?>(x["digital_emergency"].obj()["systems"].arr())
                    val names = l.map { it.obj()["name"] }.toSet()
                    var n = l.size + 1
                    while (names.contains("Sys $n")) n++
                    l.add(linkedMapOf<String, Any?>("name" to "Sys $n", "alarm_type" to "none", "alarm_mode" to "emergency_call", "revert_channel" to 0, "retries" to 5,
                        "hot_mic" to 10, "alarm_call_number" to 1, "rx_duration" to 10, "auto_emergency_call" to false))
                    x["digital_emergency"].obj()["systems"] = l
                }
            }) { Text("Add system") }
        }
    }
    askRemove?.let { i ->
        AlertDialog(onDismissRequest = { askRemove = null }, title = { Text("Remove emergency system ${i + 1}?") },
            text = { Text("The system is removed and the ones after it move up. Channels that use it keep their setting, so check them. Undo it from the review screen until you write.") },
            confirmButton = { TextButton(onClick = {
                m.edit { x -> val l = ArrayList<Any?>(x["digital_emergency"].obj()["systems"].arr()); if (i < l.size) l.removeAt(i); x["digital_emergency"].obj()["systems"] = l }
                askRemove = null
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { askRemove = null }) { Text("Cancel") } })
    }
}
