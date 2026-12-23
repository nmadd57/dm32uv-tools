package dm32.core

/**
 * Undo one difference: make an item of `target` (the app's working copy) match the same item in `ref` (what it is
 * being compared with, normally the data as it was loaded). Items are found the same way [Diff] matches them, so the
 * `key` of a [ItemChange] is all that is needed. Works on the document only; nothing touches a radio.
 */
object Revert {
    val SECTIONS = setOf("channels", "talk_groups", "zones", "scan_lists", "rx_groups", "quick_messages", "settings", "vfo", "one_key", "roaming", "roaming_channels", "roaming_zones", "aprs", "dtmf", "two_tone", "five_tone", "mdc1200", "analog_contacts", "digital_emergency", "encryption_keys")
    fun supported(section: String) = section in SECTIONS || section == "contacts"

    private fun copy(v: Any?): Any? = when (v) {
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> v.forEach { (k, x) -> m[k as String] = copy(x) } }
        is List<*> -> ArrayList<Any?>(v.map { copy(it) })
        else -> v
    }

    private fun list(doc: Doc, section: String): MutableList<Any?> {
        val cur = doc[section]
        if (cur is MutableList<*>) { @Suppress("UNCHECKED_CAST") return cur as MutableList<Any?> }
        val fresh = ArrayList<Any?>(); doc[section] = fresh; return fresh
    }

    private fun items(doc: Doc, section: String): List<MutableMap<String, Any?>> = (doc[section] as? List<*>)?.map { it.obj() } ?: emptyList()

    // --- references: a channel stores talk groups and RX groups by name, scan lists by slot index
    private fun refTalkGroup(ref: Doc, v: Any?): Map<String, Any?>? =
        if (v is String) items(ref, "talk_groups").firstOrNull { it["name"] == v } else items(ref, "talk_groups").firstOrNull { asInt(it["index"]) == asInt(v) }

    private fun translateTalkGroup(target: Doc, ref: Doc, v: Any?): Any? {
        if (v == null || (v !is String && asInt(v) == 0)) return v
        val tg = refTalkGroup(ref, v) ?: return v
        Ops.findOrAddTalkGroup(target, tg["name"] as String, asInt(tg["id"])!!, tg["type"] as? String ?: "group")
        return tg["name"]
    }

    private fun translateRxGroup(target: Doc, ref: Doc, v: Any?): Any? {
        if (v == null || (v !is String && asInt(v) == 0)) return v
        val g = (if (v is String) items(ref, "rx_groups").firstOrNull { it["name"] == v } else items(ref, "rx_groups").firstOrNull { asInt(it["index"]) == asInt(v) }) ?: return v
        Ops.findOrAddRxGroup(target, g["name"] as String, (g["ids"] as? List<*>) ?: emptyList<Any?>())
        return g["name"]
    }

    private fun translateScanList(target: Doc, ref: Doc, v: Any?): Any? {
        val i = asInt(v) ?: return v
        if (i == 0) return 0
        val name = items(ref, "scan_lists").firstOrNull { asInt(it["index"]) == i }?.get("name") ?: return 0
        return items(target, "scan_lists").firstOrNull { it["name"] == name }?.get("index") ?: 0
    }

    private fun fillChannel(dst: MutableMap<String, Any?>, src: Map<String, Any?>, target: Doc, ref: Doc) {
        val ids = (target["radio_ids"] as? List<*>)?.size ?: 0
        val keep = dst["radio_id_index"]
        dst.keys.retainAll(src.keys + "number")
        for ((k, v) in src) {
            if (k == "number") continue
            dst[k] = when (k) {
                "tx_contact" -> translateTalkGroup(target, ref, v)
                "rx_group" -> translateRxGroup(target, ref, v)
                "scan_list" -> translateScanList(target, ref, v)
                "radio_id_index" -> (keep ?: v).let { if (asInt(it) == null || asInt(it)!! >= ids) 0 else it }
                else -> copy(v)
            }
        }
    }

    /** Channel numbers in `target` for the channels `nums` of `ref` (matched by name; channels the target lacks are dropped). */
    private fun mapMembers(ref: Doc, target: Doc, nums: Any?): ArrayList<Any?> {
        val refNames = items(ref, "channels").map { it["name"] }
        val tgtNames = items(target, "channels").map { it["name"] }
        val out = ArrayList<Any?>()
        for (n in (nums as? List<*>) ?: emptyList<Any?>()) {
            val name = refNames.getOrNull((asInt(n) ?: 0) - 1) ?: continue
            val at = tgtNames.indexOf(name)
            if (at >= 0 && out.none { asInt(it) == at + 1 }) out.add(at + 1)
        }
        return out
    }

    // --- roaming: channels and zones are matched by name, like the compare screen does
    private fun roamMap(doc: Doc): MutableMap<String, Any?> = doc.getOrPut("roaming") {
        linkedMapOf<String, Any?>("auto_roaming" to false, "timer" to 1, "zone" to 1, "channels" to ArrayList<Any?>(), "zones" to ArrayList<Any?>())
    }.obj()

    private fun roamList(doc: Doc, key: String): List<MutableMap<String, Any?>> = (roamMap(doc)[key] as? List<*>)?.map { it.obj() } ?: emptyList()

    private fun mapRoamMembers(ref: Doc, target: Doc, nums: Any?): ArrayList<Any?> {
        val refNames = roamList(ref, "channels").map { it["name"] }
        val tgtNames = roamList(target, "channels").map { it["name"] }
        val out = ArrayList<Any?>()
        for (n in (nums as? List<*>) ?: emptyList<Any?>()) {
            val name = refNames.getOrNull((asInt(n) ?: 0) - 1) ?: continue
            val at = tgtNames.indexOf(name)
            if (at >= 0 && out.none { asInt(it) == at + 1 }) out.add(at + 1)
        }
        return out
    }

    /** Auto roaming, the timer and the selected zone (found again by name) go back to what the reference has. */
    private fun revertRoamingSetup(target: Doc, ref: Doc) {
        val rr = ref["roaming"] as? Map<*, *> ?: return
        val t = roamMap(target)
        t["auto_roaming"] = rr["auto_roaming"]; t["timer"] = rr["timer"]
        val name = roamList(ref, "zones").firstOrNull { asInt(it["index"]) == asInt(rr["zone"]) }?.get("name")
        val at = roamList(target, "zones").firstOrNull { it["name"] == name }?.get("index")
        if (at != null) t["zone"] = at
    }

    private fun revertRoamingItem(target: Doc, ref: Doc, channels: Boolean, key: String) {
        val kind = if (channels) "channels" else "zones"
        val t = Diff.roamingSection(target, kind)[key]
        val r = Diff.roamingSection(ref, kind)[key]
        if (t == null && r == null) return
        if (channels) when {
            r == null -> Ops.removeRoamingChannels(target, listOf(asInt(t!!["index"])))
            t == null -> Ops.addRoamingChannel(target, r["name"] as String, r["rx"], r["tx"], r["color_code"], r["slot"])
            else -> for (k in listOf("name", "rx", "tx", "color_code", "slot")) (t as MutableMap<String, Any?>)[k] = r[k]
        } else when {
            r == null -> Ops.removeRoamingZones(target, listOf(asInt(t!!["index"])))
            t == null -> Ops.addRoamingZone(target, r["name"] as String, mapRoamMembers(ref, target, r["channels"]))
            else -> (t as MutableMap<String, Any?>)["channels"] = mapRoamMembers(ref, target, r["channels"])
        }
    }

    /** The APRS settings go back as they were; report channels are found again by channel name, since numbers may have shifted. */
    @Suppress("UNCHECKED_CAST")
    private fun revertAprs(target: Doc, ref: Doc) {
        val r = ref["aprs"] as? Map<*, *> ?: return
        val t = target["aprs"] as? MutableMap<String, Any?> ?: return
        for ((k, v) in r) if (k != "report_channels") t[k as String] = copy(v)
        val refNames = items(ref, "channels").map { it["name"] }
        val tgtNames = items(target, "channels").map { it["name"] }
        t["report_channels"] = ArrayList<Any?>(((r["report_channels"] as? List<*>) ?: emptyList<Any?>()).map { n ->
            val i = asInt(n) ?: 0
            if (i == 0) 0 else (refNames.getOrNull(i - 1)?.let { nm -> tgtNames.indexOf(nm).let { if (it >= 0) it + 1 else 0 } } ?: 0)
        })
    }

    fun item(target: Doc, ref: Doc, section: String, key: String) {
        if (section == "settings") { target["settings"] = copy(ref["settings"]); return }
        if (section == "vfo") {                                   // a VFO is put back as a whole, references and all
            val rv = (ref["vfo"] as? Map<*, *>)?.get(key)?.obj() ?: return
            @Suppress("UNCHECKED_CAST")
            val all = (target["vfo"] as? MutableMap<String, Any?>) ?: LinkedHashMap<String, Any?>().also { target["vfo"] = it }
            @Suppress("UNCHECKED_CAST")
            val dst = (all[key] as? MutableMap<String, Any?>) ?: LinkedHashMap<String, Any?>().also { all[key] = it }
            fillChannel(dst, rv, target, ref)
            return
        }
        if (section == "one_key") {                               // key is "table:position"; the entry is put back as it was
            val table = key.substringBefore(':'); val at = (key.substringAfter(':').toIntOrNull() ?: return) - 1
            val rr = ((ref["one_key"] as? Map<*, *>)?.get(table) as? List<*>)?.getOrNull(at)?.obj() ?: return
            val tr = ((target["one_key"] as? Map<*, *>)?.get(table) as? List<*>)?.getOrNull(at)?.obj() ?: return
            tr.clear(); tr.putAll(copy(rr) as Map<String, Any?>)
            return
        }
        if (section == "roaming") { revertRoamingSetup(target, ref); return }
        if (section == "aprs") { revertAprs(target, ref); return }
        if (section == "dtmf") {                                  // the DTMF settings and encode entries go back as they were
            val r = ref["dtmf"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["dtmf"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "two_tone") {                              // the Two Tone settings, decode table and encode entries go back as they were
            val r = ref["two_tone"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["two_tone"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "five_tone") {                             // the Five Tone settings, message codes, PTT IDs and special calls go back as they were
            val r = ref["five_tone"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["five_tone"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "mdc1200") {                               // the MDC1200 IDs, timing and contact table go back as they were
            val r = ref["mdc1200"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["mdc1200"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "analog_contacts") {                       // the analog contact list goes back as it was
            val r = ref["analog_contacts"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["analog_contacts"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "digital_emergency") {                     // the emergency system list goes back as it was
            val r = ref["digital_emergency"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["digital_emergency"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "encryption_keys") {                       // the key list goes back as it was (the reference never carries key bytes)
            val r = ref["encryption_keys"] as? Map<*, *> ?: return
            @Suppress("UNCHECKED_CAST") val t = target["encryption_keys"] as? MutableMap<String, Any?> ?: return
            t.clear(); t.putAll(copy(r) as Map<String, Any?>)
            return
        }
        if (section == "roaming_channels" || section == "roaming_zones") { revertRoamingItem(target, ref, section == "roaming_channels", key); return }
        if (section !in SECTIONS) throw PlanError("this kind of change can't be undone one item at a time")
        val t = Diff.keyedSection(target, section)[key]
        val r = Diff.keyedSection(ref, section)[key]
        if (t == null && r == null) return
        when (section) {
            "channels" -> when {
                r == null -> Ops.removeChannels(target, listOf(asInt(t!!["number"])!!))
                t == null -> { val n = LinkedHashMap<String, Any?>(); fillChannel(n, r, target, ref); list(target, "channels").add(n); Ops.renumber(target) }
                else -> fillChannel(t as MutableMap<String, Any?>, r, target, ref)
            }
            "talk_groups" -> when {
                r == null -> Ops.removeTalkGroup(target, t!!["index"])
                t == null -> Ops.findOrAddTalkGroup(target, r["name"] as String, asInt(r["id"])!!, r["type"] as? String ?: "group")
                else -> {
                    val old = t["name"]; val new = r["name"]
                    (t as MutableMap<String, Any?>)["name"] = new
                    for (c in items(target, "channels")) if (c["tx_contact"] == old) c["tx_contact"] = new
                }
            }
            "zones" -> when {
                r == null -> Ops.removeZone(target, asInt(t!!["number"])!!)
                t == null -> Ops.addZone(target, r["name"] as String, mapMembers(ref, target, r["channels"]).map { asInt(it)!! })
                else -> (t as MutableMap<String, Any?>)["channels"] = mapMembers(ref, target, r["channels"])
            }
            "scan_lists" -> when {
                r == null -> {
                    val idx = asInt(t!!["index"])
                    list(target, "scan_lists").removeAll { it === t }
                    for (c in items(target, "channels")) if (asInt(c["scan_list"]) == idx) c["scan_list"] = 0
                }
                t == null -> Ops.addScanList(target, r["name"] as String, mapMembers(ref, target, r["channels"]).map { asInt(it)!! })
                else -> (t as MutableMap<String, Any?>)["channels"] = mapMembers(ref, target, r["channels"])
            }
            "quick_messages" -> {
                val msgs = list(target, "quick_messages")
                if (r == null) msgs.removeAll { it === t }                                   // an added message: undo removes it
                else if (t == null) {                                                         // a removed one: put it back where it was
                    val at = items(ref, "quick_messages").indexOfFirst { it["text"] == key }
                    msgs.add(minOf(at, msgs.size), linkedMapOf<String, Any?>("index" to 0, "text" to r["text"]))
                }
                msgs.forEachIndexed { i, m -> m.obj()["index"] = i + 1 }
            }
            "rx_groups" -> when {
                r == null -> {
                    if (items(target, "channels").any { it["rx_group"] == t!!["name"] }) throw PlanError("RX group '${t!!["name"]}' is still used by channels")
                    list(target, "rx_groups").removeAll { it === t }
                }
                t == null -> Ops.findOrAddRxGroup(target, r["name"] as String, (r["ids"] as? List<*>) ?: emptyList<Any?>())
                else -> (t as MutableMap<String, Any?>)["ids"] = copy(r["ids"])
            }
        }
    }

    /** Contacts, matched by DMR ID. */
    fun contact(current: List<Contact>, ref: List<Contact>, key: String): List<Contact> {
        val t = current.firstOrNull { it.dmrId.toString() == key }
        val r = ref.firstOrNull { it.dmrId.toString() == key }
        return when {
            t == null && r == null -> current
            r == null -> current.filter { it !== t }
            t == null -> current + r
            else -> current.map { if (it === t) r else it }
        }
    }

    /** Undo every change that can be undone item by item. Returns how many were undone; the rest are left as they are. */
    fun all(target: Doc, ref: Doc): Int {
        var n = 0
        val skip = HashSet<String>()
        repeat(2000) {
            val next = Diff.docs(ref, target).sections.filter { supported(it.key) }
                .flatMap { s -> s.items.map { s.key to it } }.firstOrNull { (s, i) -> "$s/${i.key}" !in skip } ?: return n
            val id = "${next.first}/${next.second.key}"
            val before = Json.write(target, sortKeys = true)
            try { item(target, ref, next.first, next.second.key) } catch (e: PlanError) { skip.add(id); return@repeat }
            if (Json.write(target, sortKeys = true) == before) skip.add(id) else n++
        }
        return n
    }
}
