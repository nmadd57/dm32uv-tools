package dm32.core

/**
 * Language-neutral edit scenarios (vectors/scenarios.json), identical to dm32/scenarios.py:
 *   {"set": [path...], "value": v}   {"update": [path...], "values": {...}, "remove": [keys]}   {"op": name, "args": {...}}
 */
object Scenarios {
    private fun walk(doc: Any?, path: List<Any?>): Any? {
        var cur = doc
        for (p in path) cur = if (p is String) cur.obj()[p] else cur.arr()[asInt(p)!!]
        return cur
    }

    fun run(doc: Doc, steps: List<Any?>) {
        for (x in steps) {
            val st = x.obj()
            when {
                "set" in st -> {
                    val path = st["set"].arr()
                    val target = walk(doc, path.dropLast(1))
                    val last = path.last()
                    if (last is String) target.obj()[last] = st["value"] else target.arr()[asInt(last)!!] = st["value"]
                }
                "update" in st -> {
                    val t = walk(doc, st["update"].arr()).obj()
                    (st["values"] as? Map<*, *>)?.forEach { (k, v) -> t[k as String] = v }
                    (st["remove"] as? List<*>)?.forEach { t.remove(it as String) }
                }
                st["op"] == "__pop_first_channel" -> doc["channels"].arr().removeAt(0)
                "op" in st -> dispatch(doc, st["op"] as String, ((st["args"] as? Map<*, *>) ?: emptyMap<String, Any?>()).entries.associate { it.key as String to it.value })
                else -> throw IllegalArgumentException("bad step $st")
            }
        }
    }

    private fun ints(v: Any?): List<Int> = (v as List<*>).map { asInt(it)!! }

    private fun dispatch(doc: Doc, op: String, a: Map<String, Any?>) {
        fun rest(vararg known: String) = a.filterKeys { it !in known }
        when (op) {
            "add_channel" -> Ops.addChannel(doc, a["name"] as String, a["rx"], a["tx"], rest("name", "rx", "tx"))
            "add_dmr_channel" -> Ops.addDmrChannel(doc, a["name"] as String, a["rx"], a["tx"],
                colorCode = asInt(a["color_code"]) ?: 1, timeslot = (a["timeslot"] as? String) ?: "TS1",
                tgName = a["tg_name"] as? String, tgId = asInt(a["tg_id"]), tgType = (a["tg_type"] as? String) ?: "group",
                tg = a["tg"], rxGroup = a["rx_group"],
                fields = rest("name", "rx", "tx", "color_code", "timeslot", "tg_name", "tg_id", "tg_type", "tg", "rx_group"))
            "remove_channels" -> Ops.removeChannels(doc, ints(a["numbers"]))
            "remove_emergency_systems" -> Ops.removeEmergencySystems(doc, ints(a["numbers"]))
            "add_encryption_key" -> Ops.addEncryptionKey(doc, a["name"] as String, a["type_"] as String, a["key"] as String?)
            "set_encryption_key" -> Ops.setEncryptionKey(doc, asInt(a["number"])!!, a["key"] as String)
            "remove_encryption_keys" -> Ops.removeEncryptionKeys(doc, ints(a["numbers"]))
            "find_or_add_talk_group" -> Ops.findOrAddTalkGroup(doc, a["name"] as String, asInt(a["dmr_id"])!!, (a["call_type"] as? String) ?: "group")
            "remove_talk_group" -> Ops.removeTalkGroup(doc, a["ref"], a["reassign"])
            "import_channels_csv" -> CsvLists.channelsFromCsv(doc, a["text"] as String, (a["replace"] as? Boolean) ?: false)
            "import_zones_csv" -> CsvLists.zonesFromCsv(doc, a["text"] as String, (a["replace"] as? Boolean) ?: false)
            "block_transmit" -> Ops.blockTransmit(doc, a["numbers"] as List<*>?)
            "allow_transmit" -> Ops.allowTransmit(doc, a["numbers"] as List<*>?)
            "add_quick_message" -> Ops.addQuickMessage(doc, a["text"] as String)
            "remove_quick_message" -> Ops.removeQuickMessage(doc, asInt(a["slot"])!!)
            "add_zone" -> Ops.addZone(doc, a["name"] as String, ints(a["channels"] ?: emptyList<Any?>()))
            "zone_add_channels" -> Ops.zoneAddChannels(doc, a["ref"], ints(a["channels"]))
            "remove_zone" -> Ops.removeZone(doc, a["ref"])
            "add_roaming_channel" -> Ops.addRoamingChannel(doc, a["name"] as String, a["rx"], a["tx"], a["color_code"] ?: 0, a["slot"] ?: 1)
            "remove_roaming_channels" -> Ops.removeRoamingChannels(doc, a["numbers"].arr())
            "add_roaming_zone" -> Ops.addRoamingZone(doc, a["name"] as String, (a["channels"] as? List<*>) ?: emptyList<Any?>())
            "remove_roaming_zones" -> Ops.removeRoamingZones(doc, a["numbers"].arr())
            "add_scan_list" -> Ops.addScanList(doc, a["name"] as String, ints(a["channels"] ?: emptyList<Any?>()))
            else -> throw IllegalArgumentException("unknown op $op")
        }
    }
}
