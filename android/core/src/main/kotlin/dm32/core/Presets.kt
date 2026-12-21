package dm32.core

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

open class PresetError(msg: String) : IllegalArgumentException(msg)

/** The preset is password-protected and no password was given: unlock it first. */
class PresetLocked(msg: String = "This preset is password-protected. Unlock it first.") : PresetError(msg)

/** A password was given but it did not open the preset (or the file is damaged: the two cannot be told apart). */
class PresetWrongPassword : PresetError("wrong password, or the preset file is damaged")

/**
 * A stored radio configuration. `kind` says where it came from: scratch, backup, radio or loaded.
 * A `locked` preset is password-protected: its notes, summary, model and firmware are inside the encrypted file,
 * so they read as empty here until the preset is opened with its password (see [PresetStore.details]).
 */
class Preset(val id: String, val name: String, val notes: String, val kind: String, val created: String, val updated: String,
             val summary: String, val model: String?, val firmware: String?, val locked: Boolean = false)

/**
 * Presets kept as files in `dir`: `<id>.dm32bak` (the same bundle the backup feature writes, so a preset can be
 * restored, exported or opened like any backup) and `<id>.json` (name, notes, origin, summary). Everything here is
 * plain file work: a preset never needs a radio, so it can always be viewed, edited and saved offline.
 *
 * A preset can be given a password. Its `.dm32bak` is then the same password-protected container the backup feature
 * writes (see [Vault]), and the `.json` keeps only what is needed to list it (name, origin, dates): notes and the
 * summary move inside the encrypted file. Exporting a locked preset therefore gives a password-protected backup.
 * `kdfIterations` is the PBKDF2 cost; only tests lower it.
 */
class PresetStore(private val dir: File, private val kdfIterations: Int = Vault.ITERATIONS) {
    init { dir.mkdirs() }

