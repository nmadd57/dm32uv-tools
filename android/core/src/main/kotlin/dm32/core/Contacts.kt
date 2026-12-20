package dm32.core

import java.io.ByteArrayOutputStream

class ContactError(msg: String) : IllegalArgumentException(msg)

/** One DMR contact. `flag` is a byte of unknown purpose that is carried along unchanged. */
data class Contact(
    val name: String, val dmrId: Int, val callsign: String = "", val city: String = "",
    val state: String = "", val country: String = "", val remark: String = "", val flag: Int = 0,
)

class CsvReport(val added: Int, val updated: Int, val unchanged: Int, val rejected: List<Pair<Int, String>>)

/**
 * The DMR contact database (V-frame 0x0F region): decode, edit, CSV import/export, verified write.
 * Port of dm32/contacts.py; the golden vectors in vectors/contacts.json pin the two together.
 *
 * Layout: 4 KB blocks from the region start. Block 0 begins with a 16-byte header (uint32 LE count, 12 bytes
 * kept as they are); entries are 92 bytes, 44 per block, none straddling a block (block 0's start at +0x10).
 * Entry: name[16] | id uint24 LE | flag | callsign[8] | city[16] | state[16] | country[16] | remark[16].
 * Edits patch: an unchanged entry keeps its exact bytes, so only blocks that really change are written.
 */
object Contacts {
    const val PAGE = 4096
    const val REC = 92
    const val PER = 44
    const val HDR = 0x10
    const val MAX_CONTACTS = 150000                       // the largest any firmware allows (stock 50000, "L01" 150000)
    const val MAX_ID = 0xFFFFFF
    private val STR = linkedMapOf("name" to (0 to 16), "callsign" to (20 to 8), "city" to (28 to 16),
        "state" to (44 to 16), "country" to (60 to 16), "remark" to (76 to 16))

    fun entryOffset(i: Int): Int {
        val page = i / PER
        return page * PAGE + (if (page == 0) HDR else 0) + (i % PER) * REC
    }

    fun blocksFor(count: Int) = maxOf(1, (count + PER - 1) / PER)

    private fun u8(b: Byte) = b.toInt() and 0xFF

    private fun cstr(d: ByteArray, from: Int, n: Int): String {
        val sb = StringBuilder()
        for (k in from until from + n) {
            val x = u8(d[k])
            if (x == 0 || x == 0xFF) break
            sb.append(x.toChar())
        }
        return sb.toString()
    }

    fun countOf(data: ByteArray): Int {
        if (data.size < HDR) throw ContactError("contact data too short")
        val n = (u8(data[0]).toLong()) or (u8(data[1]).toLong() shl 8) or (u8(data[2]).toLong() shl 16) or (u8(data[3]).toLong() shl 24)
        if (n == 0xFFFFFFFFL) return 0                                  // a blank region: no contacts yet
        if (n > MAX_CONTACTS) throw ContactError("implausible contact count $n")
        if (n > 0 && entryOffset(n.toInt() - 1) + REC > data.size) throw ContactError("contact data is shorter than its count says")
        return n.toInt()
    }

    fun decodeEntry(d: ByteArray, i: Int): Contact {
        val o = entryOffset(i)
        return Contact(
            name = cstr(d, o, 16), dmrId = u8(d[o + 16]) or (u8(d[o + 17]) shl 8) or (u8(d[o + 18]) shl 16),
            callsign = cstr(d, o + 20, 8), city = cstr(d, o + 28, 16), state = cstr(d, o + 44, 16),
            country = cstr(d, o + 60, 16), remark = cstr(d, o + 76, 16), flag = u8(d[o + 19]),
        )
    }

    fun decode(data: ByteArray): List<Contact> = List(countOf(data)) { decodeEntry(data, it) }

    private fun field(label: String, v: String, n: Int): String {
        val s = v.trim()
        if (s.length > n - 1) throw ContactError("$label '$s' is longer than ${n - 1} characters")
        if (s.any { it.code < 32 || it.code > 126 }) throw ContactError("$label '$s' must be plain ASCII")
        return s
    }

