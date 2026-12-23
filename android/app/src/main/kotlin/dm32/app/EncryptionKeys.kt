package dm32.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dm32.core.Codeplug
import dm32.core.Ops
import dm32.core.arr
import dm32.core.asInt
import dm32.core.obj
import kotlinx.coroutines.delay

private const val EK_HELP = "The radio's encryption keys: up to 8 named slots, each with a type and a secret key. A digital channel picks one by its number. Nobody can decrypt a channel without the same key, so every radio on that channel needs the same key. Keys are secrets: this app never shows one unless you ask, and never puts one in an export, a share or a comparison."
private const val EK_NAME_HELP = "A label for this key slot, 1 to 10 plain characters, different from the other slots. It is only for you; the radio and other radios never see it."
private const val EK_TYPE_HELP = "How the key is used. AES-256 is the strong choice. AES-128 is also strong. ARC4 and Custom are weak by today's standards: use them only to match an older system."
private const val EK_KEY_HELP = "The secret itself, as hex digits (0 to 9 and A to F). It must be exactly the right length for the type. Use Generate for a random key, then share it with the other radios some safe way."
private val EK_CHOICES = listOf("AES-256 (recommended)" to "aes256", "AES-128" to "aes128", "ARC4 (weak, 5 bytes)" to "arc4", "Custom (weak, 7 bytes)" to "custom")
private fun typeLabel(t: String) = if (t == "none") "None" else EK_CHOICES.firstOrNull { it.second == t }?.first ?: t
private fun keyDigits(t: String) = 2 * (Codeplug.EK_KEYLEN[t] ?: 0)

/** A fresh random key from the system's secure random source, as hex digits. */
fun generateKey(type: String): String {
    val b = ByteArray(Codeplug.EK_KEYLEN[type] ?: 0)
    java.security.SecureRandom().nextBytes(b)
    return b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}

