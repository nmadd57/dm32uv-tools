package dm32.core

import dm32.core.Image.Companion.PAGE
import dm32.core.Image.Companion.SENTINEL
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Moving data to/from the radio: verified page writes, contacts region, backup bundles, restore planning. */
object Transfer {
    const val CONTACT_PER_BLOCK = 44
    const val CAL_BLOCK = 0x02
    private const val MAX_CONTACTS_BYTES = 8 * 1024 * 1024

    /** Write one 4 KB page at a time, verifying each by read-back. New pages use the sentinel address. */
    fun writePages(r: Radio, changes: List<Image.Change>, log: (String) -> Unit = {}, progress: (Int, Int) -> Unit = { _, _ -> }) {
        for ((i, c) in changes.withIndex()) {
            r.writePage(c.addr, c.data)
            var addr = c.addr
            if (addr == SENTINEL) {
                addr = r.scanIds()[c.id] ?: throw LinkError("block 0x${Codec.hex2(c.id)} did not appear after write")
            }
            if (!r.read(addr).contentEquals(c.data)) throw LinkError("verify failed for block 0x${Codec.hex2(c.id)} at 0x${addr.toString(16)}")
            log("  [${i + 1}/${changes.size}] block 0x${Codec.hex2(c.id)} written and verified")
            progress(i + 1, changes.size)
        }
    }

