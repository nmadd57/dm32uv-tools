package dm32.core

import dm32.core.Codeplug.Companion.MAX_CHANNELS
import dm32.core.Codeplug.Companion.MAX_ZONES

/**
 * High-level operations on the exported document (what a UI calls). They keep cross references
 * consistent and never touch bytes: the result is a document that [Codeplug.apply] validates and patches.
 */
object Ops {
    private fun analogDefaults(): MutableMap<String, Any?> = linkedMapOf(
        "mode" to "analog", "forbid_tx" to false, "power" to "high", "lone_worker" to false, "bandwidth" to "25k",
        "scan_add" to false, "scan_list" to 0, "forbid_talkaround" to false, "aprs_rx" to false,
        "emergency_indicator" to false, "emergency_ack" to false, "emergency_system" to 0,
        "squelch" to 3, "rx_squelch_mode" to "carrier/ctc", "ptt_id_type" to "off", "ptt_id" to 0,
        "vox" to false, "scramble" to false, "compander" to false, "talkback" to false, "ptt_id_display" to false,
        "rx_tone" to null, "tx_tone" to null)

    private fun digitalDefaults(): MutableMap<String, Any?> = linkedMapOf(
        "mode" to "digital", "forbid_tx" to false, "power" to "high", "lone_worker" to false, "bandwidth" to "12.5k",
        "scan_add" to false, "scan_list" to 0, "forbid_talkaround" to false, "aprs_rx" to false, "squelch" to 3,
        "emergency_indicator" to false, "emergency_ack" to false, "emergency_system" to 0, "aprs_report_channel" to 0,
        "rx_squelch_mode" to "carrier/ctc", "ptt_id_type" to "off", "color_code" to 1, "timeslot" to "TS1",
        "encryption" to false, "short_data_confirm" to false, "tdma_direct" to false,
        "private_confirm" to false, "rx_group" to 0, "rx_tone" to null, "tx_tone" to null)

    fun defaultsFor(digital: Boolean) = if (digital) digitalDefaults() else analogDefaults()

    private fun section(doc: Doc, name: String): MutableList<Any?> {
        val v = doc[name]
        if (v == null) { val l = ArrayList<Any?>(); doc[name] = l; return l }
        return v.arr()
    }

    private fun channels(doc: Doc) = doc["channels"].arr()

    fun renumber(doc: Doc) {
        channels(doc).forEachIndexed { i, c -> c.obj()["number"] = i + 1 }
        (doc["zones"] as? List<*>)?.forEachIndexed { i, z -> z.obj()["number"] = i + 1 }
    }

    /** Resolve a reference (name or number) against doc[section] -> index. */
    fun refIndex(doc: Doc, sec: String, v: Any?, what: String): Int {
        asInt(v)?.let { return it }
        val hits = ((doc[sec] as? List<*>) ?: emptyList<Any?>()).map { it.obj() }.filter { it["name"] == v }.map { asInt(it["index"])!! }
        if (hits.size != 1) throw PlanError("$what '$v': ${if (hits.isEmpty()) "no such name" else "ambiguous, use the number"}")
        return hits[0]
    }

    private fun freeIndex(items: List<Any?>, limit: Int, what: String): Int {
        val used = items.mapNotNull { asInt(it.obj()["index"]) }.toSet()
        for (i in 1..limit) if (i !in used) return i
        throw PlanError("no free $what slot")
    }

    private fun nonNull(m: Map<String, Any?>) = m.filterValues { it != null }

