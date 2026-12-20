package dm32.core

import dm32.core.Codeplug.Companion.MAX_CHANNELS
import dm32.core.Codeplug.Companion.MAX_ZONES
import java.util.Locale

/**
 * Channel and zone lists as CSV, using the vendor programming software's column names and wording. A port of
 * dm32/csvlists.py: the exact export text and every import result are pinned by the shared golden vectors.
 * Works on the exported document only. Import is all or nothing: the first bad row stops it with its row number.
 */
object CsvLists {
    private class Col(val header: String, val key: String, val kind: String)

    private val CHANNEL_COLUMNS = listOf(
        Col("No.", "number", "skip"), Col("Channel Name", "name", "s"), Col("Channel Type", "mode", "mode"),
        Col("RX Frequency[MHz]", "rx", "f"), Col("TX Frequency[MHz]", "tx", "f"), Col("Power", "power", "power"),
        Col("Band Width", "bandwidth", "bandwidth"), Col("Scan List", "scan_list", "sl"), Col("Emergency System", "emergency_system", "i"),
        Col("Squelch Level", "squelch", "i"), Col("APRS Report Type", "aprs_report", "aprs"), Col("Forbid TX", "forbid_tx", "b"),
        Col("APRS Receive", "aprs_rx", "b"), Col("Forbid Talkaround", "forbid_talkaround", "b"), Col("Auto Scan", "scan_add", "b"),
        Col("Lone Work", "lone_worker", "b"), Col("Emergency Indicator", "emergency_indicator", "b"), Col("Emergency ACK", "emergency_ack", "b"),
        Col("TX Contact", "tx_contact", "tg"), Col("RX Group List", "rx_group", "rg"), Col("Color Code", "color_code", "i"),
        Col("Time Slot", "timeslot", "slot"), Col("Encryption", "encryption", "b"), Col("Encryption ID", "encryption_key", "i"),
        Col("Direct Dual Mode", "tdma_direct", "b"), Col("Private Confirm", "private_confirm", "b"), Col("Short Data Confirm", "short_data_confirm", "b"),
        Col("DMR ID", "radio_id_index", "i"), Col("CTC/DCS Decode", "rx_tone", "t"), Col("CTC/DCS Encode", "tx_tone", "t"),
        Col("Scramble", "scramble", "b"), Col("RX Squelch Mode", "rx_squelch_mode", "sqm"), Col("Signaling Type", "signaling", "sig"),
        Col("PTT ID", "ptt_id_type", "pttid"), Col("VOX Function", "vox", "b"), Col("PTT ID Display", "ptt_id_display", "b"),
    )

    private val CHOICES: Map<String, Map<String, String>> = mapOf(
        "mode" to linkedMapOf("analog" to "Analog", "digital" to "Digital", "fixed_analog" to "Fixed Analog", "fixed_digital" to "Fixed Digital"),
        "power" to linkedMapOf("low" to "Low", "mid" to "Middle", "high" to "High"),
        "bandwidth" to linkedMapOf("12.5k" to "12.5KHz", "25k" to "25KHz"),
        "aprs" to linkedMapOf("off" to "Off", "digital" to "Digital", "analog" to "Analog"),
        "slot" to linkedMapOf("TS1" to "Slot 1", "TS2" to "Slot 2"),
        "sqm" to linkedMapOf("carrier/ctc" to "Carrier/CTC", "optional" to "Optional Signaling", "ctc&optional" to "CTC & Optional Signaling",
            "ctc|optional" to "CTC | Optional Signaling"),
        "sig" to linkedMapOf("none" to "None", "dtmf" to "DTMF", "two_tone" to "Two Tone", "five_tone" to "Five Tone", "mdc1200" to "BDC1200"),
        "pttid" to linkedMapOf("off" to "OFF", "bot" to "BOT", "eot" to "EOT", "both" to "BOTH"),
    )
    private val EXTRA: Map<String, Map<String, String>> = mapOf(
        "sig" to mapOf("mdc1200" to "mdc1200", "mdc-1200" to "mdc1200", "bdc-1200" to "mdc1200"),
        "power" to mapOf("medium" to "mid"),
        "slot" to mapOf("ts1" to "TS1", "ts2" to "TS2", "1" to "TS1", "2" to "TS2"))
    private val TRUE = setOf("on", "yes", "true", "1")
    private val FALSE = setOf("off", "no", "false", "0")
    private val FAMILY = mapOf("analog" to "analog", "fixed_analog" to "analog", "digital" to "digital", "fixed_digital" to "digital")
    private val FLOAT_RE = Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")
    private val INT_RE = Regex("[+-]?\\d+")

