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
import dm32.core.Codeplug
import dm32.core.arr
import dm32.core.obj

private val MD_HELP = mapOf(
    "personal_id" to "This radio's own MDC1200 ID, four hexadecimal digits (0001 to DEEE). Other radios call it by this number.",
    "group_id" to "The MDC1200 group this radio answers to, three hexadecimal digits (000 to EEE). It is sent with an E in front, so group 123 is E123.",
    "ptt_beep_tone" to "Plays a short beep when the radio sends its MDC1200 ID at the start of a transmission.",
    "ptt_id_decode" to "Lets the radio decode the MDC1200 ID of the radio it is receiving and show or use it.",
    "pre_carrier" to "How long the radio transmits before it sends the ID burst, in milliseconds (300 to 5000, in steps of 50). Gives the other receiver time to open.",
    "bit_sync_length" to "The length of the bit-sync preamble sent before the ID data (0 to 96). Longer is more reliable on a slow receiver and takes longer on air.",
    "auto_reset" to "How many seconds the radio waits after the last MDC1200 activity before it resets its signalling state (1 to 255).",
    "ptt_id_pause" to "How many seconds the radio waits between sending the ID again when you key up repeatedly. Off sends it every time (5 to 75 seconds).",
    "contacts" to "The people and groups the radio can call with MDC1200. A private contact has its own ID (0001 to DEEE), a group contact an ID from E000 to EFFF, and an all-call is always EFFF. There can be 1 to 64.")
private val MD_TYPES = listOf("private" to "Private", "group" to "Group", "all" to "All")
private val MD_DEFAULT_ID = mapOf("private" to "0001", "group" to "E001", "all" to "EFFF")
private fun mdNumbers(lo: Int, hi: Int, by: Int = 1) = (lo..hi step by).map { it.toString().let { s -> s to s } }
private val MD_PRE = mdNumbers(300, 5000, 50)
private val MD_SYNC = mdNumbers(0, 96)
private val MD_RESET = mdNumbers(1, 255)
private val MD_PAUSE = listOf("0" to "Off") + mdNumbers(5, 75)
private fun mdHexClean(n: Int) = { s: String -> s.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }.uppercase().take(n) }
private fun mdHexOk(t: String, digits: Int, lo: Int, hi: Int) = t.length == digits && t.all { it in '0'..'9' || it in 'A'..'F' } && t.toInt(16) in lo..hi
private fun mdHex(n: Int, digits: Int) = "%0${digits}X".format(n)
private fun mdIdCheck(type: String): (String) -> String? = { t ->
    if (type == "private") (if (mdHexOk(t, 4, 1, Codeplug.MD_PERSONAL_MAX)) null else "A private ID is 0001 to ${mdHex(Codeplug.MD_PERSONAL_MAX, 4)}.")
    else (if (mdHexOk(t, 4, 0xE000, 0xEFFF)) null else "A group ID is E000 to EFFF.")
}

