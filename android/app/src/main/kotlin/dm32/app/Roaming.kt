package dm32.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dm32.core.Diff
import dm32.core.DiffResult
import dm32.core.Ops
import dm32.core.arr
import dm32.core.asInt
import dm32.core.obj

/** Which roaming dialog is open: the setup, a channel (0 = new, otherwise its number) or a zone (same). */
class RoamUi {
    var setup by mutableStateOf(false)
    var ch by mutableStateOf<Int?>(null)
    var zone by mutableStateOf<Int?>(null)
}

private const val INFO_AUTO = "When on, the radio moves between the repeaters in the selected roaming zone by itself as the signal changes."
private const val INFO_TIMER = "How often, in minutes (1 to 255), the radio looks for a better repeater while roaming."
private const val INFO_ZONE = "The roaming zone the radio uses. Each zone is a list of up to 16 roaming channels."
private const val INFO_CC = "The DMR colour code of the repeater (0 to 15). It has to match the repeater."
private const val INFO_SLOT = "The DMR time slot of the repeater, 1 or 2. It has to match the repeater."

private class RRow(val item: Map<String, Any?>, val key: String, val mark: Mark)

private fun freq(v: Any?): String = (v as? Number)?.toDouble()?.let { if (it == Math.floor(it)) it.toLong().toString() else "%.5f".format(it).trimEnd('0').trimEnd('.') } ?: ""

/** Roaming channels or zones with the edits since loading overlaid, like [pendingRows]: deleted ones stay (crossed out), new ones follow. */
private fun roamRows(m: AppModel, kind: String, diff: DiffResult?): List<RRow> {
    val base = m.baseDoc() ?: return emptyList()
    val cur = m.doc ?: return emptyList()
    val kinds = diff?.sections?.firstOrNull { it.key == "roaming_$kind" }?.items?.associate { it.key to it.kind } ?: emptyMap()
    val b = Diff.roamingSection(base, kind); val c = Diff.roamingSection(cur, kind)
    val rows = ArrayList<RRow>()
    for ((k, item) in b) {
        if (kinds[k] == "removed") rows.add(RRow(item, k, Mark.DELETED))
        else c[k]?.let { rows.add(RRow(it, k, if (kinds[k] == "changed") Mark.EDITED else Mark.NONE)) }
    }
    for ((k, item) in c) if (kinds[k] == "added") rows.add(RRow(item, k, Mark.NEW))
    return rows
}

@Composable
private fun RoamRow(title: String, sub: String, mark: Mark, onClick: () -> Unit, onUndo: (() -> Unit)?) {
    val ghost = mark == Mark.DELETED
    val line = if (ghost) TextDecoration.LineThrough else null
    Column(Modifier.fillMaxWidth().clickable(enabled = !ghost, onClick = onClick).padding(start = 40.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, textDecoration = line)
                Text(sub, style = MaterialTheme.typography.bodySmall, textDecoration = line)
                MarkLabel(mark)
            }
            if (onUndo != null) TextButton(onClick = onUndo) { Text("Undo") }
        }
    }
    HorizontalDivider()
}

