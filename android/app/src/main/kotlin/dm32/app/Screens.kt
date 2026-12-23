package dm32.app

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import dm32.core.Bands
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import dm32.core.Vault
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dm32.core.Codeplug
import dm32.core.Contact
import dm32.core.Contacts
import dm32.core.Diff
import dm32.core.Revert
import androidx.compose.ui.text.style.TextDecoration
import dm32.core.Preset
import dm32.core.PresetOps
import dm32.core.Ops
import dm32.core.arr
import dm32.core.asInt
import dm32.core.Json
import dm32.core.numEq
import dm32.core.obj
import kotlinx.coroutines.delay

// ============================================================================ shell
val LocalLive = compositionLocalOf { false }

private val TABS = listOf("Radio" to Icons.Default.Home, "Channels" to Icons.Default.List, "Talk groups" to Icons.Default.Call,
    "Settings" to Icons.Default.Settings)

private fun tabOf(s: Screen) = when (s) {
    Screen.Home, Screen.ShareScan, Screen.Backup, Screen.Write, Screen.Presets, is Screen.PresetDetail, Screen.Compare, Screen.Splash -> 0
    Screen.Channels, is Screen.ChannelEdit, is Screen.ZoneEdit -> 1
    is Screen.ShareShow -> -1                       // the tab it was opened from (see App)
    Screen.TalkGroups, Screen.Contacts, Screen.QuickMessages -> 2
    Screen.Settings -> 3
}

private val TAB_SCREENS = listOf(Screen.Home, Screen.Channels, Screen.TalkGroups, Screen.Settings)

@Composable
fun App(m: AppModel) {
    BackHandler(enabled = m.screen != Screen.Home) { m.back() }
    CompositionLocalProvider(LocalLive provides m.liveOn) {
        Scaffold(bottomBar = {
            NavigationBar {
                val sc = m.screen
                val cur = tabOf(if (sc is Screen.ShareShow) m.shareReturn else sc)
                TABS.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(cur == i, {
                        if (i > 0 && m.doc == null) m.notice = "Read the radio, open a backup or try the demo radio first (Radio tab)."
                        else m.screen = TAB_SCREENS[i]
                    }, { Icon(icon, null) }, label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall) })
                }
            }
        }) { pad -> Box(Modifier.padding(pad)) { Screens(m) } }
    }
    AppDialogs(m)
}

@Composable
private fun Screens(m: AppModel) {
    when (val s = m.screen) {
        Screen.Home -> HomeScreen(m)
        Screen.Channels -> ChannelsScreen(m)
        is Screen.ChannelEdit -> ChannelEditScreen(m, s.number)
        Screen.TalkGroups -> TalkGroupsScreen(m)
        is Screen.ZoneEdit -> ZoneEditScreen(m, s.number)
        Screen.Settings -> SettingsScreen(m)
        is Screen.ShareShow -> ShareShowScreen(m, s.sel)
        Screen.ShareScan -> ShareScanScreen(m)
        Screen.Backup -> BackupScreen(m)
        Screen.Write -> WriteScreen(m)
        Screen.Contacts -> ContactsScreen(m)
        Screen.QuickMessages -> QuickMessagesScreen(m)
        Screen.Presets -> PresetsScreen(m)
        is Screen.PresetDetail -> PresetDetailScreen(m, s.id)
        Screen.Compare -> CompareScreen(m)
        Screen.Splash -> SplashScreen(m)
    }
}

@Composable
private fun AppDialogs(m: AppModel) {
    val view = LocalView.current
    SideEffect { view.keepScreenOn = m.busy != null }          // never let the phone sleep mid-transfer
    m.passwordPrompt?.let { PasswordPromptDialog(m, it) }
    m.busy?.takeIf { m.passwordPrompt == null }?.let { title ->
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(title) }, text = {
            Column {
                val p = m.progress
                if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(12.dp))
                Text("Keep the cable connected and the app open.", style = MaterialTheme.typography.bodySmall)
            }
        })
    }
    m.notice?.let { msg ->
        val clipboard = LocalClipboardManager.current
        var copied by remember(msg) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { m.notice = null },
            confirmButton = { TextButton(onClick = { m.notice = null }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(msg)); copied = true }) { Text(if (copied) "Copied" else "Copy") } },
            text = { SelectionContainer { Text(msg, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium) } })
    }
}

/** A top-level page (no `onBack`) shows the app name with the page title in red; a sub-page gets a back bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val heading = if (LocalLive.current) "● LIVE · $title" else title
    if (onBack == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("DM32 Programmer", style = MaterialTheme.typography.titleLarge)
                    Text(heading, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                }
                actions()
            }
            Box(Modifier.weight(1f)) { content(PaddingValues(0.dp)) }
        }
    } else Scaffold(topBar = {
        TopAppBar(title = { Text(heading, style = MaterialTheme.typography.titleMedium) },
            navigationIcon = { TextButton(onClick = onBack) { Text("‹ Back") } },
            actions = { actions() })
    }, contentWindowInsets = WindowInsets(0, 0, 0, 0), content = content)
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, keyboard: KeyboardType = KeyboardType.Text, info: String? = Help.label(label)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard), modifier = Modifier.weight(1f))
        if (info != null) InfoButton(label.substringBefore(" (").substringBefore(" e.g."), info)
    }
}

@Composable
fun Choice(label: String, value: String, options: List<String>, info: String? = Help.label(label), onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            AppOutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text("$label: $value") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(o) }) }
            }
        }
        if (info != null) InfoButton(label, info)
    }
}

private fun fmtFreq(v: Any?): String = when (v) {
    is Number -> "%.5f".format(v.toDouble()).trimEnd('0').let { if (it.endsWith(".")) it + "0" else it }
    null -> "—"
    else -> v.toString()
}

private fun chans(m: AppModel) = m.doc!!["channels"].arr().map { it.obj() }
private fun tgs(m: AppModel) = (m.doc!!["talk_groups"] as? List<*>)?.map { it.obj() } ?: emptyList()

enum class Mark { NONE, NEW, EDITED, DELETED }
class PRow(val item: Map<String, Any?>, val key: String, val mark: Mark)

/** The loaded items with the edits made since overlaid: deleted ones stay in place (to be shown crossed out), new ones follow. */
fun pendingRows(m: AppModel, section: String): List<PRow> {
    val base = m.baseDoc() ?: return emptyList()
    val cur = m.doc ?: return emptyList()
    val kinds = m.pendingDiff()?.sections?.firstOrNull { it.key == section }?.items?.associate { it.key to it.kind } ?: emptyMap()
    val b = Diff.keyedSection(base, section)
    val c = Diff.keyedSection(cur, section)
    val rows = ArrayList<PRow>()
    for ((k, item) in b) {
        if (kinds[k] == "removed") rows.add(PRow(item, k, Mark.DELETED))
        else c[k]?.let { rows.add(PRow(it, k, if (kinds[k] == "changed") Mark.EDITED else Mark.NONE)) }
    }
    for ((k, item) in c) if (kinds[k] == "added") rows.add(PRow(item, k, Mark.NEW))
    return rows
}

@Composable
fun MarkLabel(mark: Mark) {
    val text = when (mark) { Mark.NEW -> "new"; Mark.EDITED -> "edited"; Mark.DELETED -> "deleted"; else -> return }
    Text(text, style = MaterialTheme.typography.labelSmall, color = if (mark == Mark.DELETED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) =
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })

/** Contacts with the edits since loading overlaid: deleted ones stay in place (crossed out), new ones follow. */
fun contactRows(m: AppModel): List<Pair<Contact, Mark>> {
    val cur = m.contactList
    val base = m.baseContacts() ?: return cur.map { it to Mark.NONE }
    val kinds = Diff.contacts(base, cur).items.associate { it.key to it.kind }
    val byId = cur.associateBy { it.dmrId.toString() }
    val rows = ArrayList<Pair<Contact, Mark>>()
    for (b in base) {
        val k = b.dmrId.toString()
        if (kinds[k] == "removed") rows.add(b to Mark.DELETED) else byId[k]?.let { rows.add(it to if (kinds[k] == "changed") Mark.EDITED else Mark.NONE) }
    }
    for (c in cur) if (kinds[c.dmrId.toString()] == "added") rows.add(c to Mark.NEW)
    return rows
}

/** One visible way into the QR importer from every data screen. */
@Composable
fun ScanShareButton(m: AppModel, from: Screen, modifier: Modifier = Modifier.fillMaxWidth()) =
    AppOutlinedButton(onClick = { m.openScan(from) }, modifier = modifier) { Text("Scan a QR code") }

// ============================================================================ home
@Composable
fun HomeScreen(m: AppModel) {
    var cable by remember { mutableStateOf(m.usb.describe()) }
    LaunchedEffect(Unit) { while (true) { cable = m.usb.describe(); delay(1500) } }          // follows plug / unplug
    Page("Radio") { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) { m.openBackup(u); m.screen = Screen.Backup } }
            val img = m.base
            val d = m.doc
            if (img == null || d == null) {
                Panel("No radio data loaded") {
                    Text(cable, style = MaterialTheme.typography.bodyMedium)
                    Text("Connect the programming cable through a USB-OTG adapter and switch the radio on normally. " +
                        "Reading takes about 80 seconds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Panel("${img.meta["model"] ?: "Radio"}  ${img.meta["firmware"] ?: ""}") {
                    Text("Source: " + when (m.source) { Source.RADIO -> "radio"; Source.DEMO -> "demo radio (fictional data)"; Source.FILE -> "backup file (offline)"; Source.PRESET -> "preset (offline)"; else -> "" })
                    Text("${d["channels"].arr().size} channels · ${(d["zones"] as? List<*>)?.size ?: 0} zones · ${(d["talk_groups"] as? List<*>)?.size ?: 0} talk groups")
                    if (m.changedBlocks.isNotEmpty()) Text("Unsaved edits touch ${m.changedBlocks.size} block(s).", color = MaterialTheme.colorScheme.primary)
                    m.lastBackup?.let { Text("Safety backup: ${it.substringAfterLast('/')}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (m.source == Source.PRESET) Panel("Editing a preset (offline)",
                info = "A preset is stored on this phone. You can open it, edit it and save it at any time without a radio. Use the Channels, Talk groups, Zones, Contacts and Settings tabs as usual.") {
                Text("'${m.presets.firstOrNull { it.id == m.editingPresetId }?.name ?: "preset"}' is open. Nothing here touches a radio.")
                AppButton(onClick = { m.saveEditedPreset() }, modifier = Modifier.fillMaxWidth(), enabled = m.hasPendingEdits()) { Text("Save preset") }
                var closing by remember { mutableStateOf(false) }
                AppOutlinedButton(onClick = { if (m.hasPendingEdits()) closing = true else m.closePreset() }, modifier = Modifier.fillMaxWidth()) { Text("Close preset" + if (m.hasPendingEdits()) " (discards unsaved edits)" else "") }
                if (closing) ConfirmDialog("Close without saving?", "Your unsaved edits to this preset will be lost.", "Close preset", { m.closePreset() }, { closing = false })
            }
            if (m.source == Source.FILE) Panel("Editing an offline backup") {
                Text("Your edits are kept in the app. Save them to a backup file to keep them; this data can't be written to a radio directly.")
                SaveBackupButton(m)
            }
            if (img != null && (m.source == Source.RADIO || m.source == Source.DEMO)) Panel("Live update mode",
                info = "Each edit is written to the radio as soon as you make it. The cable stays connected and the radio stays in programming mode until you switch this off. " +
                    "Only the changed blocks are written, each one is read back to check it, and calibration is never touched. If a write fails, live mode ends and the edit stays in the app.") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Write each edit straight to the radio", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = m.liveOn, onCheckedChange = { if (it) m.startLive() else m.stopLive() })
                }
                if (m.liveStatus.isNotBlank()) Text("Live: ${m.liveStatus}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            var rereading by remember { mutableStateOf(false) }
            AppButton(onClick = { if (m.hasPendingEdits()) rereading = true else m.readRadio() }, modifier = Modifier.fillMaxWidth()) { Text(if (img == null) "Read radio" else "Read radio again (discards edits)") }
            if (rereading) ConfirmDialog("Read the radio again?", "Reading replaces the data in the app, so your unsaved edits will be lost.", "Read radio", { m.readRadio() }, { rereading = false })
            AppOutlinedButton(onClick = { m.screen = Screen.Presets }, modifier = Modifier.fillMaxWidth()) { Text("Presets (${m.presets.size})") }
            if (img != null) {
                var choosing by remember { mutableStateOf(false) }
                AppOutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) { Text("Compare…") }
                if (choosing) CompareChooser(m, Screen.Home) { choosing = false }
            }
            AppOutlinedButton(onClick = { openBackup.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Open a backup file") }
            if (img != null) {
                var clearing by remember { mutableStateOf(false) }
                AppOutlinedButton(onClick = { if (m.hasPendingEdits() || m.liveOn) clearing = true else m.clearLoaded() }, modifier = Modifier.fillMaxWidth()) { Text("Clear loaded config") }
                if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text("Clear the loaded config?") },
                    text = { Text("This removes the data loaded in the app" + (if (m.hasPendingEdits()) " and discards your unsaved edits" else "") +
                        (if (m.liveOn) ", and ends live update mode" else "") + ". Nothing on the radio changes, and saved presets and backups are kept.") },
                    confirmButton = { TextButton(onClick = { clearing = false; m.clearLoaded() }) { Text("Clear") } },
                    dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } })
            }
            Group("More", "Start-up picture, demo radio, scan a QR code, review & write, contacts, quick messages, backup & restore", initiallyOpen = img != null) {
                AppOutlinedButton(onClick = { m.screen = Screen.Splash }, modifier = Modifier.fillMaxWidth()) { Text("Start-up picture") }
                AppOutlinedButton(onClick = { m.startDemo() }, modifier = Modifier.fillMaxWidth()) { Text("Try the demo radio") }
                ScanShareButton(m, Screen.Home)
                if (img != null) {
                    AppOutlinedButton(onClick = { m.screen = Screen.Write }, modifier = Modifier.fillMaxWidth()) { Text("Review & write to radio") }
                }
                if (img != null) AppOutlinedButton(onClick = { m.screen = Screen.QuickMessages }, modifier = Modifier.fillMaxWidth()) { Text("Quick text messages (${quickMessages(m).size})") }
                if (img != null && m.hasContacts) AppOutlinedButton(onClick = { m.screen = Screen.Contacts }, modifier = Modifier.fillMaxWidth()) { Text("DMR contacts (${m.contactList.size})") }
                AppOutlinedButton(onClick = { m.screen = Screen.Backup }, modifier = Modifier.fillMaxWidth()) { Text("Backup & restore") }
            }
        }
    }
}