    /** Validate one contact and return it normalised. `id` is whatever the source gave (a number or text). */
    private fun clean(c: Contact, idText: String? = null): Contact {
        val name = field("name", c.name, 16)
        val callsign = field("callsign", c.callsign, 8)
        val city = field("city", c.city, 16)
        val state = field("state", c.state, 16)
        val country = field("country", c.country, 16)
        val remark = field("remark", c.remark, 16)
        if (name.isEmpty()) throw ContactError("a contact needs a name")
        val id = if (idText != null) (idText.trim().toLongOrNull() ?: throw ContactError("bad DMR ID '$idText'")) else c.dmrId.toLong()
        if (id < 1 || id > MAX_ID) throw ContactError("DMR ID $id is outside 1..$MAX_ID")
        return Contact(name, id.toInt(), callsign, city, state, country, remark, if (c.flag in 0..255) c.flag else 0)
    }

    fun validate(contacts: List<Contact>): List<Contact> {
        val seen = HashMap<Int, Int>()
        val out = ArrayList<Contact>(contacts.size)
        contacts.forEachIndexed { n, c ->
            val cc = clean(c)
            seen[cc.dmrId]?.let { throw ContactError("DMR ID ${cc.dmrId} appears twice (contacts $it and ${n + 1})") }
            seen[cc.dmrId] = n + 1
            out.add(cc)
        }
        if (out.size > MAX_CONTACTS) throw ContactError("too many contacts (${out.size}; the radio holds $MAX_CONTACTS)")
        return out
    }

    fun encodeEntry(c: Contact): ByteArray {
        val e = ByteArray(REC) { 0xFF.toByte() }
        fun put(a: Int, v: String) {
            val b = v.toByteArray(Charsets.US_ASCII)
            System.arraycopy(b, 0, e, a, b.size)
            e[a + b.size] = 0
        }
        put(0, c.name); put(20, c.callsign); put(28, c.city); put(44, c.state); put(60, c.country); put(76, c.remark)
        e[16] = c.dmrId.toByte(); e[17] = (c.dmrId shr 8).toByte(); e[18] = (c.dmrId shr 16).toByte()
        e[19] = c.flag.toByte()
        return e
    }

    private fun same(a: Contact, b: Contact) = a.copy(flag = 0) == b.copy(flag = 0)

    /** `data` patched so the database holds exactly `contacts` (blocks are only ever added at the end). */
    fun apply(data: ByteArray, contacts: List<Contact>): ByteArray {
        val oldN = countOf(data)
        val new = validate(contacts)
        if (new.size == oldN && new.indices.all { same(decodeEntry(data, it), new[it]) }) return data.copyOf()   // nothing changed (also keeps a blank region blank)
        val need = blocksFor(new.size) * PAGE
        val out = if (data.size >= need) data.copyOf() else data.copyOf(need).also { java.util.Arrays.fill(it, data.size, need, 0xFF.toByte()) }
        new.forEachIndexed { i, c ->
            if (i < oldN && same(decodeEntry(data, i), c)) return@forEachIndexed
            System.arraycopy(encodeEntry(c), 0, out, entryOffset(i), REC)
        }
        for (i in new.size until oldN) java.util.Arrays.fill(out, entryOffset(i), entryOffset(i) + REC, 0xFF.toByte())
        val n = new.size
        out[0] = n.toByte(); out[1] = (n shr 8).toByte(); out[2] = (n shr 16).toByte(); out[3] = (n shr 24).toByte()
        return out
    }

    fun changedBlocks(old: ByteArray, new: ByteArray): List<Int> {
        val n = maxOf(old.size, new.size) / PAGE
        return (0 until n).filter { k ->
            val a = old.copyOfRange(minOf(k * PAGE, old.size), minOf((k + 1) * PAGE, old.size))
            val b = new.copyOfRange(minOf(k * PAGE, new.size), minOf((k + 1) * PAGE, new.size))
            !a.contentEquals(b)
        }
    }

    // ------------------------------------------------------------------ editing helpers
    fun add(contacts: List<Contact>, c: Contact): List<Contact> = (contacts + c).also { validate(it) }

