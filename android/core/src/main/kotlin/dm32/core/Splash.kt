package dm32.core

/**
 * The start-up picture: 240 x 320 pixels of raw 16-bit colour, no header, at 0x150000 (V-frame 0x0E).
 *
 * Reading is plain memory reads. Writing replaces the 153,600 picture bytes only (37 full 4 KB blocks, then one 2 KB
 * block); the last 2 KB of the region is never touched. The pixel layout is only partly confirmed, so the byte order is
 * detected from the picture already on the radio and the colour order can be flipped by the user.
 */
object Splash {
    const val W = 240
    const val H = 320
    const val IMAGE_BYTES = W * H * 2            // 153,600
    const val REGION_START = 0x150000
    const val REGION_END = 0x175FFF
    private const val BLOCK = 4096
    private const val FULL = IMAGE_BYTES / BLOCK  // 37
    private const val TAIL = IMAGE_BYTES - FULL * BLOCK   // 2048

    /** Colour order of the 16-bit value from its top bits ("bgr": blue first) and its byte order. Confirmed on a real DM-32UV: red first ("rgb"), so that is the default. */
    data class Layout(val bgr: Boolean = false, val littleEndian: Boolean = true)

    private fun word(raw: ByteArray, i: Int, le: Boolean): Int {
        val a = raw[i].toInt() and 0xFF; val b = raw[i + 1].toInt() and 0xFF
        return if (le) a or (b shl 8) else (a shl 8) or b
    }

    /** Raw bytes -> packed 0xRRGGBB ints. */
    fun unpack(raw: ByteArray, layout: Layout = Layout()): IntArray {
        val out = IntArray(raw.size / 2)
        for (p in out.indices) {
            val v = word(raw, p * 2, layout.littleEndian)
            val hi = v ushr 11; val g = (v ushr 5) and 0x3F; val lo = v and 0x1F
            val r5 = if (layout.bgr) lo else hi; val b5 = if (layout.bgr) hi else lo
            val r = (r5 shl 3) or (r5 shr 2); val gg = (g shl 2) or (g shr 4); val b = (b5 shl 3) or (b5 shr 2)
            out[p] = (r shl 16) or (gg shl 8) or b
        }
        return out
    }

    /** Packed RGB ints (alpha is ignored) -> raw bytes. */
    fun pack(rgb: IntArray, layout: Layout = Layout()): ByteArray {
        val out = ByteArray(rgb.size * 2)
        for (p in rgb.indices) {
            val r5 = ((rgb[p] shr 16) and 0xFF) shr 3; val g = ((rgb[p] shr 8) and 0xFF) shr 2; val b5 = (rgb[p] and 0xFF) shr 3
            val hi = if (layout.bgr) b5 else r5; val lo = if (layout.bgr) r5 else b5
            val v = (hi shl 11) or (g shl 5) or lo
            if (layout.littleEndian) { out[p * 2] = v.toByte(); out[p * 2 + 1] = (v shr 8).toByte() }
            else { out[p * 2] = (v shr 8).toByte(); out[p * 2 + 1] = v.toByte() }
        }
        return out
    }

    private fun roughness(raw: ByteArray, le: Boolean): Double {
        val px = unpack(raw, Layout(true, le))
        var tot = 0L; var n = 0L
        var y = 0
        while (y < H) {
            for (x in 0 until W - 1) {
                val a = px[y * W + x]; val b = px[y * W + x + 1]
                tot += Math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) + Math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) + Math.abs((a and 0xFF) - (b and 0xFF))
                n += 3
            }
            y += 2
        }
        return tot.toDouble() / maxOf(1L, n)
    }

    /** (little-endian?, confident). A flat or blank picture can't tell, and then little-endian is assumed. */
    fun detectEndian(raw: ByteArray): Pair<Boolean, Boolean> {
        if (raw.size != IMAGE_BYTES) throw IllegalArgumentException("not a start-up picture")
        val le = roughness(raw, true); val be = roughness(raw, false)
        if (maxOf(le, be) == 0.0) return true to false
        if (Math.abs(le - be) < 0.15 * maxOf(le, be) || maxOf(le, be) < 1.0) return true to false
        return (le < be) to true
    }

    fun checkRegion(r: Radio) {
        val d = r.vframes[0x0E] ?: ByteArray(0)   // asked during the handshake: after PROGRAM the radio answers V-frames with nothing
        val start = if (d.size == 8) (d[0].toInt() and 0xFF) or ((d[1].toInt() and 0xFF) shl 8) or ((d[2].toInt() and 0xFF) shl 16) else -1
        val end = if (d.size == 8) (d[4].toInt() and 0xFF) or ((d[5].toInt() and 0xFF) shl 8) or ((d[6].toInt() and 0xFF) shl 16) else -1
        if (start != REGION_START || end != REGION_END) throw LinkError("this radio doesn't report the start-up picture region where expected; not touching it")
    }

    fun read(r: Radio, progress: ((Int, Int) -> Unit)? = null): ByteArray {
        checkRegion(r)
        val out = java.io.ByteArrayOutputStream()
        for (k in 0 until FULL) { out.write(r.read(REGION_START + k * BLOCK, BLOCK)); progress?.invoke(k + 1, FULL + 1) }
        out.write(r.read(REGION_START + FULL * BLOCK, TAIL)); progress?.invoke(FULL + 1, FULL + 1)
        if (out.size() != IMAGE_BYTES) throw LinkError("incomplete read of the start-up picture")
        return out.toByteArray()
    }

    /** Write the picture and verify it by reading it back. The caller must already have saved the old one. */
    fun write(r: Radio, data: ByteArray, progress: ((Int, Int) -> Unit)? = null) {
        if (data.size != IMAGE_BYTES) throw IllegalArgumentException("a start-up picture is exactly $IMAGE_BYTES bytes")
        checkRegion(r)
        for (k in 0 until FULL) { r.writeBlock(REGION_START + k * BLOCK, data.copyOfRange(k * BLOCK, (k + 1) * BLOCK)); progress?.invoke(k + 1, FULL + 1) }
        r.writeBlock(REGION_START + FULL * BLOCK, data.copyOfRange(FULL * BLOCK, IMAGE_BYTES)); progress?.invoke(FULL + 1, FULL + 1)
        val back = read(r)
        if (!back.contentEquals(data)) {
            val bad = data.indices.first { back[it] != data[it] }
            throw LinkError("verify failed: the picture read back differs (first difference at byte $bad). Restore the backup of the old picture.")
        }
    }
}
