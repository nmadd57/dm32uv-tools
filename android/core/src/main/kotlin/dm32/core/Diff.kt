package dm32.core

/** One field that differs. For list fields (zone members, scan list members, RX group IDs) `from` holds what only the
 *  left side has and `to` what only the right side has, and the field name ends in " (members)". */
class FieldChange(val field: String, val from: String, val to: String)

/** One thing that was added (only on the right), removed (only on the left) or changed. */
class ItemChange(val kind: String, val label: String, val fields: List<FieldChange> = emptyList(), val key: String = "")

class SectionDiff(val key: String, val title: String, val items: List<ItemChange>) {
    val added get() = items.count { it.kind == "added" }
    val removed get() = items.count { it.kind == "removed" }
    val changed get() = items.count { it.kind == "changed" }
}

class DiffResult(val sections: List<SectionDiff>) {
    val isEmpty get() = sections.all { it.items.isEmpty() }
    val total get() = sections.sumOf { it.items.size }
    fun summary() = if (isEmpty) "No differences." else sections.filter { it.items.isNotEmpty() }.joinToString(" · ") { s ->
        s.title.lowercase() + ": " + listOf(s.added to "added", s.removed to "removed", s.changed to "changed").filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" }
    }
}

/**
 * Compares two codeplug documents (and contact lists) item by item. "Left" is the reference (for example what is on
 * the radio), "right" is what you have in the app: an item only on the right is "added", only on the left "removed".
 * Items are matched by what they are, not by position, so deleting one channel does not make every later channel
 * look changed: channels and zones by name, talk groups by ID and type, contacts by DMR ID.
 */
