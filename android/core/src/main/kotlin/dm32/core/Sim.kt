package dm32.core

import dm32.core.Image.Companion.BASE
import dm32.core.Image.Companion.NPAGES
import dm32.core.Image.Companion.PAGE
import dm32.core.Image.Companion.SENTINEL

/**
 * A software DM-32UV: enough of the protocol to talk to [Radio], including page allocation for writes to
 * the 0xFFF001 sentinel and a contacts region. Used by the tests and by the app's demo mode.
 */
class SimSerial(raw: ByteArray, val firmware: String = "DM32.NRF.01.049", private val failWriteAt: Int? = null,
                contacts: ByteArray? = null) : SerialPort {
    companion object { const val CONTACT_BASE = 0x278000; const val BOOT_BASE = 0x150000; const val BOOT_SIZE = 0x26000 }

    val mem = raw.copyOf()
    var contacts: ByteArray = contacts?.copyOf() ?: defaultContacts()
    /** The start-up picture region: a smooth little-endian BGR565 gradient, then a recognisable 2 KB tail. */
    var boot: ByteArray = defaultBoot()
    val writes = ArrayList<Pair<Int, Any>>()               // (addr, block id | "contacts")
    var programming = false
        private set
    private var out = ByteArray(0)
    private var inp = ByteArray(0)

    private fun defaultBoot(): ByteArray {
        val b = ByteArray(BOOT_SIZE)
        var o = 0
        for (y in 0 until 320) for (x in 0 until 240) {
            val v = ((((x + y) * 31 / 558) shl 11) or ((y * 63 / 319) shl 5) or (x * 31 / 239))
            b[o++] = v.toByte(); b[o++] = (v shr 8).toByte()
        }
        while (o < BOOT_SIZE) { b[o] = ((o * 7) and 0xFF).toByte(); o++ }
        return b
    }

    private fun defaultContacts(): ByteArray {
        val b = ByteArray(PAGE) { 0xFF.toByte() }
        b[0] = 2; b[1] = 0; b[2] = 0; b[3] = 0
        listOf("Alice", "Bob").forEachIndexed { i, nm ->
            val o = 0x10 + i * 0x5C
            for (k in 0 until 16) b[o + k] = if (k < nm.length) nm[k].code.toByte() else if (k == nm.length) 0 else 0xFF.toByte()
            val id = 3100 + i
            b[o + 16] = id.toByte(); b[o + 17] = (id shr 8).toByte(); b[o + 18] = (id shr 16).toByte()
        }
        return b
    }

    override fun resetInput() { out = ByteArray(0) }
    override fun close() { programming = false }

    override fun read(n: Int, timeoutMs: Int): ByteArray {
        val k = minOf(n, out.size)
        val r = out.copyOfRange(0, k)
        out = out.copyOfRange(k, out.size)
        return r
    }

    private fun emit(vararg b: Int) { out += ByteArray(b.size) { b[it].toByte() } }
    private fun emit(b: ByteArray) { out += b }
    private fun a24(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)
    private fun starts(b: ByteArray, s: String) = b.size >= s.length && s.indices.all { b[it].toInt() == s[it].code }

    private fun vframe(fid: Int): ByteArray {
        val d: ByteArray = when (fid) {
            1 -> firmware.toByteArray()
            3 -> "2022-06-27".toByteArray()
            4 -> "D1.01.01.004".toByteArray()
            5 -> "R1.00.01.001".toByteArray()
            0xB -> "C1.00.01.001".toByteArray()
            0xA -> Codec.unhex("00100000ff8f0c00")
            0xF -> Codec.unhex("00802700ffbf6d00")
            0xE -> Codec.unhex("00001500ff5f1700")
            else -> ByteArray(0)
        }
        val sent = if (programming) ByteArray(0) else d      // like the real radio: V-frames are only answered before PROGRAM
        return byteArrayOf(0x56, fid.toByte(), sent.size.toByte()) + sent
    }

    override fun write(data: ByteArray) {
        inp += data
        while (inp.isNotEmpty()) {
            val b = inp
            fun drop(n: Int) { inp = inp.copyOfRange(n, inp.size) }
            when {
                starts(b, "PSEARCH") -> { drop(7); programming = false; emit(0x06); emit("DP570UV".toByteArray()) }
                starts(b, "PASSSTA") -> { drop(7); emit(0x50, 0, 0) }
                starts(b, "SYSINFO") -> { drop(7); emit(0x06) }
                (b[0].toInt() and 0xFF) == 0x56 && b.size >= 5 -> { val f = b[4].toInt() and 0xFF; drop(5); emit(vframe(f)) }
                b.size >= 12 && b.copyOfRange(0, 5).contentEquals(byteArrayOf(-1, -1, -1, -1, 0x0C)) && starts(b.copyOfRange(5, b.size), "PROGRAM") -> { drop(12); emit(0x06) }
                b[0].toInt() == 2 && b.size == 1 -> { inp = ByteArray(0); emit(0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF) }
                b[0].toInt() == 6 && b.size == 1 -> { inp = ByteArray(0); emit(0x06); programming = true }
                (b[0].toInt() and 0xFF) == 0x52 && b.size >= 6 -> {
                    val a = a24(b, 1)
                    val n = (b[4].toInt() and 0xFF) or ((b[5].toInt() and 0xFF) shl 8)
                    drop(6)
                    val d: ByteArray = when {
                        a == SENTINEL -> ByteArray(PAGE)
                        a >= BOOT_BASE && a < BOOT_BASE + BOOT_SIZE -> {
                            val o = a - BOOT_BASE
                            ByteArray(n) { i -> if (o + i < boot.size) boot[o + i] else 0xFF.toByte() }
                        }
                        a >= CONTACT_BASE -> {
                            val o = a - CONTACT_BASE
                            ByteArray(n) { i -> if (o + i < contacts.size) contacts[o + i] else 0xFF.toByte() }
                        }
                        else -> mem.copyOfRange(a - BASE, a - BASE + n)
                    }
                    emit(0x57); emit(byteArrayOf(b[1], b[2], b[3], b[4], b[5])); emit(d.copyOf(n))
                }
                (b[0].toInt() and 0xFF) == 0x57 && b.size >= 6 && a24(b, 1).let { it >= BOOT_BASE && it < BOOT_BASE + BOOT_SIZE } -> {
                    val a = a24(b, 1)
                    val n = (b[4].toInt() and 0xFF) or ((b[5].toInt() and 0xFF) shl 8)
                    if (b.size < 6 + n) return
                    val payload = b.copyOfRange(6, 6 + n)
                    drop(6 + n)
                    if (failWriteAt != null && writes.size >= failWriteAt) { emit(0x15); continue }
                    System.arraycopy(payload, 0, boot, a - BOOT_BASE, n)
                    writes.add(a to "boot"); emit(0x06)
                }
                (b[0].toInt() and 0xFF) == 0x57 && b.size >= 4102 -> {
                    var a = a24(b, 1)
                    val payload = b.copyOfRange(6, 4102)
                    drop(4102)
                    if (failWriteAt != null && writes.size >= failWriteAt) { emit(0x15); continue }
                    val pid = payload[0xFFF].toInt() and 0xFF
                    if (a >= CONTACT_BASE && a != SENTINEL) {
                        val o = a - CONTACT_BASE
                        if (contacts.size < o + PAGE) contacts += ByteArray(o + PAGE - contacts.size) { 0xFF.toByte() }
                        System.arraycopy(payload, 0, contacts, o, PAGE)
                        writes.add(a to "contacts"); emit(0x06); continue
                    }
                    if (a == SENTINEL) {                                  // allocate a free page
                        val free = (0 until NPAGES).first { (mem[it * PAGE + 0xFFF].toInt() and 0xFF).let { x -> x == 0 || x == 0xFF } }
                        a = BASE + free * PAGE
                    }
                    System.arraycopy(payload, 0, mem, a - BASE, PAGE)
                    writes.add(a to pid)
                    emit(0x06)
                }
                else -> return                                            // wait for more bytes
            }
        }
    }
}