/** Add a key, or give a slot a new key. The key field is hidden by default and the dialog cannot be screenshotted. */
@Composable
private fun KeyDialog(title: String, askName: Boolean, initialType: String, lockType: Boolean, takenNames: List<String>, onSave: (String, String, String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(initialType) }
    var key by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    val want = keyDigits(type)
    val nameErr = if (!askName) null else if (name.isEmpty() || name.length > 10) "1 to 10 characters." else if (name in takenNames) "Another slot already has this name." else null
    val keyErr = if (key.isEmpty()) "Enter or generate a key." else if (key.length != want) "$want hex digits for this type (you have ${key.length})." else null
    AlertDialog(onDismissRequest = onDismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn), title = { Text(title) },
        text = {
            Column {
                if (askName) {
                    InlineLabel("Name", EK_NAME_HELP)
                    OutlinedTextField(name, { name = it.filter { ch -> ch.code in 0x20..0x7E }.take(10) }, singleLine = true, modifier = Modifier.fillMaxWidth(), isError = name.isNotEmpty() && nameErr != null)
                }
                if (!lockType) Choice("Type", typeLabel(type), EK_CHOICES.map { it.first }, EK_TYPE_HELP) { picked -> type = EK_CHOICES.first { it.first == picked }.second; key = "" }
                InlineLabel("Key", EK_KEY_HELP)
                OutlinedTextField(key, { key = it.filter { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' }.uppercase().take(want) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(), isError = key.isNotEmpty() && keyErr != null, placeholder = { Text("$want hex digits") })
                if (key.isNotEmpty() && keyErr != null) Text(keyErr, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(onClick = { key = generateKey(type) }) { Text("Generate") }
                    TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide key" else "Show key") }
                }
            }
        },
        confirmButton = { TextButton(enabled = nameErr == null && keyErr == null, onClick = { onSave(name, type, key); key = ""; onDismiss() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The one place a key is shown: it closes by itself after 30 seconds, cannot be screenshotted, and the copy is marked sensitive. */
@Composable
private fun RevealDialog(hex: String, name: String, onDismiss: () -> Unit) {
    var left by remember { mutableStateOf(30) }
    var note by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { for (s in 30 downTo 1) { left = s; delay(1000) }; onDismiss() }
    AlertDialog(onDismissRequest = onDismiss, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn), title = { Text("Key: $name") },
        text = {
            Column {
                Text("Anyone who sees this can read the traffic of every channel that uses it. Hiding in $left s.", style = MaterialTheme.typography.bodySmall)
                Text(hex, fontFamily = FontFamily.Monospace)
                if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Hide") } },
        dismissButton = { TextButton(onClick = {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("key", hex)
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
            note = "Copied. Clear your clipboard when you have used it."
        }) { Text("Copy") } })
}

/** Encryption keys: up to 8 named key slots (block 0x10). A key is written from a write-only field and is never part of the document. */
@Composable
fun EncryptionKeysGroup(m: AppModel) {
    var adding by remember { mutableStateOf(false) }
    var rekey by remember { mutableStateOf<Int?>(null) }
    var askShow by remember { mutableStateOf<Int?>(null) }
    var askRemove by remember { mutableStateOf<Int?>(null) }
    var reveal by remember { mutableStateOf<Pair<String, String>?>(null) }
    val raw = m.doc!!["encryption_keys"] as? Map<*, *> ?: return
    if (raw.isEmpty()) return
    val keys = raw.obj()["keys"].arr().map { it.obj() }
    val chans = (m.doc!!["channels"] as? List<*>)?.map { it.obj() } ?: emptyList()
    fun users(n: Int) = chans.count { asInt(it["encryption_key"]) == n && (it["mode"] == "digital" || it["mode"] == "fixed_digital") }
    fun stateOf(e: Map<String, Any?>): String = when {
        e["slot"] == "unused" -> "unused"
        e.containsKey("key") -> "new key (not written yet)"
        e["type"] == "none" -> "no key needed"
        e["has_key"] == true -> (e["fingerprint"]?.let { "key set, fingerprint $it" } ?: "key set")
        else -> "NO KEY"
    }
    fun revealHex(i: Int): String? {
        val e = keys[i]
        (e["key"] as? String)?.let { return it.uppercase() }
        val from = asInt(e["from"]) ?: (i + 1)
        return try { Codeplug(m.base!!).revealEncryptionKey(from) } catch (x: Exception) { null }
    }
    val used = keys.count { it["slot"] != "unused" }
    Group("Encryption keys", "$used of ${Codeplug.EK_MAX} slots") {
        Text(EK_HELP, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        keys.forEachIndexed { i, e ->
            if (e["slot"] == "unused") return@forEachIndexed
            Group("Key ${i + 1}", "${e["name"]} · ${typeLabel(e["type"].toString())}") {
                InlineText(m, "Name", EK_NAME_HELP, e["name"].toString(), clean = { it.filter { ch -> ch.code in 0x20..0x7E }.take(10) },
                    check = {
                        if (it.isEmpty()) "A key slot needs a name."
                        else if (keys.withIndex().any { (j, o) -> j != i && o["name"] == it }) "Another slot already has this name." else null
                    }) { t ->
                    m.edit { x ->
                        val l = ArrayList<Any?>(x["encryption_keys"].obj()["keys"].arr())
                        l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it["name"] = t }
                        x["encryption_keys"].obj()["keys"] = l
                    }
                }
                val u = users(i + 1)
                Text("Type: ${typeLabel(e["type"].toString())} · ${stateOf(e)}${if (u > 0) " · used by $u channel${if (u == 1) "" else "s"}" else ""}", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { rekey = i }) { Text("New key for key ${i + 1}") }
                if (e["type"] != "none") TextButton(onClick = { askShow = i }) { Text("Show key ${i + 1}") }
                TextButton(onClick = { askRemove = i }) { Text("Remove key ${i + 1}") }
            }
        }
        if (keys.size < Codeplug.EK_MAX) TextButton(onClick = { adding = true }) { Text("Add key") }
    }
    if (adding) KeyDialog("Add key", true, "aes256", false, keys.map { it["name"].toString() }, onSave = { name, type, key -> m.edit { x -> Ops.addEncryptionKey(x, name, type, key) } }, onDismiss = { adding = false })
    rekey?.let { i ->
        val cur = keys.getOrNull(i)
        if (cur != null) KeyDialog("New key for ${cur["name"]}", false, if (cur["type"] == "none") "aes256" else cur["type"].toString(), false, emptyList(),
            onSave = { _, type, key -> m.edit { x ->
                val l = ArrayList<Any?>(x["encryption_keys"].obj()["keys"].arr())
                l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also { it["type"] = type; it["key"] = key }
                x["encryption_keys"].obj()["keys"] = l
            } }, onDismiss = { rekey = null })
    }
    askShow?.let { i ->
        ConfirmDialog("Show this key?", "The key is shown on screen for 30 seconds. Anyone who can see your screen can read the traffic that uses it.", "Show",
            { val h = revealHex(i); if (h != null) reveal = h to keys[i]["name"].toString() else m.notice = "This key can't be shown." }, { askShow = null })
    }
    askRemove?.let { i ->
        val u = users(i + 1)
        ConfirmDialog("Remove key ${i + 1}?",
            if (u > 0) "$u channel(s) use this key. They will stop encrypting (key none, encryption off) and channels on later keys move up. Undo it from the review screen until you write."
            else "The key is removed and later keys move up. Undo it from the review screen until you write.", "Remove",
            { m.edit { x -> Ops.removeEncryptionKeys(x, listOf(i + 1)) } }, { askRemove = null })
    }
    reveal?.let { (hex, name) -> RevealDialog(hex, name) { reveal = null } }
}
