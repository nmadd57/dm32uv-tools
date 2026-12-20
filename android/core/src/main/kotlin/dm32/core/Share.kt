package dm32.core

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Sharing channels, talk groups, contacts and zones via QR codes (frame format "DM32:1"), see docs/share-format.md.
 *   text    := "DM32:1:" part "/" total ":" chunk          (one per QR code)
 *   payload := base45( zlib( canonical-json ) )            (chunks concatenated in order)
 *   json    := {"v":1,"ch":[channel, ...]}                                  channels only
 *            | {"v":2,"ch":[...],"tg":[...],"ct":[...],"zn":[...]}          any mix, each list optional
 * Imported data is untrusted: sizes are capped, unknown fields rejected, and the normal codeplug
 * validation still applies when the result is written.
 */
object Share {
    const val PREFIX = "DM32:1:"
    private const val B45 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
    const val MAX_CHANNELS_PER_SHARE = 64
    const val MAX_TG_PER_SHARE = 64
    const val MAX_CT_PER_SHARE = 200
    const val MAX_ZN_PER_SHARE = 16
    val CONTACT_KEYS = setOf("name", "dmr_id", "callsign", "city", "state", "country", "remark")
    const val MAX_JSON = 64 * 1024
    val STRIP = setOf("number", "radio_id_index", "scan_list", "scan_add", "encryption", "encryption_key")