object Diff {
    private fun show(v: Any?): String = when (v) {
        null -> "—"
        is Double -> if (v == Math.floor(v) && Math.abs(v) < 1e9) v.toLong().toString() else "%.6f".format(v).trimEnd('0').trimEnd('.')
        is Boolean -> if (v) "on" else "off"
        is Map<*, *>, is List<*> -> Json.write(v, sortKeys = true)
        else -> v.toString()
    }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is Map<*, *> && b is Map<*, *> -> a.keys == b.keys && a.keys.all { same(a[it], b[it]) }
        a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
        else -> a == b
    }

    /** How each section's items are identified when matching two documents. */
    val KEYS: Map<String, (Map<String, Any?>) -> String> = mapOf(
        "channels" to { it["name"].toString() }, "talk_groups" to { "${it["id"]}/${it["type"]}" }, "zones" to { it["name"].toString() },
        "scan_lists" to { it["name"].toString() }, "rx_groups" to { it["name"].toString() }, "radio_ids" to { it["id"].toString() },
        "quick_messages" to { it["text"].toString() })

    private fun roamItems(doc: Doc, key: String): List<Map<String, Any?>> =
        ((doc["roaming"] as? Map<*, *>)?.get(key) as? List<*>)?.map { it.obj() } ?: emptyList()

    /** Roaming channels or zones of a document, matched by name. */
    fun roamingSection(doc: Doc, key: String): LinkedHashMap<String, Map<String, Any?>> = keyed(roamItems(doc, key)) { it["name"].toString() }

    private fun roamChannelName(doc: Doc, n: Any?): String = roamItems(doc, "channels").getOrNull((asInt(n) ?: 0) - 1)?.get("name")?.toString() ?: "#$n"

    fun keyedSection(doc: Doc, section: String): LinkedHashMap<String, Map<String, Any?>> = keyed(items(doc, section), KEYS.getValue(section))

    private fun items(doc: Doc, key: String): List<Map<String, Any?>> = (doc[key] as? List<*>)?.map { it.obj() } ?: emptyList()

    /** A readable name for a reference stored as an index (or name) into another section. */
    private fun refLabel(doc: Doc, section: String, v: Any?): String {
        if (v == null || (isInt(v) && asInt(v) == 0)) return "—"
        if (v is String) return v
        val it = items(doc, section).firstOrNull { asInt(it["index"]) == asInt(v) } ?: return "#$v"
        return if (section == "talk_groups") "${it["name"]} (${it["id"]})" else it["name"].toString()
    }

    private fun channelName(doc: Doc, n: Any?): String = items(doc, "channels").getOrNull((asInt(n) ?: 0) - 1)?.get("name")?.toString() ?: "#$n"

    /** Multiset difference of two lists of labels. */
    private fun listDiff(left: List<String>, right: List<String>): Pair<List<String>, List<String>> {
        val l = left.toMutableList(); val r = right.toMutableList()
        for (x in right) l.remove(x)
        for (x in left) r.remove(x)
        return l to r
    }

    /** Field-level comparison of two records; `norm` maps a field's raw value to what is compared and shown. */
    private fun fields(l: Map<String, Any?>, r: Map<String, Any?>, ln: (String, Any?) -> Any?, rn: (String, Any?) -> Any?,
                       skip: Set<String> = emptySet()): List<FieldChange> {
        val out = ArrayList<FieldChange>()
        for (k in (l.keys + r.keys).distinct()) {
            if (k in skip) continue
            val a = ln(k, l[k]); val b = rn(k, r[k])
            if (a is ListDiff || b is ListDiff) continue
            if (!same(a, b)) out.add(FieldChange(k, show(a), show(b)))
        }
        return out
    }

    private class ListDiff

    fun keyed(list: List<Map<String, Any?>>, key: (Map<String, Any?>) -> String): LinkedHashMap<String, Map<String, Any?>> {
        val seen = HashMap<String, Int>()
        val m = LinkedHashMap<String, Map<String, Any?>>()
        for (it in list) {
            val k = key(it); val n = (seen[k] ?: 0) + 1; seen[k] = n
            m[if (n == 1) k else "$k #$n"] = it
        }
        return m
    }

    private fun compare(title: String, key: String, l: LinkedHashMap<String, Map<String, Any?>>, r: LinkedHashMap<String, Map<String, Any?>>,
                        label: (String, Map<String, Any?>) -> String, change: (Map<String, Any?>, Map<String, Any?>) -> List<FieldChange>): SectionDiff {
        val out = ArrayList<ItemChange>()
        for ((k, a) in l) {
            val b = r[k]
            if (b == null) out.add(ItemChange("removed", label(k, a), key = k))
            else change(a, b).let { if (it.isNotEmpty()) out.add(ItemChange("changed", label(k, b), it, k)) }
        }
        for ((k, b) in r) if (k !in l) out.add(ItemChange("added", label(k, b), key = k))
        return SectionDiff(key, title, out)
    }

    fun docs(left: Doc, right: Doc): DiffResult {
        val sections = ArrayList<SectionDiff>()

        // channels, matched by name; references are compared by the name they point to
        fun chResolve(doc: Doc) = { k: String, v: Any? -> when (k) {
            "tx_contact" -> refLabel(doc, "talk_groups", v); "rx_group" -> refLabel(doc, "rx_groups", v); "scan_list" -> refLabel(doc, "scan_lists", v)
            else -> v } }
        sections.add(compare("Channels", "channels", keyed(items(left, "channels")) { it["name"].toString() }, keyed(items(right, "channels")) { it["name"].toString() },
            { _, c -> "${c["number"]}  ${c["name"]}" }) { a, b -> fields(a, b, chResolve(left), chResolve(right), skip = setOf("number")) })

        // the two VFOs, matched by A / B; references compared by name like channels
        fun vfos(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["vfo"] as? Map<*, *>)?.forEach { (k, v) -> if (v is Map<*, *>) m[k as String] = v.obj() } }
        sections.add(compare("VFOs", "vfo", vfos(left), vfos(right), { k, _ -> "VFO ${k.uppercase()}" }) { a, b -> fields(a, b, chResolve(left), chResolve(right)) })

        // One Touch Call and Fun+ entries, matched by table and position
        fun oneKey(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["one_key"] as? Map<*, *>)?.forEach { (t, rows) -> (rows as? List<*>)?.forEachIndexed { i, r -> if (r is Map<*, *>) m["$t:${i + 1}"] = r.obj() } } }
        fun okLabel(k: String): String = k.substringBefore(':').let { if (it == "one_touch_call") "One touch call" else "Fun+" } + " " + k.substringAfter(':')
        sections.add(compare("One-key operation", "one_key", oneKey(left), oneKey(right), { k, _ -> okLabel(k) }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("index")) })

        // roaming: the global setup as one item (the selected zone shown by name), then channels and zones matched by name
        fun roamSetup(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            val r = doc["roaming"] as? Map<*, *> ?: return@also
            val zones = roamItems(doc, "zones")
            m["roaming"] = linkedMapOf("auto_roaming" to r["auto_roaming"], "timer" to r["timer"],
                "zone" to (zones.firstOrNull { asInt(it["index"]) == asInt(r["zone"]) }?.get("name") ?: r["zone"]))
        }
        sections.add(compare("Roaming setup", "roaming", roamSetup(left), roamSetup(right), { _, _ -> "Roaming setup" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        sections.add(compare("Roaming channels", "roaming_channels", roamingSection(left, "channels"), roamingSection(right, "channels"),
            { _, c -> "${c["index"]}  ${c["name"]}" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("index")) })
        sections.add(compare("Roaming zones", "roaming_zones", roamingSection(left, "zones"), roamingSection(right, "zones"), { _, z -> z["name"].toString() }) { a, b ->
            val out = ArrayList(fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("channels", "index")))
            val (gone, new) = listDiff((a["channels"] as? List<*> ?: emptyList<Any?>()).map { roamChannelName(left, it) },
                (b["channels"] as? List<*> ?: emptyList<Any?>()).map { roamChannelName(right, it) })
            if (gone.isNotEmpty() || new.isNotEmpty()) out.add(FieldChange("channels (members)", gone.joinToString(", "), new.joinToString(", ")))
            out
        })

        // DTMF: one item with a line per differing setting; the sixteen encode entries are compared one by one
        fun dtmfItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["dtmf"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                for ((k, v) in d) if (k != "encode") flat[k as String] = v
                ((d["encode"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> flat["code ${i + 1}"] = e }
                m["dtmf"] = flat
            } }
        sections.add(compare("DTMF", "dtmf", dtmfItem(left), dtmfItem(right), { _, _ -> "DTMF" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // Two Tone: one item with a line per differing setting, the decode rows and encode entries compared one by one
        fun tt(x: Any?): String = x?.toString() ?: "-"
        fun ttItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["two_tone"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                for ((k, v) in d) if (k != "decode" && k != "encode") flat[k as String] = v
                ((d["decode"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, r -> (r as? Map<*, *>)?.let { flat["decode ${i + 1}"] = "${tt(r["format"])}, ${tt(r["call_type"])}, reply ${tt(r["reply"])}" } }
                ((d["encode"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let { flat["encode ${i + 1}"] = "${tt(e["name"])}: ${tt(e["type"])} ${tt(e["first"])} Hz" + (if (e["type"] == "dual") " + ${tt(e["second"])} Hz" else "") } }
                m["two_tone"] = flat
            } }
        sections.add(compare("Two Tone", "two_tone", ttItem(left), ttItem(right), { _, _ -> "Two Tone" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // Five Tone: one item with a line per differing setting; message codes, PTT IDs and special calls are compared one by one
        fun ftItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["five_tone"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                for ((k, v) in d) if (k != "messages" && k != "bot" && k != "eot" && k != "special_calls") flat[k as String] = v
                ((d["messages"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let { flat["message ${i + 1}"] = "${tt(e["function"])}, ${tt(e["response"])}, code ${tt(e["code"])}" } }
                for ((k, label) in listOf("bot" to "PTT ID start", "eot" to "PTT ID end")) (d[k] as? Map<*, *>)?.let { e ->
                    flat[label] = "${tt(e["id"])}, ${tt(e["standard"])}, ${tt(e["tone_long"])} ms" }
                ((d["special_calls"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let {
                    flat["special call ${i + 1}"] = "${tt(e["name"])}: ${tt(e["call_type"])}, other ${tt(e["other_side_code"])}, delimiter ${tt(e["delimiter"])}, ${tt(e["standard"])} ${tt(e["tone_long"])} ms, data ${tt(e["data_code"])}" } }
                m["five_tone"] = flat
            } }
        sections.add(compare("Five Tone", "five_tone", ftItem(left), ftItem(right), { _, _ -> "Five Tone" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // MDC1200: one item with a line per differing setting; the contacts are compared one by one
        fun mdItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["mdc1200"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                for ((k, v) in d) if (k != "contacts") flat[k as String] = v
                ((d["contacts"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let { flat["contact ${i + 1}"] = "${tt(e["name"])}: ${tt(e["type"])} ${tt(e["id"])}" } }
                m["mdc1200"] = flat
            } }
        sections.add(compare("MDC1200", "mdc1200", mdItem(left), mdItem(right), { _, _ -> "MDC1200" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // Analog Contacts: one item with a line per contact
        fun acItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["analog_contacts"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                ((d["contacts"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let { flat["contact ${i + 1}"] = "${tt(e["name"])}: ${tt(e["id"])}" } }
                m["analog_contacts"] = flat
            } }
        sections.add(compare("Analog Contacts", "analog_contacts", acItem(left), acItem(right), { _, _ -> "Analog Contacts" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // Digital emergency systems: one item with a line per system
        fun deItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["digital_emergency"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                ((d["systems"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let {
                    flat["system ${i + 1}"] = if (e["slot"] == "unused") "(unused slot)" else
                        "${tt(e["name"])}: ${tt(e["alarm_type"])}, ${tt(e["alarm_mode"])}, revert ${tt(e["revert_channel"])}, retries ${tt(e["retries"])}, hot mic ${tt(e["hot_mic"])}, calls ${tt(e["alarm_call_number"])}, rx ${tt(e["rx_duration"])}, auto ${tt(e["auto_emergency_call"])}" } }
                m["digital_emergency"] = flat
            } }
        sections.add(compare("Digital Emergency", "digital_emergency", deItem(left), deItem(right), { _, _ -> "Digital Emergency" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // Encryption keys: one item with a line per key slot. A pending key is only ever shown as "new key", never its value.
        fun ekItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["encryption_keys"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { d ->
                val flat = LinkedHashMap<String, Any?>()
                ((d["keys"] as? List<*>) ?: emptyList<Any?>()).forEachIndexed { i, e -> (e as? Map<*, *>)?.let {
                    flat["key ${i + 1}"] = if (e["slot"] == "unused") "(unused slot)" else {
                        val state = when {
                            e.containsKey("key") -> "new key"
                            e["has_key"] == true -> e["fingerprint"]?.let { fp -> "key $fp" } ?: "key set"
                            e["has_key"] == false -> "no key"
                            else -> "key set"
                        }
                        val from = if (isInt(e["from"])) asInt(e["from"]) else null
                        val moved = if (from != null && from != i + 1) ", moved from slot $from" else ""
                        "${tt(e["name"])}: ${tt(e["type"])}, $state$moved"
                    }
                } }
                m["encryption_keys"] = flat
            } }
        sections.add(compare("Encryption Keys", "encryption_keys", ekItem(left), ekItem(right), { _, _ -> "Encryption Keys" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) })
        // APRS: one item with a line per differing setting
        fun aprsItem(doc: Doc): LinkedHashMap<String, Map<String, Any?>> = LinkedHashMap<String, Map<String, Any?>>().also { m ->
            (doc["aprs"] as? Map<*, *>)?.takeIf { it.isNotEmpty() }?.let { m["aprs"] = it.obj() } }
        // report channels are channel numbers, so they are compared (and shown) by channel name, like zone members
        fun aprsResolve(doc: Doc) = { k: String, v: Any? ->
            if (k == "report_channels") (v as? List<*>)?.map { n -> if ((asInt(n) ?: 0) == 0) "current" else channelName(doc, n) } else v }
        sections.add(compare("APRS", "aprs", aprsItem(left), aprsItem(right), { _, _ -> "APRS" }) { a, b -> fields(a, b, aprsResolve(left), aprsResolve(right)) })

        // talk groups, matched by ID and type
        sections.add(compare("Talk groups", "talk_groups", keyed(items(left, "talk_groups")) { "${it["id"]}/${it["type"]}" }, keyed(items(right, "talk_groups")) { "${it["id"]}/${it["type"]}" },
            { _, t -> "${t["name"]}  (${t["id"]})" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("index")) })

        // zones and scan lists, matched by name; members compared by channel name
        fun members(title: String, key: String): SectionDiff {
            val l = keyed(items(left, key)) { it["name"].toString() }
            val r = keyed(items(right, key)) { it["name"].toString() }
            return compare(title, key, l, r, { _, z -> z["name"].toString() }) { a, b ->
                val out = ArrayList(fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("channels", "number", "index")))
                val (gone, new) = listDiff((a["channels"] as? List<*> ?: emptyList<Any?>()).map { channelName(left, it) },
                    (b["channels"] as? List<*> ?: emptyList<Any?>()).map { channelName(right, it) })
                if (gone.isNotEmpty() || new.isNotEmpty()) out.add(FieldChange("channels (members)", gone.joinToString(", "), new.joinToString(", ")))
                out
            }
        }
        sections.add(members("Zones", "zones"))
        sections.add(members("Scan lists", "scan_lists"))

        // RX groups by name; member IDs compared as a list
        sections.add(compare("RX groups", "rx_groups", keyed(items(left, "rx_groups")) { it["name"].toString() }, keyed(items(right, "rx_groups")) { it["name"].toString() },
            { _, g -> g["name"].toString() }) { a, b ->
            val out = ArrayList(fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("ids", "index")))
            val (gone, new) = listDiff((a["ids"] as? List<*> ?: emptyList<Any?>()).map { it.toString() }, (b["ids"] as? List<*> ?: emptyList<Any?>()).map { it.toString() })
            if (gone.isNotEmpty() || new.isNotEmpty()) out.add(FieldChange("ids (members)", gone.joinToString(", "), new.joinToString(", ")))
            out
        })

        // this radio's own IDs
        sections.add(compare("Radio IDs", "radio_ids", keyed(items(left, "radio_ids")) { it["id"].toString() }, keyed(items(right, "radio_ids")) { it["id"].toString() },
            { _, x -> "${x["name"] ?: ""}  (${x["id"]})".trim() }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("index")) })

        // canned messages, matched by text so removing one (which renumbers the rest) isn't read as many edits
        sections.add(compare("Quick messages", "quick_messages", keyed(items(left, "quick_messages")) { it["text"].toString() }, keyed(items(right, "quick_messages")) { it["text"].toString() },
            { _, x -> x["text"].toString() }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }, skip = setOf("index")) })

        // radio settings: one item with a line per differing setting
        val ls = left["settings"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val rs = right["settings"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val sf = fields(ls.obj(), rs.obj(), { _, v -> v }, { _, v -> v })
        sections.add(SectionDiff("settings", "Settings", if (sf.isEmpty()) emptyList() else listOf(ItemChange("changed", "Radio settings", sf))))
        return DiffResult(sections)
    }

    /** Contacts by DMR ID. */
    fun contacts(left: List<Contact>, right: List<Contact>): SectionDiff {
        fun m(l: List<Contact>) = LinkedHashMap<String, Map<String, Any?>>().also { o -> l.forEach { c ->
            o[c.dmrId.toString()] = linkedMapOf("name" to c.name, "callsign" to c.callsign, "city" to c.city, "state" to c.state, "country" to c.country, "remark" to c.remark) } }
        val ids = (left + right).associate { it.dmrId.toString() to it }
        return compare("Contacts", "contacts", m(left), m(right), { k, _ -> "${ids[k]?.name}  (ID $k)" }) { a, b -> fields(a, b, { _, v -> v }, { _, v -> v }) }
    }

    /** Everything: the codeplug sections plus, when both sides have them, the contact list. */
    fun all(left: Doc, right: Doc, leftContacts: List<Contact>?, rightContacts: List<Contact>?): DiffResult {
        val d = docs(left, right)
        return if (leftContacts != null && rightContacts != null) DiffResult(d.sections + contacts(leftContacts, rightContacts)) else d
    }
}
