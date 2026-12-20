package dm32.app

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dm32.core.Bands
import dm32.core.Codeplug
import dm32.core.Contact
import dm32.core.ContactError
import dm32.core.Contacts
import dm32.core.Diff
import dm32.core.DiffResult
import dm32.core.Preset
import dm32.core.PresetError
import dm32.core.PresetWrongPassword
import dm32.core.PresetOps
import dm32.core.PresetStore
import dm32.core.Revert
import dm32.core.Splash
import dm32.core.CsvReport
import dm32.core.CsvLists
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
import dm32.core.Vault
import dm32.core.VaultError
import dm32.core.Writer
import dm32.core.arr
import dm32.core.obj
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    data class ZoneEdit(val number: Int) : Screen
    object Settings : Screen
    data class ShareShow(val sel: ShareSelection) : Screen
    object ShareScan : Screen
    object Backup : Screen
    object Write : Screen
    object Contacts : Screen
    object QuickMessages : Screen
    object Presets : Screen
    data class PresetDetail(val id: String) : Screen
    object Compare : Screen
    object Splash : Screen
}

enum class Source { NONE, RADIO, DEMO, FILE, PRESET }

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
    /** Channel-list groups (zones) the user has opened; everything starts collapsed. */
    val expandedGroups = mutableStateListOf<String>()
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
            is Screen.PresetDetail -> Screen.Presets
            Screen.Compare -> compareReturn
            is Screen.ZoneEdit -> Screen.Channels
            Screen.Contacts, Screen.QuickMessages -> Screen.TalkGroups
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
            try { block() } catch (e: Cancelled) { /* the user backed out of a password prompt */ } catch (e: Throwable) { notice = describe(e) } finally { busy = null; progress = null; backupPassword = null }
        }
    }

    // ---- password-protected backups: a prompt a background task can wait on, unlock after reading, seal before saving
    class PasswordPrompt(val title: String, val body: String, val confirm: Boolean, val result: CompletableDeferred<String?>)
    class Cancelled : Exception("cancelled")
    var passwordPrompt by mutableStateOf<PasswordPrompt?>(null)
    private var backupPassword: String? = null     // chosen by protectThen, used once by the next save, then dropped

    private suspend fun askPassword(title: String, body: String, confirm: Boolean = false): String? {
        val d = CompletableDeferred<String?>()
        passwordPrompt = PasswordPrompt(title, body, confirm, d)
        return try { d.await() } finally { passwordPrompt = null }
    }

    fun answerPassword(pw: String?) { passwordPrompt?.result?.complete(pw) }

    /** The bytes of a backup, decrypted when it is password-protected (asks again after a wrong password). */
    private suspend fun unlock(data: ByteArray): ByteArray {
        if (!Vault.isEncrypted(data)) return data
        var note = ""
        while (true) {
            val pw = askPassword("Password-protected backup", "${note}Enter the password for this backup.") ?: throw Cancelled()
            try { return Vault.decrypt(data, pw) }
            catch (e: VaultError) { if (e.message?.startsWith("wrong password") == true) { note = "That password did not work. "; continue }; throw e }
        }
    }

    /** Before a save: when `protect` is on, ask for a new password first, then run `then` (which opens the file picker). */
    fun protectThen(protect: Boolean, then: () -> Unit) {
        backupPassword = null
        if (!protect) { then(); return }
        viewModelScope.launch {
            val pw = askPassword("Protect this backup", "Choose a password of at least ${Vault.MIN_PASSWORD} characters. There is no way to recover the backup if you forget it, and it is not stored anywhere.", true)
            if (pw != null) { backupPassword = pw; then() }
        }
    }

    fun dropBackupPassword() { backupPassword = null }

    /** Encrypt `data` with the password chosen for this save, if one was; the password is used once and forgotten. */
    private fun seal(data: ByteArray): ByteArray { val pw = backupPassword; backupPassword = null; return if (pw == null) data else Vault.encrypt(data, pw) }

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
        if (src != Source.PRESET) editingPresetId = null
        scanned.clear(); scanPayload = null; scanStatus = ""
    }

    private fun unload() {
        endLive()
        screen = Screen.Home                           // leave the data screens before their data disappears
        base = null; doc = null; changedBlocks = emptyList(); source = Source.NONE
        contacts = null; contactsBase = null; csvPreview = null; editingPresetId = null; expandedGroups.clear(); refreshContacts()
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

    // ---- channel and zone lists as CSV (vendor column names); import is checked on a copy before anything changes
    class ListsCsvPlan(val zones: Boolean, val replace: Boolean, val text: String, val report: Map<String, Any?>)
    /** Advisory band profile id for the Channels screen ("" = off). Kept for this session only. */
    var bandProfile by mutableStateOf("")
    var bandPickerOpen by mutableStateOf(false)
    var listsCsvOpen by mutableStateOf(false)
    var listsCsvPlan by mutableStateOf<ListsCsvPlan?>(null)

    private fun runListsCsv(d: Doc, zones: Boolean, text: String, replace: Boolean) =
        if (zones) CsvLists.zonesFromCsv(d, text, replace) else CsvLists.channelsFromCsv(d, text, replace)

    fun previewListsCsv(uri: Uri, zones: Boolean, replace: Boolean) = launchBusy("Reading CSV…") {
        val cur = doc ?: throw PlanError("no data is loaded")
        val input = app.contentResolver.openInputStream(uri) ?: throw LinkError("cannot read that file")
        val bytes = input.use { s ->
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); var total = 0
            while (true) { val n = s.read(buf); if (n < 0) break; total += n; if (total > 32 * 1024 * 1024) throw PlanError("that CSV is larger than 32 MB"); out.write(buf, 0, n) }
            out.toByteArray()
        }
        val text = String(bytes, Charsets.UTF_8)
        val report = runListsCsv(deepCopy(cur).obj(), zones, text, replace)
        listsCsvPlan = ListsCsvPlan(zones, replace, text, report)
    }

    fun applyListsCsv() {
        val p = listsCsvPlan ?: return
        listsCsvPlan = null; listsCsvOpen = false
        if (edit { runListsCsv(it, p.zones, p.text, p.replace) }) notice = "Imported ${if (p.zones) "zones" else "channels"}: ${p.report["added"]} added, ${p.report["updated"]} updated."
    }

    fun exportListsCsv(uri: Uri, zones: Boolean) = launchBusy("Saving CSV…") {
        val d = doc ?: throw PlanError("no data is loaded")
        writeUri(uri, (if (zones) CsvLists.zonesToCsv(d) else CsvLists.channelsToCsv(d)).toByteArray(Charsets.UTF_8))
        notice = "Saved the ${if (zones) "zones" else "channels"} as CSV."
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

    // ------------------------------------------------------------------ presets, offline saving, comparing
    val presetStore = PresetStore(File(app.filesDir, "presets"))
    var presets by mutableStateOf<List<Preset>>(emptyList())
    var editingPresetId by mutableStateOf<String?>(null)
    var comparison by mutableStateOf<Comparison?>(null)
    private var compareReturn: Screen = Screen.Home
    class Comparison(val left: String, val result: DiffResult, val ref: Doc, val refContacts: List<Contact>?)

    init { refreshPresets() }

    fun refreshPresets() { presets = runCatching { presetStore.list() }.getOrDefault(emptyList()) }

    private fun attempt(block: () -> Unit): Boolean = try { block(); true } catch (e: Exception) { notice = describe(e); false }

    fun hasPendingEdits() = changedBlocks.isNotEmpty() || contactBlocksChanged > 0

    private fun kindOfSource() = when (source) { Source.RADIO -> "radio"; Source.FILE -> "backup"; Source.PRESET -> "edited"; Source.DEMO -> "demo"; else -> "loaded" }

    /** The loaded data with the edits applied, as a storable image. No radio is involved. */
    private fun workingImage(): Image {
        val b = base ?: throw PresetError("no data is loaded")
        val d = doc ?: throw PresetError("no data is loaded")
        val img = Image(b.raw, b.meta)
        Codeplug(img).apply(d)
        val probs = Codeplug(img).check()
        if (probs.isNotEmpty()) throw PresetError("fix these first: " + probs.take(3).joinToString("; "))
        if (img.newPages.isNotEmpty()) throw PresetError("these edits need blocks this image does not have yet, so they can only be written to a radio")
        return img
    }

    private fun markSaved(img: Image) {
        val fresh = Image(img.raw, HashMap(img.meta))
        base = fresh; doc = Codeplug(fresh).export(); changedBlocks = emptyList()
        contactsBase = contacts; refreshContacts()
    }

    private fun templateImage(): Image {
        val raw = app.assets.open("synthetic.img").use { it.readBytes() }
        val meta = Json.parse(app.assets.open("manifest.json").use { String(it.readBytes()) }).obj()
        return Image(raw, HashMap(meta.entries.associate { it.key to it.value as? String }))
    }

    private fun readCapped(uri: Uri, cap: Int = 64 * 1024 * 1024): ByteArray {
        val input = app.contentResolver.openInputStream(uri) ?: throw LinkError("cannot read that file")
        return input.use { s ->
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); var total = 0
            while (true) { val n = s.read(buf); if (n < 0) break; total += n; if (total > cap) throw PresetError("that file is too large"); out.write(buf, 0, n) }
            out.toByteArray()
        }
    }

    // --- offline saving
    fun saveWorkingAs(uri: Uri) = launchBusy("Saving…") {
        val img = workingImage()
        val lock = backupPassword != null
        writeUri(uri, seal(Transfer.makeBundle(img, contacts, contactsStart)))
        notice = "Saved a ${if (lock) "password-protected " else ""}backup file with your edits (${changedBlocks.size} config block(s), ${contactBlocksChanged} contact block(s) changed)."
    }

    // --- locked presets: the password and the opened contents stay in memory for this session only (until Lock or the app closes)
    private class Unlocked(val password: String, val bundle: Transfer.Bundle, val notes: String, val summary: String)
    private val unlockedPresets = mutableStateMapOf<String, Unlocked>()

    fun presetUnlocked(id: String) = unlockedPresets.containsKey(id)
    fun presetNotes(p: Preset): String = unlockedPresets[p.id]?.notes ?: p.notes
    fun presetSummary(p: Preset): String = if (p.locked) (unlockedPresets[p.id]?.summary ?: "") else p.summary
    private fun isLockedPreset(id: String) = presets.firstOrNull { it.id == id }?.locked == true
    private fun presetPassword(id: String): String? = unlockedPresets[id]?.password
    /** The preset's contents: from memory when it is unlocked, otherwise from its file (which fails for a locked preset: unlock it first). */
    private fun presetBundle(id: String): Transfer.Bundle = unlockedPresets[id]?.bundle ?: presetStore.load(id)

    /** Run `block`; password work is slow on a phone, so a locked preset's runs in the background with a progress dialog. */
    private fun heavy(locked: Boolean, title: String, block: () -> Unit): Boolean = if (locked) { launchBusy(title) { block() }; true } else attempt(block)

    private fun rememberUnlocked(id: String, password: String?, img: Image, ct: ByteArray?, start: Int?, notes: String) {
        if (password == null) return
        unlockedPresets[id] = Unlocked(password, Transfer.Bundle(emptyMap(), img, ct, start), notes, presetStore.summarize(img, ct))
    }

    private fun refreshUnlocked(id: String, img: Image, ct: ByteArray?, start: Int?) {
        val u = unlockedPresets[id] ?: return
        unlockedPresets[id] = Unlocked(u.password, Transfer.Bundle(u.bundle.manifest, img, ct, start), u.notes, presetStore.summarize(img, ct))
    }

    /** Ask for a preset's password if it is locked and not open yet, then run `then`. A wrong password asks again. */
    fun unlockThen(id: String, then: () -> Unit) {
        val p = presets.firstOrNull { it.id == id } ?: return
        if (!p.locked || unlockedPresets.containsKey(id)) { then(); return }
        viewModelScope.launch {
            var note = ""
            while (true) {
                val pw = askPassword("Locked preset", "${note}Enter the password for '${p.name}'.") ?: return@launch
                busy = "Unlocking…"
                val r = withContext(Dispatchers.IO) { runCatching { presetStore.load(id, pw) } }
                busy = null
                val b = r.getOrNull()
                if (b != null) {
                    val x = b.manifest["preset"] as? Map<*, *>
                    unlockedPresets[id] = Unlocked(pw, b, (x?.get("notes") as? String) ?: "", (x?.get("summary") as? String) ?: "")
                    then(); return@launch
                }
                val e = r.exceptionOrNull()
                if (e is PresetWrongPassword) { note = "That password did not work. "; continue }
                notice = describe(e ?: PresetError("cannot open the preset")); return@launch
            }
        }
    }

    /** Forget a preset's password and contents; it asks for the password again next time. */
    fun lockPreset(id: String) {
        if (editingPresetId == id) { notice = "Close this preset first (save or discard your edits)."; return }
        unlockedPresets.remove(id)
        val s = screen
        if (s is Screen.PresetDetail && s.id == id) screen = Screen.Presets
    }

    /** Ask for a NEW password (twice), then run `then` with it. */
    fun chooseNewPassword(title: String = "Protect this preset", then: (String) -> Unit) {
        viewModelScope.launch {
            val pw = askPassword(title, "Choose a password of at least ${Vault.MIN_PASSWORD} characters. There is no way to recover the preset if you forget it, and it is not stored anywhere. Exporting it gives a password-protected backup.", true) ?: return@launch
            then(pw)
        }
    }

    /** Lock a preset with a password, change its password, or (with null) remove it. */
    fun setPresetPassword(id: String, new: String?) = heavy(true, "Encrypting…") {
        val b = presetBundle(id)
        val u = unlockedPresets[id]
        val before = presets.firstOrNull { it.id == id } ?: throw PresetError("no such preset")
        val notes = u?.notes ?: before.notes
        presetStore.setPassword(id, presetPassword(id), new)
        if (new == null) unlockedPresets.remove(id) else rememberUnlocked(id, new, b.image, b.contacts, b.contactsStart, notes)
        refreshPresets()
        notice = if (new == null) "Removed the password. '${before.name}' is no longer protected." else "'${before.name}' is protected with the new password."
    }

    // --- creating presets (with a password, the preset is locked and stays open for this session)
    fun createPresetScratch(name: String, notes: String, password: String? = null) = heavy(password != null, "Encrypting…") {
        val img = PresetOps.blank(templateImage()); val ct = PresetOps.blankContacts()
        val p = presetStore.create(name, "scratch", img, ct, 0x278000, notes, password = password)
        rememberUnlocked(p.id, password, img, ct, 0x278000, notes)
        refreshPresets(); notice = "Created the empty ${if (password != null) "password-protected " else ""}preset '${name.trim()}'. Open it with Edit to build it up, no radio needed."
    }

    fun savePresetFromLoaded(name: String, notes: String, password: String? = null) = heavy(password != null, "Encrypting…") {
        val img = workingImage()
        val p = presetStore.create(name, kindOfSource(), img, contacts, contactsStart, notes, password = password)
        rememberUnlocked(p.id, password, img, contacts, contactsStart, notes)
        refreshPresets(); notice = "Saved '${name.trim()}' from the data loaded now."
    }

    fun createPresetFromBackup(uri: Uri, name: String, notes: String, password: String? = null) = launchBusy("Reading backup…") {
        val b = Transfer.openBundle(unlock(readCapped(uri)))
        val p = presetStore.create(name, "backup", b.image, b.contacts, b.contactsStart, notes, password = password)
        rememberUnlocked(p.id, password, b.image, b.contacts, b.contactsStart, notes)
        refreshPresets(); notice = "Created '${name.trim()}' from the backup."
    }

    fun createPresetFromRadio(name: String, notes: String, password: String? = null) {
        if (liveOn) { notice = "Switch live update mode off first: reading uses its own connection."; return }
        launchBusy("Reading radio…") {
            val r = openRadio()
            val b = try { Writer.backup(r, withContacts = true, log = ::log, progress = ::onProgress) } finally { r.close() }
            val p = presetStore.create(name, "radio", b.image, b.contacts, b.contactsStart, notes, password = password)
            rememberUnlocked(p.id, password, b.image, b.contacts, b.contactsStart, notes)
            refreshPresets(); notice = "Created '${name.trim()}' from the live radio."
        }
    }

    // --- editing a preset offline
    fun openPreset(id: String) = attempt {
        val b = presetBundle(id)
        load(b.image, b.contacts, b.contactsStart, Source.PRESET)
        editingPresetId = id
        screen = Screen.Home
    }

    fun saveEditedPreset() = heavy(editingPresetId?.let { isLockedPreset(it) } == true, "Encrypting…") {
        val id = editingPresetId ?: throw PresetError("no preset is open")
        val img = workingImage()
        val p = presetStore.updateContents(id, img, contacts, contactsStart, password = presetPassword(id))
        refreshUnlocked(id, img, contacts, contactsStart)
        markSaved(img); refreshPresets()
        notice = "Saved '${p.name}'."
    }

    fun closePreset() { unload() }

    /** Forget everything loaded in the app (data, edits, contacts, comparison). The radio, presets and backups are untouched. */
    fun clearLoaded() {
        unload()
        comparison = null
        lastBackup = null
        notice = "Cleared the loaded config."
    }

    // --- updating, renaming, applying
    fun updatePresetFromLoaded(id: String) = heavy(isLockedPreset(id), "Encrypting…") {
        val img = workingImage()
        presetStore.updateContents(id, img, contacts, contactsStart, kind = kindOfSource(), password = presetPassword(id))
        refreshUnlocked(id, img, contacts, contactsStart)
        refreshPresets(); notice = "Updated the preset from the data loaded now."
    }

    fun updatePresetFromBackup(id: String, uri: Uri) = launchBusy("Reading backup…") {
        val b = Transfer.openBundle(unlock(readCapped(uri)))
        presetStore.updateContents(id, b.image, b.contacts, b.contactsStart, kind = "backup", password = presetPassword(id))
        refreshUnlocked(id, b.image, b.contacts, b.contactsStart)
        refreshPresets(); notice = "Updated the preset from the backup."
    }

    fun updatePresetFromRadio(id: String) {
        if (liveOn) { notice = "Switch live update mode off first: reading uses its own connection."; return }
        launchBusy("Reading radio…") {
            val r = openRadio()
            val b = try { Writer.backup(r, withContacts = true, log = ::log, progress = ::onProgress) } finally { r.close() }
            presetStore.updateContents(id, b.image, b.contacts, b.contactsStart, kind = "radio", password = presetPassword(id))
            refreshUnlocked(id, b.image, b.contacts, b.contactsStart)
            refreshPresets(); notice = "Updated the preset from the live radio."
        }
    }

    fun renamePreset(id: String, name: String, notes: String) = heavy(isLockedPreset(id), "Encrypting…") {
        presetStore.rename(id, name, notes, presetPassword(id))
        unlockedPresets[id]?.let { unlockedPresets[id] = Unlocked(it.password, it.bundle, notes, it.summary) }
        refreshPresets()
    }

    fun duplicatePreset(id: String, name: String) = heavy(isLockedPreset(id), "Encrypting…") { presetStore.duplicate(id, name, password = presetPassword(id)); refreshPresets() }

    fun deletePreset(id: String) {
        if (editingPresetId == id) unload()
        unlockedPresets.remove(id)
        presetStore.delete(id); refreshPresets()
        if (screen is Screen.PresetDetail) screen = Screen.Presets
    }

    fun exportPreset(id: String, uri: Uri) = launchBusy("Saving…") { writeUri(uri, presetStore.bytes(id)); notice = "Exported the preset as a backup file." }

    /** Replace parts of the loaded data with the preset's. Nothing is written to a radio by this. */
    fun applyPreset(id: String, plan: Boolean, settings: Boolean, withContacts: Boolean): Boolean {
        if (doc == null) { notice = "Load some data first (read the radio, open a backup or a preset)."; return false }
        val b = try { presetBundle(id) } catch (e: Exception) { notice = describe(e); return false }
        val pd = Codeplug(b.image).export()
        val newContacts: List<Contact>? = if (!withContacts) null else {
            if (!hasContacts) { notice = "No contact list is loaded to replace."; return false }
            val raw = b.contacts ?: run { notice = "This preset has no contacts."; return false }
            try { Contacts.decode(raw) } catch (e: ContactError) { notice = e.message; return false }
        }
        if ((plan || settings) && !edit { d -> if (plan) PresetOps.applyPlan(d, pd); if (settings) PresetOps.applySettings(d, pd) }) return false
        if (newContacts != null && !editContacts { newContacts }) return false
        return true
    }

    // --- comparing
    private fun finishCompare(label: String, img: Image, ct: ByteArray?, from: Screen) {
        val d = doc ?: return
        val left = Codeplug(img).export()
        val lc = ct?.let { runCatching { Contacts.decode(it) }.getOrNull() }
        comparison = Comparison(label, Diff.all(left, d, lc, if (hasContacts && contactsError == null) contactList else null), left, lc)
        compareReturn = from
        screen = Screen.Compare
    }

    // --- pending edits shown in the lists, and undoing them
    private var baseDocCache: Pair<Image, Doc>? = null
    private var baseContactsCache: Pair<ByteArray, List<Contact>>? = null

    /** The data as it was loaded (or last saved), for showing what has been edited since. */
    fun baseDoc(): Doc? {
        val b = base ?: return null
        baseDocCache?.let { if (it.first === b) return it.second }
        return Codeplug(b).export().also { baseDocCache = b to it }
    }

    fun baseContacts(): List<Contact>? {
        val raw = contactsBase ?: return null
        baseContactsCache?.let { if (it.first === raw) return it.second }
        return try { Contacts.decode(raw).also { baseContactsCache = raw to it } } catch (e: ContactError) { null }
    }

    /** Differences between what is loaded and what is edited now (cheap enough to recompute on each change). */
    fun pendingDiff(): DiffResult? {
        val b = baseDoc() ?: return null
        val d = doc ?: return null
        return Diff.all(b, d, baseContacts(), if (hasContacts && contactsError == null) contactList else null)
    }

    fun undoPending(section: String, key: String): Boolean {
        if (section == "contacts") { val ref = baseContacts() ?: return false; return editContacts { Revert.contact(it, ref, key) } }
        val ref = baseDoc() ?: return false
        return edit { Revert.item(it, ref, section, key) }
    }

    /** Undo one difference shown in the compare view: make the app's item match the one it is compared with. */
    fun undoInComparison(section: String, key: String) {
        val c = comparison ?: return
        val ok = if (section == "contacts") { val ref = c.refContacts ?: return; editContacts { Revert.contact(it, ref, key) } }
                 else edit { Revert.item(it, c.ref, section, key) }
        if (ok) refreshComparison()
    }

    fun undoAllInComparison() {
        val c = comparison ?: return
        var n = 0
        if (edit { n = Revert.all(it, c.ref) }) {
            c.refContacts?.let { ref -> if (hasContacts && contactsError == null) {
                var cur = contactList
                for (i in Diff.contacts(ref, cur).items) cur = Revert.contact(cur, ref, i.key)
                if (cur != contactList) editContacts { cur }
            } }
            refreshComparison()
            notice = if (n == 0 && !hasContacts) "Nothing could be undone here." else "Undid the changes that can be undone one by one."
        }
    }

    private fun refreshComparison() {
        val c = comparison ?: return
        val d = doc ?: return
        comparison = Comparison(c.left, Diff.all(c.ref, d, c.refContacts, if (hasContacts && contactsError == null) contactList else null), c.ref, c.refContacts)
    }

    fun compareWithLastRead(from: Screen) { val b = base ?: return; finishCompare("the data as it was loaded", b, contactsBase, from) }

    fun compareWithPreset(id: String, from: Screen) { attempt { val b = presetBundle(id); finishCompare("preset '${presetStore.get(id).name}'", b.image, b.contacts, from) } }

    fun compareWithBackup(uri: Uri, from: Screen) = launchBusy("Reading backup…") {
        val b = Transfer.openBundle(unlock(readCapped(uri))); finishCompare("the backup file", b.image, b.contacts, from)
    }

    fun compareWithLiveRadio(from: Screen) {
        if (liveOn) { notice = "Live update mode is on, so the radio already matches this app: every edit is written as you make it."; return }
        launchBusy("Reading the radio…") {
            val r = openRadio()
            val b = try { Writer.backup(r, withContacts = true, log = ::log, progress = ::onProgress) } finally { r.close() }
            finishCompare("the live radio", b.image, b.contacts, from)
        }
    }

    // ------------------------------------------------------------------ start-up picture
    private val splashDir = File(app.filesDir, "splash-backups")
    var splashCurrent by mutableStateOf<ByteArray?>(null)         // the picture last read from the radio
    var splashCurrentBitmap by mutableStateOf<Bitmap?>(null)
    var splashLayout by mutableStateOf(Splash.Layout())           // how the radio's picture bytes are read and written
    var splashLayoutSure by mutableStateOf(true)
    var splashSource by mutableStateOf<Bitmap?>(null)             // the picture chosen as a replacement, before fitting
    var splashFit by mutableStateOf("cover")
    var splashNew by mutableStateOf<ByteArray?>(null)             // the replacement as it will be written
    var splashNewBitmap by mutableStateOf<Bitmap?>(null)
    var splashNewIsRaw by mutableStateOf(false)                   // a saved raw picture file: layout changes don't apply to it
    var splashBackups by mutableStateOf<List<File>>(emptyList())

    init { refreshSplashBackups() }

    fun refreshSplashBackups() { splashBackups = splashDir.listFiles { f -> f.name.endsWith(".bin") }?.sortedByDescending { it.name } ?: emptyList() }

    private fun toBitmap(raw: ByteArray, layout: Splash.Layout): Bitmap {
        val px = Splash.unpack(raw, layout)
        for (i in px.indices) px[i] = px[i] or (0xFF shl 24)
        return Bitmap.createBitmap(px, Splash.W, Splash.H, Bitmap.Config.ARGB_8888)
    }

    private fun fit(src: Bitmap, mode: String): Bitmap {
        val out = Bitmap.createBitmap(Splash.W, Splash.H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val dst = when (mode) {
            "stretch" -> RectF(0f, 0f, Splash.W.toFloat(), Splash.H.toFloat())
            else -> {
                val kw = Splash.W / src.width.toFloat(); val kh = Splash.H / src.height.toFloat()
                val k = if (mode == "cover") maxOf(kw, kh) else minOf(kw, kh)
                val w = src.width * k; val h = src.height * k
                RectF((Splash.W - w) / 2, (Splash.H - h) / 2, (Splash.W + w) / 2, (Splash.H + h) / 2)
            }
        }
        c.drawBitmap(src, null, dst, paint)
        return out
    }

    private fun rebuildSplashNew() {
        val src = splashSource ?: return
        val fitted = fit(src, splashFit)
        val px = IntArray(Splash.W * Splash.H); fitted.getPixels(px, 0, Splash.W, 0, 0, Splash.W, Splash.H)
        splashNew = Splash.pack(px, splashLayout)
        splashNewBitmap = toBitmap(splashNew!!, splashLayout)
        splashNewIsRaw = false
    }

    private fun applySplashCurrent(raw: ByteArray) {
        splashCurrent = raw
        val (le, sure) = Splash.detectEndian(raw)
        splashLayout = Splash.Layout(splashLayout.bgr, le); splashLayoutSure = sure
        splashCurrentBitmap = toBitmap(raw, splashLayout)
        if (splashNewIsRaw) splashNewBitmap = splashNew?.let { toBitmap(it, splashLayout) } else rebuildSplashNew()
    }

    fun changeSplashLayout(bgr: Boolean, littleEndian: Boolean) {
        splashLayout = Splash.Layout(bgr, littleEndian)
        splashCurrent?.let { splashCurrentBitmap = toBitmap(it, splashLayout) }
        if (splashNewIsRaw) splashNewBitmap = splashNew?.let { toBitmap(it, splashLayout) } else rebuildSplashNew()
    }

    fun changeSplashFit(mode: String) { splashFit = mode; rebuildSplashNew() }

    private fun saveSplashBackup(raw: ByteArray): File {
        splashDir.mkdirs()
        val f = File(splashDir, "splash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".bin")
        f.writeBytes(raw)
        refreshSplashBackups()
        return f
    }

    /** Read the picture (read-only) and keep a copy inside the app. */
    fun readSplash() {
        if (liveOn) { notice = "Switch live update mode off first: reading uses its own connection."; return }
        launchBusy("Reading the start-up picture…") {
            val r = openRadio()
            val raw = try { r.connect(); r.program(); Splash.read(r) { d, t -> progress = d / t.toFloat() } } finally { r.close() }
            val f = saveSplashBackup(raw)
            applySplashCurrent(raw)
            notice = "Read the start-up picture. A copy is kept in the app (${f.name})."
        }
    }

    fun saveSplashToFile(uri: Uri, asPng: Boolean) = launchBusy("Saving…") {
        val raw = splashCurrent ?: throw LinkError("read the picture first")
        if (asPng) {
            val out = java.io.ByteArrayOutputStream()
            toBitmap(raw, splashLayout).compress(Bitmap.CompressFormat.PNG, 100, out)
            writeUri(uri, out.toByteArray())
        } else writeUri(uri, raw)
        notice = "Saved the picture."
    }

    private fun decodeSampled(bytes: ByteArray): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) throw LinkError("that file is not a picture this phone can open")
        var k = 1
        while (o.outWidth / k > 2048 || o.outHeight / k > 2048) k *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = k })
            ?: throw LinkError("that file is not a picture this phone can open")
    }

    fun chooseSplashPicture(uri: Uri) = launchBusy("Opening picture…") {
        val bytes = readCapped(uri, 32 * 1024 * 1024)
        if (bytes.size == Splash.IMAGE_BYTES) {                                // a raw picture saved by this app or the CLI
            splashSource = null; splashNew = bytes; splashNewBitmap = toBitmap(bytes, splashLayout); splashNewIsRaw = true
        } else { splashSource = decodeSampled(bytes); rebuildSplashNew() }
    }

    fun useSplashBackup(f: File) {
        val bytes = f.readBytes()
        if (bytes.size != Splash.IMAGE_BYTES) { notice = "That backup file is damaged."; return }
        splashSource = null; splashNew = bytes; splashNewBitmap = toBitmap(bytes, splashLayout); splashNewIsRaw = true
        notice = "Loaded the backup as the replacement. Check the preview, then upload it."
    }

    fun deleteSplashBackup(f: File) { f.delete(); refreshSplashBackups() }

    fun uploadSplash() {
        val new = splashNew ?: return
        if (splashCurrent == null) { notice = "Read the current picture first, so it can be backed up."; return }
        if (liveOn) { notice = "Switch live update mode off first: the picture is written on its own connection."; return }
        launchBusy("Writing the start-up picture…") {
            val r = openRadio()
            try {
                r.connect(); r.program()
                val old = Splash.read(r)                                   // always back up what is there right now
                val f = saveSplashBackup(old)
                Splash.write(r, new) { d, t -> progress = d / t.toFloat() }
                applySplashCurrent(new)
                notice = "Wrote and verified the new start-up picture. Power-cycle the radio to see it. The old one is saved as ${f.name} in the app's backups."
            } finally { r.close() }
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
            val lock = backupPassword != null
            writeUri(uri, seal(Transfer.makeBundle(b.image, b.contacts, b.contactsStart)))
            notice = "${if (lock) "Password-protected backup" else "Backup"} saved (config + ${(b.contacts?.size ?: 0) / 4096} contacts block(s))."
        } finally { r.close() }
    }

    fun saveLoadedTo(uri: Uri) {
        val b = base ?: return
        launchBusy("Saving…") {
            val lock = backupPassword != null
            writeUri(uri, seal(Transfer.makeBundle(b, contacts, contactsStart)))
            notice = "Saved the image that was read from the radio${if (lock) ", password-protected," else ""} (without your unsaved edits)."
        }
    }

    private fun writeUri(uri: Uri, data: ByteArray) {
        (app.contentResolver.openOutputStream(uri, "wt") ?: throw LinkError("cannot write to that location")).use { it.write(data) }
    }

    fun openBackup(uri: Uri) = launchBusy("Opening backup…") {
        val bytes = (app.contentResolver.openInputStream(uri) ?: throw LinkError("cannot read that file")).use { it.readBytes() }
        restoreBundle = Transfer.openBundle(unlock(bytes))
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
