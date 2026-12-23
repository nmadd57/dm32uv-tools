package dm32.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptionKeysTest {
    private val k256 = "5A4B3C2D1E0F5A4B3C2D1E0F9A8B7C6D5E4F9A8B7C6D5E4F0123456789ABCDEF"
    private val k128 = "FEDCBA98765432100123456789ABCDEF"
    private fun cp() = Codeplug(Vectors.image())
    private fun page(c: Codeplug) = c.img.page(Codeplug.EK_BLOCK).bytes()
    private fun entry(c: Codeplug, n: Int): ByteArray { val o = Codeplug.EK_BASE + (n - 1) * Codeplug.EK_SIZE; return page(c).copyOfRange(o, o + Codeplug.EK_SIZE) }
    private fun keys(c: Codeplug) = c.decodeEncryptionKeys()["keys"].arr()
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun decodesTheFictionalKeysAndCarriesNoKeyBytes() {
        val c = cp(); val k = keys(c).map { it.obj() }
        assertEquals(listOf("Net Alpha", "Net Beta", "Legacy"), k.map { it["name"] })
        assertEquals(listOf("aes256", "aes128", "arc4"), k.map { it["type"] })
        assertTrue(k.all { it["has_key"] == true })
        assertTrue(k[0]["fingerprint"] != null && k[1]["fingerprint"] != null); assertNull(k[2]["fingerprint"])           // a weak key gets no fingerprint
        val text = c.export().toString().lowercase()
        for (secret in listOf("a1b2c3d4e5f6", "00112233445566778899", "1f2e3d4c5b")) assertFalse(secret in text)
    }

    @Test fun vendorByteLayoutsDecodeAndRevealAsObserved() {
        val c = cp(); val p = c.img.page(Codeplug.EK_BLOCK)
        fun put(n: Int, name: String, typ: Int, at: Int, payload: ByteArray) {
            val o = Codeplug.EK_BASE + (n - 1) * Codeplug.EK_SIZE
            p.put(o, ByteArray(Codeplug.EK_SIZE)); p[o] = n; p.put(o + 1, name.toByteArray()); p[o + 0x0B] = typ; p.put(o + at, payload)
        }
        put(1, "A256", 4, 0x0C, hex("1000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1"))
        put(2, "A256s", 4, 0x2C - 9, hex("01abcdef1234567890"))
        put(3, "A128s", 3, 0x1C - 3, hex("01abcd"))
        put(4, "RC4", 2, 0x0C, hex("1c0c1c2c3c"))
        put(5, "Cust", 1, 0x0C, hex("1d0d1d2d3d4d5d"))
        assertEquals(listOf("aes256", "aes256", "aes128", "arc4", "custom"), keys(c).map { it.obj()["type"] })
        assertTrue(keys(c).all { it.obj()["has_key"] == true })
        assertEquals("1000102030405060708090A0B0C0D0E0F101112131415161718191A1B1C1D1E1", c.revealEncryptionKey(1))
        assertEquals("00".repeat(23) + "01ABCDEF1234567890", c.revealEncryptionKey(2))
        assertEquals("00".repeat(13) + "01ABCD", c.revealEncryptionKey(3))
        assertEquals("1C0C1C2C3C", c.revealEncryptionKey(4)); assertEquals("1D0D1D2D3D4D5D", c.revealEncryptionKey(5))
        assertFailsWith<PlanError> { c.revealEncryptionKey(6) }
    }

    @Test fun aNewKeyLandsWhereTheVendorSoftwarePutsItAndNothingElseMoves() {
        val c = cp(); val before = page(c); val doc = c.export()
        doc["encryption_keys"].obj()["keys"].arr().add(linkedMapOf("name" to "Net Gamma", "type" to "aes128", "key" to k128))
        c.apply(doc)
        val after = page(c); val o = Codeplug.EK_BASE + 3 * Codeplug.EK_SIZE
        assertEquals(4, after[o].toInt()); assertContentEquals("Net Gamma".toByteArray(), after.copyOfRange(o + 1, o + 10)); assertEquals(3, after[o + 0x0B].toInt())
        assertContentEquals(hex(k128), after.copyOfRange(o + 0x0C, o + 0x1C)); assertContentEquals(ByteArray(16), after.copyOfRange(o + 0x1C, o + Codeplug.EK_SIZE))
        val changed = after.indices.filter { after[it] != before[it] }
        assertTrue(changed.min() >= o && changed.max() < o + Codeplug.EK_SIZE)
    }

    @Test fun everyTypeWritesItsKeyFromTheFirstKeyByte() {
        for ((typ, key, span) in listOf(Triple("aes256", k256, 32), Triple("aes128", k128, 16), Triple("arc4", "A1B2C3D4E5", 5), Triple("custom", "0A1B2C3D4E5F60", 7))) {
            val c = cp(); val doc = c.export()
            doc["encryption_keys"].obj()["keys"].arr()[2].obj().apply { put("type", typ); put("key", key) }
            c.apply(doc)
            val e = entry(c, 3)
            assertContentEquals(hex(key), e.copyOfRange(0x0C, 0x0C + span)); assertContentEquals(ByteArray(0x2C - 0x0C - span), e.copyOfRange(0x0C + span, 0x2C))
            assertEquals(key.uppercase(), c.revealEncryptionKey(3))
        }
    }

    @Test fun renamingKeepsTheKeyAndTypeNoneClearsIt() {
        val c = cp(); val old = entry(c, 1); val doc = c.export()
        doc["encryption_keys"].obj()["keys"].arr()[0].obj()["name"] = "Renamed"
        c.apply(doc)
        var e = entry(c, 1)
        assertContentEquals(old.copyOfRange(0x0B, 0x2C), e.copyOfRange(0x0B, 0x2C)); assertContentEquals("Renamed".toByteArray() + ByteArray(3), e.copyOfRange(1, 11))
        val d2 = c.export(); d2["encryption_keys"].obj()["keys"].arr()[0].obj()["type"] = "none"
        c.apply(d2)
        e = entry(c, 1)
        assertEquals(0, e[0x0B].toInt()); assertContentEquals(ByteArray(0x2C - 0x0C), e.copyOfRange(0x0C, 0x2C))
    }

    @Test fun removingAKeyMovesTheLaterKeysWithTheirBytesAndFixesTheChannels() {
        val c = cp(); val key2 = c.revealEncryptionKey(2); val key3 = c.revealEncryptionKey(3); val doc = c.export()
        Ops.removeEncryptionKeys(doc, listOf(1))
        assertTrue(doc["encryption_keys"].obj()["keys"].arr().none { it.obj().containsKey("key") })
        c.apply(doc)
        assertEquals(listOf("Net Beta", "Legacy"), keys(c).map { it.obj()["name"] })
        assertEquals(key2, c.revealEncryptionKey(1)); assertEquals(key3, c.revealEncryptionKey(2))
        assertContentEquals(ByteArray(Codeplug.EK_SIZE), entry(c, 3)); assertEquals(1, entry(c, 1)[0].toInt()); assertEquals(2, entry(c, 2)[0].toInt())
        val ch = c.decodeChannels().map { it.obj() }.associateBy { it["number"] }
        assertEquals(false, ch[3]!!["encryption"]); assertEquals(0, asInt(ch[3]!!["encryption_key"]))
        assertEquals(true, ch[4]!!["encryption"]); assertEquals(1, asInt(ch[4]!!["encryption_key"]))
        assertTrue(c.check().isEmpty())
    }

    @Test fun aRefusedEditChangesNothingAndOddSlotsSurviveUnrelatedEdits() {
        val c = cp(); val before = page(c)
        for (bad in listOf(
            listOf(linkedMapOf("name" to "X", "type" to "aes256", "key" to "AB")), listOf(linkedMapOf("name" to "X", "type" to "aes128")),
            listOf(linkedMapOf("name" to "Net Alpha", "type" to "none", "key" to k128)))) {
            assertFailsWith<PlanError> { c.applyEncryptionKeys(linkedMapOf("keys" to bad)) }
            assertContentEquals(before, page(c))
        }
        val p = c.img.page(Codeplug.EK_BLOCK)
        val o = Codeplug.EK_BASE + 4 * Codeplug.EK_SIZE
        p.put(o, byteArrayOf(0) + ByteArray(Codeplug.EK_SIZE - 1) { 0xFF.toByte() })                       // an erased slot as real radios hold them
        val o4 = Codeplug.EK_BASE + 3 * Codeplug.EK_SIZE
        p.put(o4, byteArrayOf(4) + "Fifth".toByteArray() + ByteArray(5) + byteArrayOf(1) + hex("D0D1D2D3D4D5D6") + ByteArray(25))
        val snap = page(c); val doc = c.export()
        doc["encryption_keys"].obj()["keys"].arr()[0].obj()["name"] = "Alpha"
        c.apply(doc)
        val now = page(c)
        assertContentEquals(snap.copyOfRange(o4, o + Codeplug.EK_SIZE), now.copyOfRange(o4, o + Codeplug.EK_SIZE))
    }

    @Test fun checkReportsAChannelOnAMissingKeySlot() {
        val c = cp(); val doc = c.export()
        doc["channels"].arr()[2].obj()["encryption_key"] = 7
        c.apply(doc)
        assertTrue(c.check().any { "encryption key 7 does not exist" in it })
    }

    @Test fun compareNeverShowsAPendingKeyAndRevertRestoresTheList() {
        val left = cp().export(); val right = cp().export()
        val k = right["encryption_keys"].obj()["keys"].arr()
        k[1].obj()["key"] = "112233445566778899AABBCCDDEEFF00"; k[0].obj()["name"] = "Alpha"
        val d = Diff.docs(left, right)
        val sec = d.sections.first { it.key == "encryption_keys" }
        assertEquals(1, sec.items.size)
        val shown = sec.items.joinToString("\n") { it.label + it.fields.joinToString { f -> "${f.field} ${f.from} ${f.to}" } }
        assertTrue("new key" in shown); assertFalse("112233445566778899" in shown.lowercase())
        Revert.item(right, left, "encryption_keys", sec.items[0].key)
        assertEquals(left["encryption_keys"], right["encryption_keys"])
    }

    @Test fun compareShowsAMovedKey() {
        val left = cp().export(); val right = cp().export()
        Ops.removeEncryptionKeys(right, listOf(1))
        val sec = Diff.docs(left, right).sections.first { it.key == "encryption_keys" }
        val shown = sec.items.joinToString("\n") { it.fields.joinToString { f -> "${f.field}: ${f.to}" } }
        assertTrue("moved from slot 2" in shown && "moved from slot 3" in shown)
    }
}