    // ---------------------------------------------------------------- contacts region
    fun contactsRange(r: Radio): Pair<Int, Int> {
        val d = r.vframes[0x0F] ?: ByteArray(0)   // asked during the handshake: the radio doesn't answer V-frames after PROGRAM
        if (d.size != 8) throw LinkError("radio did not report a contacts region")
        fun le(o: Int) = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8) or ((d[o + 2].toInt() and 0xFF) shl 16) or ((d[o + 3].toLong() and 0xFF) shl 24).toInt()
        return le(0) to le(4)
    }

    /** (start_addr, bytes of the used 4 KB blocks). */
    fun readContacts(r: Radio, log: (String) -> Unit = {}): Pair<Int, ByteArray> {
        val (start, end) = contactsRange(r)
        if (start == 0 && end == 0) return start to ByteArray(0)
        val h = r.read(start, 4)
        var count = (h[0].toLong() and 0xFF) or ((h[1].toLong() and 0xFF) shl 8) or ((h[2].toLong() and 0xFF) shl 16) or ((h[3].toLong() and 0xFF) shl 24)
        if (count == 0xFFFFFFFFL) count = 0                    // a blank region: no contacts yet
        if (count > 150000) throw LinkError("implausible contact count $count")
        val blocks = maxOf(1, ((count + CONTACT_PER_BLOCK - 1) / CONTACT_PER_BLOCK).toInt())
        val out = ByteArrayOutputStream()
        for (k in 0 until blocks) { out.write(r.read(start + k * PAGE)); log("  contacts block ${k + 1}/$blocks") }
        return start to out.toByteArray()
    }

    fun writeContacts(r: Radio, start: Int, data: ByteArray, log: (String) -> Unit = {}) {
        for (k in 0 until data.size / PAGE) {
            val blk = data.copyOfRange(k * PAGE, (k + 1) * PAGE)
            r.writePage(start + k * PAGE, blk)
            if (!r.read(start + k * PAGE).contentEquals(blk)) throw LinkError("verify failed for contacts block $k")
            log("  contacts block ${k + 1}/${data.size / PAGE} written and verified")
        }
    }

    // ---------------------------------------------------------------- bundle (.dm32bak = zip)
    class Bundle(val manifest: Map<String, Any?>, val image: Image, val contacts: ByteArray?, val contactsStart: Int?)

    private fun sha(b: ByteArray) = Codec.hex(MessageDigest.getInstance("SHA-256").digest(b))

    /** `extra`, when given, is stored under "preset" in the manifest (other readers ignore it): the apps keep a locked preset's notes and summary there, inside the encrypted file. */
    fun makeBundle(img: Image, contacts: ByteArray? = null, contactsStart: Int? = null,
                   now: Instant = Instant.now(), extra: Map<String, Any?>? = null): ByteArray {
        if (img.newPages.isNotEmpty()) throw IllegalArgumentException("cannot back up an image with unwritten new pages")
        val man = linkedMapOf<String, Any?>(
            "format" to "dm32bak", "version" to 1,
            "created" to DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC).format(now),
            "model" to img.meta["model"], "firmware" to img.meta["firmware"],
            "codeplug_version" to img.meta["codeplug_version"], "config_sha256" to img.sha256())
        if (extra != null) man["preset"] = extra
        val buf = ByteArrayOutputStream()
        ZipOutputStream(buf).use { z ->
            fun put(name: String, data: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() }
            put("config.img", img.raw)
            if (contacts != null) {
                put("contacts.bin", contacts)
                man["contacts"] = linkedMapOf<String, Any?>("start" to contactsStart, "bytes" to contacts.size, "sha256" to sha(contacts))
            }
            try {                                                     // human-readable copy; a convenience only
                put("codeplug.json", Json.write(Codeplug(img).export(), indent = 1).toByteArray())
            } catch (e: Exception) { /* ignore */ }
            put("manifest.json", Json.write(man, indent = 1).toByteArray())
        }
        return buf.toByteArray()
    }

    private fun readCapped(z: ZipInputStream, cap: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (true) {
            val n = z.read(b)
            if (n < 0) break
            out.write(b, 0, n)
            if (out.size() > cap) throw IllegalArgumentException("backup entry too large")
        }
        return out.toByteArray()
    }

    fun openBundle(data: ByteArray): Bundle {
        val files = HashMap<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(data)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val cap = when (e.name) { "config.img" -> Image.SIZE; "contacts.bin" -> MAX_CONTACTS_BYTES; "manifest.json", "codeplug.json" -> 4 * 1024 * 1024; else -> 0 }
                    if (cap > 0 && e.name in setOf("config.img", "contacts.bin", "manifest.json")) files[e.name] = readCapped(z, cap)
                }
            }
        } catch (e: java.io.IOException) {                      // ZipException, truncated stream, ...
            throw IllegalArgumentException("not a dm32 backup bundle")
        }
        val manText = files["manifest.json"]; val cfg = files["config.img"]
        if (manText == null || cfg == null) throw IllegalArgumentException("not a dm32 backup bundle")
        val man = try { Json.parse(String(manText, Charsets.UTF_8)).obj() } catch (e: Exception) { throw IllegalArgumentException("not a dm32 backup bundle") }
        if (man["format"] != "dm32bak" || asInt(man["version"]) != 1) throw IllegalArgumentException("unsupported backup bundle version")
        if (sha(cfg) != man["config_sha256"]) throw IllegalArgumentException("backup is corrupt (config checksum mismatch)")
        val img = Image(cfg, hashMapOf("model" to man["model"] as? String, "firmware" to man["firmware"] as? String,
            "codeplug_version" to man["codeplug_version"] as? String))
        var contacts: ByteArray? = null
        var start: Int? = null
        if (man.containsKey("contacts")) {
            val cm = man["contacts"].obj()
            contacts = files["contacts.bin"] ?: throw IllegalArgumentException("backup is corrupt (contacts missing)")
            if (sha(contacts) != cm["sha256"]) throw IllegalArgumentException("backup is corrupt (contacts checksum mismatch)")
            start = asInt(cm["start"])
        }
        return Bundle(man, img, contacts, start)
    }

    // ---------------------------------------------------------------- restore planning
    /**
     * Pages to write so that `live` ends up with `backup`'s content, matched by logical block id (the radio
     * may have moved pages since the backup). Calibration is skipped unless asked for.
     */
    /** "block 0x5C: 2 bytes differ (offsets 0x001, 0x005)": shows what a "differs" really is. */
    internal fun describeDiff(pid: Int, live: ByteArray, backup: ByteArray): String {
        val at = (0 until minOf(live.size, backup.size)).filter { live[it] != backup[it] }
        val shown = at.take(6).joinToString(", ") { "0x%03X".format(it) } + if (at.size > 6) ", …" else ""
        return "block 0x${"%02X".format(pid)}: ${at.size} byte(s) differ (offsets $shown)"
    }

    fun planRestore(backup: Image, live: Image, includeCalibration: Boolean = false): Pair<List<Image.Change>, List<String>> {
        val changes = ArrayList<Image.Change>()
        val notes = ArrayList<String>()
        for (pid in backup.addr.keys.sorted()) {
            val data = backup.page(pid).bytes()
            if (pid == CAL_BLOCK && !includeCalibration) {
                if (live.has(pid) && !live.page(pid).bytes().contentEquals(data))
                    notes.add("calibration (block 0x02) differs but is never restored without --include-calibration")
                continue
            }
            if (live.has(pid)) {
                val now = live.page(pid).bytes()
                if (!now.contentEquals(data)) {
                    changes.add(Image.Change(pid, live.addr.getValue(pid), data))
                    notes.add(describeDiff(pid, now, data))
                }
            } else changes.add(Image.Change(pid, SENTINEL, data))
        }
        for (pid in (live.addr.keys - backup.addr.keys).sorted())
            notes.add("block 0x${Codec.hex2(pid)} exists on the radio but not in the backup: left unchanged")
        return changes to notes
    }
}