/** The Roaming group of the Channels screen: setup, roaming channels and roaming zones. Every edit shows as edited/new/deleted with an Undo. */
fun LazyListScope.roamingItems(m: AppModel, ui: RoamUi, open: Boolean, onToggle: () -> Unit) {
    val r = m.doc?.get("roaming") as? Map<*, *> ?: return
    val chans = (r["channels"] as? List<*>).orEmpty().map { it.obj() }
    val zones = (r["zones"] as? List<*>).orEmpty().map { it.obj() }
    val diff = m.pendingDiff()
    val setupEdited = diff?.sections?.firstOrNull { it.key == "roaming" }?.items?.isNotEmpty() == true
    val chRows = roamRows(m, "channels", diff)
    val znRows = roamRows(m, "zones", diff)
    item(key = "h:roam") { GroupHeader("Roaming", "${chans.size} channels · ${zones.size} zones", open, onToggle = onToggle) }
    if (!open) return
    item(key = "roam:setup") {
        val zoneName = zones.firstOrNull { asInt(it["index"]) == asInt(r["zone"]) }?.get("name") ?: r["zone"]
        RoamRow("Roaming setup", "Auto roaming ${if (r["auto_roaming"] == true) "on" else "off"} · timer ${r["timer"]} min · zone $zoneName",
            if (setupEdited) Mark.EDITED else Mark.NONE, { ui.setup = true }, if (setupEdited) ({ m.undoPending("roaming", "roaming") }) else null)
    }
    item(key = "roam:ch:head") {
        Row(Modifier.fillMaxWidth().padding(start = 40.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Roaming channels", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { ui.ch = 0 }) { Text("+ Channel") }
        }
    }
    items(chRows, key = { "roam:c:${it.mark}:${it.key}" }) { row ->
        val c = row.item
        RoamRow("${c["index"]}  ${c["name"]}", "${freq(c["rx"])} MHz" + (if (!freq(c["tx"]).equals(freq(c["rx"]))) " · TX ${freq(c["tx"])}" else "") + " · CC ${c["color_code"]} · TS${c["slot"]}",
            row.mark, { ui.ch = asInt(c["index"]) }, if (row.mark != Mark.NONE) ({ m.undoPending("roaming_channels", row.key) }) else null)
    }
    item(key = "roam:zone:head") {
        Row(Modifier.fillMaxWidth().padding(start = 40.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Roaming zones", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { ui.zone = 0 }) { Text("+ Zone") }
        }
    }
    items(znRows, key = { "roam:z:${it.mark}:${it.key}" }) { row ->
        val z = row.item
        val names = (z["channels"] as? List<*>).orEmpty().joinToString(", ") { n -> chans.getOrNull((asInt(n) ?: 0) - 1)?.get("name")?.toString() ?: "#$n" }
        RoamRow(z["name"].toString() + if (asInt(r["zone"]) == asInt(z["index"]) && row.mark != Mark.DELETED) " (in use)" else "", names.ifEmpty { "no channels" },
            row.mark, { ui.zone = asInt(z["index"]) }, if (row.mark != Mark.NONE) ({ m.undoPending("roaming_zones", row.key) }) else null)
    }
}

@Composable
fun RoamingDialogs(m: AppModel, ui: RoamUi) {
    if (ui.setup) RoamSetupDialog(m) { ui.setup = false }
    ui.ch?.let { RoamChannelDialog(m, it) { ui.ch = null } }
    ui.zone?.let { RoamZoneDialog(m, it) { ui.zone = null } }
}

@Composable
private fun RoamSetupDialog(m: AppModel, close: () -> Unit) {
    val r = m.doc?.get("roaming")?.obj() ?: run { close(); return }
    val zones = r["zones"].arr().map { it.obj() }
    var auto by remember { mutableStateOf(r["auto_roaming"] == true) }
    var timer by remember { mutableStateOf(r["timer"].toString()) }
    var zone by remember { mutableStateOf(asInt(r["zone"]) ?: 1) }
    fun label(z: Map<String, Any?>) = "${z["index"]}  ${z["name"]}"
    AlertDialog(onDismissRequest = close, title = { Text("Roaming setup") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto roaming", Modifier.weight(1f)); InfoButton("Auto roaming", INFO_AUTO)
                Switch(checked = auto, onCheckedChange = { auto = it })
            }
            Field("Timer (minutes)", timer, { timer = it }, KeyboardType.Number, info = INFO_TIMER)
            if (zones.isNotEmpty()) Choice("Zone in use", zones.firstOrNull { asInt(it["index"]) == zone }?.let(::label) ?: "—", zones.map(::label), info = INFO_ZONE) { picked ->
                zone = zones.firstOrNull { label(it) == picked }?.let { asInt(it["index"]) } ?: zone
            }
        }
    }, confirmButton = {
        TextButton(onClick = {
            val t = timer.toIntOrNull()
            if (t == null || t !in 1..255) { m.notice = "The timer must be 1 to 255 minutes."; return@TextButton }
            val ok = m.edit { d ->
                val x = d["roaming"].obj()
                x["auto_roaming"] = auto; x["timer"] = t
                if (zones.isNotEmpty()) x["zone"] = zone
            }
            if (ok) close()
        }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
private fun RoamChannelDialog(m: AppModel, n: Int, close: () -> Unit) {
    val r = m.doc?.get("roaming")?.obj() ?: run { close(); return }
    val cur = if (n == 0) null else r["channels"].arr().getOrNull(n - 1)?.obj() ?: run { close(); return }
    var name by remember { mutableStateOf(cur?.get("name")?.toString() ?: "") }
    var rx by remember { mutableStateOf(freq(cur?.get("rx"))) }
    var tx by remember { mutableStateOf(freq(cur?.get("tx"))) }
    var cc by remember { mutableStateOf(cur?.get("color_code")?.toString() ?: "1") }
    var slot by remember { mutableStateOf(asInt(cur?.get("slot")) ?: 1) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) ConfirmDialog("Delete this roaming channel?", "It is removed from every roaming zone that lists it, and the later channels move up one number. You can undo it until you write to the radio.", "Delete",
        { if (m.edit { Ops.removeRoamingChannels(it, listOf(n)) }) close() }, { confirmDelete = false })
    AlertDialog(onDismissRequest = close, title = { Text(if (n == 0) "New roaming channel" else "Roaming channel") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Name", name, { name = it }, info = "The name shown for this repeater, up to 16 characters.")
            Field("RX MHz", rx, { rx = it }, KeyboardType.Decimal, info = "The repeater's output frequency, which the radio listens on.")
            Field("TX MHz (blank = same as RX)", tx, { tx = it }, KeyboardType.Decimal, info = "The frequency the radio transmits on. Leave it blank to use the RX frequency.")
            Field("Colour code (0 to 15)", cc, { cc = it }, KeyboardType.Number, info = INFO_CC)
            Choice("Time slot", "TS$slot", listOf("TS1", "TS2"), info = INFO_SLOT) { slot = if (it == "TS2") 2 else 1 }
        }
    }, confirmButton = {
        Row {
            if (n != 0) TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
            TextButton(onClick = {
                val rxF = rx.toDoubleOrNull(); val txF = if (tx.isBlank()) rxF else tx.toDoubleOrNull(); val ccI = cc.toIntOrNull()
                if (name.isBlank() || rxF == null || txF == null || ccI == null) { m.notice = "Give the channel a name, numeric frequencies and a colour code."; return@TextButton }
                val ok = m.edit { d ->
                    if (n == 0) Ops.addRoamingChannel(d, name, rxF, txF, ccI, slot)
                    else d["roaming"].obj()["channels"].arr()[n - 1].obj().let { it["name"] = name; it["rx"] = rxF; it["tx"] = txF; it["color_code"] = ccI; it["slot"] = slot }
                }
                if (ok) close()
            }) { Text("Save") }
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable
private fun RoamZoneDialog(m: AppModel, n: Int, close: () -> Unit) {
    val r = m.doc?.get("roaming")?.obj() ?: run { close(); return }
    val chans = r["channels"].arr().map { it.obj() }
    val cur = if (n == 0) null else r["zones"].arr().getOrNull(n - 1)?.obj() ?: run { close(); return }
    var name by remember { mutableStateOf(cur?.get("name")?.toString() ?: "") }
    var sel by remember { mutableStateOf<List<Int>>((cur?.get("channels") as? List<*>)?.mapNotNull { asInt(it) } ?: emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) ConfirmDialog("Delete this roaming zone?", "The zone is removed; its roaming channels stay. If it was the zone in use, zone 1 is selected. You can undo it until you write to the radio.", "Delete",
        { if (m.edit { Ops.removeRoamingZones(it, listOf(n)) }) close() }, { confirmDelete = false })
    AlertDialog(onDismissRequest = close, title = { Text(if (n == 0) "New roaming zone" else "Roaming zone") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Field("Name", name, { name = it }, info = "The name of the zone, up to 16 characters.")
            Text("${sel.size} of 16 channels. The radio tries them in the order you tick them.", style = MaterialTheme.typography.bodySmall)
            if (chans.isEmpty()) Text("Add roaming channels first.", style = MaterialTheme.typography.bodySmall)
            chans.forEach { c ->
                val i = asInt(c["index"]) ?: return@forEach
                Row(Modifier.fillMaxWidth().clickable { sel = if (i in sel) sel - i else sel + i }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = i in sel, onCheckedChange = { sel = if (i in sel) sel - i else sel + i })
                    Text("$i  ${c["name"]}" + if (i in sel) " · #${sel.indexOf(i) + 1}" else "")
                }
            }
        }
    }, confirmButton = {
        Row {
            if (n != 0) TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
            TextButton(onClick = {
                if (name.isBlank()) { m.notice = "Give the zone a name."; return@TextButton }
                val ok = m.edit { d ->
                    if (n == 0) Ops.addRoamingZone(d, name, sel)
                    else d["roaming"].obj()["zones"].arr()[n - 1].obj().let { it["name"] = name; it["channels"] = ArrayList<Any?>(sel) }
                }
                if (ok) close()
            }) { Text("Save") }
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
