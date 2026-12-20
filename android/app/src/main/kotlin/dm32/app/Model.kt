package dm32.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dm32.core.Codeplug
import dm32.core.Contact
import dm32.core.ContactError
import dm32.core.Contacts
import dm32.core.CsvReport
import dm32.core.CodecError
import dm32.core.Doc
import dm32.core.Image
import dm32.core.ImageError
import dm32.core.Json
import dm32.core.LinkError
import dm32.core.LiveSession
import dm32.core.Ops
import dm32.core.PlanError
import dm32.core.Radio
import dm32.core.Share
import dm32.core.SimSerial
import dm32.core.TracingPort
import dm32.core.Transfer
import dm32.core.Writer
import dm32.core.arr
import dm32.core.obj
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What to put in a share: channel numbers, talk group indexes, zone numbers and contact DMR IDs. */
data class ShareSelection(val channels: List<Int> = emptyList(), val talkGroups: List<Int> = emptyList(),
                          val zones: List<Int> = emptyList(), val contacts: List<Int> = emptyList()) {
    val isEmpty get() = channels.isEmpty() && talkGroups.isEmpty() && zones.isEmpty() && contacts.isEmpty()
}

sealed interface Screen {
    object Home : Screen
    object Channels : Screen
    data class ChannelEdit(val number: Int) : Screen
    object TalkGroups : Screen
    object Zones : Screen
    data class ZoneEdit(val number: Int) : Screen
    object Settings : Screen
    data class ShareShow(val sel: ShareSelection) : Screen
    object ShareScan : Screen
    object Backup : Screen
    object Write : Screen
    object Contacts : Screen
}

enum class Source { NONE, RADIO, DEMO, FILE }

fun deepCopy(v: Any?): Any? = when (v) {
    is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> v.forEach { (k, x) -> m[k as String] = deepCopy(x) } }
    is List<*> -> ArrayList<Any?>(v.map { deepCopy(it) })
    else -> v
}

class AppModel(private val app: Application) : AndroidViewModel(app) {
    val usb = UsbLink(app)

    var screen by mutableStateOf<Screen>(Screen.Home)
    var source by mutableStateOf(Source.NONE)
    var base by mutableStateOf<Image?>(null)          // what the radio held when it was read
    var doc by mutableStateOf<Doc?>(null)             // working copy with the user's edits
    var changedBlocks by mutableStateOf<List<Int>>(emptyList())
    var busy by mutableStateOf<String?>(null)
    var progress by mutableStateOf<Float?>(null)
    var notice by mutableStateOf<String?>(null)
    var lastBackup by mutableStateOf<String?>(null)
    val logLines = mutableStateListOf<String>()

    // live mode: one open programming session, each edit is written as soon as it is made
    private var liveSession: LiveSession? = null
    var liveOn by mutableStateOf(false)
    var liveStatus by mutableStateOf("")

    private var contacts: ByteArray? = null               // the working contact database (edited in memory)
    private var contactsBase: ByteArray? = null           // what the radio holds (last read or written)
    private var contactsStart: Int? = null
    var contactList by mutableStateOf<List<Contact>>(emptyList())
    var contactBlocksChanged by mutableStateOf(0)
    var contactsError by mutableStateOf<String?>(null)
    var csvPreview by mutableStateOf<CsvPreview?>(null)
    class CsvPreview(val result: List<Contact>, val report: CsvReport, val replace: Boolean)
    val hasContacts get() = contacts != null
    private var sim: SimSerial? = null
    private var useDemo = false

    // share import state
    val scanned = mutableStateListOf<String>()
    var scanStatus by mutableStateOf("")
    var scanPayload by mutableStateOf<Map<String, Any?>?>(null)

    // restore state
    var restoreBundle by mutableStateOf<Transfer.Bundle?>(null)
    var restorePlan by mutableStateOf<Writer.RestorePlan?>(null)

    fun back() {
        screen = when (screen) {
            is Screen.ChannelEdit -> Screen.Channels
            is Screen.ShareShow -> shareReturn
            Screen.ShareScan -> scanReturn
            is Screen.ZoneEdit -> Screen.Zones
            Screen.Contacts -> Screen.TalkGroups
            else -> Screen.Home
        }
    }