// ============================================================================ quick text messages
private const val QT_MAX = 20
private const val QT_MAXLEN = 127

fun quickMessages(m: AppModel): List<Map<String, Any?>> = (m.doc?.get("quick_messages") as? List<*>)?.map { it.obj() } ?: emptyList()

private fun messageProblem(text: String): String? = when {
    text.isBlank() -> "Type a message."
    text != text.trim() -> "Leading and trailing spaces are not kept by the radio."
    text.length > QT_MAXLEN -> "At most $QT_MAXLEN characters."
    !text.all { it.code in 0x20..0x7E } -> "Plain letters, numbers and punctuation only."
    else -> null
}

@Composable
fun QuickMessagesScreen(m: AppModel) {
    var editing by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var adding by remember { mutableStateOf(false) }
    val used = quickMessages(m).size
    val rows = pendingRows(m, "quick_messages")
    Page("Quick text messages ($used of $QT_MAX)", onBack = { m.back() }, actions = {
        TextButton(enabled = used < QT_MAX, onClick = { adding = true }) { Text("+ Add") }
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Canned messages the radio can send with one pick.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    InfoButton("Quick text messages", Help.QUICK_MESSAGES)
                }
                HorizontalDivider()
            }
            if (rows.isEmpty()) item { Text("No messages yet.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(rows, key = { "${it.mark}:${it.key}" }) { r ->
                val t = r.item
                val ghost = r.mark == Mark.DELETED
                val line = if (ghost) TextDecoration.LineThrough else null
                val tint = if (ghost) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${if (ghost) "" else "${t["index"]}  "}${t["text"]}", style = MaterialTheme.typography.bodyLarge, textDecoration = line, color = tint)
                        MarkLabel(r.mark)
                    }
                    if (ghost) TextButton(onClick = { m.undoPending("quick_messages", r.key) }) { Text("Undo") }
                    else {
                        if (r.mark != Mark.NONE) TextButton(onClick = { m.undoPending("quick_messages", r.key) }) { Text("Undo") }
                        TextButton(onClick = { editing = t }) { Text("Edit") }
                        TextButton(onClick = { m.edit { Ops.removeQuickMessage(it, asInt(t["index"])!!) } }) { Text("Delete") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
    if (adding || editing != null) {
        val cur = editing
        var text by remember(cur) { mutableStateOf((cur?.get("text") as? String) ?: "") }
        val problem = messageProblem(text)
        AlertDialog(onDismissRequest = { adding = false; editing = null }, title = { Text(if (cur != null) "Edit message ${cur["index"]}" else "Add a quick message") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Field("Message", text, { text = it }, info = Help.QUICK_MESSAGE_TEXT)
                Text(problem ?: "${text.length} of $QT_MAXLEN characters", style = MaterialTheme.typography.bodySmall,
                    color = if (problem != null && text.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, confirmButton = {
            TextButton(enabled = problem == null, onClick = {
                val ok = if (cur != null) m.edit { d -> d["quick_messages"].arr().map { it.obj() }.first { x -> asInt(x["index"]) == asInt(cur["index"]) }["text"] = text }
                         else m.edit { Ops.addQuickMessage(it, text) }
                if (ok) { adding = false; editing = null }
            }) { Text(if (cur != null) "Save" else "Add") }
        }, dismissButton = { TextButton(onClick = { adding = false; editing = null }) { Text("Cancel") } })
    }
}

// ============================================================================ contacts
@Composable
fun ContactsScreen(m: AppModel) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    var editing by remember { mutableStateOf<Contact?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmWrite by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf(false) }
    val all = m.contactList
    val rows = remember(all, m.base) { contactRows(m) }
    val shown = remember(rows, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) rows else rows.filter { "${it.first.name} ${it.first.callsign} ${it.first.dmrId} ${it.first.city}".lowercase().contains(q) }
    }
    val openCsv = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) m.previewCsv(u, replace) }
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { u: Uri? -> if (u != null) m.exportContactsCsv(u) }
    Page("Contacts (${all.size})", onBack = { m.back() }, actions = {
        if (selected.isNotEmpty()) {
            TextButton(onClick = { m.openShare(ShareSelection(contacts = selected.toList()), Screen.Contacts) }) { Text("Share") }
            TextButton(onClick = { if (m.editContacts { Contacts.remove(it, selected.toList()) }) selected = emptySet() }) { Text("Delete ${selected.size}") }
        } else TextButton(onClick = { adding = true }) { Text("+ Add") }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                m.contactsError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(query, { query = it }, label = { Text("Search name, callsign, ID or city") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (m.contactBlocksChanged > 0) Panel("Unsaved changes",
                    info = "Contacts are stored in 4 KB blocks. Only the blocks that changed are written, and each is read back to check it. The radio must still match what was last read.") {
                    Text("${m.contactBlocksChanged} contact block(s) differ from the radio.", style = MaterialTheme.typography.bodyMedium)
                    AppButton(onClick = { confirmWrite = true }, modifier = Modifier.fillMaxWidth(), enabled = m.source == Source.RADIO || m.source == Source.DEMO) { Text("Write contacts to radio") }
                    if (m.source != Source.RADIO && m.source != Source.DEMO) Text("This data is offline: save it from the Radio tab (Save preset, or Save as backup file).", style = MaterialTheme.typography.bodySmall)
                    AppOutlinedButton(onClick = { m.compareWithLastRead(Screen.Contacts) }, modifier = Modifier.fillMaxWidth()) { Text("Show the changes") }
                }
                ScanShareButton(m, Screen.Contacts)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppOutlinedButton(onClick = { openCsv.launch(arrayOf("text/*", "application/*")) }, modifier = Modifier.weight(1f)) { Text("Import CSV") }
                    AppOutlinedButton(onClick = { saveCsv.launch("dm32-contacts.csv") }, modifier = Modifier.weight(1f)) { Text("Export CSV") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Replace the whole list when importing", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    InfoButton("Replace the whole list", Help.label("Replace the whole list when importing")!!)
                    Switch(checked = replace, onCheckedChange = { replace = it })
                }
            }
            HorizontalDivider()
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { "${it.second}:${it.first.dmrId}" }) { (c, mark) ->
                    val ghost = mark == Mark.DELETED
                    val line = if (ghost) TextDecoration.LineThrough else null
                    Row(Modifier.fillMaxWidth().clickable(enabled = !ghost) { if (selected.isNotEmpty()) selected = if (c.dmrId in selected) selected - c.dmrId else selected + c.dmrId else editing = c }
                        .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ghost) Spacer(Modifier.width(48.dp))
                        else Checkbox(checked = c.dmrId in selected, onCheckedChange = { selected = if (it) selected + c.dmrId else selected - c.dmrId })
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleSmall, textDecoration = line, color = if (ghost) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
                            Text("ID ${c.dmrId}" + (if (c.callsign.isNotEmpty()) " · ${c.callsign}" else "") + (if (c.city.isNotEmpty()) " · ${c.city}" else ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textDecoration = line)
                            MarkLabel(mark)
                        }
                        if (mark != Mark.NONE) TextButton(onClick = { m.undoPending("contacts", c.dmrId.toString()) }) { Text("Undo") }
                    }
                    HorizontalDivider()
                }
                if (all.isEmpty() && m.contactsError == null) item { Text("No contacts yet. Add one, or import a CSV.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    if (adding) ContactDialog(null, onBadId = { m.notice = "Enter a numeric DMR ID." }, onDismiss = { adding = false }) { c -> if (m.editContacts { it + c }) adding = false }
    editing?.let { cur ->
        ContactDialog(cur, onBadId = { m.notice = "Enter a numeric DMR ID." }, onDismiss = { editing = null }) { c -> if (m.editContacts { l -> l.map { if (it.dmrId == cur.dmrId) c else it } }) editing = null }
    }
    if (confirmWrite) AlertDialog(onDismissRequest = { confirmWrite = false }, title = { Text("Write contacts?") },
        text = { Text("This writes ${m.contactBlocksChanged} contact block(s) to the radio, each checked after writing. The radio can't be used until the transfer finishes.") },
        confirmButton = { TextButton(onClick = { confirmWrite = false; m.writeContacts() }) { Text("Write") } },
        dismissButton = { TextButton(onClick = { confirmWrite = false }) { Text("Cancel") } })
    m.csvPreview?.let { p ->
        val r = p.report
        AlertDialog(onDismissRequest = { m.csvPreview = null }, title = { Text(if (p.replace) "Replace the list?" else "Import contacts?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${r.added} new · ${r.updated} updated · ${r.unchanged} unchanged · ${r.rejected.size} rejected")
                    Text("The list will hold ${p.result.size} contact(s)" + if (p.replace) ", replacing the current ${m.contactList.size}." else ".")
                    if (r.rejected.isNotEmpty()) {
                        Text("Rejected rows are skipped:", style = MaterialTheme.typography.titleSmall)
                        r.rejected.take(8).forEach { (line, why) -> Text("row $line: $why", style = MaterialTheme.typography.bodySmall) }
                        if (r.rejected.size > 8) Text("…and ${r.rejected.size - 8} more", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { m.applyCsv() }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { m.csvPreview = null }) { Text("Cancel") } })
    }
}

@Composable
private fun ContactDialog(initial: Contact?, onBadId: () -> Unit, onDismiss: () -> Unit, onSave: (Contact) -> Unit) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var id by remember { mutableStateOf(initial?.dmrId?.toString() ?: "") }
    var call by remember { mutableStateOf(initial?.callsign ?: "") }
    var city by remember { mutableStateOf(initial?.city ?: "") }
    var state by remember { mutableStateOf(initial?.state ?: "") }
    var country by remember { mutableStateOf(initial?.country ?: "") }
    var remark by remember { mutableStateOf(initial?.remark ?: "") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (initial == null) "Add contact" else "Edit contact") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Field("Name (max 15)", name, { name = it }, info = Help.CONTACT_NAME)
            Field("DMR ID", id, { id = it }, KeyboardType.Number)
            Field("Callsign (max 7)", call, { call = it })
            Field("City", city, { city = it })
            Field("State / province", state, { state = it })
            Field("Country", country, { country = it })
            Field("Remark", remark, { remark = it })
        }
    }, confirmButton = {
        TextButton(onClick = {
            val v = id.trim().toIntOrNull()
            if (v == null) { onBadId(); return@TextButton }
            onSave(Contact(name.trim(), v, call.trim(), city.trim(), state.trim(), country.trim(), remark.trim(), initial?.flag ?: 0))
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// ============================================================================ offline saving, presets, compare
@Composable
fun SaveBackupButton(m: AppModel) {
    var protect by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u: Uri? -> if (u != null) m.saveWorkingAs(u) else m.dropBackupPassword() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Protect the file with a password", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(checked = protect, onCheckedChange = { protect = it })
    }
    AppOutlinedButton(onClick = { m.protectThen(protect) { save.launch("dm32-edited.dm32bak") } }, modifier = Modifier.fillMaxWidth()) { Text("Save as backup file…") }
}

/** Asks for a backup password. When choosing one ("confirm") it asks twice and needs the minimum length. */
@Composable
private fun PasswordPromptDialog(m: AppModel, p: AppModel.PasswordPrompt) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val tooShort = p.confirm && a.codePointCount(0, a.length) < Vault.MIN_PASSWORD
    val mismatch = p.confirm && a != b
    val ok = a.isNotEmpty() && !tooShort && !mismatch
    val visual = if (show) VisualTransformation.None else PasswordVisualTransformation()
    AlertDialog(onDismissRequest = { m.answerPassword(null) }, title = { Text(p.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.body, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(a, { a = it }, label = { Text(if (p.confirm) "New password" else "Password") }, singleLine = true, visualTransformation = visual,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                if (p.confirm) OutlinedTextField(b, { b = it }, label = { Text("Type it again") }, singleLine = true, visualTransformation = visual,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show the password", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = show, onCheckedChange = { show = it })
                }
                if (p.confirm && a.isNotEmpty() && tooShort) Text("At least ${Vault.MIN_PASSWORD} characters.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (p.confirm && !tooShort && b.isNotEmpty() && mismatch) Text("The two entries differ.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { m.answerPassword(a) }) { Text(if (p.confirm) "Encrypt" else "Unlock") } },
        dismissButton = { TextButton(onClick = { m.answerPassword(null) }) { Text("Cancel") } })
}

private fun kindLabel(k: String) = when (k) {
    "scratch" -> "from scratch"; "backup" -> "from a backup"; "radio" -> "from a live radio"; "edited" -> "edited offline"; "demo" -> "from the demo"; else -> "from loaded data"
}

@Composable
fun PresetsScreen(m: AppModel) {
    var creating by remember { mutableStateOf(false) }
    // The picker's result must outlive the dialog, which closes while the file chooser is open.
    var pending by remember { mutableStateOf<Triple<String, String, String?>?>(null) }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? ->
        val p = pending; pending = null
        if (u != null && p != null) m.createPresetFromBackup(u, p.first, p.second, p.third)
    }
    Page("Presets (${m.presets.size})", onBack = { m.back() }, actions = { TextButton(onClick = { creating = true }) { Text("+ New") } }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Text("A preset is a saved configuration kept on this phone. Build one from a backup, a live radio or from scratch, and edit it whenever you like: no radio is needed.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
            }
            items(m.presets, key = { it.id }) { p ->
                Column(Modifier.fillMaxWidth().clickable { m.unlockThen(p.id) { m.screen = Screen.PresetDetail(p.id) } }.padding(16.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleSmall)
                    val sum = m.presetSummary(p)
                    Text(if (p.locked) "Password-protected · ${kindLabel(p.kind)}" + if (sum.isNotEmpty()) " · $sum" else " · tap to unlock" else "${kindLabel(p.kind)} · $sum",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Updated ${p.updated.take(10)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
            if (m.presets.isEmpty()) item { Text("No presets yet. Tap + New.", Modifier.padding(16.dp)) }
        }
    }
    if (creating) NewPresetDialog(m, onPickBackup = { n, t, pw -> pending = Triple(n, t, pw); pickBackup.launch(arrayOf("*/*")) }) { creating = false }
}

@Composable
private fun NewPresetDialog(m: AppModel, onPickBackup: (String, String, String?) -> Unit, close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    val options = listOf("Scratch (empty)", "The data loaded now", "A backup file…", "The live radio (reads it now)")
    var from by remember { mutableStateOf(options[0]) }
    var protect by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text("New preset") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Field("Name", name, { name = it }, info = Help.PRESET_NAME)
            Field("Notes (optional)", notes, { notes = it })
            Choice("Build it from", from, options) { from = it }
            Text(when (from) {
                options[0] -> "An empty configuration: no channels, zones or talk groups. Fill it in with the normal editors."
                options[1] -> if (m.doc == null) "Nothing is loaded yet." else "Includes your unsaved edits. Source: ${when (m.source) { Source.RADIO -> "radio"; Source.DEMO -> "demo"; Source.FILE -> "backup file"; Source.PRESET -> "a preset"; else -> "" }}."
                options[2] -> "Pick a .dm32bak file made by this app or the Python tool."
                else -> "Reads the radio over the cable (about 80 seconds) without touching what is loaded in the app."
            }, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Protect it with a password", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                InfoButton("Password-protected presets", "A password encrypts the preset on this phone (AES-256-GCM, key from your password with PBKDF2), so its contents, notes and summary can't be read without it. Only its name, where it came from and its dates stay readable so it can be listed. There is no way to recover it if you forget the password, and the password is never stored. Exporting it gives a password-protected backup file. It stays open until you tap Lock or close the app.")
                Switch(checked = protect, onCheckedChange = { protect = it })
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            if ((protect || from == options[2]) && name.isBlank()) { m.notice = "Give the preset a name first."; return@TextButton }
            fun go(pw: String?) {
                when (from) {
                    options[0] -> m.createPresetScratch(name, notes, pw)
                    options[1] -> m.savePresetFromLoaded(name, notes, pw)
                    options[2] -> onPickBackup(name, notes, pw)
                    else -> m.createPresetFromRadio(name, notes, pw)
                }
            }
            close()
            if (protect) m.chooseNewPassword { go(it) } else go(null)
        }) { Text("Create") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
fun PresetDetailScreen(m: AppModel, id: String) {
    val p = m.presets.firstOrNull { it.id == id } ?: run { m.back(); return }
    if (p.locked && !m.presetUnlocked(id)) { m.back(); return }
    val shownNotes = m.presetNotes(p)
    val shownSummary = m.presetSummary(p)
    var name by remember(p.id, p.name) { mutableStateOf(p.name) }
    var notes by remember(p.id, shownNotes) { mutableStateOf(shownNotes) }
    var removingPassword by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var duplicating by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u: Uri? -> if (u != null) m.exportPreset(id, u) }
    val fromBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) m.updatePresetFromBackup(id, u) }
    Page(p.name, onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Panel("About this preset") {
                Text("${kindLabel(p.kind)} · $shownSummary")
                Text("Created ${p.created.take(10)} · updated ${p.updated.take(10)}" + (p.firmware?.let { " · firmware $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                if (p.locked) Text("Password-protected. It stays open until you tap Lock below or close the app.", style = MaterialTheme.typography.bodySmall)
                Field("Name", name, { name = it }, info = Help.PRESET_NAME)
                Field("Notes", notes, { notes = it })
                AppOutlinedButton(onClick = { m.renamePreset(id, name, notes) }, modifier = Modifier.fillMaxWidth(), enabled = name != p.name || notes != shownNotes) { Text("Save name and notes") }
            }
            AppButton(onClick = { if (m.hasPendingEdits()) confirmOpen = true else m.openPreset(id) }, modifier = Modifier.fillMaxWidth()) { Text("Edit this preset (works offline)") }
            AppOutlinedButton(onClick = { applying = true }, modifier = Modifier.fillMaxWidth(), enabled = m.doc != null) { Text("Apply to the loaded data…") }
            AppOutlinedButton(onClick = { m.compareWithPreset(id, Screen.PresetDetail(id)) }, modifier = Modifier.fillMaxWidth(), enabled = m.doc != null) { Text("Compare with the loaded data") }
            if (m.doc == null) Text("Applying and comparing need data to be loaded (read a radio, open a backup, or edit another preset).", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Group("Update this preset from…", "the loaded data, a live radio or a backup file") {
                AppOutlinedButton(onClick = { updating = "loaded" }, modifier = Modifier.fillMaxWidth(), enabled = m.doc != null) { Text("The data loaded now") }
                AppOutlinedButton(onClick = { updating = "radio" }, modifier = Modifier.fillMaxWidth()) { Text("The live radio (reads it now)") }
                AppOutlinedButton(onClick = { updating = "backup" }, modifier = Modifier.fillMaxWidth()) { Text("A backup file…") }
            }
            Group("Password", if (p.locked) "protected" else "not protected") {
                if (!p.locked) {
                    Text("A password encrypts this preset on the phone so its contents can't be read without it. There is no way to recover it if you forget it.", style = MaterialTheme.typography.bodySmall)
                    AppOutlinedButton(onClick = { m.chooseNewPassword { m.setPresetPassword(id, it) } }, modifier = Modifier.fillMaxWidth()) { Text("Set a password…") }
                } else {
                    AppOutlinedButton(onClick = { m.lockPreset(id) }, modifier = Modifier.fillMaxWidth()) { Text("Lock now") }
                    AppOutlinedButton(onClick = { m.chooseNewPassword("Change the password") { m.setPresetPassword(id, it) } }, modifier = Modifier.fillMaxWidth()) { Text("Change the password…") }
                    AppOutlinedButton(onClick = { removingPassword = true }, modifier = Modifier.fillMaxWidth()) { Text("Remove the password…") }
                }
            }
            Group("More") {
                AppOutlinedButton(onClick = { duplicating = true }, modifier = Modifier.fillMaxWidth()) { Text("Duplicate") }
                AppOutlinedButton(onClick = { export.launch(p.name.replace(Regex("[^A-Za-z0-9._-]+"), "-") + ".dm32bak") }, modifier = Modifier.fillMaxWidth()) { Text("Export as a backup file…") }
                AppOutlinedButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth()) { Text("Delete this preset") }
            }
        }
    }
    if (confirmOpen) AlertDialog(onDismissRequest = { confirmOpen = false }, title = { Text("Discard unsaved edits?") },
        text = { Text("The data loaded now has edits that have not been saved. Opening this preset replaces it.") },
        confirmButton = { TextButton(onClick = { confirmOpen = false; m.openPreset(id) }) { Text("Open preset") } },
        dismissButton = { TextButton(onClick = { confirmOpen = false }) { Text("Cancel") } })
    if (removingPassword) AlertDialog(onDismissRequest = { removingPassword = false }, title = { Text("Remove the password?") },
        text = { Text("'${p.name}' will be stored on this phone without protection, and exporting it gives an ordinary backup file.") },
        confirmButton = { TextButton(onClick = { removingPassword = false; m.setPresetPassword(id, null) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { removingPassword = false }) { Text("Keep it protected") } })
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete '${p.name}'?") }, text = { Text("This removes the preset from this phone. It can't be undone.") },
        confirmButton = { TextButton(onClick = { deleting = false; m.deletePreset(id) }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    if (duplicating) {
        var copyName by remember { mutableStateOf(p.name + " copy") }
        AlertDialog(onDismissRequest = { duplicating = false }, title = { Text("Duplicate") }, text = { Field("Name of the copy", copyName, { copyName = it }) },
            confirmButton = { TextButton(onClick = { if (m.duplicatePreset(id, copyName)) duplicating = false }) { Text("Duplicate") } },
            dismissButton = { TextButton(onClick = { duplicating = false }) { Text("Cancel") } })
    }
    updating?.let { src ->
        AlertDialog(onDismissRequest = { updating = null }, title = { Text("Update '${p.name}'?") },
            text = { Text("The preset's contents are replaced by " + when (src) { "loaded" -> "the data loaded now (with your edits)."; "radio" -> "what is on the live radio."; else -> "the backup file you choose." } + " Its name and notes stay.") },
            confirmButton = { TextButton(onClick = { updating = null; when (src) { "loaded" -> m.updatePresetFromLoaded(id); "radio" -> m.updatePresetFromRadio(id); else -> fromBackup.launch(arrayOf("*/*")) } }) { Text("Update") } },
            dismissButton = { TextButton(onClick = { updating = null }) { Text("Cancel") } })
    }
    if (applying) {
        var plan by remember { mutableStateOf(true) }
        var settings by remember { mutableStateOf(false) }
        var contactsToo by remember { mutableStateOf(false) }
        val cur = m.doc?.let { PresetOps.describe(it) } ?: ""
        AlertDialog(onDismissRequest = { applying = false }, title = { Text("Apply '${p.name}'") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("This replaces the chosen parts of the loaded data (your radio's own IDs and calibration are never touched). Nothing is written to a radio until you use Review & write.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(plan, { plan = it }); Column { Text("Channel plan"); Text("replaces $cur", style = MaterialTheme.typography.bodySmall) } }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(settings, { settings = it }); Text("Radio settings") }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(contactsToo, { contactsToo = it }); Column { Text("Contact list"); Text("replaces the whole list (${m.contactList.size} contacts now)", style = MaterialTheme.typography.bodySmall) } }
            }
        }, confirmButton = {
            TextButton(onClick = {
                if (!plan && !settings && !contactsToo) { m.notice = "Choose something to apply."; return@TextButton }
                if (m.applyPreset(id, plan, settings, contactsToo)) { applying = false; m.notice = "Applied. Use Compare to see what changed, and Review & write (or Write contacts) to send it to the radio." }
            }) { Text("Apply") }
        }, dismissButton = { TextButton(onClick = { applying = false }) { Text("Cancel") } })
    }
}

/** Pick what to compare the app's data with. */
@Composable
fun CompareChooser(m: AppModel, from: Screen, onDismiss: () -> Unit) {
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) m.compareWithBackup(u, from) }
    var presets by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Compare the app's data with…") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AppOutlinedButton(onClick = { onDismiss(); m.compareWithLiveRadio(from) }, modifier = Modifier.fillMaxWidth()) { Text("The live radio (reads it, about 80 s)") }
            AppOutlinedButton(onClick = { onDismiss(); m.compareWithLastRead(from) }, modifier = Modifier.fillMaxWidth()) { Text("The data as loaded (shows my edits)") }
            AppOutlinedButton(onClick = { onDismiss(); pickBackup.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("A backup file…") }
            AppOutlinedButton(onClick = { presets = !presets }, modifier = Modifier.fillMaxWidth(), enabled = m.presets.isNotEmpty()) { Text(if (m.presets.isEmpty()) "A preset (none saved yet)" else "A preset…") }
            if (presets) m.presets.forEach { p -> TextButton(onClick = { onDismiss(); m.unlockThen(p.id) { m.compareWithPreset(p.id, from) } }) { Text(p.name + if (p.locked) " (locked)" else "") } }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun CompareScreen(m: AppModel) {
    val c = m.comparison ?: run { m.back(); return }
    var choosing by remember { mutableStateOf(false) }
    Page("Compare", onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Panel("This app's data vs ${c.left}", info = "Items are matched by what they are (channels and zones by name, talk groups by ID, contacts by DMR ID), so removing one channel doesn't make every later channel look changed.") {
                Text(c.result.summary(), style = MaterialTheme.typography.bodyMedium)
                var undoAll by remember { mutableStateOf(false) }
                val undoable = c.result.sections.filter { Revert.supported(it.key) }.sumOf { it.items.size }
                if (undoable > 0) AppOutlinedButton(onClick = { undoAll = true }, modifier = Modifier.fillMaxWidth()) { Text("Undo all $undoable change(s)") }
                if (undoAll) ConfirmDialog("Undo all changes?", "Every difference listed here is undone in the app's data, so it matches ${c.left}. Radio IDs can't be undone one by one and stay as they are. Nothing is written to a radio.",
                    "Undo all", { m.undoAllInComparison() }, { undoAll = false })
                Text("+ only in the app    − only in ${c.left}    ~ differs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val shown = c.result.sections.filter { it.items.isNotEmpty() }
            shown.forEach { sec ->
                Group("${sec.title} (${sec.items.size})",
                    listOf(sec.added to "added", sec.removed to "removed", sec.changed to "changed").filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" },
                    initiallyOpen = shown.size == 1 || sec.items.size <= 6) {
                    sec.items.take(200).forEach { it ->
                        val mark = when (it.kind) { "added" -> "+"; "removed" -> "−"; else -> "~" }
                        val color = when (it.kind) { "added" -> MaterialTheme.colorScheme.primary; "removed" -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurface }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("$mark ${it.label}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = color)
                                if (Revert.supported(sec.key)) TextButton(onClick = { m.undoInComparison(sec.key, it.key) }) { Text("Undo") }
                            }
                            it.fields.forEach { f ->
                                if (f.field.endsWith("(members)")) {
                                    if (f.from.isNotEmpty()) Text("   ${f.field.removeSuffix(" (members)")}: − ${f.from}", style = MaterialTheme.typography.bodySmall)
                                    if (f.to.isNotEmpty()) Text("   ${f.field.removeSuffix(" (members)")}: + ${f.to}", style = MaterialTheme.typography.bodySmall)
                                } else Text("   ${f.field}: ${f.from} → ${f.to}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (sec.items.size > 200) Text("…and ${sec.items.size - 200} more", style = MaterialTheme.typography.bodySmall)
                }
            }
            AppOutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) { Text("Compare with something else…") }
        }
    }
    if (choosing) CompareChooser(m, m.screen.let { Screen.Home }) { choosing = false }
}

// ============================================================================ start-up picture
@Composable
private fun PictureBox(bmp: android.graphics.Bitmap?, empty: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (bmp == null) Text(empty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else androidx.compose.foundation.Image(bmp.asImageBitmap(), "Start-up picture preview", Modifier.width(180.dp).aspectRatio(240f / 320f),
            contentScale = androidx.compose.ui.layout.ContentScale.Fit)
    }
}

@Composable
fun SplashScreen(m: AppModel) {
    var confirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<java.io.File?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) m.chooseSplashPicture(u) }
    val saveBin = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u: Uri? -> if (u != null) m.saveSplashToFile(u, false) }
    val savePng = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { u: Uri? -> if (u != null) m.saveSplashToFile(u, true) }
    val layout = m.splashLayout
    Page("Start-up picture", onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Panel("Picture on the radio", info = "The picture the radio shows when it switches on: 240 by 320 pixels. Reading it only reads; nothing on the radio changes. " +
                "Every read also keeps a copy inside this app, so there is always a backup of what was there before you replace it.") {
                PictureBox(m.splashCurrentBitmap, "Not read yet")
                AppButton(onClick = { m.readSplash() }, modifier = Modifier.fillMaxWidth()) { Text(if (m.splashCurrent == null) "Read from the radio (read-only)" else "Read again") }
                if (m.splashCurrent != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppOutlinedButton(onClick = { saveBin.launch("dm32-startup-picture.bin") }, modifier = Modifier.weight(1f)) { Text("Save as .bin") }
                    AppOutlinedButton(onClick = { savePng.launch("dm32-startup-picture.png") }, modifier = Modifier.weight(1f)) { Text("Save as PNG") }
                }
                if (m.splashCurrent != null && !m.splashLayoutSure) Text("The current picture is flat or blank, so the app can't confirm how the radio stores pixels. Check the preview of the replacement against the colours you chose before uploading.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Panel("Replacement", info = "Choose any picture from the phone. It is fitted to 240 by 320: Fill crops the edges, Fit adds black bars, Stretch distorts it. " +
                "You can also load a raw .bin picture saved earlier (or one of the app's backups below). Nothing is sent to the radio until you tap Upload.") {
                AppOutlinedButton(onClick = { pick.launch(arrayOf("image/*", "application/octet-stream")) }, modifier = Modifier.fillMaxWidth()) { Text("Choose a picture…") }
                if (m.splashSource != null) Choice("Fit", when (m.splashFit) { "cover" -> "Fill (crop)"; "contain" -> "Fit (bars)"; else -> "Stretch" }, listOf("Fill (crop)", "Fit (bars)", "Stretch"),
                    info = "Fill: the picture covers the whole screen and the overflow is cropped. Fit: the whole picture is shown, with black bars where it doesn't match. Stretch: the picture is squashed to the screen shape.") {
                    m.changeSplashFit(when (it) { "Fill (crop)" -> "cover"; "Fit (bars)" -> "contain"; else -> "stretch" })
                }
                PictureBox(m.splashNewBitmap, "No replacement chosen")
                Group("If the preview colours look wrong", "swap red/blue or byte order") {
                    Text("The preview of the picture on the radio should look right. If the colours are off, change these until it does; the replacement is written the same way.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Swap red and blue", Modifier.weight(1f))
                        Switch(checked = layout.bgr, onCheckedChange = { m.changeSplashLayout(it, layout.littleEndian) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Swap byte order", Modifier.weight(1f))
                        Switch(checked = !layout.littleEndian, onCheckedChange = { m.changeSplashLayout(layout.bgr, !it) })
                    }
                }
                AppButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth(), enabled = m.splashNew != null && m.splashCurrent != null) { Text("Upload to the radio") }
                if (m.splashCurrent == null) Text("Read the current picture first: that is what gets backed up.", style = MaterialTheme.typography.bodySmall)
            }
            Group("Backups kept in the app (${m.splashBackups.size})", "every read and every upload saves one") {
                if (m.splashBackups.isEmpty()) Text("None yet.", style = MaterialTheme.typography.bodySmall)
                m.splashBackups.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(f.name.removePrefix("splash-").removeSuffix(".bin"), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { m.useSplashBackup(f) }) { Text("Use as replacement") }
                        TextButton(onClick = { deleting = f }) { Text("Delete") }
                    }
                }
            }
        }
    }
    if (confirm) ConfirmDialog("Replace the start-up picture?",
        "The radio's current picture is saved in the app first, then the new one is written and read back to check it. " +
            "The radio can't be used until it finishes (about 10 seconds). Keep the cable connected and the radio on. " +
            "To undo it later, use the saved backup as the replacement and upload it.", "Upload", { m.uploadSplash() }, { confirm = false })
    deleting?.let { f -> ConfirmDialog("Delete this backup?", "The saved picture ${f.name} is removed from the app. It can't be undone.", "Delete", { m.deleteSplashBackup(f) }, { deleting = null }) }
}

// ============================================================================ channels
private const val NO_ZONE = "~nozone"
private const val DELETED_CHANNELS = "~deleted"

@Composable
internal fun GroupHeader(title: String, count: String, open: Boolean, expandable: Boolean = true, ghost: Boolean = false, mark: Mark = Mark.NONE,
                        alert: Boolean = false, onToggle: () -> Unit = {}, onUndo: (() -> Unit)? = null) {
    val line = if (ghost) TextDecoration.LineThrough else null
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).clickable(enabled = expandable, onClick = onToggle)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (!expandable) "" else if (open) "▾" else "▸", Modifier.width(24.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, textDecoration = line,
                color = if (alert) MaterialTheme.colorScheme.error else if (ghost) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified)
            Text(count, style = MaterialTheme.typography.bodySmall, textDecoration = line, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MarkLabel(mark)
        }
        if (onUndo != null) TextButton(onClick = onUndo) { Text("Undo") }
    }
    HorizontalDivider()
}

@Composable
private fun ChannelRowView(m: AppModel, r: PRow, selected: Set<Int>, setSelected: (Set<Int>) -> Unit) {
    val c = r.item
    val n = asInt(c["number"])!!
    val ghost = r.mark == Mark.DELETED
    val line = if (ghost) TextDecoration.LineThrough else null
    val tint = if (ghost) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
    Column(Modifier.fillMaxWidth().clickable(enabled = !ghost) {
        if (selected.isNotEmpty()) setSelected(if (n in selected) selected - n else selected + n) else m.screen = Screen.ChannelEdit(n)
    }.padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (ghost) Spacer(Modifier.width(48.dp))
            else Checkbox(checked = n in selected, onCheckedChange = { setSelected(if (it) selected + n else selected - n) })
            Column(Modifier.weight(1f)) {
                Text("${if (ghost) "" else "$n  "}${c["name"]}", style = MaterialTheme.typography.titleSmall, textDecoration = line, color = tint)
                Text("${fmtFreq(c["rx"])} MHz · ${c["mode"]}" + (c["rx_tone"]?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, textDecoration = line, color = tint)
                if (c["forbid_tx"] == true && !ghost) Text("No TX · forbids transmit", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                MarkLabel(r.mark)
            }
            if (r.mark != Mark.NONE) TextButton(onClick = { m.undoPending("channels", r.key) }) { Text("Undo") }
        }
    }
    HorizontalDivider()
}

/** Set or clear the "forbid transmit" flag (null numbers = every channel). Frequencies are kept; each change shows as edited and can be undone. */
private fun setTxFlag(m: AppModel, numbers: List<Int>?, block: Boolean, done: () -> Unit = {}) {
    var n = 0
    if (m.edit { n = if (block) Ops.blockTransmit(it, numbers) else Ops.allowTransmit(it, numbers) }) {
        val what = if (block) "forbid transmit" else "allowed to transmit"
        m.notice = if (n == 0) "Nothing to change: those channels already ${if (block) "forbid transmit" else "can transmit"}." else "$n channel${if (n == 1) "" else "s"} now $what. Undo is on each channel."
        done()
    }
}

/** One dialog for block/allow on a selection, a zone or every channel. */
@Composable
private fun TxFlagDialog(m: AppModel, what: String, numbers: List<Int>?, close: () -> Unit, done: () -> Unit = {}) {
    AlertDialog(onDismissRequest = close, title = { Text("Transmit on $what") }, text = {
        Text("Block sets the “forbid transmit” flag: the radio only receives on those channels. Allow clears it again. Frequencies are never changed, and you can undo either until you write to the radio.")
    }, confirmButton = {
        Row {
            TextButton(onClick = { close(); setTxFlag(m, numbers, false, done) }) { Text("Allow") }
            TextButton(onClick = { close(); setTxFlag(m, numbers, true, done) }) { Text("Block") }
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
private fun VfoRowView(m: AppModel, w: String, v: Map<String, Any?>, base: Map<String, Any?>?, onClick: () -> Unit) {
    val edited = base != null && Json.write(v, sortKeys = true) != Json.write(base, sortKeys = true)
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 40.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("VFO ${w.uppercase()}", style = MaterialTheme.typography.titleSmall)
                Text("${fmtFreq(v["rx"])} MHz · ${v["mode"]}" + (if (v["tx"] == null) " · no TX" else if (!numEq(v["tx"], v["rx"])) " · TX ${fmtFreq(v["tx"])}" else "") +
                    (v["rx_tone"]?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                MarkLabel(if (edited) Mark.EDITED else Mark.NONE)
            }
            if (edited) TextButton(onClick = { m.undoPending("vfo", w) }) { Text("Undo") }
        }
    }
    HorizontalDivider()
}

@Composable
private fun VfoDialog(m: AppModel, w: String, close: () -> Unit) {
    val v = (m.doc?.get("vfo") as? Map<*, *>)?.get(w)?.obj() ?: run { close(); return }
    var mode by remember(w) { mutableStateOf(v["mode"].toString()) }
    var rx by remember(w) { mutableStateOf(fmtFreq(v["rx"])) }
    var tx by remember(w) { mutableStateOf(if (v["tx"] == null) "" else fmtFreq(v["tx"])) }
    var rxTone by remember(w) { mutableStateOf((v["rx_tone"] as? String) ?: "") }
    var txTone by remember(w) { mutableStateOf((v["tx_tone"] as? String) ?: "") }
    var power by remember(w) { mutableStateOf(v["power"].toString()) }
    var bw by remember(w) { mutableStateOf(v["bandwidth"].toString()) }
    val modes = (listOf("analog", "digital") + v["mode"].toString()).distinct()
    AlertDialog(onDismissRequest = close, title = { Text("VFO ${w.uppercase()}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("The radio's VFOs are free-tuning channels with no name. The talk group of a digital VFO is set on the radio.", style = MaterialTheme.typography.bodySmall)
            Choice("Mode", mode, modes) { mode = it }
            Text("Switching to digital resets the color code to 1 and the time slot to TS1.", style = MaterialTheme.typography.bodySmall)
            Field("RX MHz", rx, { rx = it }, KeyboardType.Decimal)
            Field("TX MHz (blank = no transmit)", tx, { tx = it }, KeyboardType.Decimal)
            Field("RX tone", rxTone, { rxTone = it })
            Field("TX tone", txTone, { txTone = it })
            Choice("Power", power, Codeplug.channelChoices("power").orEmpty()) { power = it }
            Choice("Bandwidth", bw, Codeplug.channelChoices("bandwidth").orEmpty()) { bw = it }
        }
    }, confirmButton = {
        TextButton(onClick = {
            val rxF = rx.toDoubleOrNull(); val txF = if (tx.isBlank()) null else tx.toDoubleOrNull()
            if (rxF == null || (tx.isNotBlank() && txF == null)) { m.notice = "Frequencies must be numbers."; return@TextButton }
            val ok = m.edit { d ->
                val x = d["vfo"].obj()[w].obj()
                x["mode"] = mode; x["rx"] = rxF; x["tx"] = txF; x["power"] = power; x["bandwidth"] = bw
                x["rx_tone"] = rxTone.ifBlank { null }; x["tx_tone"] = txTone.ifBlank { null }
            }
            if (ok) close()
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

/** Channels grouped by zone. Every group starts collapsed; searching opens the groups that contain a match. */
@Composable
fun ChannelsScreen(m: AppModel) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    var addingChannel by remember { mutableStateOf(false) }
    var addingZone by remember { mutableStateOf(false) }
    var vfoDlg by remember { mutableStateOf<String?>(null) }
    val roam = remember { RoamUi() }
    var txDlg by remember { mutableStateOf<Triple<String, List<Int>?, Boolean>?>(null) }      // what, numbers (null = all), clear selection after
    val channelRows = pendingRows(m, "channels")
    val zoneRows = pendingRows(m, "zones")
    val live = channelRows.filter { it.mark != Mark.DELETED }
    val byNumber = live.associateBy { asInt(it.item["number"]) }
    val deleted = channelRows.filter { it.mark == Mark.DELETED }
    val q = query.trim()
    fun matches(r: PRow) = q.isEmpty() || (r.item["name"] as String).contains(q, ignoreCase = true)
    val inAnyZone = zoneRows.filter { it.mark != Mark.DELETED }.flatMap { z -> z.item["channels"].arr().mapNotNull { asInt(it) } }.toSet()
    val unzoned = live.filter { asInt(it.item["number"]) !in inAnyZone }
    val expanded = m.expandedGroups
    fun isOpen(k: String) = q.isNotEmpty() || k in expanded
    fun toggle(k: String) { if (k in expanded) expanded.remove(k) else expanded.add(k) }
    val zoneCount = zoneRows.count { it.mark != Mark.DELETED }
    ListsCsvDialogs(m)
    vfoDlg?.let { VfoDialog(m, it) { vfoDlg = null } }
    RoamingDialogs(m, roam)
    txDlg?.let { (what, nums, clear) -> TxFlagDialog(m, what, nums, { txDlg = null }) { if (clear) selected = emptySet() } }
    if (m.bandPickerOpen) AlertDialog(onDismissRequest = { m.bandPickerOpen = false }, title = { Text("Band check") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("A warning only: nothing is blocked. Pick the TX ranges of your radio's model variant (from the vendor software's list); channels that transmit outside them are flagged. The radio can't report its variant, so check its documentation. Receiving is not limited. Kept until the app closes.", style = MaterialTheme.typography.bodySmall)
                (listOf("" to "Off") + Bands.PROFILES.map { it.id to it.label }).forEach { (id, label) ->
                    TextButton(onClick = { m.bandProfile = id; m.bandPickerOpen = false }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (m.bandProfile == id) "✓ " else "") + label, Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { m.bandPickerOpen = false }) { Text("Close") } })
    Page("Channels (${live.size}) · $zoneCount zones", actions = {
        if (selected.isNotEmpty()) {
            TextButton(onClick = { m.openShare(ShareSelection(channels = selected.sorted()), Screen.Channels) }) { Text("Share") }
            TextButton(onClick = { txDlg = Triple("${selected.size} selected channel${if (selected.size == 1) "" else "s"}", selected.sorted(), true) }) { Text("TX flag") }
            TextButton(onClick = { if (m.edit { Ops.removeChannels(it, selected) }) selected = emptySet() }) { Text("Delete") }
        } else {
            TextButton(onClick = { m.listsCsvOpen = true }) { Text("CSV") }
            TextButton(onClick = { addingZone = true }) { Text("+ Zone") }
            TextButton(onClick = { addingChannel = true }) { Text("+ Channel") }
        }
    }) { pad ->
        Column(Modifier.padding(pad)) {
            ScanShareButton(m, Screen.Channels, Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            m.doc?.let { d ->
                val out = if (m.bandProfile.isEmpty()) emptyList() else Bands.check(d, m.bandProfile)
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (m.bandProfile.isEmpty()) "Band check: off" else "Band check: ${out.size} channel(s) transmit outside ${Bands.PROFILES.first { it.id == m.bandProfile }.label}",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                        color = if (out.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    TextButton(onClick = { m.bandPickerOpen = true }) { Text("Change") }
                }
                if (out.isNotEmpty()) Text("Outside: " + out.take(6).joinToString(", ") { "${it.number} ${it.name}" } + if (out.size > 6) ", …" else "",
                    Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val blocked = live.count { it.item["forbid_tx"] == true }
                Text("Forbid transmit: $blocked of ${live.size} channels", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { txDlg = Triple("every channel", null, false) }) { Text("Change all…") }
            }
            OutlinedTextField(query, { query = it }, label = { Text("Search channels") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            if (selected.isNotEmpty()) Text("${selected.size} selected — tap to toggle", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.fillMaxSize()) {
                val vfos = (m.doc?.get("vfo") as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v.obj() } ?: emptyMap()
                val vfoBase = m.baseDoc()?.get("vfo") as? Map<*, *>
                if (q.isEmpty() && vfos.isNotEmpty()) {
                    item(key = "h:vfo") { GroupHeader("VFO A / VFO B", "the radio's two free-tuning channels", isOpen("vfo"), onToggle = { toggle("vfo") }) }
                    if (isOpen("vfo")) items(vfos.keys.toList(), key = { "vfo:$it" }) { w -> VfoRowView(m, w, vfos.getValue(w), vfoBase?.get(w)?.obj()) { vfoDlg = w } }
                }
                if (q.isEmpty()) roamingItems(m, roam, isOpen("roam")) { toggle("roam") }
                zoneRows.forEach { zr ->
                    val z = zr.item
                    val ghost = zr.mark == Mark.DELETED
                    val zk = "z:${zr.key}"
                    val members = if (ghost) emptyList() else z["channels"].arr().mapNotNull { byNumber[asInt(it)] }
                    val shownMembers = members.filter(::matches)
                    if (q.isNotEmpty() && shownMembers.isEmpty()) return@forEach
                    val n = asInt(z["number"])!!
                    item(key = "h:${zr.mark}:$zk") {
                        GroupHeader(z["name"].toString(), if (ghost) "deleted zone" else "${members.size} channel${if (members.size == 1) "" else "s"}", isOpen(zk),
                            expandable = !ghost, ghost = ghost, mark = zr.mark, onToggle = { toggle(zk) },
                            onUndo = if (zr.mark != Mark.NONE) ({ m.undoPending("zones", zr.key) }) else null)
                    }
                    if (!ghost && isOpen(zk)) {
                        item(key = "a:$zk") {
                            Row(Modifier.fillMaxWidth().padding(start = 40.dp, end = 8.dp)) {
                                TextButton(onClick = { m.screen = Screen.ZoneEdit(n) }) { Text("Edit channels") }
                                TextButton(onClick = { m.openShare(ShareSelection(zones = listOf(n)), Screen.Channels) }) { Text("Share") }
                                TextButton(onClick = { txDlg = Triple("this zone", z["channels"].arr().mapNotNull { asInt(it) }, false) }) { Text("TX flag") }
                                TextButton(onClick = { m.edit { Ops.removeZone(it, n) } }) { Text("Delete zone") }
                            }
                            if (members.isEmpty()) Text("No channels in this zone yet.", Modifier.padding(start = 40.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
                            HorizontalDivider()
                        }
                        items(shownMembers, key = { "$zk:${it.mark}:${it.key}" }) { r -> ChannelRowView(m, r, selected) { selected = it } }
                    }
                }
                val shownUnzoned = unzoned.filter(::matches)
                if (shownUnzoned.isNotEmpty() || (q.isEmpty() && unzoned.isNotEmpty())) {
                    item(key = "h:$NO_ZONE") { GroupHeader("No zone", "${unzoned.size} channel${if (unzoned.size == 1) "" else "s"} not in any zone", isOpen(NO_ZONE), onToggle = { toggle(NO_ZONE) }) }
                    if (isOpen(NO_ZONE)) items(shownUnzoned, key = { "$NO_ZONE:${it.mark}:${it.key}" }) { r -> ChannelRowView(m, r, selected) { selected = it } }
                }
                val shownDeleted = deleted.filter(::matches)
                if (shownDeleted.isNotEmpty()) {
                    item(key = "h:$DELETED_CHANNELS") { GroupHeader("Deleted channels", "${deleted.size} — undo to bring one back", isOpen(DELETED_CHANNELS), alert = true, onToggle = { toggle(DELETED_CHANNELS) }) }
                    if (isOpen(DELETED_CHANNELS)) items(shownDeleted, key = { "$DELETED_CHANNELS:${it.mark}:${it.key}" }) { r -> ChannelRowView(m, r, selected) { selected = it } }
                }
                if (live.isEmpty() && zoneRows.isEmpty()) item { Text("No channels yet. Tap + Channel.", Modifier.padding(16.dp)) }
            }
        }
    }
    if (addingChannel) AddChannelDialog(m) { addingChannel = false }
    if (addingZone) {
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { addingZone = false }, title = { Text("New zone") }, text = { Field("Name (max 11)", name, { name = it }, info = Help.ZONE_NAME) },
            confirmButton = { TextButton(onClick = { if (name.isNotBlank() && m.edit { Ops.addZone(it, name) }) addingZone = false }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { addingZone = false }) { Text("Cancel") } })
    }
}

@Composable
fun AddChannelDialog(m: AppModel, close: () -> Unit) {
    var digital by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var rx by remember { mutableStateOf("") }
    var tx by remember { mutableStateOf("") }
    var rxTone by remember { mutableStateOf("") }
    var txTone by remember { mutableStateOf("") }
    var cc by remember { mutableStateOf("1") }
    var slot by remember { mutableStateOf("TS1") }
    var tgName by remember { mutableStateOf("") }
    var tgId by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text("Add channel") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row { TextButton(onClick = { digital = false }) { Text(if (!digital) "● Analog" else "○ Analog") }
                TextButton(onClick = { digital = true }) { Text(if (digital) "● DMR" else "○ DMR") } }
            Field("Name (max 16)", name, { name = it }, info = Help.CHANNEL_NAME)
            Field("RX MHz", rx, { rx = it }, KeyboardType.Decimal)
            Field("TX MHz (blank = same)", tx, { tx = it }, KeyboardType.Decimal)
            if (!digital) {
                Field("RX tone (e.g. 100.0 or D023N)", rxTone, { rxTone = it })
                Field("TX tone", txTone, { txTone = it })
            } else {
                Field("Color code (0-15)", cc, { cc = it }, KeyboardType.Number)
                Choice("Time slot", slot, listOf("TS1", "TS2")) { slot = it }
                Field("Talk group name", tgName, { tgName = it })
                Field("Talk group DMR ID", tgId, { tgId = it }, KeyboardType.Number)
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            val rxF = rx.toDoubleOrNull()
            val txF = if (tx.isBlank()) null else tx.toDoubleOrNull()
            if (name.isBlank() || rxF == null || (tx.isNotBlank() && txF == null)) { m.notice = "Enter a name and valid frequencies."; return@TextButton }
            val ok = m.edit { d ->
                if (!digital) Ops.addChannel(d, name, rxF, txF, mapOf("rx_tone" to rxTone.ifBlank { null }, "tx_tone" to txTone.ifBlank { null }))
                else Ops.addDmrChannel(d, name, rxF, txF, colorCode = cc.toIntOrNull() ?: 1, timeslot = slot,
                    tgName = tgName.ifBlank { null }, tgId = tgId.toIntOrNull())
            }
            if (ok) close()
        }) { Text("Add") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
fun ChannelEditScreen(m: AppModel, n: Int) {
    val c = chans(m).getOrNull(n - 1) ?: run { m.back(); return }
    val digital = c["mode"] == "digital" || c["mode"] == "fixed_digital"
    var name by remember(n) { mutableStateOf(c["name"] as String) }
    var rx by remember(n) { mutableStateOf(fmtFreq(c["rx"])) }
    var tx by remember(n) { mutableStateOf(fmtFreq(c["tx"])) }
    var rxTone by remember(n) { mutableStateOf((c["rx_tone"] as? String) ?: "") }
    var txTone by remember(n) { mutableStateOf((c["tx_tone"] as? String) ?: "") }
    var power by remember(n) { mutableStateOf(c["power"].toString()) }
    var bw by remember(n) { mutableStateOf(c["bandwidth"].toString()) }
    var cc by remember(n) { mutableStateOf(c["color_code"]?.toString() ?: "1") }
    var slot by remember(n) { mutableStateOf(c["timeslot"]?.toString() ?: "TS1") }
    var aprsRc by remember(n) { mutableStateOf(asInt(c["aprs_report_channel"]) ?: 0) }
    var emInd by remember(n) { mutableStateOf(c["emergency_indicator"] == true) }
    var emAck by remember(n) { mutableStateOf(c["emergency_ack"] == true) }
    var emSys by remember(n) { mutableStateOf(asInt(c["emergency_system"]) ?: 0) }
    val emNames = remember(n) { ((m.doc?.get("digital_emergency") as? Map<*, *>)?.get("systems") as? List<*>)?.map { (it as? Map<*, *>)?.get("name")?.toString() ?: "?" } ?: emptyList() }
    val emLabel = { v: Int -> if (v == 0) "None" else if (v <= emNames.size) "$v ${emNames[v - 1]}" else "$v (no such system)" }
    val groups = tgs(m)
    val tgLabel = { idx: Int -> groups.firstOrNull { asInt(it["index"]) == idx }?.let { "$idx ${it["name"]}" } ?: "(none)" }
    val curTg = remember(n) {
        val v = c["tx_contact"]
        mutableStateOf(if (v == null || asInt(v) == 0) 0 else runCatching { Ops.refIndex(m.doc!!, "talk_groups", v, "tx_contact") }.getOrDefault(0))
    }
    Page("Channel $n", onBack = { m.back() }, actions = {
        TextButton(onClick = { m.openShare(ShareSelection(channels = listOf(n)), Screen.ChannelEdit(n)) }) { Text("Share") }
        val blockedNow = c["forbid_tx"] == true
        TextButton(onClick = { setTxFlag(m, listOf(n), !blockedNow) { m.back() } }) { Text(if (blockedNow) "Allow TX" else "Block TX") }
        TextButton(onClick = {
            val rxF = rx.toDoubleOrNull(); val txF = tx.toDoubleOrNull()
            if (rxF == null || txF == null) { m.notice = "Frequencies must be numbers."; return@TextButton }
            val ok = m.edit { d ->
                val ch = d["channels"].arr()[n - 1].obj()
                ch["name"] = name; ch["rx"] = rxF; ch["tx"] = txF; ch["power"] = power; ch["bandwidth"] = bw
                ch["rx_tone"] = rxTone.ifBlank { null }; ch["tx_tone"] = txTone.ifBlank { null }
                ch["emergency_indicator"] = emInd; ch["emergency_ack"] = emAck
                if (digital) {
                    ch["color_code"] = cc.toIntOrNull() ?: 1; ch["timeslot"] = slot; ch["tx_contact"] = curTg.value
                    ch["emergency_system"] = emSys
                    ch["aprs_report_channel"] = aprsRc
                }
            }
            if (ok) m.back()
        }) { Text("Save") }
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Mode: ${c["mode"]}", style = MaterialTheme.typography.bodySmall)
            Field("Name (max 16)", name, { name = it }, info = Help.CHANNEL_NAME)
            Field("RX MHz", rx, { rx = it }, KeyboardType.Decimal)
            Field("TX MHz", tx, { tx = it }, KeyboardType.Decimal)
            Field("RX tone", rxTone, { rxTone = it })
            Field("TX tone", txTone, { txTone = it })
            Choice("Power", power, Codeplug.channelChoices("power").orEmpty()) { power = it }
            Choice("Bandwidth", bw, Codeplug.channelChoices("bandwidth").orEmpty()) { bw = it }
            if (digital) {
                Field("Color code (0-15)", cc, { cc = it }, KeyboardType.Number)
                Choice("Time slot", slot, Codeplug.channelChoices("timeslot").orEmpty()) { slot = it }
                Choice("Transmit talk group", tgLabel(curTg.value), listOf("(none)") + groups.map { "${it["index"]} ${it["name"]}" }) { pick ->
                    curTg.value = pick.substringBefore(' ').toIntOrNull() ?: 0
                }
            }
            if (digital) Choice("APRS report channel", if (aprsRc in 0..7) "${aprsRc + 1}" else "$aprsRc (outside 1-8)", (1..8).map { "$it" },
                info = "Which of the eight APRS report channels (Radio settings → APRS) this digital channel sends its position reports on. It only matters when the channel's APRS report mode is on.") { aprsRc = (it.toIntOrNull() ?: 1) - 1 }
            InlineSwitch("Emergency indicator", "Marks this channel as an emergency channel on the radio.", emInd) { emInd = it }
            InlineSwitch("Emergency acknowledge", "Whether the radio expects an acknowledgement when an emergency call is made on this channel.", emAck) { emAck = it }
            if (digital) {
                Choice("Emergency system", emLabel(emSys), listOf("None") + emNames.mapIndexed { i, nm -> "${i + 1} $nm" },
                    info = "Which digital emergency system (Settings → Digital emergency) this channel uses. Only digital channels have one.") { pick ->
                    emSys = pick.substringBefore(' ').toIntOrNull() ?: 0
                }
            }
        }
    }
}

// ============================================================================ talk groups
@Composable
fun TalkGroupsScreen(m: AppModel) {
    var adding by remember { mutableStateOf(false) }
    val list = tgs(m)
    val rows = pendingRows(m, "talk_groups")
    Page("Talk groups (${list.size})", actions = { TextButton(onClick = { adding = true }) { Text("+ Add") } }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Column(Modifier.padding(16.dp)) {
                    if (m.hasContacts) {
                        AppOutlinedButton(onClick = { m.screen = Screen.Contacts }, modifier = Modifier.fillMaxWidth()) { Text("DMR contacts (${m.contactList.size})") }
                        Spacer(Modifier.height(8.dp))
                    }
                    AppOutlinedButton(onClick = { m.screen = Screen.QuickMessages }, modifier = Modifier.fillMaxWidth()) { Text("Quick text messages (${quickMessages(m).size})") }
                    Spacer(Modifier.height(8.dp))
                    ScanShareButton(m, Screen.TalkGroups)
                }
                HorizontalDivider()
            }
            items(rows, key = { "${it.mark}:${it.key}" }) { r ->
                val t = r.item
                val ghost = r.mark == Mark.DELETED
                val line = if (ghost) TextDecoration.LineThrough else null
                val tint = if (ghost) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${if (ghost) "" else "${t["index"]}  "}${t["name"]}", style = MaterialTheme.typography.titleSmall, textDecoration = line, color = tint)
                        Text("ID ${t["id"]} · ${t["type"]}", style = MaterialTheme.typography.bodySmall, textDecoration = line, color = tint)
                        MarkLabel(r.mark)
                    }
                    if (ghost) TextButton(onClick = { m.undoPending("talk_groups", r.key) }) { Text("Undo") }
                    else {
                        TextButton(onClick = { m.openShare(ShareSelection(talkGroups = listOf(asInt(t["index"])!!)), Screen.TalkGroups) }) { Text("Share") }
                        if (r.mark != Mark.NONE) TextButton(onClick = { m.undoPending("talk_groups", r.key) }) { Text("Undo") }
                        TextButton(onClick = { m.edit { Ops.removeTalkGroup(it, t["index"]) } }) { Text("Delete") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
    if (adding) {
        var name by remember { mutableStateOf("") }
        var id by remember { mutableStateOf("") }
        var type by remember { mutableStateOf("group") }
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("Add talk group") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Field("Name (max 16)", name, { name = it }, info = Help.TALK_GROUP_NAME)
                Field("DMR ID", id, { id = it }, KeyboardType.Number)
                Choice("Call type", type, listOf("group", "private", "all")) { type = it }
            }
        }, confirmButton = {
            TextButton(onClick = {
                val v = id.toIntOrNull()
                if (name.isBlank() || v == null) { m.notice = "Enter a name and a numeric DMR ID."; return@TextButton }
                if (m.edit { Ops.findOrAddTalkGroup(it, name, v, type) }) adding = false
            }) { Text("Add") }
        }, dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } })
    }
}

// ============================================================================ zone members
@Composable
fun ZoneEditScreen(m: AppModel, n: Int) {
    val zone = (m.doc!!["zones"] as? List<*>)?.getOrNull(n - 1)?.obj() ?: run { m.back(); return }
    var chosen by remember(n) { mutableStateOf(zone["channels"].arr().map { asInt(it)!! }.toSet()) }
    val all = chans(m)
    Page("Zone: ${zone["name"]}", onBack = { m.back() }, actions = {
        TextButton(onClick = { if (m.edit { it["zones"].arr()[n - 1].obj()["channels"] = ArrayList<Any?>(chosen.sorted()) }) m.back() }) { Text("Save") }
    }) { pad ->
        Column(Modifier.padding(pad)) {
            Text("${chosen.size} of max 64 channels", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.fillMaxSize()) {
                items(all, key = { asInt(it["number"])!! }) { c ->
                    val num = asInt(c["number"])!!
                    Row(Modifier.fillMaxWidth().clickable { chosen = if (num in chosen) chosen - num else chosen + num }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = num in chosen, onCheckedChange = { chosen = if (it) chosen + num else chosen - num })
                        Text("$num  ${c["name"]}")
                    }
                }
            }
        }
    }
}

// ============================================================================ settings
/** A setting's title with its ⓘ right beside it, so the two read as one label. */
@Composable
private fun SettingLabel(key: String, modifier: Modifier = Modifier, suffix: String = "") {
    val title = Help.settingTitle(key)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(title + suffix, style = MaterialTheme.typography.bodyMedium)
        InfoButton(title, Help.setting(key) ?: "This setting is stored in the radio, but this app doesn't have a description for it yet.")
    }
}

@Composable
private fun SettingRow(m: AppModel, key: String, v: Any?) {
    when (Codeplug.settingKind(key)) {
        "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
            SettingLabel(key, Modifier.weight(1f))
            Switch(checked = v as Boolean, onCheckedChange = { b -> m.edit { it["settings"].obj()[key] = b } })
        }
        "enum" -> Column {
            SettingLabel(key)
            var open by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxWidth()) {
                AppOutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(v.toString().replace('_', ' ')) }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    Codeplug.settingChoices(key).orEmpty().forEach { o -> DropdownMenuItem(text = { Text(o.replace('_', ' ')) }, onClick = { open = false; m.edit { it["settings"].obj()[key] = o } }) }
                }
            }
        }
        "int" -> Column {
            val r = Codeplug.settingRange(key)
            SettingLabel(key, suffix = r?.let { "  (${it.first}–${it.last})" } ?: "")
            var text by remember(v) { mutableStateOf(v.toString()) }
            OutlinedTextField(text, { text = it }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                trailingIcon = { TextButton(onClick = {
                    val n = text.toIntOrNull()
                    if (n == null) m.notice = "${Help.settingTitle(key)} must be a whole number" else m.edit { it["settings"].obj()[key] = n }
                }, enabled = text != v.toString()) { Text("Set") } })
        }
        else -> Column {
            SettingLabel(key)
            var text by remember(v) { mutableStateOf(v?.toString() ?: "") }
            OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                trailingIcon = { TextButton(onClick = { m.edit { it["settings"].obj()[key] = text } }, enabled = text != (v?.toString() ?: "")) { Text("Set") } })
        }
    }
}

@Composable
fun SettingsScreen(m: AppModel) {
    val settings = m.doc!!["settings"].obj()
    val listed = Help.SETTING_SECTIONS.flatMap { it.third }.toSet()
    val other = settings.keys.filter { it !in listed }
    Page("Radio settings") { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Tap a section to open it. ⓘ explains a setting.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Help.SETTING_SECTIONS.forEach { (title, hint, keys) ->
                val present = keys.filter { it in settings }
                if (present.isNotEmpty()) Group(title, hint) { present.forEach { SettingRow(m, it, settings[it]) } }
            }
            if ((m.doc!!["one_key"] as? Map<*, *>)?.isNotEmpty() == true) OneKeyGroup(m)
            AprsGroup(m)
            DtmfGroup(m)
            TwoToneGroup(m)
            FiveToneGroup(m)
            Mdc1200Group(m)
            AnalogContactsGroup(m)
            EncryptionKeysGroup(m)
            DigitalEmergencyGroup(m)
            if (other.isNotEmpty()) Group("Other", "settings without a group") { other.forEach { SettingRow(m, it, settings[it]) } }
        }
    }
}

/** The largest stored-item number an analog call key can point at, by call type. */
private val AC_ID_MAX = mapOf("off" to 0, "dtmf" to 16, "two_tone" to 32, "five_tone" to 32)
private fun okTitle(t: String) = when (t) { "one_touch_call" -> "One touch call"; "analog_call" -> "Analog call"; else -> "Fun+" }
private val OK_HELP = mapOf(
    "call_type" to "What this one-touch key does: nothing (off), an analog call, or a digital (DMR) call.",
    "call_object" to "Who the key calls: the contact or ID number the radio uses. One touch call takes up to 65535, Fun+ up to 255.",
    "digital_call_type" to "For a digital call, the kind of call to send: private, group, message, call alert, radio check, remote monitor, active or kill.",
    "sms" to "The number of the canned message to send, for a message call.",
    "operate_mode" to "Call places a call; menu opens a radio menu.",
    "menu_select" to "The menu this Fun+ key opens when its operate mode is menu.",
    "call_way" to "Off, analog or digital, for a Fun+ key that places a call.",
    "call_id" to "For an analog call key: which stored item to send, counting from 1 (0 = none). DTMF has 16 codes, Two Tone and Five Tone special calls 32 each. It must be 0 when the call type is off.")

@Composable
private fun OneKeyGroup(m: AppModel) {
    val one = m.doc!!["one_key"].obj()
    Group("One-key operation", "One Touch Call, Fun+ and Analog Call keys") {
        Text("One Touch Call places a call with one key; Fun+ opens a menu or places a call from the keypad. Only the fields of an entry are edited: the radio's other bytes are left alone. Analog Call keys send a stored DTMF code, Two Tone encode entry or Five Tone special call: pick the type, then the number (1-based) of the stored item. Changing the type clears the number, as in the vendor software.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        one.keys.forEach { t ->
            val info = Codeplug.oneKeyFieldInfo(t)
            Group(okTitle(t), "${one[t].arr().size} entries") {
                one[t].arr().forEachIndexed { i, r ->
                    val row = r.obj()
                    Group("${okTitle(t)} ${i + 1}", row.filterKeys { it != "index" }.values.joinToString(" · ")) {
                        info.forEach { f ->
                            val label = f.key.replace('_', ' ')
                            val choices = f.choices
                            val set = { v: Any? -> m.edit { d ->
                                val l = ArrayList<Any?>(d["one_key"].obj()[t].arr())
                                l[i] = LinkedHashMap<String, Any?>(l[i].obj()).also {
                                    it[f.key] = v
                                    if (t == "analog_call" && f.key == "call_type") it["call_id"] = 0      // changing the type clears the stored-item number, as in the vendor software
                                }
                                d["one_key"].obj()[t] = l }; Unit }
                            if (choices != null) InlineChoice(label, OK_HELP[f.key], row[f.key].toString(), choices.map { it to it.replace('_', ' ') }) { set(it) }
                            else {
                                val max = if (t == "analog_call") (AC_ID_MAX[row["call_type"].toString()] ?: f.max ?: 0) else (f.max ?: 0)
                                InlineText(m, "$label (0-$max)", OK_HELP[f.key], row[f.key].toString(), KeyboardType.Number,
                                    check = { v -> val n = v.trim().toIntOrNull(); if (n != null && n in 0..max) null else "$label must be a whole number from 0 to $max." }) { set(it.trim().toInt()) }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================ share
@Composable
fun ShareShowScreen(m: AppModel, sel: ShareSelection) {
    val codes = remember(sel) { runCatching { m.shareCodes(sel) }.getOrElse { m.notice = it.message; emptyList() } }
    var part by remember { mutableIntStateOf(0) }
    LaunchedEffect(codes) { while (codes.size > 1) { delay(2500); part = (part + 1) % codes.size } }
    val what = listOf(sel.channels.size to "channel", sel.talkGroups.size to "talk group", sel.zones.size to "zone", sel.contacts.size to "contact")
        .filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" + if (it.first == 1) "" else "s" }
    Page("Share: $what", onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            if (codes.isNotEmpty()) {
                val bmp = remember(codes, part) { qrBitmap(codes[part]) }
                Image(bmp, contentDescription = "QR code", modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                if (codes.size > 1) {
                    Text("Code ${part + 1} of ${codes.size}. It changes every few seconds; the other phone must scan all of them.")
                    Row { TextButton(onClick = { part = (part + codes.size - 1) % codes.size }) { Text("‹ Previous") }
                        TextButton(onClick = { part = (part + 1) % codes.size }) { Text("Next ›") } }
                } else Text("Scan this with DM32 Programmer on another phone.")
                Text(if (sel.contacts.isNotEmpty()) "It contains the DMR IDs and names of the contacts you chose, but never your radio's own IDs, scan lists or keys."
                    else "It contains frequencies, tones and talk groups only: no radio IDs, scan lists or keys.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sel.zones.isNotEmpty()) Text("A zone is shared together with its channels.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun ShareScanScreen(m: AppModel) {
    var zone by remember { mutableStateOf("") }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.let { m.onScanned(it) } }
    val launch = { scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false)
        .setPrompt("Scan a DM32 share code")) }
    Page("Import a share", onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppButton(onClick = { launch() }, modifier = Modifier.fillMaxWidth()) { Text(if (m.scanned.isEmpty()) "Scan QR code" else "Scan next code") }
            if (m.scanStatus.isNotBlank()) Text(m.scanStatus)
            val p = m.scanPayload
            if (p != null) {
                fun items(k: String) = (p[k] as? List<*>)?.map { it.obj() } ?: emptyList()
                Panel("In this share") {
                    items("ch").forEach { c -> Text("Channel: ${c["name"]}  ${fmtFreq(c["rx"])} MHz  ${c["mode"] ?: "analog"}") }
                    items("tg").forEach { t -> Text("Talk group: ${t["name"]}  ID ${t["id"]}  ${t["type"]}") }
                    items("zn").forEach { z -> Text("Zone: ${z["name"]}  (${z["members"].arr().size} channels)") }
                    items("ct").forEach { c -> Text("Contact: ${c["name"]}  ID ${c["dmr_id"]}" + ((c["callsign"] as? String)?.takeIf { it.isNotEmpty() }?.let { "  $it" } ?: "")) }
                }
                if (items("ch").isNotEmpty()) Field("Also add the channels to a zone (optional, max 11 chars)", zone, { zone = it })
                AppButton(onClick = { m.importScanned(zone) }, modifier = Modifier.fillMaxWidth()) { Text("Add to my radio data") }
                Text("Nothing is written to the radio until you use Review & write" + (if (items("ct").isNotEmpty()) " (contacts: Write contacts)." else "."),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (m.scanned.isNotEmpty()) TextButton(onClick = { m.resetScan() }) { Text("Start over") }
        }
    }
}

// ============================================================================ backup / restore
@Composable
fun BackupScreen(m: AppModel) {
    var withContacts by remember { mutableStateOf(true) }
    var protect by remember { mutableStateOf(false) }
    val createRadio = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u: Uri? -> if (u != null) m.backupRadioTo(u) else m.dropBackupPassword() }
    val createLoaded = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u: Uri? -> if (u != null) m.saveLoadedTo(u) else m.dropBackupPassword() }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) m.openBackup(u) }
    Page("Backup & restore", onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Backups are .dm32bak files: the radio's whole configuration area plus the contact list, with checksums. " +
                "They can also be opened by the dm32 command-line tool.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Protect the file with a password", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                InfoButton("Password-protected backups", "The file is encrypted (AES-256-GCM, key from your password with PBKDF2, 600,000 rounds) so it cannot be read without the password. There is no way to recover it if you forget the password, and the password is never stored. Use a long, unique one. The app asks for it again when you open the file. The automatic safety copy made on each read stays in the app's private storage and is not password-protected.")
                Switch(checked = protect, onCheckedChange = { protect = it })
            }
            AppButton(onClick = { m.protectThen(protect) { createRadio.launch("dm32-backup.dm32bak") } }, modifier = Modifier.fillMaxWidth()) { Text("Back up the radio now (reads it)") }
            if (m.base != null) AppOutlinedButton(onClick = { m.protectThen(protect) { createLoaded.launch("dm32-backup.dm32bak") } }, modifier = Modifier.fillMaxWidth()) { Text("Save the data already read") }
            HorizontalDivider()
            AppOutlinedButton(onClick = { open.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Open a backup to restore…") }
            val b = m.restoreBundle
            if (b != null) {
                AppCard {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Backup: ${b.manifest["model"]} ${b.manifest["firmware"]}", style = MaterialTheme.typography.titleSmall)
                        Text("Created ${b.manifest["created"]}" + if (b.contacts != null) " · includes contacts" else "", style = MaterialTheme.typography.bodySmall)
                        if (b.contacts != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = withContacts, onCheckedChange = { withContacts = it }); Text("Also restore the contact list")
                        }
                        Text("Radio calibration is never restored from the app.", style = MaterialTheme.typography.bodySmall)
                        val plan = m.restorePlan
                        if (plan == null) {
                            AppButton(onClick = { m.planRestore(withContacts) }, modifier = Modifier.fillMaxWidth()) { Text("Compare with the radio") }
                        } else {
                            Text(if (plan.changes.isEmpty() && !plan.restoreContacts) "The radio already matches this backup."
                            else "${plan.changes.size} block(s) differ" + if (plan.restoreContacts) " + contacts" else "")
                            plan.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            if (plan.changes.isNotEmpty() || plan.restoreContacts) {
                                var confirm by remember { mutableStateOf(false) }
                                AppButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) { Text("Restore to radio") }
                                if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Restore?") },
                                    text = { Text("This overwrites ${plan.changes.size} block(s) on the radio with the backup's content. The radio is read again first; every block is verified after writing.") },
                                    confirmButton = { TextButton(onClick = { confirm = false; m.restore(withContacts) }) { Text("Restore") } },
                                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
                            }
                        }
                        AppOutlinedButton(onClick = { m.editBackupOffline() }, modifier = Modifier.fillMaxWidth()) { Text("Open it for offline editing instead") }
                    }
                }
            }
        }
    }
}

// ============================================================================ review & write
@Composable
fun WriteScreen(m: AppModel) {
    val problems = remember(m.doc) { m.problems() }
    var confirm by remember { mutableStateOf(false) }
    Page("Review & write", onBack = { m.back() }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (m.changedBlocks.isEmpty()) Text("No changes to write.")
            else {
                Text("${m.changedBlocks.size} block(s) will be written: " + m.changedBlocks.joinToString { "0x%02X".format(it) })
                Text("Only changed blocks are written, each verified by reading it back. Calibration is never touched.", style = MaterialTheme.typography.bodySmall)
            }
            if (problems.isNotEmpty()) {
                Text("Problems found — fix them before writing:", color = MaterialTheme.colorScheme.error)
                problems.take(20).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
            m.lastBackup?.let { Text("A safety backup was saved when you read the radio:\n${it.substringAfterLast('/')}", style = MaterialTheme.typography.bodySmall) }
            val live = m.source == Source.RADIO || m.source == Source.DEMO
            if (live) AppButton(onClick = { confirm = true }, enabled = m.changedBlocks.isNotEmpty() && problems.isEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Write to radio") }
            else Text("This data is offline, so it can't be written to a radio from here. Save it instead, or apply it to data read from a radio.", style = MaterialTheme.typography.bodySmall)
            AppOutlinedButton(onClick = { m.compareWithLastRead(Screen.Write) }, modifier = Modifier.fillMaxWidth()) { Text("See every change, item by item") }
            SaveBackupButton(m)
            var discarding by remember { mutableStateOf(false) }
            if (m.changedBlocks.isNotEmpty()) TextButton(onClick = { discarding = true }) { Text("Discard all edits") }
            if (discarding) ConfirmDialog("Discard all edits?", "Every unsaved edit is removed and the data goes back to how it was loaded.", "Discard", { m.discardEdits() }, { discarding = false })
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Write to the radio?") },
        text = { Text("The radio must be switched on, connected, and must not be changed on its own while writing. Do not unplug the cable until it finishes.") },
        confirmButton = { TextButton(onClick = { confirm = false; m.writeToRadio() }) { Text("Write") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}


/** Channel and zone lists as CSV: pick the list, import a file (checked first) or export it. */
@Composable
fun ListsCsvDialogs(m: AppModel) {
    var zones by remember { mutableStateOf(false) }
    var replace by remember { mutableStateOf(false) }
    val openCsv = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) m.previewListsCsv(u, zones, replace) }
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { u: Uri? -> if (u != null) m.exportListsCsv(u, zones) }
    val what = if (zones) "zones" else "channels"
    if (m.listsCsvOpen && m.listsCsvPlan == null) AlertDialog(onDismissRequest = { m.listsCsvOpen = false }, title = { Text("Channels and zones as CSV") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Columns use the vendor software's names (Channel Name, RX Frequency[MHz], Power, Time Slot and so on) and are matched by header, so a file with only some columns works. Rows are matched by name: an existing name is updated with the cells that are filled in, a new name is added. The layout follows the vendor's column names but has not been checked against a file the vendor software wrote.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!zones) AppButton(onClick = {}, modifier = Modifier.weight(1f)) { Text("Channels") }
                    else AppOutlinedButton(onClick = { zones = false }, modifier = Modifier.weight(1f)) { Text("Channels") }
                    if (zones) AppButton(onClick = {}, modifier = Modifier.weight(1f)) { Text("Zones") }
                    else AppOutlinedButton(onClick = { zones = true }, modifier = Modifier.weight(1f)) { Text("Zones") }
                }
                if (zones) Text("Zone members are channel names separated by |, or #number.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Replace all existing $what when importing", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = replace, onCheckedChange = { replace = it })
                }
                AppButton(onClick = { openCsv.launch(arrayOf("text/*", "application/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Import a CSV file…") }
                AppOutlinedButton(onClick = { saveCsv.launch("dm32-$what.csv") }, modifier = Modifier.fillMaxWidth()) { Text("Export CSV") }
            }
        },
        confirmButton = { TextButton(onClick = { m.listsCsvOpen = false }) { Text("Close") } })
    m.listsCsvPlan?.let { p ->
        val r = p.report
        val ignored = (r["ignored_columns"] as? List<*>).orEmpty()
        AlertDialog(onDismissRequest = { m.listsCsvPlan = null }, title = { Text(if (p.replace) "Replace the ${if (p.zones) "zones" else "channels"}?" else "Import ${if (p.zones) "zones" else "channels"}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${r["added"]} to add · ${r["updated"]} to update · ${r["unchanged"]} unchanged")
                    if (ignored.isNotEmpty()) Text("Columns not used: ${ignored.joinToString(", ")}.", style = MaterialTheme.typography.bodySmall)
                    Text("Nothing changes on the radio until you write it from Review & write, and Undo reverts the import.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { m.applyListsCsv() }) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { m.listsCsvPlan = null }) { Text("Back") } })
    }
}