    private val idRx = Regex("[0-9a-f]{12}")
    private fun bak(id: String) = File(dir, "$id.dm32bak")
    private fun meta(id: String) = File(dir, "$id.json")
    private fun checkId(id: String): String { if (!idRx.matches(id)) throw PresetError("bad preset id"); return id }
    private fun stamp(now: Instant) = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC).format(now)

    private fun cleanName(name: String, except: String? = null): String {
        val n = name.trim()
        if (n.isEmpty()) throw PresetError("a preset needs a name")
        if (n.length > 40) throw PresetError("a preset name is at most 40 characters")
        if (n.any { it.code < 32 }) throw PresetError("a preset name cannot contain control characters")
        if (list().any { it.id != except && it.name.equals(n, ignoreCase = true) }) throw PresetError("there is already a preset called '$n'")
        return n
    }

    private fun writeAtomic(f: File, data: ByteArray) {
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw PresetError("cannot write ${f.name}") }
    }

    /** "12 channels · 3 zones · …" for a configuration; shown on the preset's card. */
    fun summarize(img: Image, contacts: ByteArray?): String {
        val d = Codeplug(img).export()
        fun n(k: String) = (d[k] as? List<*>)?.size ?: 0
        val c = contacts?.let { runCatching { Contacts.countOf(it) }.getOrNull() }
        return "${n("channels")} channels · ${n("zones")} zones · ${n("talk_groups")} talk groups" + (c?.let { " · $it contacts" } ?: "")
    }

    private fun writeMeta(id: String, name: String, notes: String, kind: String, created: String, updated: String, img: Image, contacts: ByteArray?, locked: Boolean) {
        val m = linkedMapOf<String, Any?>("name" to name, "kind" to kind, "created" to created, "updated" to updated)
        if (locked) m["locked"] = true
        else { m["notes"] = notes; m["summary"] = summarize(img, contacts); m["model"] = img.meta["model"]; m["firmware"] = img.meta["firmware"] }
        writeAtomic(meta(id), Json.write(m, indent = 1).toByteArray())
    }

    /** The bundle bytes to store: plain, or (with a password) encrypted with the notes and summary sealed inside. */
    private fun seal(img: Image, contacts: ByteArray?, contactsStart: Int?, now: Instant, password: String?, notes: String): ByteArray {
        if (password == null) return Transfer.makeBundle(img, contacts, contactsStart, now)
        val extra = linkedMapOf<String, Any?>("notes" to notes, "summary" to summarize(img, contacts))
        return try { Vault.encrypt(Transfer.makeBundle(img, contacts, contactsStart, now, extra), password, kdfIterations) }
        catch (e: VaultError) { throw PresetError(e.message ?: "cannot protect the preset") }
    }

    /** Read a preset's bundle, decrypting it with `password` when it is locked. */
    private fun open(id: String, password: String?): Transfer.Bundle {
        val f = bak(id)
        if (!f.exists()) throw PresetError("no such preset")
        var data = f.readBytes()
        if (Vault.isEncrypted(data)) {
            if (password == null) throw PresetLocked()
            data = try { Vault.decrypt(data, password) }
            catch (e: VaultError) { throw if (e.message?.startsWith("wrong password") == true) PresetWrongPassword() else PresetError(e.message ?: "cannot open the preset") }
        }
        return Transfer.openBundle(data)
    }

    private fun sealedInfo(b: Transfer.Bundle): Pair<String, String> {
        val x = b.manifest["preset"] as? Map<*, *>
        return ((x?.get("notes") as? String) ?: "") to ((x?.get("summary") as? String) ?: "")
    }

    fun list(): List<Preset> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
        val id = f.name.removeSuffix(".json")
        if (!idRx.matches(id) || !bak(id).exists()) return@mapNotNull null
        runCatching {
            val m = Json.parse(f.readText()).obj()
            Preset(id, m["name"] as String, (m["notes"] as? String) ?: "", (m["kind"] as? String) ?: "loaded", (m["created"] as? String) ?: "",
                (m["updated"] as? String) ?: "", (m["summary"] as? String) ?: "", m["model"] as? String, m["firmware"] as? String, m["locked"] == true)
        }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun get(id: String): Preset = list().firstOrNull { it.id == checkId(id) } ?: throw PresetError("no such preset")

    fun isLocked(id: String): Boolean = get(id).locked

    /** The preset with its notes, summary, model and firmware filled in; for a locked one this needs the password. */
    fun details(id: String, password: String? = null): Preset {
        val p = get(id)
        if (!p.locked) return p
        val b = open(id, password)
        val (notes, summary) = sealedInfo(b)
        return Preset(p.id, p.name, notes, p.kind, p.created, p.updated, summary, b.manifest["model"] as? String, b.manifest["firmware"] as? String, true)
    }

    fun create(name: String, kind: String, img: Image, contacts: ByteArray?, contactsStart: Int?, notes: String = "", now: Instant = Instant.now(), password: String? = null): Preset {
        val n = cleanName(name)
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        writeAtomic(bak(id), seal(img, contacts, contactsStart, now, password, notes))
        writeMeta(id, n, notes, kind, stamp(now), stamp(now), img, contacts, password != null)
        return get(id)
    }

    /** The preset's backup file as stored, for exporting: password-protected when the preset is locked. */
    fun bytes(id: String): ByteArray {
        checkId(id)
        val f = bak(id)
        if (!f.exists()) throw PresetError("no such preset")
        return f.readBytes()
    }

    fun load(id: String, password: String? = null): Transfer.Bundle = open(checkId(id), password)

    /** Replace what the preset holds (name, notes and origin are kept; `kind` may change to record the new source). A locked preset stays locked and needs its password. */
    fun updateContents(id: String, img: Image, contacts: ByteArray?, contactsStart: Int?, kind: String? = null, now: Instant = Instant.now(), password: String? = null): Preset {
        val p = get(id)
        val notes = if (p.locked) details(id, password).notes else p.notes      // also proves the password before anything is overwritten
        writeAtomic(bak(id), seal(img, contacts, contactsStart, now, if (p.locked) password else null, notes))
        writeMeta(id, p.name, notes, kind ?: p.kind, p.created, stamp(now), img, contacts, p.locked)
        return get(id)
    }

    fun rename(id: String, name: String, notes: String, password: String? = null): Preset {
        val p = get(id)
        val n = cleanName(name, except = id)
        val b = open(id, if (p.locked) password else null)
        if (p.locked && notes != sealedInfo(b).first)
            writeAtomic(bak(id), seal(b.image, b.contacts, b.contactsStart, Instant.now(), password, notes))
        writeMeta(id, n, notes, p.kind, p.created, p.updated, b.image, b.contacts, p.locked)
        return get(id)
    }

    /** A copy with a new name. A locked preset's copy is locked with the same password. */
    fun duplicate(id: String, newName: String, now: Instant = Instant.now(), password: String? = null): Preset {
        val p = get(id)
        val b = open(id, if (p.locked) password else null)
        val notes = if (p.locked) sealedInfo(b).first else p.notes
        return create(newName, p.kind, b.image, b.contacts, b.contactsStart, notes, now, if (p.locked) password else null)
    }

    /**
     * Lock, unlock or change the password. `current` is needed when the preset is locked; `new` null removes the
     * password. The preset's contents, name, notes and origin are kept.
     */
    fun setPassword(id: String, current: String?, new: String?, now: Instant = Instant.now()): Preset {
        val p = get(id)
        val b = open(id, if (p.locked) current else null)
        val notes = if (p.locked) sealedInfo(b).first else p.notes
        writeAtomic(bak(id), seal(b.image, b.contacts, b.contactsStart, now, new, notes))
        writeMeta(id, p.name, notes, p.kind, p.created, p.updated, b.image, b.contacts, new != null)
        return get(id)
    }

    fun delete(id: String) {
        checkId(id)
        bak(id).delete(); meta(id).delete()
    }
}