    // ------------------------------------------------------------------ channels
    /** Append an analog channel (digital ones: use [addDmrChannel]). Returns its number. */
    fun addChannel(doc: Doc, name: String, rx: Any?, tx: Any? = null, fields: Map<String, Any?> = emptyMap()): Int {
        if (channels(doc).size >= MAX_CHANNELS) throw PlanError("channel table is full")
        val f = LinkedHashMap(fields)
        if (!f.containsKey("mode")) f["mode"] = "analog"
        if (f["mode"] == "digital" || f["mode"] == "fixed_digital") throw PlanError("use add_dmr_channel for digital channels")
        val ch = analogDefaults(); ch.putAll(nonNull(f))
        ch["name"] = name; ch["rx"] = rx; ch["tx"] = tx ?: rx
        if ((doc["radio_ids"] as? List<*>)?.isNotEmpty() == true && !ch.containsKey("radio_id_index")) ch["radio_id_index"] = 0
        channels(doc).add(ch)
        renumber(doc)
        return channels(doc).size
    }

    /** Remove channels and renumber; zones and scan lists drop them and follow the renumbering. Returns removed names. */
    /** Remove digital emergency systems (1-based) and keep the channels that use them right: a channel on a removed system goes to none,
     *  and a channel on a later system follows its system up. Returns the removed names. */
    fun removeEmergencySystems(doc: Doc, numbers: List<Int>): List<String> {
        val dd = doc["digital_emergency"] as? MutableMap<String, Any?>
        if (dd == null || dd.isEmpty()) throw PlanError("this image has no emergency block (0x10)")
        val systems = dd["systems"].arr()
        val gone = numbers.toSortedSet()
        val bad = gone.filter { it !in 1..systems.size }
        if (bad.isNotEmpty()) throw PlanError("no such emergency system(s): $bad")
        val newnum = HashMap<Int, Int>(); var k = 0
        for (old in 1..systems.size) if (old !in gone) { k++; newnum[old] = k }
        val removed = gone.map { systems[it - 1].obj()["name"] as String }
        dd["systems"] = ArrayList<Any?>(systems.filterIndexed { i, _ -> (i + 1) !in gone })
        for (c in (doc["channels"] as? List<*>) ?: emptyList<Any?>()) {
            val m = c as? MutableMap<String, Any?> ?: continue
            val v = if (isInt(m["emergency_system"])) asInt(m["emergency_system"]) else null
            if (v != null && v != 0) m["emergency_system"] = newnum[v] ?: 0
        }
        return removed
    }

    private fun encKeys(doc: Doc): MutableList<Any?> {
        val d = doc["encryption_keys"] as? Map<*, *>
        if (d == null || d.isEmpty()) throw PlanError("this image has no key block (0x10)")
        @Suppress("UNCHECKED_CAST")
        return d["keys"] as MutableList<Any?>
    }

    /** Append a key slot (up to 8). `key` is hex digits and is required for every type but none; it stays write-only. */
    fun addEncryptionKey(doc: Doc, name: String, type: String, key: String? = null) {
        val keys = encKeys(doc)
        if (keys.size >= 8) throw PlanError("all 8 key slots are in use")
        val e = linkedMapOf<String, Any?>("name" to name, "type" to type)
        if (key != null) e["key"] = key
        keys.add(e)
    }

    /** Replace the key of slot `number` (1-based); the type stays as it is. */
    fun setEncryptionKey(doc: Doc, number: Int, key: String) {
        val keys = encKeys(doc)
        if (number !in 1..keys.size || keys[number - 1].obj()["slot"] == "unused") throw PlanError("no encryption key in slot $number")
        @Suppress("UNCHECKED_CAST")
        (keys[number - 1] as MutableMap<String, Any?>)["key"] = key
    }

