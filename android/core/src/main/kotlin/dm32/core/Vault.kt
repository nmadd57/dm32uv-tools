package dm32.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class VaultError(msg: String) : Exception(msg)

/**
 * Password protection for backup files, the "dm32enc" container (port of dm32/vault.py; the golden vector pins
 * the exact bytes). The whole backup bundle is encrypted as one piece:
 *
 *     8 bytes "DM32ENC1" | 4 bytes PBKDF2 iterations (big-endian) | 16 bytes salt | 12 bytes nonce |
 *     AES-256-GCM ciphertext + 16-byte tag, with the 36 header bytes authenticated as associated data
 *
 * The key is PBKDF2-HMAC-SHA256 of the NFC-normalised UTF-8 password. PBKDF2 is written out here over HmacSHA256
 * so the bytes cannot depend on how a platform's own PBKDF2 encodes the password. A wrong password and a damaged
 * file both fail the tag check and cannot be told apart.
 */
object Vault {
    private val MAGIC = "DM32ENC1".toByteArray(Charsets.US_ASCII)
    const val ITERATIONS = 600_000
    const val MIN_ITERATIONS = 1_000
    const val MAX_ITERATIONS = 10_000_000
    const val MIN_PASSWORD = 8
    private const val HEADER = 8 + 4 + 16 + 12

    fun isEncrypted(data: ByteArray) = data.size >= MAGIC.size && data.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    private fun pbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val pw = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        if (pw.isEmpty()) throw VaultError("wrong password, or the backup file is damaged")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(pw, "HmacSHA256"))
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val t = u.copyOf()
        for (i in 1 until iterations) {
            u = mac.doFinal(u)
            for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
        }
        return t
    }

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    /** Encrypt `data`. salt and nonce are random unless given (only tests give them). */
    fun encrypt(data: ByteArray, password: String, iterations: Int = ITERATIONS, salt: ByteArray? = null, nonce: ByteArray? = null): ByteArray {
        if (password.length < MIN_PASSWORD) throw VaultError("the password needs at least $MIN_PASSWORD characters")
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw VaultError("iteration count out of range")
        val rnd = SecureRandom()
        val s = salt ?: ByteArray(16).also { rnd.nextBytes(it) }
        val n = nonce ?: ByteArray(12).also { rnd.nextBytes(it) }
        val header = MAGIC + be32(iterations) + s + n
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(pbkdf2(password, s, iterations), "AES"), GCMParameterSpec(128, n))
        c.updateAAD(header)
        return header + c.doFinal(data)
    }

    fun decrypt(blob: ByteArray, password: String): ByteArray {
        if (!isEncrypted(blob)) throw VaultError("this is not a password-protected backup")
        if (blob.size < HEADER + 16) throw VaultError("the backup file is truncated")
        val iterations = ((blob[8].toLong() and 0xFF) shl 24) or ((blob[9].toLong() and 0xFF) shl 16) or ((blob[10].toLong() and 0xFF) shl 8) or (blob[11].toLong() and 0xFF)
        if (iterations !in MIN_ITERATIONS.toLong()..MAX_ITERATIONS.toLong()) throw VaultError("the backup file is damaged (bad iteration count)")
        val salt = blob.copyOfRange(12, 28); val nonce = blob.copyOfRange(28, 40); val header = blob.copyOfRange(0, HEADER)
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(pbkdf2(password, salt, iterations.toInt()), "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(header)
            c.doFinal(blob, HEADER, blob.size - HEADER)
        } catch (e: VaultError) { throw e }
        catch (e: GeneralSecurityException) { throw VaultError("wrong password, or the backup file is damaged") }
    }
}