    private fun norm(h: String) = h.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    private fun fmtFreq(v: Any?): String = if (v == null) "" else String.format(Locale.ROOT, "%.5f", (v as Number).toDouble())
    private fun lookup(table: String, label: String): String? {
        val t = norm(label)
        for ((v, lab) in CHOICES.getValue(table)) if (t == norm(lab) || t == norm(v)) return v
        return EXTRA[table]?.get(t)
    }
    private fun nameOf(items: List<Any?>, idx: Any?): String? = items.map { it.obj() }.firstOrNull { asInt(it["index"]) == asInt(idx) && asInt(idx) != null }?.get("name") as? String
    private fun q(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    private fun list(doc: Doc, key: String): List<Any?> = (doc[key] as? List<*>) ?: emptyList<Any?>()
    private fun deepCopy(d: Doc): Doc = Json.parse(Json.write(d)).obj()

    // ------------------------------------------------------------------ channels: export
    fun channelsToCsv(doc: Doc): String {
        val scans = list(doc, "scan_lists"); val tgs = list(doc, "talk_groups"); val rxgs = list(doc, "rx_groups")
        val sb = StringBuilder(CHANNEL_COLUMNS.joinToString(",") { q(it.header) }).append('\n')
        for (cx in list(doc, "channels")) {
            val c = cx.obj()
            sb.append(CHANNEL_COLUMNS.joinToString(",") { col ->
                val v = c[col.key]
                val cell = when {
                    col.kind == "skip" -> c["number"].toString()
                    col.key !in c -> ""
                    col.kind == "s" -> v as String
                    col.kind == "f" -> fmtFreq(v)
                    col.kind == "i" -> if (v == null) "" else v.toString()
                    col.kind == "b" -> if (truthy(v)) "On" else "Off"
                    col.kind == "t" -> if (v == null) "None" else v.toString()
                    col.kind == "sl" -> if (!truthy(v)) "None" else (nameOf(scans, v) ?: v.toString())
                    col.kind == "tg" -> if (!truthy(v)) "None" else (v as? String ?: nameOf(tgs, v) ?: v.toString())
                    col.kind == "rg" -> if (!truthy(v)) "None" else (v as? String ?: nameOf(rxgs, v) ?: v.toString())
                    else -> CHOICES.getValue(col.kind)[v] ?: v.toString()
                }
                q(Contacts.defuse(cell))
            }).append('\n')
        }
        return sb.toString()
    }

    /** Python truthiness for the few value types a channel holds. */
    private fun truthy(v: Any?) = when (v) { null -> false; is Boolean -> v; is Number -> v.toDouble() != 0.0; is String -> v.isNotEmpty(); else -> true }

    // ------------------------------------------------------------------ channels: import
    private fun parseCell(kind: String, text: String, doc: Doc, what: String): Any? {
        val t = text.trim()
        when (kind) {
            "s" -> return t
            "f" -> { if (!FLOAT_RE.matches(t)) throw PlanError("$what: '$t' is not a frequency in MHz"); return t.toDouble() }
            "i" -> { if (norm(t) == "none") return 0; if (!INT_RE.matches(t)) throw PlanError("$what: '$t' is not a whole number"); return t.toInt() }
            "b" -> { if (norm(t) in TRUE) return true; if (norm(t) in FALSE) return false; throw PlanError("$what: '$t' is not On or Off") }
            "t" -> return if (norm(t) == "none") null else t
            "sl", "tg", "rg" -> {
                if (norm(t) == "none") return 0
                val (sect, label) = when (kind) { "sl" -> "scan_lists" to "scan list"; "tg" -> "talk_groups" to "talk group"; else -> "rx_groups" to "receive group" }
                val hits = list(doc, sect).map { it.obj() }.filter { it["name"] == t }
                if (hits.isEmpty()) throw PlanError("$what: no $label named '$t'")
                if (hits.size > 1) throw PlanError("$what: more than one $label is named '$t'")
                return if (kind == "sl") hits[0]["index"] else t
            }
        }
        return lookup(kind, t) ?: throw PlanError("$what: '$t' is not one of ${CHOICES.getValue(kind).values.joinToString(", ")}")
    }

    /** Merge a channel CSV into `doc` (rows matched on channel name). With replace the existing channels go first. */
    fun channelsFromCsv(doc: Doc, text: String, replace: Boolean = false): Map<String, Any?> {
        val rows = Contacts.parseCsv(text.trimStart('\uFEFF'))
        if (rows.isEmpty()) throw PlanError("the CSV is empty")
        val cols = LinkedHashMap<Int, Col>(); val ignored = ArrayList<String>()
        val byHeader = CHANNEL_COLUMNS.associateBy { norm(it.header) }
        rows[0].forEachIndexed { i, h ->
            val c = byHeader[norm(h)]
            if (c != null && c.kind != "skip") cols[i] = c else if (h.trim().isNotEmpty() && norm(h) != "no.") ignored.add(h.trim())
        }
        if (cols.values.none { it.key == "name" }) throw PlanError("the CSV needs a header row with a 'Channel Name' column")
        val work = deepCopy(doc)
        if (replace && list(work, "channels").isNotEmpty()) Ops.removeChannels(work, list(work, "channels").map { asInt(it.obj()["number"])!! })
        var added = 0; var updated = 0; var unchanged = 0
        for ((n, row) in rows.drop(1).withIndex()) {
            val ln = n + 2
            if (row.none { it.trim().isNotEmpty() }) continue
            val given = LinkedHashMap<String, Any?>()
            for ((i, col) in cols) {
                val cell = if (i < row.size) Contacts.undefuse(row[i].trim()) else ""
                if (cell != "") given[col.key] = parseCell(col.kind, cell, work, "row $ln, '${col.header}'")
            }
            val name = given["name"] as? String
            if (name.isNullOrEmpty()) throw PlanError("row $ln: the channel name is empty")
            val chans = list(work, "channels").map { it.obj() }
            val hits = chans.filter { it["name"] == name }
            if (hits.size > 1) throw PlanError("row $ln: more than one channel is named '$name'; rename them first")
            if (hits.isNotEmpty()) {
                val ch = hits[0]
                val fam = FAMILY[(given["mode"] ?: ch["mode"]) as String]
                if (fam != FAMILY[ch["mode"] as String])
                    throw PlanError("row $ln: '$name' is ${ch["mode"]}; changing a channel between analog and digital is not supported (remove it first)")
                val before = Json.write(ch, sortKeys = true)
                ch.putAll(given)
                if (Json.write(ch, sortKeys = true) == before) unchanged++ else updated++
                continue
            }
            if ("rx" !in given) throw PlanError("row $ln: a new channel needs an RX Frequency")
            if (chans.size >= MAX_CHANNELS) throw PlanError("row $ln: the channel table is full ($MAX_CHANNELS)")
            val mode = (given["mode"] as? String) ?: "analog"
            val ch: MutableMap<String, Any?> = Ops.defaultsFor(FAMILY[mode] == "digital")
            ch.putAll(given)
            if ("tx" !in ch) ch["tx"] = ch["rx"]
            if (FAMILY[mode] == "digital") { ch.putIfAbsent("tx_contact", 0); ch.putIfAbsent("rx_group", 0) }
            if (list(work, "radio_ids").isNotEmpty()) ch.putIfAbsent("radio_id_index", 0)
            work["channels"].arr().add(ch)
            Ops.renumber(work)
            added++
        }
        doc.clear(); doc.putAll(work)
        return linkedMapOf("added" to added, "updated" to updated, "unchanged" to unchanged, "ignored_columns" to ignored)
    }

    // ------------------------------------------------------------------ zones
    fun zonesToCsv(doc: Doc): String {
        val names = list(doc, "channels").map { it.obj()["name"] as String }
        val sb = StringBuilder("No.,Zone Name,Channel Members\n")
        for (zx in list(doc, "zones")) {
            val z = zx.obj()
            val members = list(z.let { it }, "channels").map { asInt(it)!! }.joinToString("|") { n ->
                val nm = names.getOrNull(n - 1)
                if (nm == null || names.count { it == nm } != 1 || '|' in nm) "#$n" else nm
            }
            sb.append(listOf(z["number"].toString(), Contacts.defuse(z["name"] as String), Contacts.defuse(members)).joinToString(",") { q(it) }).append('\n')
        }
        return sb.toString()
    }

    private fun member(token: String, chans: List<Map<String, Any?>>, ln: Int): Int {
        val t = token.trim()
        val hits = chans.filter { it["name"] == t }.map { asInt(it["number"])!! }
        if (hits.size == 1) return hits[0]
        if (hits.size > 1) throw PlanError("row $ln: more than one channel is named '$t'; use #number instead")
        val digits = if (t.startsWith("#")) t.substring(1) else t
        if (Regex("\\d+").matches(digits) && digits.toLong() in 1L..chans.size.toLong()) return digits.toInt()
        throw PlanError("row $ln: no channel '$t'")
    }

    fun zonesFromCsv(doc: Doc, text: String, replace: Boolean = false): Map<String, Any?> {
        val rows = Contacts.parseCsv(text.trimStart('\uFEFF'))
        if (rows.isEmpty()) throw PlanError("the CSV is empty")
        val low = rows[0].map { norm(it) }
        val ni = low.indexOf("zone name")
        if (ni < 0) throw PlanError("the CSV needs a header row with a 'Zone Name' column")
        val mi = low.indexOf("channel members").takeIf { it >= 0 }
        val work = deepCopy(doc)
        if (replace) work["zones"] = ArrayList<Any?>()
        var added = 0; var updated = 0; var unchanged = 0
        for ((n, row) in rows.drop(1).withIndex()) {
            val ln = n + 2
            if (row.none { it.trim().isNotEmpty() }) continue
            val name = if (ni < row.size) Contacts.undefuse(row[ni].trim()) else ""
            if (name.isEmpty()) throw PlanError("row $ln: the zone name is empty")
            var members: MutableList<Int>? = null
            if (mi != null) {
                val cell = if (mi < row.size) Contacts.undefuse(row[mi].trim()) else ""
                members = ArrayList()
                val chans = list(work, "channels").map { it.obj() }
                for (tok in (if (cell.isNotEmpty()) cell.split("|") else emptyList())) {
                    val num = member(tok, chans, ln)
                    if (num !in members) members.add(num)
                }
            }
            val hits = list(work, "zones").map { it.obj() }.filter { it["name"] == name }
            if (hits.size > 1) throw PlanError("row $ln: more than one zone is named '$name'")
            if (hits.isNotEmpty()) {
                val cur = list(hits[0], "channels").map { asInt(it)!! }
                if (members == null || members == cur) unchanged++ else { hits[0]["channels"] = ArrayList<Any?>(members); updated++ }
            } else {
                if (list(work, "zones").size >= MAX_ZONES) throw PlanError("row $ln: the zone table is full ($MAX_ZONES)")
                Ops.addZone(work, name, members ?: emptyList())
                added++
            }
        }
        doc.clear(); doc.putAll(work)
        return linkedMapOf("added" to added, "updated" to updated, "unchanged" to unchanged)
    }
}
