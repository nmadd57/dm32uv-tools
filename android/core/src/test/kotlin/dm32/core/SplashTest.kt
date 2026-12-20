package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SplashTest {
    private fun radio(sim: SimSerial = SimSerial(Vectors.image().raw)): Pair<Radio, SimSerial> {
        val r = Radio(sim, settle = false); r.connect(); r.program(); return r to sim
    }

    private fun picture(layout: Splash.Layout): ByteArray {
        val px = IntArray(Splash.W * Splash.H) { i -> val x = i % Splash.W; val y = i / Splash.W; ((x * 255 / 239) shl 16) or ((y * 255 / 319) shl 8) or ((x + y) * 255 / 558) }
        return Splash.pack(px, layout)
    }

    @Test fun packUnpackRoundTripsAllLayouts() {
        val raw = ByteArray(2000) { ((it * 37 + 11) and 0xFF).toByte() }
        for (bgr in listOf(true, false)) for (le in listOf(true, false)) {
            val l = Splash.Layout(bgr, le)
            assertContentEquals(raw, Splash.pack(Splash.unpack(raw, l), l))
        }
    }

    @Test fun knownPixels() {
        assertContentEquals(byteArrayOf(0x1F, 0x00), Splash.pack(intArrayOf(0xFF0000), Splash.Layout(true, true)))   // red, BGR565 LE
        assertContentEquals(byteArrayOf(0x00, 0xF8.toByte()), Splash.pack(intArrayOf(0x0000FF), Splash.Layout(true, true)))
        assertContentEquals(byteArrayOf(0x07, 0xE0.toByte()), Splash.pack(intArrayOf(0x00FF00), Splash.Layout(true, false)))
        assertContentEquals(byteArrayOf(0x00, 0xF8.toByte()), Splash.pack(intArrayOf(0xFF0000), Splash.Layout(false, true)))
        assertEquals(0xFFFFFF, Splash.unpack(byteArrayOf(-1, -1))[0])
    }

    @Test fun byteOrderIsDetected() {
        for (le in listOf(true, false)) assertEquals(le to true, Splash.detectEndian(picture(Splash.Layout(true, le))))
        assertEquals(true to false, Splash.detectEndian(ByteArray(Splash.IMAGE_BYTES)))
    }

    @Test fun readWriteRoundTripLeavesTheTailAlone() {
        val (r, s) = radio()
        val tail = s.boot.copyOfRange(Splash.IMAGE_BYTES, s.boot.size)
        assertContentEquals(s.boot.copyOfRange(0, Splash.IMAGE_BYTES), Splash.read(r))
        val new = picture(Splash.Layout(false, true))
        Splash.write(r, new)
        assertContentEquals(new, s.boot.copyOfRange(0, Splash.IMAGE_BYTES))
        assertContentEquals(tail, s.boot.copyOfRange(Splash.IMAGE_BYTES, s.boot.size))
        assertEquals(Splash.REGION_START + 37 * 4096, s.writes.filter { it.second == "boot" }.last().first)
        assertContentEquals(new, Splash.read(r))
    }

    @Test fun failuresAreReported() {
        val (r, _) = radio(SimSerial(Vectors.image().raw, failWriteAt = 5))
        assertFailsWith<LinkError> { Splash.write(r, picture(Splash.Layout())) }
        val (r2, _) = radio()
        assertFailsWith<IllegalArgumentException> { Splash.write(r2, ByteArray(100)) }
    }

    @Test fun aWrongRegionIsNotTouched() {
        val sim = SimSerial(Vectors.image().raw)
        // a port that answers the "boot picture region" query with a different range and passes everything else through
        val bad = object : SerialPort {
            var fake = ByteArray(0)
            override fun write(data: ByteArray) {
                if (data.size == 5 && data[0].toInt() == 0x56 && data[4].toInt() == 0x0E)
                    fake += byteArrayOf(0x56, 0x0E, 8, 0x00, 0x00, 0x16, 0x00, 0xFF.toByte(), 0x5F, 0x17, 0x00)
                else sim.write(data)
            }
            override fun read(n: Int, timeoutMs: Int): ByteArray {
                if (fake.isNotEmpty()) { val k = minOf(n, fake.size); val r = fake.copyOfRange(0, k); fake = fake.copyOfRange(k, fake.size); return r }
                return sim.read(n, timeoutMs)
            }
            override fun resetInput() = sim.resetInput()
            override fun close() = sim.close()
        }
        val r = Radio(bad, settle = false); r.connect(); r.program()
        val e = assertFailsWith<LinkError> { Splash.read(r) }
        assertTrue("not touching" in (e.message ?: ""), e.message)
        assertEquals(0, sim.writes.count { it.second == "boot" })
    }

    @Test fun defaultLayoutIsTheOneConfirmedOnARealRadio() {
        // red in the top 5 bits (read the other way round, a radio picture of blue text looked yellow)
        assertContentEquals(byteArrayOf(0x00, 0xF8.toByte()), Splash.pack(intArrayOf(0xFF0000)))
    }
}