    private fun log(s: String) { logLines.add(s); if (logLines.size > 200) logLines.removeAt(0) }

    private var trace: TracingPort? = null

    fun traceTail(): String = trace?.tail(14)?.joinToString("\n").orEmpty()

    init {
        Crash.take(app)?.let { notice = "The app closed unexpectedly last time. Details:\n\n$it" }
    }

    private fun describe(e: Throwable): String = when (e) {
        is LinkError -> (e.message ?: "link error") + (trace?.tail()?.takeIf { it.isNotEmpty() }
            ?.let { "\n\nLast traffic (TX = sent, RX = received):\n" + it.joinToString("\n") } ?: "")
        is PlanError, is CodecError, is ImageError, is IllegalArgumentException -> e.message ?: e::class.simpleName.orEmpty()
        else -> "${e::class.simpleName}: ${e.message}\n" + e.stackTraceToString().lines().drop(1).take(8).joinToString("\n")
    }

    private fun launchBusy(title: String, block: suspend () -> Unit) {
        if (busy != null) return
        busy = title
        progress = null
        viewModelScope.launch(Dispatchers.IO) {
            try { block() } catch (e: Throwable) { notice = describe(e) } finally { busy = null; progress = null }
        }
    }

    private fun onProgress(p: Writer.Progress) {
        busy = p.step.replaceFirstChar { it.uppercase() } + "…"
        progress = p.done / p.total.toFloat()
    }

    private suspend fun openRadio(): Radio {
        val port = TracingPort(if (useDemo) sim!! else usb.open())
        trace = port
        return Radio(port, settle = !useDemo, log = ::log)
    }

    // ------------------------------------------------------------------ loading
    private fun load(img: Image, ct: ByteArray?, ctStart: Int?, src: Source) {
        val exported = Codeplug(img).export()          // build everything first, then publish it, doc before base:
        doc = exported                                 // the UI treats "base != null" as "loaded" and reads doc
        base = img
        contacts = ct
        contactsBase = ct
        contactsStart = ctStart
        csvPreview = null
        refreshContacts()
        changedBlocks = emptyList()
        source = src
        scanned.clear(); scanPayload = null; scanStatus = ""
    }

    private fun unload() {
        endLive()
        screen = Screen.Home                           // leave the data screens before their data disappears
        base = null; doc = null; changedBlocks = emptyList(); source = Source.NONE
        contacts = null; contactsBase = null; csvPreview = null; refreshContacts()
    }

    // ------------------------------------------------------------------ DMR contacts
    private fun refreshContacts() {
        val c = contacts
        contactsError = null
        contactList = if (c == null) emptyList() else try { Contacts.decode(c) } catch (e: ContactError) {
            contactsError = "The contact list could not be read (${e.message}). It is kept as it is in backups, but cannot be edited."
            emptyList()
        }
        val b = contactsBase
        contactBlocksChanged = if (c == null || b == null) 0 else Contacts.changedBlocks(b, c).size
    }

    /** Apply an edit to the contact list; nothing changes if it is invalid (the reason is shown). */
    fun editContacts(f: (List<Contact>) -> List<Contact>): Boolean {
        val c = contacts ?: run { notice = "No contact data is loaded."; return false }
        if (contactsError != null) { notice = contactsError; return false }
        return try { contacts = Contacts.apply(c, f(contactList)); refreshContacts(); true }
        catch (e: ContactError) { notice = e.message; false }
    }

