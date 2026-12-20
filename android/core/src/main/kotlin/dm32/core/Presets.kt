package dm32.core

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

class PresetError(msg: String) : IllegalArgumentException(msg)

/** A stored radio configuration. `kind` says where it came from: scratch, backup, radio or loaded. */
class Preset(val id: String, val name: String, val notes: String, val kind: String, val created: String, val updated: String,
             val summary: String, val model: String?, val firmware: String?)

/**
 * Presets kept as files in `dir`: `<id>.dm32bak` (the same bundle the backup feature writes, so a preset can be
 * restored, exported or opened like any backup) and `<id>.json` (name, notes, origin, summary). Everything here is
 * plain file work: a preset never needs a radio, so it can always be viewed, edited and saved offline.
 */
class PresetStore(private val dir: File) {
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

    private fun summarize(img: Image, contacts: ByteArray?): String {
        val d = Codeplug(img).export()
        fun n(k: String) = (d[k] as? List<*>)?.size ?: 0
        val c = contacts?.let { runCatching { Contacts.countOf(it) }.getOrNull() }
        return "${n("channels")} channels · ${n("zones")} zones · ${n("talk_groups")} talk groups" + (c?.let { " · $it contacts" } ?: "")
    }

    private fun writeMeta(id: String, name: String, notes: String, kind: String, created: String, updated: String, img: Image, contacts: ByteArray?) {
        val m = linkedMapOf<String, Any?>("name" to name, "notes" to notes, "kind" to kind, "created" to created, "updated" to updated,
            "summary" to summarize(img, contacts), "model" to img.meta["model"], "firmware" to img.meta["firmware"])
        writeAtomic(meta(id), Json.write(m, indent = 1).toByteArray())
    }

    fun list(): List<Preset> = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
        val id = f.name.removeSuffix(".json")
        if (!idRx.matches(id) || !bak(id).exists()) return@mapNotNull null
        runCatching {
            val m = Json.parse(f.readText()).obj()
            Preset(id, m["name"] as String, (m["notes"] as? String) ?: "", (m["kind"] as? String) ?: "loaded", (m["created"] as? String) ?: "",
                (m["updated"] as? String) ?: "", (m["summary"] as? String) ?: "", m["model"] as? String, m["firmware"] as? String)
        }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun get(id: String): Preset = list().firstOrNull { it.id == checkId(id) } ?: throw PresetError("no such preset")

    fun create(name: String, kind: String, img: Image, contacts: ByteArray?, contactsStart: Int?, notes: String = "", now: Instant = Instant.now()): Preset {
        val n = cleanName(name)
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        writeAtomic(bak(id), Transfer.makeBundle(img, contacts, contactsStart, now))
        writeMeta(id, n, notes, kind, stamp(now), stamp(now), img, contacts)
        return get(id)
    }

    /** The preset's backup file as stored, for exporting. */
    fun bytes(id: String): ByteArray {
        checkId(id)
        val f = bak(id)
        if (!f.exists()) throw PresetError("no such preset")
        return f.readBytes()
    }

    fun load(id: String): Transfer.Bundle {
        checkId(id)
        val f = bak(id)
        if (!f.exists()) throw PresetError("no such preset")
        return Transfer.openBundle(f.readBytes())
    }

    /** Replace what the preset holds (name, notes and origin are kept; `kind` may change to record the new source). */
    fun updateContents(id: String, img: Image, contacts: ByteArray?, contactsStart: Int?, kind: String? = null, now: Instant = Instant.now()): Preset {
        val p = get(id)
        writeAtomic(bak(id), Transfer.makeBundle(img, contacts, contactsStart, now))
        writeMeta(id, p.name, p.notes, kind ?: p.kind, p.created, stamp(now), img, contacts)
        return get(id)
    }

    fun rename(id: String, name: String, notes: String): Preset {
        val p = get(id)
        val n = cleanName(name, except = id)
        val b = load(id)
        writeMeta(id, n, notes, p.kind, p.created, p.updated, b.image, b.contacts)
        return get(id)
    }

    fun duplicate(id: String, newName: String, now: Instant = Instant.now()): Preset {
        val p = get(id)
        val b = load(id)
        return create(newName, p.kind, b.image, b.contacts, b.contactsStart, p.notes, now)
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
        cp.apply(d)
        img.meta.remove("created")
        return img
    }

    fun blankContacts(): ByteArray = ByteArray(Contacts.PAGE) { 0xFF.toByte() }

    /**
     * Replace the channel plan in `target` with the one in `preset`. The target radio keeps its own radio IDs:
     * a channel's radio-ID choice is kept only if the target has that many IDs, otherwise it falls back to the first.
     */
    fun applyPlan(target: Doc, preset: Doc) {
        for (k in PLAN) target[k] = copy(preset[k] ?: ArrayList<Any?>())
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