    /** Remove key slots (1-based). Later keys move up and keep their key bytes (each carries a `from` pointer, never the key itself). A channel
     *  that used a removed key stops encrypting (key none, encryption off); a channel on a later key follows its key up. Returns the removed names. */
    fun removeEncryptionKeys(doc: Doc, numbers: List<Int>): List<String> {
        val keys = encKeys(doc)
        val gone = numbers.toSortedSet()
        val bad = gone.filter { it !in 1..keys.size || keys[it - 1].obj()["slot"] == "unused" }
        if (bad.isNotEmpty()) throw PlanError("no such encryption key slot(s): $bad")
        val newnum = HashMap<Int, Int>(); var k = 0
        for (old in 1..keys.size) if (old !in gone) { k++; newnum[old] = k }
        val kept = ArrayList<Any?>()
        for (old in 1..keys.size) {
            if (old in gone) continue
            val e = LinkedHashMap<String, Any?>(keys[old - 1].obj())
            if (e["slot"] != "unused" && !e.containsKey("from")) e["from"] = old
            kept.add(e)
        }
        while (kept.isNotEmpty() && kept.last().obj()["slot"] == "unused") kept.removeAt(kept.size - 1)
        val removed = gone.map { keys[it - 1].obj()["name"] as String }
        @Suppress("UNCHECKED_CAST")
        (doc["encryption_keys"] as MutableMap<String, Any?>)["keys"] = kept
        for (c in (doc["channels"] as? List<*>) ?: emptyList<Any?>()) {
            val m = c as? MutableMap<String, Any?> ?: continue
            val v = if (isInt(m["encryption_key"])) asInt(m["encryption_key"]) else null
            if (v != null && v != 0) {
                if (v in gone || v !in newnum) {
                    m["encryption_key"] = 0
                    if (m.containsKey("encryption")) m["encryption"] = false
                } else m["encryption_key"] = newnum[v]!!
            }
        }
        return removed
    }

    fun removeChannels(doc: Doc, numbers: Collection<Int>): List<String> {
        val nums = numbers.toSortedSet().toList()
        val n = channels(doc).size
        val bad = nums.filter { it !in 1..n }
        if (bad.isNotEmpty()) throw PlanError("no such channel(s): $bad")
        val gone = nums.toSet()
        val newnum = HashMap<Int, Int>()
        var k = 0
        for (old in 1..n) if (old !in gone) { k++; newnum[old] = k }
        val removed = channels(doc).map { it.obj() }.filter { asInt(it["number"]) in gone }.map { it["name"] as String }
        val kept = channels(doc).filter { asInt(it.obj()["number"]) !in gone }
        doc["channels"] = ArrayList(kept)
        for (sec in listOf("zones", "scan_lists"))
            for (item in (doc[sec] as? List<*>) ?: emptyList<Any?>()) {
                val m = item.obj()
                m["channels"] = ArrayList<Any?>(((m["channels"] as? List<*>) ?: emptyList<Any?>()).mapNotNull { newnum[asInt(it)] })
            }
        (doc["aprs"] as? MutableMap<String, Any?>)?.let { a ->          // APRS report channels: a removed channel becomes "current channel" (0)
            (a["report_channels"] as? List<*>)?.let { rc ->
                a["report_channels"] = ArrayList<Any?>(rc.map { c -> val n = asInt(c) ?: 0; if (n == 0) 0 else (newnum[n] ?: 0) })
            }
        }
        ((doc["digital_emergency"] as? Map<*, *>)?.get("systems") as? List<*>)?.forEach { e ->      // emergency revert channels: a removed channel becomes "none" (0)
            (e as? MutableMap<String, Any?>)?.let { m ->
                val n = if (isInt(m["revert_channel"])) asInt(m["revert_channel"]) else null
                if (n != null && n != 0) m["revert_channel"] = newnum[n] ?: 0
            }
        }
        renumber(doc)
        return removed
    }

    // ------------------------------------------------------------------ talk groups / rx groups
    fun findOrAddTalkGroup(doc: Doc, name: String, dmrId: Int, callType: String = "group"): Int {
        val tgs = section(doc, "talk_groups")
        for (t in tgs) if (same(t.obj()["id"], dmrId) && t.obj()["type"] == callType) return asInt(t.obj()["index"])!!
        val idx = freeIndex(tgs, 169, "talk group")
        tgs.add(linkedMapOf<String, Any?>("index" to idx, "name" to name, "id" to dmrId, "type" to callType))
        tgs.sortBy { asInt(it.obj()["index"]) }
        return idx
    }

