package dm32.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

// Rows for the settings groups, laid out like the main settings: a title with its ⓘ beside it, then the control. Switches and
// lists apply when you pick; text and number fields apply with their Set button, once the value passes the check.

/** A setting's title with its ⓘ right beside it, so the two read as one label. */
@Composable
fun InlineLabel(title: String, info: String?, modifier: Modifier = Modifier, suffix: String = "") {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(title + suffix, style = MaterialTheme.typography.bodyMedium)
        if (info != null) InfoButton(title, info)
    }
}

@Composable
fun InlineSwitch(label: String, info: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        InlineLabel(label, info, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A list of options as (value, label) pairs. A value the radio holds that the list lacks is shown as it is. */
@Composable
fun InlineChoice(label: String, info: String?, value: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    val all = if (options.any { it.first == value }) options else options + (value to "(radio value ${value.removePrefix("raw:")})")
    Column {
        InlineLabel(label, info)
        var open by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxWidth()) {
            AppOutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(all.firstOrNull { it.first == value }?.second ?: value) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                all.forEach { (v, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { open = false; onPick(v) }) }
            }
        }
    }
}

/** A text or number field with a Set button. `check` returns a message for a value that must not be set, or null. */
@Composable
fun InlineText(m: AppModel, label: String, info: String?, value: String, keyboard: KeyboardType = KeyboardType.Text, suffix: String = "",
               clean: (String) -> String = { it }, check: (String) -> String? = { null }, onSet: (String) -> Unit) {
    Column {
        InlineLabel(label, info, suffix = suffix)
        var text by remember(value) { mutableStateOf(value) }
        OutlinedTextField(text, { text = clean(it) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard), modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { val e = check(text); if (e != null) m.notice = e else onSet(text) }, enabled = text != value) { Text("Set") } })
    }
}
