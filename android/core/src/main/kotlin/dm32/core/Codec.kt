package dm32.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

class CodecError(msg: String) : Exception(msg)
class PlanError(msg: String) : Exception(msg)
class ImageError(msg: String) : Exception(msg)
class LinkError(msg: String) : Exception(msg)

/** A window onto a byte array (a page or a record inside one). Reads are unsigned. */
class Page(val buf: ByteArray, val off: Int, val size: Int) {
    operator fun get(i: Int): Int {
        if (i !in 0 until size) throw IndexOutOfBoundsException("$i of $size")
        return buf[off + i].toInt() and 0xFF
    }

    operator fun set(i: Int, v: Int) {
        if (i !in 0 until size) throw IndexOutOfBoundsException("$i of $size")
        buf[off + i] = v.toByte()
    }

    fun sub(from: Int, len: Int): Page {
        if (from < 0 || len < 0 || from + len > size) throw IndexOutOfBoundsException("sub($from,$len) of $size")
        return Page(buf, off + from, len)
    }

    fun bytes(from: Int = 0, len: Int = size - from): ByteArray = buf.copyOfRange(off + from, off + from + len.also {
        if (from < 0 || from + it > size) throw IndexOutOfBoundsException("bytes($from,$it) of $size")
    })

    fun put(at: Int, data: ByteArray) {
        if (at < 0 || at + data.size > size) throw IndexOutOfBoundsException("put($at,${data.size}) of $size")
        System.arraycopy(data, 0, buf, off + at, data.size)
    }

    fun fill(at: Int, len: Int, v: Int) = put(at, ByteArray(len) { v.toByte() })
}

object Codec {
    val NO_TX = ByteArray(4) { 0xFF.toByte() }
    private val HUNDRED_K = BigDecimal(100000)

    // ---- frequency ------------------------------------------------------------------
    /** 4 bytes BCD little-endian, 10 Hz resolution -> MHz (null for FF FF FF FF). */
    fun decodeFreq(b: ByteArray): Double? {
        if (b.contentEquals(NO_TX)) return null
        val digits = StringBuilder()
        for (x in b.reversed()) digits.append(String.format("%02x", x.toInt() and 0xFF))
        val s = digits.toString()
        if (!s.all { it in '0'..'9' }) throw CodecError("invalid BCD frequency ${hex(b)}")
        return s.toLong().toDouble() / 100000.0
    }

    fun toDecimal(v: Any): BigDecimal = when (v) {
        is Int, is Long -> BigDecimal((v as Number).toLong())
        is Double -> {
            if (v.isNaN() || v.isInfinite()) throw CodecError("bad number $v")
            BigDecimal(v).round(MathContext(15))            // shortest decimal a user could have typed
        }
        is String -> try { BigDecimal(v.trim()) } catch (e: NumberFormatException) { throw CodecError("bad number $v") }
        else -> throw CodecError("bad number $v")
    }

    fun encodeFreq(mhz: Any?): ByteArray {
        if (mhz == null) return NO_TX.copyOf()
        val n = toDecimal(mhz).multiply(HUNDRED_K).setScale(0, RoundingMode.HALF_UP)
        if (n.signum() < 0 || n > BigDecimal(99999999)) throw CodecError("frequency out of range: $mhz")
        val s = n.toPlainString().padStart(8, '0')
        val out = ByteArray(4) { (((s[2 * it] - '0') shl 4) or (s[2 * it + 1] - '0')).toByte() }
        out.reverse()
        return out
    }

    // ---- CTCSS / DCS ------------------------------------------------------------------
    /** 2 bytes -> null | "127.3" (CTCSS) | "D023N" / "D023I" (DCS) | "raw:XXXX". */
    fun decodeTone(b: ByteArray): String? {
        val lo = b[0].toInt() and 0xFF
        val hi = b[1].toInt() and 0xFF
        if ((lo == 0xFF && hi == 0xFF) || (lo == 0 && hi == 0)) return null
        if (hi >= 0x80) {
            val h = hi and 0x0F
            val t = lo shr 4
            val o = lo and 0x0F
            if ((hi and 0x30) != 0 || maxOf(h, t, o) > 7) return "raw:" + hex2(lo) + hex2(hi)
            return "D$h$t$o" + (if (hi >= 0xC0) "I" else "N")
        }
        val s = hex2(hi) + hex2(lo)
        if (!s.all { it in '0'..'9' }) return "raw:" + hex2(lo) + hex2(hi)
        val n = s.toInt()
        return "${n / 10}.${n % 10}"
    }