/** MDC1200 (BDC1200 in the vendor software): the radio's IDs, timing and the contact table (block 0x06). */
@Composable
fun Mdc1200Group(m: AppModel) {
    var askRemove by remember { mutableStateOf<Int?>(null) }
    val raw = m.doc!!["mdc1200"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val d = raw.obj()
    val contacts = d["contacts"].arr().map { it.obj() }
    fun set(k: String, v: Any?) { m.edit { x -> x["mdc1200"].obj()[k] = v } }
    fun setContact(i: Int, patch: Map<String, Any?>) {
        m.edit { x -> val l = ArrayList<Any?>(x["mdc1200"].obj()["contacts"].arr()); l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it.putAll(patch) }; x["mdc1200"].obj()["contacts"] = l }
    }
    Group("MDC1200", "${contacts.size} contact${if (contacts.size == 1) "" else "s"}") {
        Text("MDC1200 signalling for analog channels (called BDC1200 in the vendor software): this radio's IDs, the ID burst timing and the contacts it can call. Bytes this app does not know about are left as they are.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        InlineText(m, "Personal ID", MD_HELP["personal_id"], d["personal_id"].toString(), clean = mdHexClean(4),
            check = { if (mdHexOk(it, 4, 1, Codeplug.MD_PERSONAL_MAX)) null else "0001 to ${mdHex(Codeplug.MD_PERSONAL_MAX, 4)}, four hex digits." }) { set("personal_id", it) }
        InlineText(m, "Group ID", MD_HELP["group_id"], d["group_id"].toString(), clean = mdHexClean(3),
            check = { if (mdHexOk(it, 3, 0, Codeplug.MD_GROUP_MAX)) null else "000 to ${mdHex(Codeplug.MD_GROUP_MAX, 3)}, three hex digits." }) { set("group_id", it) }
        InlineSwitch("PTT beep tone", MD_HELP["ptt_beep_tone"], d["ptt_beep_tone"] == true) { set("ptt_beep_tone", it) }
        InlineSwitch("PTT ID decode", MD_HELP["ptt_id_decode"], d["ptt_id_decode"] == true) { set("ptt_id_decode", it) }
        for ((k, label, opts) in listOf(Triple("pre_carrier", "Pre-carrier time (ms)", MD_PRE), Triple("bit_sync_length", "Bit sync length", MD_SYNC),
            Triple("auto_reset", "Auto reset time (s)", MD_RESET), Triple("ptt_id_pause", "PTT ID pause time (s)", MD_PAUSE))) {
            val cur = d[k].toString()
            val shown = if (opts.any { it.first == cur }) opts else opts + (cur to "(radio value ${cur.removePrefix("raw:")})")
            InlineChoice(label, MD_HELP[k], cur, shown) { set(k, if (it.startsWith("raw:")) it else it.toInt()) }
        }
        Group("Contacts", "${contacts.size} of ${Codeplug.MD_CMAX}") {
            Text("${MD_HELP.getValue("contacts")} Names are 1 to 16 plain characters.", style = MaterialTheme.typography.bodySmall)
            contacts.forEachIndexed { i, c ->
                Group("Contact ${i + 1}", c["name"].toString()) {
                    InlineText(m, "Name", MD_HELP["contacts"], c["name"].toString(), clean = { it.filter { ch -> ch.code in 0x20..0x7E }.take(16) },
                        check = { if (it.isNotEmpty()) null else "Contact ${i + 1} needs a name." }) { setContact(i, mapOf("name" to it)) }
                    val type = c["type"].toString()
                    val types = if (MD_TYPES.any { it.first == type }) MD_TYPES else MD_TYPES + (type to "(radio value ${type.removePrefix("raw:")})")
                    InlineChoice("Type", MD_HELP["contacts"], type, types) { setContact(i, if (it.startsWith("raw:")) mapOf("type" to it) else mapOf("type" to it, "id" to MD_DEFAULT_ID.getValue(it))) }
                    if (type == "all") Text("ID: EFFF (an all-call always uses this)", style = MaterialTheme.typography.bodySmall)
                    else InlineText(m, "ID", MD_HELP["contacts"], c["id"].toString(), clean = mdHexClean(4), check = mdIdCheck(type)) { setContact(i, mapOf("id" to it)) }
                    if (contacts.size > 1) TextButton(onClick = { askRemove = i }) { Text("Remove contact ${i + 1}") }
                }
            }
            if (contacts.size < Codeplug.MD_CMAX) TextButton(onClick = {
                m.edit { x ->
                    val l = ArrayList<Any?>(x["mdc1200"].obj()["contacts"].arr())
                    val used = l.map { it.obj()["id"] }.toSet()
                    var n = 1
                    while (used.contains("E" + mdHex(n, 3)) && n <= 0xEEE) n++
                    l.add(linkedMapOf<String, Any?>("name" to "Contact ${l.size + 1}", "type" to "group", "id" to "E" + mdHex(n, 3)))
                    x["mdc1200"].obj()["contacts"] = l
                }
            }) { Text("Add contact") }
        }
    }
    askRemove?.let { i ->
        AlertDialog(onDismissRequest = { askRemove = null }, title = { Text("Remove contact ${i + 1}?") },
            text = { Text("The contact is removed from the list and the ones after it move up. Undo it from the review screen until you write.") },
            confirmButton = { TextButton(onClick = {
                m.edit { x -> val l = ArrayList<Any?>(x["mdc1200"].obj()["contacts"].arr()); if (i < l.size) l.removeAt(i); x["mdc1200"].obj()["contacts"] = l }
                askRemove = null
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { askRemove = null }) { Text("Cancel") } })
    }
}
