package dm32.core

import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VaultTest {
    private val v = Vectors.json("vault.json").obj()
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun hexOf(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private val pw = v["password"] as String
    private val plain = hex(v["plain_hex"] as String)
    private val enc = hex(v["encrypted_hex"] as String)

    @Test
    fun decryptsTheBytesPythonProduced() {
        assertContentEquals(plain, Vault.decrypt(enc, pw))
    }

    @Test
    fun producesExactlyTheBytesPythonProducesForTheSameSaltAndNonce() {
        val got = Vault.encrypt(plain, pw, asInt(v["iterations"])!!, hex(v["salt_hex"] as String), hex(v["nonce_hex"] as String))
        assertEquals(v["encrypted_hex"], hexOf(got))
    }

    @Test
    fun aDecomposedPasswordOpensTheSameFile() {
        val d = v["decomposed_password"] as String
        assertFalse(d == pw)
        assertContentEquals(plain, Vault.decrypt(enc, d))
        assertContentEquals(plain, Vault.decrypt(enc, Normalizer.normalize(pw, Normalizer.Form.NFD)))
    }

    @Test
    fun wrongPasswordTamperingAndTruncationAreRefused() {
        assertFailsWith<VaultError> { Vault.decrypt(enc, pw + "x") }
        assertFailsWith<VaultError> { Vault.decrypt(enc, "") }
        for (i in listOf(0, 9, 14, 30, 45, enc.size - 1)) { val t = enc.copyOf(); t[i] = (t[i].toInt() xor 1).toByte(); assertFailsWith<VaultError>("byte $i") { Vault.decrypt(t, pw) } }
        for (cut in listOf(0, 7, 8, 39, 40, 55)) assertFailsWith<VaultError>("cut $cut") { Vault.decrypt(enc.copyOf(cut), pw) }
        assertFailsWith<VaultError> { Vault.decrypt("PK\u0003\u0004 plain zip".toByteArray(), pw) }
    }

    @Test
    fun hostileIterationCountsAreRefusedBeforeAnyWork() {
        for (bad in listOf(0L, 999L, 10_000_001L, 4_294_967_295L)) {
            val t = enc.copyOf()
            for (k in 0..3) t[8 + k] = (bad ushr (24 - 8 * k)).toByte()
            val e = assertFailsWith<VaultError>("$bad") { Vault.decrypt(t, pw) }
            assertTrue("iteration" in e.message!!)
        }
    }

    @Test
    fun shortPasswordsAreRefusedAndTheDefaultCostIsTheDocumentedOne() {
        for (bad in listOf("", "short", "1234567")) assertFailsWith<VaultError>(bad) { Vault.encrypt(plain, bad, 1000) }
        assertEquals(600_000, Vault.ITERATIONS)
        val blob = Vault.encrypt(byteArrayOf(1, 2, 3), "correct horse battery")
        assertEquals(600_000, ((blob[8].toInt() and 0xFF) shl 24) or ((blob[9].toInt() and 0xFF) shl 16) or ((blob[10].toInt() and 0xFF) shl 8) or (blob[11].toInt() and 0xFF))
        assertContentEquals(byteArrayOf(1, 2, 3), Vault.decrypt(blob, "correct horse battery"))
    }
}
