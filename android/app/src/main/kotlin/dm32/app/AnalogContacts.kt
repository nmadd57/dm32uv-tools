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

private const val AC_HELP = "The analog quick-call list: people the radio can call on an analog channel by name. Each has a name of 1 to 16 plain characters and a number from 1 to 99999. Names must be different from each other, and so must the numbers. There can be 1 to 64."
private const val AC_NAME_HELP = "The name shown for this contact, 1 to 16 plain characters. No two contacts can share a name."
private const val AC_ID_HELP = "The contact's number, from 1 to 99999 (digits only). No two contacts can share a number."

/** Analog Contacts: the quick-call list of up to 64 names and numbers (block 0x06). */
@Composable
fun AnalogContactsGroup(m: AppModel) {
    var askRemove by remember { mutableStateOf<Int?>(null) }
    val raw = m.doc!!["analog_contacts"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val contacts = raw.obj()["contacts"].arr().map { it.obj() }
    fun setContact(i: Int, k: String, v: Any?) {
        m.edit { x ->
            val l = ArrayList<Any?>(x["analog_contacts"].obj()["contacts"].arr())
            l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it[k] = v }
            x["analog_contacts"].obj()["contacts"] = l
        }
    }
    Group("Analog Contacts", "${contacts.size} contact${if (contacts.size == 1) "" else "s"}") {
        Text("$AC_HELP Numbers the radio holds that this app does not recognise are shown as they are and kept unless you change that field.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Group("Contacts", "${contacts.size} of ${Codeplug.AC_MAX}") {
            contacts.forEachIndexed { i, c ->
                Group("Contact ${i + 1}", c["name"].toString()) {
                    InlineText(m, "Name", AC_NAME_HELP, c["name"].toString(), clean = { it.filter { ch -> ch.code in 0x20..0x7E }.take(16) },
                        check = {
                            if (it.isEmpty()) "Contact ${i + 1} needs a name."
                            else if (contacts.withIndex().any { (j, o) -> j != i && o["name"] == it }) "Another contact already has this name." else null
                        }) { setContact(i, "name", it) }
                    InlineText(m, "Number", AC_ID_HELP, c["id"].toString(), KeyboardType.Number, clean = { it.filter { ch -> ch in '0'..'9' }.take(5) },
                        check = {
                            val n = it.toIntOrNull()
                            if (n == null || n < 1 || n > Codeplug.AC_ID_MAX) "A number is 1 to ${Codeplug.AC_ID_MAX}, digits only."
                            else if (contacts.withIndex().any { (j, o) -> j != i && o["id"] == n }) "Another contact already has this number." else null
                        }) { setContact(i, "id", it.toInt()) }
                    if (contacts.size > 1) TextButton(onClick = { askRemove = i }) { Text("Remove contact ${i + 1}") }
                }
            }
            if (contacts.size < Codeplug.AC_MAX) TextButton(onClick = {
                m.edit { x ->
                    val l = ArrayList<Any?>(x["analog_contacts"].obj()["contacts"].arr())
                    val ids = l.map { it.obj()["id"] }.toSet()
                    val names = l.map { it.obj()["name"] }.toSet()
                    var id = 1
                    while (ids.contains(id) && id < Codeplug.AC_ID_MAX) id++
                    var n = l.size + 1
                    while (names.contains("Contact $n")) n++
                    l.add(linkedMapOf<String, Any?>("name" to "Contact $n".take(16), "id" to id))
                    x["analog_contacts"].obj()["contacts"] = l
                }
            }) { Text("Add contact") }
        }
    }
    askRemove?.let { i ->
        AlertDialog(onDismissRequest = { askRemove = null }, title = { Text("Remove contact ${i + 1}?") },
            text = { Text("The contact is removed from the list and the ones after it move up. Undo it from the review screen until you write.") },
            confirmButton = { TextButton(onClick = {
                m.edit { x -> val l = ArrayList<Any?>(x["analog_contacts"].obj()["contacts"].arr()); if (i < l.size) l.removeAt(i); x["analog_contacts"].obj()["contacts"] = l }
                askRemove = null
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { askRemove = null }) { Text("Cancel") } })
    }
}
