package dm32.core

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Channel sharing via QR codes (format "DM32:1"), see docs/share-format.md.
 *   text    := "DM32:1:" part "/" total ":" chunk          (one per QR code)
 *   payload := base45( zlib( canonical-json ) )            (chunks concatenated in order)
 *   json    := {"v":1,"ch":[channel, ...]}
 * Imported data is untrusted: sizes are capped, unknown fields rejected, and the normal codeplug
 * validation still applies when the result is written.
 */
object Share {
    const val PREFIX = "DM32:1:"
    private const val B45 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
    const val MAX_CHANNELS_PER_SHARE = 64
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

    fun encode(payload: Map<String, Any?>, maxChunk: Int = 800): List<String> {
        val raw = Json.write(payload, sortKeys = true).toByteArray(Charsets.US_ASCII)
        val def = Deflater(9)
        def.setInput(raw); def.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!def.finished()) out.write(buf, 0, def.deflate(buf))
        def.end()
        val data = b45encode(out.toByteArray())
        val parts = data.chunked(maxChunk).ifEmpty { listOf("") }
        return parts.mapIndexed { k, p -> "$PREFIX${k + 1}/${parts.size}:$p" }
    }

    // ---------------------------------------------------------------- import
    /** Reassemble parts (any order, duplicates ok) and return the payload. */
    fun decode(strings: List<String>): Map<String, Any?> {
        val parts = HashMap<Int, String>()
        var total: Int? = null
        for (raw in strings) {
            val s = raw.trim()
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
        if (payload !is Map<*, *> || asInt(payload["v"]) != 1 || payload["ch"] !is List<*>) throw PlanError("unsupported share version")
        val ch = payload["ch"] as List<*>
        if (ch.size !in 1..MAX_CHANNELS_PER_SHARE) throw PlanError("share must contain 1..64 channels")
        return payload.obj()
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