    /** Remove by DMR ID (Int) or exact name (String); an unknown reference is an error. */
    fun remove(contacts: List<Contact>, refs: List<Any>): List<Contact> {
        val out = contacts.toMutableList()
        for (r in refs) {
            val hit = out.filter { (r is Number && it.dmrId == r.toInt()) || (r is String && it.name == r) }
            if (hit.isEmpty()) throw ContactError("no contact '$r'")
            out.removeAll(hit.toSet())
        }
        return out
    }

    /** Merge contacts from a share (maps with name, dmr_id, ...) on the DMR ID. */
    fun mergeShared(contacts: List<Contact>, items: List<Any?>): Pair<List<Contact>, CsvReport> {
        val out = ArrayList(contacts)
        val byId = HashMap<Int, Int>()
        out.forEachIndexed { k, c -> byId[c.dmrId] = k }
        var added = 0; var updated = 0; var unchanged = 0
        for (it in items) {
            val m = it as? Map<*, *>
            if (m == null || !m.keys.containsAll(listOf("name", "dmr_id")) || (m.keys.map { k -> k as String }.toSet() - Share.CONTACT_KEYS).isNotEmpty() ||
                !isInt(m["dmr_id"]) || m.entries.any { e -> e.key != "dmr_id" && e.value !is String }) throw PlanError("malformed contact in share")
            fun s(k: String) = (m[k] as? String) ?: ""
            val rec = clean(Contact(s("name"), asInt(m["dmr_id"])!!, s("callsign"), s("city"), s("state"), s("country"), s("remark")))
            val at = byId[rec.dmrId]
            if (at == null) { byId[rec.dmrId] = out.size; out.add(rec); added++ }
            else if (same(out[at], rec)) unchanged++
            else { out[at] = rec.copy(flag = out[at].flag); updated++ }
        }
        validate(out)
        return out to CsvReport(added, updated, unchanged, emptyList())
    }

    // ------------------------------------------------------------------ CSV
    private val ALIASES = linkedMapOf(
        "dmr_id" to listOf("radio id", "radioid", "dmr id", "dmrid", "id", "dmr_id", "radio_id"),
        "callsign" to listOf("callsign", "call sign", "call", "callsign/name"),
        "name" to listOf("name", "contact name", "first name", "firstname", "fname"),
        "city" to listOf("city", "town"),
        "state" to listOf("state", "province", "state/province", "region", "state/prov"),
        "country" to listOf("country"),
        "remark" to listOf("remarks", "remark", "comment", "comments", "notes", "note"),
    )