    /** Remove a talk group; channels using it must be reassigned (or the call is refused). Returns number reassigned. */
    fun removeTalkGroup(doc: Doc, ref: Any?, reassign: Any? = null): Int {
        val idx = refIndex(doc, "talk_groups", ref, "talk group")
        val users = channels(doc).map { it.obj() }.filter {
            val tc = it["tx_contact"]
            !(tc == null || (isInt(tc) && asInt(tc) == 0)) && refIndex(doc, "talk_groups", tc, "tx_contact") == idx
        }
        if (users.isNotEmpty() && reassign == null)
            throw PlanError("talk group $idx is used by channel(s) ${users.map { it["number"] }}; pass a replacement or remove them first")
        for (c in users) c["tx_contact"] = reassign ?: 0
        doc["talk_groups"] = ArrayList(doc["talk_groups"].arr().filter { asInt(it.obj()["index"]) != idx })
        return users.size
    }

    fun findOrAddRxGroup(doc: Doc, name: String, ids: List<Any?>): Int {
        val groups = section(doc, "rx_groups")
        for (g in groups) if (same(g.obj()["ids"], ids)) return asInt(g.obj()["index"])!!
        val idx = freeIndex(groups, 32, "rx group")
        groups.add(linkedMapOf<String, Any?>("index" to idx, "name" to name.take(11), "ids" to ArrayList(ids)))
        groups.sortBy { asInt(it.obj()["index"]) }
        return idx
    }

    // ------------------------------------------------------------------ DMR channel
    /**
     * Add a digital channel. The transmit talk group is either an existing one (`tg`: name or number) or
     * (tgName, tgId[, tgType]) which is created if no talk group has that ID/type yet. `rxGroup` is an
     * existing group (name/number) or a list of DMR IDs (a group is found or created).
     */
    fun addDmrChannel(doc: Doc, name: String, rx: Any?, tx: Any? = null, colorCode: Int = 1, timeslot: String = "TS1",
                      tgName: String? = null, tgId: Int? = null, tgType: String = "group", tg: Any? = null,
                      rxGroup: Any? = null, fields: Map<String, Any?> = emptyMap()): Int {
        if (channels(doc).size >= MAX_CHANNELS) throw PlanError("channel table is full")
        val tgIdx = when {
            tg != null -> refIndex(doc, "talk_groups", tg, "talk group")
            tgId != null -> findOrAddTalkGroup(doc, tgName ?: "TG $tgId", tgId, tgType)
            else -> 0
        }
        var rxg = 0
        if (rxGroup != null) {
            rxg = if (rxGroup is List<*>) findOrAddRxGroup(doc, "RXG $name".take(11), rxGroup)
            else refIndex(doc, "rx_groups", rxGroup, "rx group")
        }
        val ch = digitalDefaults(); ch.putAll(nonNull(fields))
        ch["name"] = name; ch["rx"] = rx; ch["tx"] = tx ?: rx; ch["color_code"] = colorCode; ch["timeslot"] = timeslot
        ch["rx_group"] = rxg; ch["tx_contact"] = tgIdx
        if ((doc["radio_ids"] as? List<*>)?.isNotEmpty() == true && !ch.containsKey("radio_id_index")) ch["radio_id_index"] = 0
        channels(doc).add(ch)
        renumber(doc)
        return channels(doc).size
    }

    // ------------------------------------------------------------------ roaming zones and channels
    private fun roam(doc: Doc): MutableMap<String, Any?> =
        doc.getOrPut("roaming") {
            linkedMapOf<String, Any?>("auto_roaming" to false, "timer" to 1, "zone" to 1, "channels" to ArrayList<Any?>(), "zones" to ArrayList<Any?>())
        }.obj()

