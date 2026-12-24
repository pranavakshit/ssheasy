package `in`.pranavakshit.easyssh.security

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DerivedMasterKeys(val authKey: ByteArray, val kek: ByteArray)

/**
 * Exact Kotlin/BouncyCastle mirror of `easyssh-core::crypto` for cross-platform
 * Windows/Web/Android encrypted vault compatibility.
 */
object CrossPlatformVaultCrypto {
    private val HKDF_INFO_AUTH = "easyssh/v1/auth-key".toByteArray(Charsets.UTF_8)
    private val HKDF_INFO_KEK = "easyssh/v1/kek".toByteArray(Charsets.UTF_8)

    fun deriveMasterKeys(
        email: String,
        password: String,
        salt: ByteArray,
        memoryKib: Int = 65_536,
        iterations: Int = 3,
        parallelism: Int = 4,
    ): DerivedMasterKeys {
        val normEmail = email.trim().lowercase()
        val ikm = "$normEmail:$password".toByteArray(Charsets.UTF_8)
        val root = ByteArray(32)
        try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(memoryKib)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .build()
            val gen = Argon2BytesGenerator()
            gen.init(params)
            gen.generateBytes(ikm, root)

            val authKey = hkdfExpand(root, salt, HKDF_INFO_AUTH, 32)
            val kek = hkdfExpand(root, salt, HKDF_INFO_KEK, 32)
            return DerivedMasterKeys(authKey, kek)
        } finally {
            ikm.fill(0)
            root.fill(0)
        }
    }

    private fun hkdfExpand(ikm: ByteArray, salt: ByteArray, info: ByteArray, outLen: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(outLen)
        hkdf.generateBytes(out, 0, outLen)
        return out
    }

    fun decryptAead(key: ByteArray, nonceB64: String, ciphertextB64: String, aad: ByteArray): ByteArray {
        val nonce = Base64.getDecoder().decode(nonceB64)
        val ct = Base64.getDecoder().decode(ciphertextB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }
}