    fun previewCsv(uri: Uri, replace: Boolean) = launchBusy("Reading CSV…") {
        val input = app.contentResolver.openInputStream(uri) ?: throw LinkError("cannot read that file")
        val bytes = input.use { s ->
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); var total = 0
            while (true) { val n = s.read(buf); if (n < 0) break; total += n; if (total > 32 * 1024 * 1024) throw ContactError("that CSV is larger than 32 MB"); out.write(buf, 0, n) }
            out.toByteArray()
        }
        val (result, report) = Contacts.importCsv(contactList, String(bytes, Charsets.UTF_8), replace)
        csvPreview = CsvPreview(result, report, replace)
    }

    fun applyCsv() {
        val p = csvPreview ?: return
        csvPreview = null
        editContacts { p.result }
    }

    fun exportContactsCsv(uri: Uri) = launchBusy("Saving CSV…") {
        writeUri(uri, Contacts.exportCsv(contactList).toByteArray(Charsets.UTF_8))
        notice = "Saved ${contactList.size} contact(s)."
    }

    fun writeContacts() {
        val work = contacts ?: return
        val old = contactsBase ?: return
        if (source != Source.RADIO && source != Source.DEMO) { notice = "Contacts can only be written to a radio that was read in this app."; return }
        if (liveOn) { notice = "Switch live update mode off first: contacts are written on their own connection."; return }
        launchBusy("Writing contacts…") {
            val r = openRadio()
            try {
                r.connect(); r.program()
                val start = contactsStart ?: Transfer.contactsRange(r).first
                val ids = Contacts.writeChanges(r, start, old, work, ::log) { d, t -> progress = d / t.toFloat() }
                contactsBase = work
                refreshContacts()
                notice = "Wrote and verified ${ids.size} contact block(s)."
            } finally { r.close() }
        }
    }

    fun readRadio() { useDemo = false; doRead() }

    fun startDemo() {
        val img = app.assets.open("synthetic.img").use { it.readBytes() }
        val meta = Json.parse(app.assets.open("manifest.json").use { String(it.readBytes()) }).obj()
        val image = Image(img, HashMap(meta.entries.associate { it.key to it.value as? String }))
        sim = SimSerial(image.raw)
        useDemo = true
        doRead()
    }

    private fun doRead() = launchBusy("Reading radio…") {
        endLive()
        val r = openRadio()
        try {
            val b = Writer.backup(r, withContacts = true, log = ::log, progress = ::onProgress)
            load(b.image, b.contacts, b.contactsStart, if (useDemo) Source.DEMO else Source.RADIO)
            lastBackup = autoBackup(b.image, b.contacts, b.contactsStart)
        } finally { r.close() }
    }

    private fun autoBackup(img: Image, ct: ByteArray?, start: Int?): String {
        val dir = File(app.filesDir, "backups").apply { mkdirs() }
        val f = File(dir, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".dm32bak")
        f.writeBytes(Transfer.makeBundle(img, ct, start))
        return f.absolutePath
    }

    // ------------------------------------------------------------------ editing
    /** Apply [block] to a copy of the document; keep the result only if the whole codeplug still validates. */
    fun edit(block: (Doc) -> Unit): Boolean {
        val cur = doc ?: return false
        val b = base ?: return false
        val copy = deepCopy(cur).obj()
        return try {
            block(copy)
            val scratch = Image(b.raw, b.meta)
            Codeplug(scratch).apply(copy)
            changedBlocks = scratch.diff(b).map { it.id }
            doc = copy
            if (liveOn) pushLive()
            true
        } catch (e: Exception) {
            notice = describe(e)
            false
        }
    }

    // ------------------------------------------------------------------ live mode
    private fun endLive() {
        val s = liveSession ?: return
        liveSession = null
        liveOn = false
        runCatching { s.close() }
    }

    fun startLive() {
        val b = base ?: return
        if (source != Source.RADIO && source != Source.DEMO) { notice = "Live mode needs data read from the radio."; return }
        if (changedBlocks.isNotEmpty()) { notice = "Write or discard your pending edits first (Review & write)."; return }
        launchBusy("Starting live mode…") {
            val r = openRadio()
            try { liveSession = LiveSession.open(r, b, log = ::log) } catch (e: Throwable) { runCatching { r.close() }; throw e }
            liveOn = true
            liveStatus = "connected: edits are written to the radio as you make them"
        }
    }

    fun stopLive() {
        viewModelScope.launch(Dispatchers.IO) { endLive(); liveStatus = "" }
    }

    /** Write the edit that was just validated. On any failure the session ends and the edit stays pending. */
    private fun pushLive() {
        val s = liveSession ?: return
        val d = doc ?: return
        val cur = base ?: return
        launchBusy("Updating radio…") {
            try {
                val work = Image(cur.raw, cur.meta)
                Codeplug(work).apply(d)
                val ids = s.push(work) { done, total -> progress = done / total.toFloat() }
                base = s.current
                changedBlocks = emptyList()
                liveStatus = if (ids.isEmpty()) "no change to write" else "wrote ${ids.size} block(s): " + ids.joinToString { "0x%02X".format(it) }
            } catch (e: Throwable) {
                endLive()
                liveStatus = "ended after an error"
                throw e
            }
        }
    }

    fun problems(): List<String> {
        val d = doc ?: return emptyList()
        val b = base ?: return emptyList()
        return try { val s = Image(b.raw, b.meta); Codeplug(s).apply(d); Codeplug(s).check() } catch (e: Exception) { listOf(describe(e)) }
    }

    fun discardEdits() { base?.let { doc = Codeplug(it).export(); changedBlocks = emptyList() } }

    // ------------------------------------------------------------------ write
    fun writeToRadio() {
        val b = base ?: return
        val d = doc ?: return
        launchBusy("Preparing write…") {
            val work = Image(b.raw, b.meta)
            Codeplug(work).apply(d)
            val changes = Writer.prepareEdits(work, b)
            val r = openRadio()
            try { Writer.writeEdits(r, changes, b, log = ::log, progress = ::onProgress) } finally { r.close() }
            unload()
            notice = "Wrote and verified ${changes.size} block(s). Power-cycle the radio to apply them, then read it again before editing further."
        }
    }

    // ------------------------------------------------------------------ share
    var shareReturn: Screen = Screen.Channels
    private var scanReturn: Screen = Screen.Home

    /** Open the QR scanner/import screen; needs loaded data to import into. */
    fun openScan(from: Screen) {
        if (doc == null) { notice = "Read the radio, open a backup or try the demo radio first (Radio tab), then scan."; return }
        scanReturn = from; screen = Screen.ShareScan
    }

    fun openShare(sel: ShareSelection, from: Screen) { shareReturn = from; screen = Screen.ShareShow(sel) }

    fun shareCodes(sel: ShareSelection): List<String> {
        val ids = sel.contacts.toSet()
        return Share.encode(Share.export(doc!!, sel.channels, sel.talkGroups, sel.zones, contactList.filter { it.dmrId in ids }), 600)
    }

    fun onScanned(text: String) {
        val t = text.trim('\r', '\n')
        if (!t.startsWith(Share.PREFIX)) { scanStatus = "That QR code is not a DM32 share."; return }
        if (t !in scanned) scanned.add(t)
        try {
            val p = Share.decode(scanned.toList())
            scanPayload = p
            scanStatus = "Ready: " + describeShare(p)
        } catch (e: PlanError) {
            scanPayload = null
            scanStatus = e.message ?: ""
            if (e.message?.startsWith("incomplete") != true) scanned.clear()
        }
    }

    fun resetScan() { scanned.clear(); scanPayload = null; scanStatus = "" }

    private fun count(p: Map<String, Any?>, k: String) = (p[k] as? List<*>)?.size ?: 0

    fun describeShare(p: Map<String, Any?>): String = listOf("ch" to "channel", "tg" to "talk group", "zn" to "zone", "ct" to "contact")
        .filter { count(p, it.first) > 0 }.joinToString(", ") { "${count(p, it.first)} ${it.second}" + if (count(p, it.first) == 1) "" else "s" }

    /** Add everything in the scanned share. Contacts are checked first so a bad share changes nothing. */
    fun importScanned(zoneName: String) {
        val p = scanPayload ?: return
        val ct = (p["ct"] as? List<*>) ?: emptyList<Any?>()
        var merged: List<Contact>? = null
        var contactReport: CsvReport? = null
        if (ct.isNotEmpty()) {
            if (!hasContacts) { notice = "This share contains contacts, but no contact list is loaded. Read the radio first."; return }
            try { Contacts.mergeShared(contactList, ct).let { merged = it.first; contactReport = it.second } }
            catch (e: PlanError) { notice = e.message; return } catch (e: ContactError) { notice = e.message; return }
        }
        var report: Share.ImportReport? = null
        val touchesConfig = count(p, "ch") + count(p, "tg") + count(p, "zn") > 0
        if (touchesConfig) {
            val ok = edit { d ->
                val r = Share.importAll(d, p)
                val z = zoneName.trim()
                if (z.isNotEmpty() && r.channels.isNotEmpty()) {
                    if ((d["zones"] as? List<*>)?.none { it.obj()["name"] == z } != false) Ops.addZone(d, z)
                    Ops.zoneAddChannels(d, z, r.channels)
                }
                report = r
            }
            if (!ok) return
        }
        if (merged != null && !editContacts { merged!! }) return
        val parts = ArrayList<String>()
        report?.let { r ->
            if (r.channels.isNotEmpty()) parts.add("${r.channels.size} channel(s)")
            if (r.talkGroupsAdded + r.talkGroupsExisting > 0) parts.add("${r.talkGroupsAdded} new talk group(s) (${r.talkGroupsExisting} already present)")
            if (r.zones.isNotEmpty()) parts.add("zone(s) " + r.zones.joinToString())
        }
        contactReport?.let { parts.add("contacts: ${it.added} added, ${it.updated} updated, ${it.unchanged} unchanged") }
        resetScan()
        screen = if (touchesConfig) Screen.Channels else Screen.Contacts
        notice = "Imported " + parts.joinToString("; ") + ". Nothing is written to the radio until you use Review & write" +
            (if (merged != null) " (and, for contacts, Write contacts)." else ".")
    }

    // ------------------------------------------------------------------ backup / restore
    fun backupRadioTo(uri: Uri) = launchBusy("Backing up radio…") {
        val r = openRadio()
        try {
            val b = Writer.backup(r, withContacts = true, log = ::log, progress = ::onProgress)
            writeUri(uri, Transfer.makeBundle(b.image, b.contacts, b.contactsStart))
            notice = "Backup saved (config + ${(b.contacts?.size ?: 0) / 4096} contacts block(s))."
        } finally { r.close() }
    }

    fun saveLoadedTo(uri: Uri) {
        val b = base ?: return
        launchBusy("Saving…") {
            writeUri(uri, Transfer.makeBundle(b, contacts, contactsStart))
            notice = "Saved the image that was read from the radio (without your unsaved edits)."
        }
    }

    private fun writeUri(uri: Uri, data: ByteArray) {
        (app.contentResolver.openOutputStream(uri, "wt") ?: throw LinkError("cannot write to that location")).use { it.write(data) }
    }

    fun openBackup(uri: Uri) = launchBusy("Opening backup…") {
        val bytes = (app.contentResolver.openInputStream(uri) ?: throw LinkError("cannot read that file")).use { it.readBytes() }
        restoreBundle = Transfer.openBundle(bytes)
        restorePlan = null
    }

    fun editBackupOffline() {
        val b = restoreBundle ?: return
        useDemo = false
        load(b.image, b.contacts, b.contactsStart, Source.FILE)
        screen = Screen.Home
    }

    fun planRestore(withContacts: Boolean) {
        val b = restoreBundle ?: return
        launchBusy("Comparing with radio…") {
            val r = openRadio()
            try { restorePlan = Writer.restore(r, b, contacts = withContacts, dryRun = true, log = ::log, progress = ::onProgress) } finally { r.close() }
        }
    }

    fun restore(withContacts: Boolean) {
        val b = restoreBundle ?: return
        launchBusy("Restoring…") {
            val r = openRadio()
            try { Writer.restore(r, b, contacts = withContacts, dryRun = false, log = ::log, progress = ::onProgress) } finally { r.close() }
            restorePlan = null; restoreBundle = null
            unload()
            notice = "Restore finished and verified. Power-cycle the radio, then read it again."
        }
    }
}