    /** Append a roaming channel; returns its number. */
    fun addRoamingChannel(doc: Doc, name: String, rx: Any?, tx: Any? = null, colorCode: Any? = 0, slot: Any? = 1): Int {
        val chans = roam(doc)["channels"].arr()
        if (chans.size >= Codeplug.RC_MAX) throw PlanError("all ${Codeplug.RC_MAX} roaming channel slots are used")
        val n = chans.size + 1
        chans.add(linkedMapOf<String, Any?>("index" to n, "name" to name, "rx" to rx, "tx" to (tx ?: rx), "color_code" to colorCode, "slot" to slot))
        return n
    }

    private fun renumberPlan(items: List<Any?>, numbers: List<Any?>, what: String): Pair<Set<Int>, Map<Int, Int>> {
        val n = items.size
        val nums = numbers.filter { isInt(it) }.map { asInt(it)!! }.toSortedSet().toList()
        val bad = numbers.filter { !isInt(it) || asInt(it) !in 1..n }
        if (bad.isNotEmpty()) throw PlanError("no such roaming $what(s): $bad")
        val gone = nums.toSet()
        val newnum = HashMap<Int, Int>()
        var k = 0
        for (old in 1..n) if (old !in gone) { k++; newnum[old] = k }
        return gone to newnum
    }

    /** Remove roaming channels and renumber; zones drop them and follow the renumbering. */
    fun removeRoamingChannels(doc: Doc, numbers: List<Any?>): List<String> {
        val r = roam(doc)
        val chans = r["channels"].arr()
        val (gone, newnum) = renumberPlan(chans, numbers, "channel")
        val removed = chans.filter { asInt(it.obj()["index"]) in gone }.map { it.obj()["name"] as String }
        r["channels"] = ArrayList<Any?>(chans.filter { asInt(it.obj()["index"]) !in gone }.map {
            LinkedHashMap(it.obj()).also { m -> m["index"] = newnum[asInt(it.obj()["index"])] } })
        for (z in r["zones"].arr()) {
            val m = z.obj()
            m["channels"] = ArrayList<Any?>(m["channels"].arr().mapNotNull { c -> newnum[asInt(c)] })
        }
        return removed
    }

    /** Append a roaming zone with the given member channel numbers; returns its number. */
    fun addRoamingZone(doc: Doc, name: String, channels: List<*> = emptyList<Any?>()): Int {
        val zones = roam(doc)["zones"].arr()
        if (zones.size >= Codeplug.RZ_MAX) throw PlanError("all ${Codeplug.RZ_MAX} roaming zone slots are used")
        val n = zones.size + 1
        zones.add(linkedMapOf<String, Any?>("index" to n, "name" to name, "channels" to ArrayList<Any?>(channels)))
        return n
    }

    /** Remove roaming zones and renumber. The selected zone follows its zone; if it was removed, zone 1 is selected. */
    fun removeRoamingZones(doc: Doc, numbers: List<Any?>): List<String> {
        val r = roam(doc)
        val zones = r["zones"].arr()
        val (gone, newnum) = renumberPlan(zones, numbers, "zone")
        val removed = zones.filter { asInt(it.obj()["index"]) in gone }.map { it.obj()["name"] as String }
        r["zones"] = ArrayList<Any?>(zones.filter { asInt(it.obj()["index"]) !in gone }.map {
            LinkedHashMap(it.obj()).also { m -> m["index"] = newnum[asInt(it.obj()["index"])] } })
        r["zone"] = newnum[asInt(r["zone"])] ?: 1
        return removed
    }

    // ------------------------------------------------------------------ quick text messages
    const val MAX_QUICK = 20

    fun addQuickMessage(doc: Doc, text: String): Int {
        val msgs = section(doc, "quick_messages")
        if (msgs.size >= MAX_QUICK) throw PlanError("all $MAX_QUICK quick message slots are used")
        msgs.add(linkedMapOf<String, Any?>("index" to msgs.size + 1, "text" to text))
        return msgs.size
    }