    // ---------------------------------------------------------------- base45 (RFC 9285)
    fun b45encode(b: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < b.size) {
            val n = (b[i].toInt() and 0xFF) * 256 + (b[i + 1].toInt() and 0xFF)
            sb.append(B45[n % 45]).append(B45[n / 45 % 45]).append(B45[n / 2025])
            i += 2
        }
        if (b.size % 2 == 1) {
            val x = b.last().toInt() and 0xFF
            sb.append(B45[x % 45]).append(B45[x / 45])
        }
        return sb.toString()
    }

    fun b45decode(s: String): ByteArray {
        val v = IntArray(s.length) { val k = B45.indexOf(s[it]); if (k < 0) throw PlanError("invalid share data (bad character)"); k }
        val out = ByteArrayOutputStream()
        var i = 0
        while (i + 2 < v.size) {
            val n = v[i] + v[i + 1] * 45 + v[i + 2] * 2025
            if (n > 0xFFFF) throw PlanError("invalid share data")
            out.write(n shr 8); out.write(n and 0xFF)
            i += 3
        }
        when (v.size % 3) {
            2 -> {
                val n = v[v.size - 2] + v[v.size - 1] * 45
                if (n > 0xFF) throw PlanError("invalid share data")
                out.write(n)
            }
            1 -> throw PlanError("invalid share data (length)")
        }
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- export
    private fun ref(doc: Doc, sec: String, v: Any?): Map<String, Any?>? {
        if (v == null || (isInt(v) && asInt(v) == 0)) return null
        val idx = Ops.refIndex(doc, sec, v, sec)
        return ((doc[sec] as? List<*>) ?: emptyList<Any?>()).map { it.obj() }.firstOrNull { asInt(it["index"]) == idx }
    }

    fun exportChannels(doc: Doc, numbers: List<Int>): Map<String, Any?> {
        val chans = ArrayList<Any?>()
        for (n in numbers) {
            if (n !in 1..doc["channels"].arr().size) throw PlanError("no such channel $n")
            val c = LinkedHashMap(doc["channels"].arr()[n - 1].obj().filterKeys { it !in STRIP })
            val tg = ref(doc, "talk_groups", c.remove("tx_contact"))
            if (tg != null) c["tx_contact"] = linkedMapOf("name" to tg["name"], "id" to tg["id"], "type" to tg["type"])
            val rg = ref(doc, "rx_groups", c.remove("rx_group"))
            if (rg != null) c["rx_group"] = linkedMapOf("name" to rg["name"], "ids" to rg["ids"])
            chans.add(c)
        }
        return linkedMapOf("v" to 1, "ch" to chans)
    }

    /**
     * Build a share payload. `channels`: channel numbers; `talkGroups`: indexes or names; `zones`: numbers or names
     * (their channels travel with them); `contacts`: the contacts to share. Channel-only shares keep the v1 shape.
     */
    fun export(doc: Doc, channels: List<Int> = emptyList(), talkGroups: List<Any> = emptyList(), zones: List<Any> = emptyList(),
               contacts: List<Contact> = emptyList()): Map<String, Any?> {
        val numbers = channels.distinct().toMutableList()
        val zn = ArrayList<Any?>()
        for (z in zones) {
            val zz = Ops.zoneBy(doc, z)
            val members = zz["channels"].arr().map { asInt(it)!! }
            for (n in members) if (n !in numbers) numbers.add(n)
            zn.add(linkedMapOf("name" to zz["name"], "members" to members.map { numbers.indexOf(it) }))
        }
        val payload = exportChannels(doc, numbers)
        val tg = ArrayList<Any?>()
        for (ref in talkGroups.distinct()) {
            val idx = Ops.refIndex(doc, "talk_groups", ref, "talk group")
            val t = doc["talk_groups"].arr().map { it.obj() }.first { asInt(it["index"]) == idx }
            tg.add(linkedMapOf("name" to t["name"], "id" to t["id"], "type" to t["type"]))
        }
        val ct = contacts.map { c ->
            linkedMapOf<String, Any?>("name" to c.name, "dmr_id" to c.dmrId, "callsign" to c.callsign, "city" to c.city,
                "state" to c.state, "country" to c.country, "remark" to c.remark)
        }
        if (tg.isEmpty() && ct.isEmpty() && zn.isEmpty()) {
            if (payload["ch"].arr().isEmpty()) throw PlanError("nothing selected to share")
            return payload
        }
        val out = linkedMapOf<String, Any?>("v" to 2)
        for ((k, v) in listOf("ch" to payload["ch"], "tg" to tg, "ct" to ct, "zn" to zn)) if ((v as List<*>).isNotEmpty()) out[k] = v
        checkSizes(out)
        return out
    }

    private fun checkSizes(p: Map<String, Any?>) {
        fun n(k: String) = (p[k] as? List<*>)?.size ?: 0
        if (n("ch") > MAX_CHANNELS_PER_SHARE) throw PlanError("a share holds at most $MAX_CHANNELS_PER_SHARE channels")
        if (n("tg") > MAX_TG_PER_SHARE) throw PlanError("a share holds at most $MAX_TG_PER_SHARE talk groups")
        if (n("ct") > MAX_CT_PER_SHARE) throw PlanError("a share holds at most $MAX_CT_PER_SHARE contacts")
        if (n("zn") > MAX_ZN_PER_SHARE) throw PlanError("a share holds at most $MAX_ZN_PER_SHARE zones")
    }

    fun encode(payload: Map<String, Any?>, maxChunk: Int = 800): List<String> {
        val raw = Json.write(payload, sortKeys = true).toByteArray(Charsets.US_ASCII)
        val def = Deflater(9)
        def.setInput(raw); def.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!def.finished()) out.write(buf, 0, def.deflate(buf))
        def.end()
        val data = b45encode(out.toByteArray())
        // Base45 has a space in its alphabet: never end a part with one, or tools that trim text would corrupt it
        val parts = ArrayList<String>()
        var i = 0
        while (i < data.length) {
            var j = minOf(i + maxChunk, data.length)
            while (j < data.length && data[j - 1] == ' ') j++
            parts.add(data.substring(i, j))
            i = j
        }
        if (parts.isEmpty()) parts.add("")
        return parts.mapIndexed { k, p -> "$PREFIX${k + 1}/${parts.size}:$p" }
    }

    // ---------------------------------------------------------------- import
    /** Reassemble parts (any order, duplicates ok) and return the payload. */
    fun decode(strings: List<String>): Map<String, Any?> {
        val parts = HashMap<Int, String>()
        var total: Int? = null
        for (raw in strings) {
            val s = raw.trim('\r', '\n')          // not trim(): a part may legitimately end with a space
            if (!s.startsWith(PREFIX)) throw PlanError("not a DM32 share code")
            val rest = s.substring(PREFIX.length)
            val colon = rest.indexOf(':')
            if (colon < 0) throw PlanError("malformed share code")
            val kn = rest.substring(0, colon).split("/")
            val k = kn.getOrNull(0)?.toIntOrNull()
            val n = kn.getOrNull(1)?.toIntOrNull()
            if (kn.size != 2 || k == null || n == null) throw PlanError("malformed share code")
            if (k !in 1..n || n > 64 || (total != null && total != n)) throw PlanError("inconsistent share parts")
            total = n
            parts[k] = rest.substring(colon + 1)
        }
        if (total == null || parts.size != total) {
            val missing = (1..(total ?: 0)).filter { it !in parts }
            throw PlanError("incomplete share: missing part(s) $missing")
        }
        val comp = b45decode((1..total).joinToString("") { parts.getValue(it) })
        val inf = Inflater()
        val out = ByteArrayOutputStream()
        try {
            inf.setInput(comp)
            val buf = ByteArray(4096)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > MAX_JSON) throw PlanError("share data too large")
            }
            if (!inf.finished()) throw PlanError("corrupt share data")
        } catch (e: DataFormatException) {
            throw PlanError("corrupt share data")
        } finally {
            inf.end()
        }
        val payload = try {
            Json.parse(String(out.toByteArray(), Charsets.UTF_8))
        } catch (e: Json.ParseError) {
            throw PlanError("corrupt share data")
        }
        val version = (payload as? Map<*, *>)?.get("v")?.let { if (isInt(it)) asInt(it) else null }
        if (payload !is Map<*, *> || (version != 1 && version != 2)) throw PlanError("unsupported share version")
        if (version == 1) {
            if (payload["ch"] !is List<*>) throw PlanError("unsupported share version")
            if ((payload["ch"] as List<*>).size !in 1..MAX_CHANNELS_PER_SHARE) throw PlanError("share must contain 1..64 channels")
            return payload.obj()
        }
        val extra = payload.keys.map { it as String }.toSet() - setOf("v", "ch", "tg", "ct", "zn")
        if (extra.isNotEmpty()) throw PlanError("share contains unsupported part(s): ${extra.sorted()}")
        for (k in listOf("ch", "tg", "ct", "zn")) if (payload.containsKey(k) && payload[k] !is List<*>) throw PlanError("malformed share ($k is not a list)")
        if (listOf("ch", "tg", "ct", "zn").none { (payload[it] as? List<*>)?.isNotEmpty() == true }) throw PlanError("the share is empty")
        val p = payload.obj()
        checkSizes(p)
        val nch = (p["ch"] as? List<*>)?.size ?: 0
        for (z in (p["zn"] as? List<*>) ?: emptyList<Any?>()) {
            val zm = z as? Map<*, *>
            val members = zm?.get("members") as? List<*>
            if (zm == null || zm.keys != setOf("name", "members") || zm["name"] !is String || members == null || members.size > 64 ||
                members.any { !isInt(it) || asInt(it)!! !in 0 until nch }) throw PlanError("malformed zone in share")
        }
        return p
    }

    /**
     * Apply the talk groups, channels and zones of a decoded share to `doc` (contacts live elsewhere: see
     * Contacts.mergeShared). A zone whose name is taken is imported under a numbered variant.
     */
    class ImportReport(val channels: List<Int>, val talkGroupsAdded: Int, val talkGroupsExisting: Int, val zones: List<String>)

    fun importAll(doc: Doc, payload: Map<String, Any?>): ImportReport {
        var added = 0; var existing = 0
        for (x in (payload["tg"] as? List<*>) ?: emptyList<Any?>()) {
            val t = x as? Map<*, *>
            if (t == null || t.keys != setOf("name", "id", "type") || !isInt(t["id"]) || t["name"] !is String ||
                t["type"] !in setOf("group", "private", "all")) throw PlanError("malformed talk group in share")
            val before = (doc["talk_groups"] as? List<*>)?.size ?: 0
            Ops.findOrAddTalkGroup(doc, t["name"] as String, asInt(t["id"])!!, t["type"] as String)
            if (doc["talk_groups"].arr().size > before) added++ else existing++
        }
        val newChannels = importChannels(doc, mapOf("ch" to (payload["ch"] ?: ArrayList<Any?>())))
        val zones = ArrayList<String>()
        for (z in (payload["zn"] as? List<*>) ?: emptyList<Any?>()) {
            val zm = z.obj()
            val base = zm["name"] as String
            var name = base; var k = 1
            while (((doc["zones"] as? List<*>) ?: emptyList<Any?>()).any { it.obj()["name"] == name }) {
                k++
                name = base.take(11 - k.toString().length - 1) + " " + k
            }
            Ops.addZone(doc, name, zm["members"].arr().map { newChannels[asInt(it)!!] })
            zones.add(name)
        }
        return ImportReport(newChannels, added, existing, zones)
    }

    /** Append the shared channels to `doc`. Returns the new channel numbers. */
    fun importChannels(doc: Doc, payload: Map<String, Any?>, zone: Any? = null): List<Int> {
        val added = ArrayList<Int>()
        for (x in payload["ch"].arr()) {
            val c0 = x as? Map<*, *> ?: throw PlanError("malformed channel in share")
            val keys = c0.keys.map { it as String }.toSet()
            val bad = (keys - (Codeplug.CH_ALLOWED + setOf("tx_contact", "rx_group"))) + (keys intersect STRIP)
            if (bad.isNotEmpty()) throw PlanError("share contains unsupported field(s): ${bad.sorted()}")
            val c = LinkedHashMap<String, Any?>(); c0.forEach { (k, v) -> c[k as String] = v }
            val tg = c.remove("tx_contact")
            val rg = c.remove("rx_group")
            if (doc["channels"].arr().size >= 4000) throw PlanError("channel table is full")
            if (tg != null) {
                val t = tg as? Map<*, *>
                if (t == null || t.keys != setOf("name", "id", "type") || !isInt(t["id"])) throw PlanError("malformed talk group in share")
                c["tx_contact"] = Ops.findOrAddTalkGroup(doc, t["name"] as? String ?: throw PlanError("malformed talk group in share"),
                    asInt(t["id"]) ?: throw PlanError("malformed talk group in share"),
                    t["type"] as? String ?: throw PlanError("malformed talk group in share"))
            }
            if (rg != null) {
                val r = rg as? Map<*, *>
                if (r == null || r.keys != setOf("name", "ids") || r["ids"] !is List<*>) throw PlanError("malformed rx group in share")
                c["rx_group"] = Ops.findOrAddRxGroup(doc, (r["name"] as? String) ?: "RXG", r["ids"] as List<*>)
            }
            val mode = if (c.containsKey("mode")) c["mode"] else "analog"
            val digital = mode == "digital" || mode == "fixed_digital"
            val ch = Ops.defaultsFor(digital); ch.putAll(c)
            if ((doc["radio_ids"] as? List<*>)?.isNotEmpty() == true && !ch.containsKey("radio_id_index")) ch["radio_id_index"] = 0
            doc["channels"].arr().add(ch)
            Ops.renumber(doc)
            added.add(doc["channels"].arr().size)
        }
        if (zone != null) Ops.zoneAddChannels(doc, zone, added)
        return added
    }
}