/** Building presets and applying them to loaded data. Pure functions over codeplug documents. */
object PresetOps {
    /** The sections that make up a channel plan: they reference each other, so they travel together. */
    val PLAN = listOf("channels", "zones", "scan_lists", "talk_groups", "rx_groups")

    private fun copy(v: Any?): Any? = when (v) {
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> v.forEach { (k, x) -> m[k as String] = copy(x) } }
        is List<*> -> ArrayList<Any?>(v.map { copy(it) })
        else -> v
    }

    /** An empty configuration built from any valid image: no channels, zones, scan lists, talk groups or RX groups. */
    fun blank(template: Image): Image {
        val img = Image(template.raw, HashMap(template.meta))
        val cp = Codeplug(img)
        val d = cp.export()
        for (k in PLAN) d[k] = ArrayList<Any?>()
        setReportChannels(d, null)
        cp.apply(d)
        img.meta.remove("created")
        return img
    }

    /** APRS report channels are channel numbers, so they belong to the channel plan: they travel with it, and are cleared when it is. */
    private fun setReportChannels(doc: Doc, from: Map<*, *>?) {
        @Suppress("UNCHECKED_CAST")
        val a = doc["aprs"] as? MutableMap<String, Any?> ?: return
        a["report_channels"] = ArrayList<Any?>((from?.get("report_channels") as? List<*>) ?: List(Codeplug.AP_REPORTS) { 0 })
    }

    fun blankContacts(): ByteArray = ByteArray(Contacts.PAGE) { 0xFF.toByte() }

    /**
     * Replace the channel plan in `target` with the one in `preset`. The target radio keeps its own radio IDs:
     * a channel's radio-ID choice is kept only if the target has that many IDs, otherwise it falls back to the first.
     */
    fun applyPlan(target: Doc, preset: Doc) {
        for (k in PLAN) target[k] = copy(preset[k] ?: ArrayList<Any?>())
        setReportChannels(target, copy(preset["aprs"]) as? Map<*, *>)
        val ids = (target["radio_ids"] as? List<*>)?.size ?: 0
        for (c in target["channels"].arr()) {
            val m = c.obj()
            val v = asInt(m["radio_id_index"])
            if (m.containsKey("radio_id_index") && (v == null || v >= ids)) m["radio_id_index"] = 0
        }
    }

    fun applySettings(target: Doc, preset: Doc) { target["settings"] = copy(preset["settings"]) }

    /** What applying would replace, for a confirmation message. */
    fun describe(doc: Doc): String {
        fun n(k: String) = (doc[k] as? List<*>)?.size ?: 0
        return "${n("channels")} channels, ${n("zones")} zones, ${n("talk_groups")} talk groups, ${n("scan_lists")} scan lists"
    }
}
