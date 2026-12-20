package dm32.core

import dm32.core.Image.Companion.BASE
import dm32.core.Image.Companion.NPAGES
import dm32.core.Image.Companion.PAGE
import dm32.core.Image.Companion.SENTINEL
import dm32.core.Image.Companion.SIZE

/** Byte pipe to the radio. On Android this wraps a USB-serial port; tests use [SimSerial]. */
interface SerialPort {
    fun write(data: ByteArray)

    /** Read up to [n] bytes, waiting at most [timeoutMs] for data; may return fewer. */
    fun read(n: Int, timeoutMs: Int): ByteArray
    fun resetInput()
    fun close()
}

/**
 * Serial protocol for the DM-32UV (see infamy/DM32-Protocol-Spec). Reads use 0x52, writes 0x57; nothing
 * else mutates radio state. Closing the port is how the radio leaves programming mode.
 */
class Radio(private val port: SerialPort, settle: Boolean = true, private val log: (String) -> Unit = {}) {
    private val fast = !settle
    var idMap: Map<Int, Int>? = null
        private set
    val vframes = HashMap<Int, ByteArray>()
    var model: String = ""
        private set

    init {
        if (settle) { sleep(400); port.resetInput(); sleep(400) }
    }

    private fun sleep(ms: Long) { if (!fast && ms > 0) Thread.sleep(ms) }

    private fun rd(n: Int, timeoutMs: Int = 5000): ByteArray {
        val out = ByteArray(n)
        var got = 0
        val deadline = System.currentTimeMillis() + timeoutMs
        while (got < n) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            val chunk = port.read(n - got, maxOf(left, 0))
            if (chunk.isNotEmpty()) { System.arraycopy(chunk, 0, out, got, chunk.size); got += chunk.size }
            else if (left <= 0) throw LinkError("short read: wanted $n bytes, got $got (${Codec.hex(out.copyOf(got))})")
        }
        return out
    }

    private fun tx(b: ByteArray, delayMs: Long = 50) { port.write(b); sleep(delayMs) }
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    fun connect(): String {
        var r: ByteArray? = null
        for (attempt in 0 until 4) {                // the radio sometimes ignores the first PSEARCH
            tx(ascii("PSEARCH"), 160)
            try { r = rd(8, 2000); break } catch (e: LinkError) {
                log("no reply to PSEARCH (attempt ${attempt + 1}), retrying")
                sleep(500); port.resetInput()
            }
        }
        if (r == null) throw LinkError("no reply from the radio: is it powered on, with the cable connected " +
            "and not stuck in programming mode (power-cycle it)?")
        val txt = String(r, 1, 7, Charsets.US_ASCII)
        if (r[0].toInt() != 6 || listOf("DP570", "DM32", "DM-32").none { it in txt }) throw LinkError("unexpected radio identity: ${Codec.hex(r)}")
        model = txt.trimEnd('\u0000')
        sleep(50)
        tx(ascii("PASSSTA")); val p = rd(3)
        if ((p[0].toInt() and 0xFF) != 0x50) throw LinkError("PASSSTA: ${Codec.hex(p)}")
        sleep(50)
        tx(ascii("SYSINFO"))
        if (rd(1)[0].toInt() != 6) throw LinkError("SYSINFO not ACKed")
        for (fid in listOf(1, 3, 4, 5, 0xA, 0xB, 0xE, 0xF)) vframes[fid] = vframe(fid)
        return model
    }

    fun vframe(fid: Int): ByteArray {
        tx(byteArrayOf(0x56, 0, 0, 0, fid.toByte()))
        val h = rd(3)
        if (h[0].toInt() != 0x56 || (h[1].toInt() and 0xFF) != fid) throw LinkError("bad V-frame header ${Codec.hex(h)}")
        val len = h[2].toInt() and 0xFF
        val d = if (len != 0) rd(len) else ByteArray(0)
        sleep(50)
        return d
    }

    private fun text(b: ByteArray?) = if (b == null) "" else String(b, Charsets.US_ASCII).trimEnd('\u0000')
    val firmware: String get() = text(vframes[1])

    fun program() {
        tx(byteArrayOf(-1, -1, -1, -1, 0x0C) + ascii("PROGRAM"), 10)
        if (rd(1)[0].toInt() != 6) throw LinkError("PROGRAM not ACKed")
        tx(byteArrayOf(2), 10)
        if (!rd(8).all { it.toInt() == -1 }) throw LinkError("mode 02 reply bad")
        tx(byteArrayOf(6), 10)
        if (rd(1)[0].toInt() != 6) throw LinkError("programming ACK failed")
        sleep(10)
    }

    fun close() {
        try { port.close() } finally { sleep(400) }
    }

    private fun a24(a: Int) = byteArrayOf(a.toByte(), (a shr 8).toByte(), (a shr 16).toByte())
    private fun u16le(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte())

    fun read(addr: Int, n: Int = PAGE): ByteArray {
        tx(byteArrayOf(0x52) + a24(addr) + u16le(n), 0)
        val h = rd(6)
        if (h[0].toInt() != 0x57) throw LinkError("bad read header ${Codec.hex(h)}")
        val ln = (h[4].toInt() and 0xFF) or ((h[5].toInt() and 0xFF) shl 8)
        if (ln == 0 || ln > n) throw LinkError("bad read length $ln")
        return rd(ln, 15000)
    }

    fun writePage(addr: Int, data: ByteArray) {
        if (data.size != PAGE) throw LinkError("page must be 4096 bytes")
        tx(byteArrayOf(0x57) + a24(addr) + u16le(PAGE) + data, 0)
        val r = rd(1)
        if (r[0].toInt() != 6) throw LinkError("write at 0x${addr.toString(16).padStart(6, '0')} not ACKed (got ${Codec.hex(r)})")
        sleep(150)
    }

    /** Write a 4096- or 2048-byte block (the only sizes known to be used by the vendor software). */
    fun writeBlock(addr: Int, data: ByteArray) {
        if (data.size != 2048 && data.size != PAGE) throw LinkError("block must be 2048 or 4096 bytes")
        tx(byteArrayOf(0x57) + a24(addr) + u16le(data.size) + data, 0)
        val r = rd(1)
        if (r[0].toInt() != 6) throw LinkError("write at 0x${addr.toString(16).padStart(6, '0')} not ACKed (got ${Codec.hex(r)})")
        sleep(150)
    }

    /** Probe +0xFFF of every page -> {logical_id: physical_addr}. */
    fun scanIds(): Map<Int, Int> {
        val m = HashMap<Int, Int>()
        for (i in 0 until NPAGES) {
            val a = BASE + i * PAGE
            val b = read(a + 0xFFF, 1)[0].toInt() and 0xFF
            if (b != 0 && b != 0xFF) {
                if (b in m) throw LinkError("duplicate logical id 0x${Codec.hex2(b)} on radio")
                m[b] = a
            }
            sleep(5)
        }
        idMap = m
        return m
    }

    fun readImage(progress: ((Int, Int) -> Unit)? = null): Image {
        val raw = ByteArray(SIZE)
        for (i in 0 until NPAGES) {
            val page = read(BASE + i * PAGE)
            if (page.size != PAGE) throw LinkError("incomplete read")
            System.arraycopy(page, 0, raw, i * PAGE, PAGE)
            progress?.invoke(i + 1, NPAGES)
        }
        val meta = hashMapOf<String, String?>("model" to model, "firmware" to firmware,
            "build_date" to text(vframes[3]), "codeplug_version" to text(vframes[0xB]))
        return Image(raw, meta)
    }

    companion object { const val SENTINEL_ADDR = SENTINEL }
}