    /** RFC 4180 rows (quotes, doubled quotes, embedded commas and newlines), like Python's csv.reader. */
    fun parseCsv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var any = false
        var i = 0
        fun endCell() { row.add(cell.toString()); cell.setLength(0) }
        fun endRow() { rows.add(row); row = ArrayList(); any = false }
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ } else inQuotes = false
                } else cell.append(ch)
            } else when (ch) {
                '"' -> { inQuotes = true; any = true }
                ',' -> { endCell(); any = true }
                '\r' -> { if (i + 1 < text.length && text[i + 1] == '\n') i++; endCell(); endRow() }
                '\n' -> { endCell(); endRow() }
                else -> { cell.append(ch); any = true }
            }
            i++
        }
        if (any || cell.isNotEmpty()) { endCell(); endRow() }
        return rows
    }

    private const val FORMULA = "=+-@\t\r"
    /** A spreadsheet would run a cell starting with = + - @ as a formula: it gets a leading quote on export. */
    private fun defuse(v: String) = if (v.isNotEmpty() && v[0] in FORMULA) "'$v" else v
    private fun undefuse(v: String) = if (v.length > 1 && v[0] == '\'' && v[1] in FORMULA) v.substring(1) else v

    fun importCsv(contacts: List<Contact>, text: String, replace: Boolean = false): Pair<List<Contact>, CsvReport> {
        val rows = parseCsv(text.trimStart('\uFEFF'))
        if (rows.isEmpty()) throw ContactError("the CSV is empty")
        val low = rows[0].map { it.trim().lowercase() }
        val idx = HashMap<String, Int>()
        for ((key, names) in ALIASES) for (n in names) if (n in low) { idx[key] = low.indexOf(n); break }
        if ("dmr_id" !in idx || ("name" !in idx && "callsign" !in idx))
            throw ContactError("the CSV needs a header row with a DMR/Radio ID column and a Name or Callsign column")
        val out = if (replace) ArrayList() else ArrayList(contacts)
        val byId = HashMap<Int, Int>()
        out.forEachIndexed { k, c -> byId[c.dmrId] = k }
        var added = 0; var updated = 0; var unchanged = 0
        val rejects = ArrayList<Pair<Int, String>>()
        for ((k, row) in rows.drop(1).withIndex()) {
            val ln = k + 2
            if (row.none { it.isNotBlank() }) continue
            fun g(key: String) = idx[key]?.let { if (it < row.size) undefuse(row[it].trim()) else "" } ?: ""
            try {
                val cs = g("callsign"); val nm = g("name")
                val joined = if (cs.isNotEmpty() && nm.isNotEmpty()) "$cs $nm".trim() else cs.ifEmpty { nm }
                val rec = clean(Contact(joined.take(15).trim(), 0, cs, g("city"), g("state"), g("country"), g("remark")), idText = g("dmr_id"))
                val at = byId[rec.dmrId]
                if (at == null) { byId[rec.dmrId] = out.size; out.add(rec); added++ }
                else if (same(out[at], rec)) unchanged++
                else { out[at] = rec.copy(flag = out[at].flag); updated++ }
            } catch (e: ContactError) { rejects.add(ln to (e.message ?: "invalid")) }
        }
        validate(out)
        return out to CsvReport(added, updated, unchanged, rejects)
    }

    fun exportCsv(contacts: List<Contact>): String {
        fun q(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        val sb = StringBuilder("Radio ID,Callsign,Name,City,State,Country,Remarks\n")
        for (c in contacts) {
            val nm = if (c.callsign.isNotEmpty() && c.name.startsWith(c.callsign + " ")) c.name.substring(c.callsign.length + 1) else c.name
            sb.append((listOf(c.dmrId.toString()) + listOf(c.callsign, nm, c.city, c.state, c.country, c.remark).map { defuse(it) }).joinToString(",") { q(it) }).append('\n')
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ JSON-friendly steps (golden vectors)
    fun runSteps(contacts: List<Contact>, steps: List<Any?>): List<Contact> {
        var cs = contacts
        for (st in steps) {
            val s = st.obj()
            when (val op = s["op"] as String) {
                "add" -> cs = add(cs, Contact(
                    s["name"] as? String ?: "", (s["dmr_id"] as Number).toInt(), s["callsign"] as? String ?: "", s["city"] as? String ?: "",
                    s["state"] as? String ?: "", s["country"] as? String ?: "", s["remark"] as? String ?: ""))
                "rm" -> cs = remove(cs, s["refs"].arr().map { it as Any })
                "csv" -> cs = importCsv(cs, s["text"] as String, s["replace"] == true).first
                else -> throw ContactError("unknown step '$op'")
            }
        }
        return cs
    }

    // ------------------------------------------------------------------ radio
    /**
     * Write the changed blocks of `new` (data blocks first, block 0 with the count last), each verified by read-back.
     * Blocks that existed in `old` must still match the radio, otherwise nothing is written.
     */
    fun writeChanges(r: Radio, start: Int, old: ByteArray, new: ByteArray, log: (String) -> Unit = {},
                     progress: (Int, Int) -> Unit = { _, _ -> }): List<Int> {
        val ch = changedBlocks(old, new)
        if (ch.isEmpty()) return emptyList()
        for (k in ch) if ((k + 1) * PAGE <= old.size && !r.read(start + k * PAGE).contentEquals(old.copyOfRange(k * PAGE, (k + 1) * PAGE)))
            throw LinkError("contacts block $k on the radio differs from the last read; read again")
        val order = ch.filter { it != 0 } + (if (0 in ch) listOf(0) else emptyList())
        order.forEachIndexed { n, k ->
            val blk = new.copyOfRange(k * PAGE, (k + 1) * PAGE)
            r.writePage(start + k * PAGE, blk)
            if (!r.read(start + k * PAGE).contentEquals(blk)) throw LinkError("verify failed for contacts block $k")
            log("  [${n + 1}/${order.size}] contacts block $k written and verified")
            progress(n + 1, order.size)
        }
        return order
    }
}