    /** Remove a message; later ones move up so the slots stay contiguous. */
    fun removeQuickMessage(doc: Doc, slot: Int) {
        val msgs = (doc["quick_messages"] as? List<*>) ?: emptyList<Any?>()
        val keep = msgs.filter { asInt(it.obj()["index"]) != slot }
        if (keep.size == msgs.size) throw PlanError("no quick message in slot $slot")
        doc["quick_messages"] = ArrayList<Any?>(keep.mapIndexed { i, m -> linkedMapOf<String, Any?>("index" to i + 1, "text" to m.obj()["text"]) })
    }

    // ------------------------------------------------------------------ transmit block
    private fun setForbidTx(doc: Doc, numbers: List<Any?>?, value: Boolean): Int {
        val all = section(doc, "channels")
        val targets: List<Doc> = if (numbers == null) all.map { it.obj() } else {
            val byNumber = all.associateBy { asInt(it.obj()["number"]) }
            val nums = numbers.distinct()
            val bad = nums.filter { !isInt(it) || byNumber[asInt(it)] == null }
            if (bad.isNotEmpty()) throw PlanError("no such channel(s): ${Json.write(bad)}")
            nums.map { byNumber.getValue(asInt(it)).obj() }
        }
        var changed = 0
        for (c in targets) if (c["forbid_tx"] != value) { c["forbid_tx"] = value; changed++ }
        return changed
    }

    /**
     * Set the "forbid transmit" flag on channels (every channel when [numbers] is null). Frequencies are kept, so
     * [allowTransmit] puts a channel back exactly as it was. Unknown channel numbers are refused before anything
     * changes. Returns how many channels were changed.
     */
    fun blockTransmit(doc: Doc, numbers: List<Any?>? = null): Int = setForbidTx(doc, numbers, true)

    /** Clear the "forbid transmit" flag (every channel when [numbers] is null): the manual allow after a global block. */
    fun allowTransmit(doc: Doc, numbers: List<Any?>? = null): Int = setForbidTx(doc, numbers, false)

    // ------------------------------------------------------------------ zones
    fun addZone(doc: Doc, name: String, chans: List<Int> = emptyList()): Int {
        val zones = section(doc, "zones")
        if (zones.size >= MAX_ZONES) throw PlanError("zone table is full")
        zones.add(linkedMapOf<String, Any?>("number" to zones.size + 1, "name" to name, "channels" to ArrayList<Any?>(chans)))
        return zones.size
    }

    fun zoneBy(doc: Doc, ref: Any?): MutableMap<String, Any?> {
        val zs = (doc["zones"] as? List<*>) ?: emptyList<Any?>()
        asInt(ref)?.let {
            if (it !in 1..zs.size) throw PlanError("no zone $it")
            return zs[it - 1].obj()
        }
        val hits = zs.map { it.obj() }.filter { it["name"] == ref }
        if (hits.size != 1) throw PlanError("zone '$ref': ${if (hits.isEmpty()) "no such zone" else "ambiguous"}")
        return hits[0]
    }

    fun zoneAddChannels(doc: Doc, ref: Any?, chans: List<Int>) {
        val z = zoneBy(doc, ref)
        val list = z["channels"].arr()
        for (c in chans) {
            if (c !in 1..channels(doc).size) throw PlanError("no such channel $c")
            if (list.none { asInt(it) == c }) list.add(c)
        }
        if (list.size > 64) throw PlanError("a zone holds at most 64 channels")
    }

    fun removeZone(doc: Doc, ref: Any?) {
        val z = zoneBy(doc, ref)
        val zones = doc["zones"].arr()
        zones.removeAll { it === z }
        zones.forEachIndexed { i, zz -> zz.obj()["number"] = i + 1 }
    }

    // ------------------------------------------------------------------ scan lists
    fun addScanList(doc: Doc, name: String, chans: List<Int> = emptyList()): Int {
        val sl = section(doc, "scan_lists")
        sl.add(linkedMapOf<String, Any?>("index" to sl.size + 1, "name" to name, "channels" to ArrayList<Any?>(chans)))
        return sl.size
    }
}