    fun encodeTone(v: Any?): ByteArray {
        if (v == null) return byteArrayOf(-1, -1)
        val s = v.toString()
        if (s == "" || s.lowercase() == "none" || s.lowercase() == "off") return byteArrayOf(-1, -1)
        if (s.startsWith("raw:")) {
            val r = try { unhex(s.substring(4)) } catch (e: Exception) { throw CodecError("bad raw tone $s") }
            if (r.size != 2) throw CodecError("bad raw tone $s")
            return r
        }
        if (s[0] == 'D' || s[0] == 'd') {
            val code = if (s.length >= 2) s.substring(1, s.length - 1) else ""
            val pol = s.last().uppercaseChar()
            if (code.length != 3 || !code.all { it in '0'..'9' } || code.any { it > '7' } || (pol != 'N' && pol != 'I'))
                throw CodecError("bad DCS code '$s' (use e.g. D023N or D023I)")
            val hi = (if (pol == 'I') 0xC0 else 0x80) or (code[0] - '0')
            return byteArrayOf((((code[1] - '0') shl 4) or (code[2] - '0')).toByte(), hi.toByte())
        }
        val n = try {
            toDecimal(v).multiply(BigDecimal.TEN).setScale(0, RoundingMode.HALF_UP).intValueExact()
        } catch (e: Exception) { throw CodecError("bad tone '$s'") }
        if (n !in 1..2999) throw CodecError("CTCSS tone out of range: $s")
        val d = n.toString().padStart(4, '0')
        val w0 = ((d[0] - '0') shl 4) or (d[1] - '0')
        val w1 = ((d[2] - '0') shl 4) or (d[3] - '0')
        return byteArrayOf(w1.toByte(), w0.toByte())
    }

    // ---- strings --------------------------------------------------------------------
    private fun pyWs(c: Char) = c == ' ' || c in '\t'..'\r' || c in '\u001c'..'\u001f'

    fun decodeStr(b: ByteArray): String {
        var end = b.indexOf(0)
        if (end < 0) end = b.size
        val sb = StringBuilder()
        for (i in 0 until end) {
            val x = b[i].toInt() and 0xFF
            if (x == 0xFF) continue
            sb.append(if (x < 0x80) x.toChar() else '\uFFFD')
        }
        var s = 0
        var e = sb.length
        while (s < e && pyWs(sb[s])) s++
        while (e > s && pyWs(sb[e - 1])) e--
        return sb.substring(s, e)
    }

    fun checkAscii(s: String, size: Int, what: String = "name") {
        if (!s.all { it.code in 0x20..0x7E }) throw CodecError("$what '$s': only printable ASCII is allowed")
        if (s.length > size) throw CodecError("$what '$s' is ${s.length} chars, max $size")
    }

    /** Fixed-size field; `size` is the full width. */
    fun encodeStr(s: String?, size: Int, pad: Int = 0x00, terminate: Boolean = true): ByteArray {
        val str = s ?: ""
        checkAscii(str, if (terminate) size - 1 else size, "text")
        val out = ByteArray(size) { pad.toByte() }
        for (i in str.indices) out[i] = str[i].code.toByte()
        if (str.length < size) out[str.length] = 0
        return out
    }

    // ---- bit fields -----------------------------------------------------------------
    fun shiftOf(mask: Int): Int = Integer.numberOfTrailingZeros(mask)

    fun getBits(p: Page, off: Int, mask: Int): Int = (p[off] and mask) shr shiftOf(mask)

    fun setBits(p: Page, off: Int, mask: Int, v: Int) {
        val sh = shiftOf(mask)
        if (v < 0 || v > (mask shr sh)) throw CodecError("value $v does not fit in mask 0x${hex2(mask).uppercase()}")
        p[off] = (p[off] and mask.inv() and 0xFF) or ((v shl sh) and mask)
    }

    // ---- hex ------------------------------------------------------------------------
    fun hex2(v: Int) = "0123456789abcdef"[(v shr 4) and 15].toString() + "0123456789abcdef"[v and 15]
    fun hex(b: ByteArray) = b.joinToString("") { hex2(it.toInt() and 0xFF) }
    fun unhex(s: String): ByteArray {
        require(s.length % 2 == 0) { "odd hex length" }
        return ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
