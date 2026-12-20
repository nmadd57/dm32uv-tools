package dm32.core

import java.security.MessageDigest

/** The radio's config region as 4 KB pages keyed by logical block ID (the byte at +0xFFF). */
class Image(raw: ByteArray, val meta: MutableMap<String, String?> = HashMap()) {
    companion object {
        const val PAGE = 0x1000
        const val BASE = 0x001000
        const val NPAGES = 200
        const val SIZE = PAGE * NPAGES
        const val SENTINEL = 0xFFF001
    }

    val raw: ByteArray
    val orig: ByteArray
    val newPages = sortedMapOf<Int, ByteArray>()      // id -> bytes (no physical page yet)
    val addr = HashMap<Int, Int>()                    // id -> physical address

    init {
        if (raw.size != SIZE) throw ImageError("image must be $SIZE bytes, got ${raw.size}")
        this.raw = raw.copyOf()
        orig = raw.copyOf()
        for (i in 0 until NPAGES) {
            val pid = this.raw[i * PAGE + 0xFFF].toInt() and 0xFF
            if (pid == 0x00 || pid == 0xFF) continue
            if (addr.containsKey(pid)) throw ImageError("duplicate logical block id 0x${Codec.hex2(pid)}")
            addr[pid] = BASE + i * PAGE
        }
    }

    fun sha256(): String = Codec.hex(MessageDigest.getInstance("SHA-256").digest(raw))

    fun has(pid: Int) = addr.containsKey(pid) || newPages.containsKey(pid)

    /** Mutable view of a page. `create` makes a blank 0xFF page for a block that does not exist yet. */
    fun page(pid: Int, create: Boolean = false): Page {
        addr[pid]?.let { return Page(raw, it - BASE, PAGE) }
        newPages[pid]?.let { return Page(it, 0, PAGE) }
        if (!create) throw ImageError("block 0x${Codec.hex2(pid)} is not present in this image")
        val p = ByteArray(PAGE) { 0xFF.toByte() }
        p[0xFFF] = pid.toByte()
        newPages[pid] = p
        return Page(p, 0, PAGE)
    }

    class Change(val id: Int, val addr: Int, val data: ByteArray)

    /** Every page that differs from load time (new pages use the SENTINEL address). */
    fun changedPages(): List<Change> {
        val out = ArrayList<Change>()
        for ((pid, a) in addr.entries.sortedBy { it.key }) {
            val o = a - BASE
            if (!raw.copyOfRange(o, o + PAGE).contentEquals(orig.copyOfRange(o, o + PAGE)))
                out.add(Change(pid, a, raw.copyOfRange(o, o + PAGE)))
        }
        for ((pid, p) in newPages) out.add(Change(pid, SENTINEL, p.copyOf()))
        return out.sortedBy { it.id }
    }

    /** Pages that differ from `base`. Refuses if a block moved between the two images. */
    fun diff(base: Image): List<Change> {
        val out = ArrayList<Change>()
        for (pid in (addr.keys + newPages.keys).toSortedSet()) {
            val new = page(pid).bytes()
            if (base.addr.containsKey(pid)) {
                if (addr[pid] != base.addr[pid]) throw ImageError("block 0x${Codec.hex2(pid)} moved between images; refusing")
                if (base.page(pid).bytes().contentEquals(new)) continue
                out.add(Change(pid, base.addr.getValue(pid), new))
            } else if (base.newPages.containsKey(pid)) {
                if (!base.page(pid).bytes().contentEquals(new)) out.add(Change(pid, SENTINEL, new))
            } else out.add(Change(pid, SENTINEL, new))
        }
        return out
    }
}
