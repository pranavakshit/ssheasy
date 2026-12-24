package `in`.pranavakshit.easyssh.security

import com.google.gson.Gson
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.util.encoders.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DerivedMasterKeys(val authKey: ByteArray, val kek: ByteArray)

data class VaultCipherBlob(val nonceB64: String, val ciphertextB64: String)

data class VaultKdfParams(
    val memoryKib: Int = 65_536,
    val iterations: Int = 3,
    val parallelism: Int = 4,
)

data class BackupFileEnvelope(
    val format: String = "easyssh-backup",
    val schemaVersion: Int = 1,
    val kdfParams: VaultKdfParams = VaultKdfParams(),
    val kdfSaltB64: String,
    val wrappedDek: VaultCipherBlob,
    val vault: VaultCipherBlob,
)

data class CloudWrappedMeta(
    val kdfParams: VaultKdfParams,
    val wrappedDek: VaultCipherBlob,
    val aad: String,
)

/**
 * Exact Kotlin/BouncyCastle mirror of `easyssh-core::crypto` for cross-platform
 * Windows/Web/Android encrypted vault compatibility.
 */
object CrossPlatformVaultCrypto {
    private val HKDF_INFO_AUTH = "easyssh/v1/auth-key".toByteArray(Charsets.UTF_8)
    private val HKDF_INFO_KEK = "easyssh/v1/kek".toByteArray(Charsets.UTF_8)
    private val rng = SecureRandom()
    private val gson = Gson()

    fun generateSalt(): ByteArray = ByteArray(16).also { rng.nextBytes(it) }
    fun generateDek(): ByteArray = ByteArray(32).also { rng.nextBytes(it) }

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

    fun encryptAead(key: ByteArray, plaintext: ByteArray, aad: ByteArray): VaultCipherBlob {
        val nonce = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return VaultCipherBlob(
            nonceB64 = Base64.toBase64String(nonce),
            ciphertextB64 = Base64.toBase64String(ct),
        )
    }

    fun decryptAead(key: ByteArray, nonceB64: String, ciphertextB64: String, aad: ByteArray): ByteArray {
        val nonce = Base64.decode(nonceB64)
        val ct = Base64.decode(ciphertextB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    fun exportEncryptedBackupJson(plaintextJson: String, password: String): String {
        val params = VaultKdfParams()
        val salt = generateSalt()
        val keys = deriveMasterKeys("offline-backup", password, salt, params.memoryKib, params.iterations, params.parallelism)
        val dek = generateDek()
        try {
            val wrapped = encryptAead(keys.kek, dek, "easyssh-backup-dek-v1".toByteArray(Charsets.UTF_8))
            val vault = encryptAead(dek, plaintextJson.toByteArray(Charsets.UTF_8), "easyssh-backup-vault-v1".toByteArray(Charsets.UTF_8))
            val env = BackupFileEnvelope(
                kdfParams = params,
                kdfSaltB64 = Base64.toBase64String(salt),
                wrappedDek = wrapped,
                vault = vault,
            )
            return gson.toJson(env)
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
            dek.fill(0)
        }
    }

    fun importEncryptedBackupJson(envelopeJson: String, password: String): String {
        val env = gson.fromJson(envelopeJson, BackupFileEnvelope::class.java)
            ?: throw IllegalArgumentException("Invalid .easyssh backup file")
        require(env.format == "easyssh-backup") { "Not a valid EasySSH (.easyssh) backup file" }
        val salt = Base64.decode(env.kdfSaltB64)
        val keys = deriveMasterKeys("offline-backup", password, salt, env.kdfParams.memoryKib, env.kdfParams.iterations, env.kdfParams.parallelism)
        try {
            val dek = decryptAead(keys.kek, env.wrappedDek.nonceB64, env.wrappedDek.ciphertextB64, "easyssh-backup-dek-v1".toByteArray(Charsets.UTF_8))
            try {
                val pt = decryptAead(dek, env.vault.nonceB64, env.vault.ciphertextB64, "easyssh-backup-vault-v1".toByteArray(Charsets.UTF_8))
                return String(pt, Charsets.UTF_8)
            } finally {
                dek.fill(0)
            }
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
        }
    }

    fun buildCloudPushBodyJson(
        plaintextJson: String,
        email: String,
        password: String,
        expectedVersion: Long,
        recoveryMode: String,
    ): String {
        val params = VaultKdfParams()
        val salt = generateSalt()
        val keys = deriveMasterKeys(email, password, salt, params.memoryKib, params.iterations, params.parallelism)
        val dek = generateDek()
        val aadStr = "${email.trim().lowercase()}:v${expectedVersion + 1}:s1"
        val aad = aadStr.toByteArray(Charsets.UTF_8)
        try {
            val wrapped = encryptAead(keys.kek, dek, aad)
            val encVault = encryptAead(dek, plaintextJson.toByteArray(Charsets.UTF_8), aad)
            val metaJson = gson.toJson(CloudWrappedMeta(params, wrapped, aadStr))
            val body = mapOf(
                "expectedVersion" to expectedVersion,
                "ciphertextB64" to encVault.ciphertextB64,
                "nonceB64" to encVault.nonceB64,
                "kdfSaltB64" to Base64.toBase64String(salt),
                "clientWrappedDekB64" to Base64.toBase64String(metaJson.toByteArray(Charsets.UTF_8)),
                "dekForEasyRecoveryB64" to if (recoveryMode == "easy_recovery") Base64.toBase64String(dek) else null,
            )
            return gson.toJson(body)
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
            dek.fill(0)
        }
    }

    fun decryptCloudPullJson(
        ciphertextB64: String,
        nonceB64: String,
        kdfSaltB64: String,
        clientWrappedDekB64: String,
        email: String,
        password: String,
    ): String {
        val salt = Base64.decode(kdfSaltB64)
        val metaJson = String(Base64.decode(clientWrappedDekB64), Charsets.UTF_8)
        val meta = gson.fromJson(metaJson, CloudWrappedMeta::class.java)
            ?: throw IllegalArgumentException("Corrupt cloud vault metadata")
        val keys = deriveMasterKeys(email, password, salt, meta.kdfParams.memoryKib, meta.kdfParams.iterations, meta.kdfParams.parallelism)
        val aad = meta.aad.toByteArray(Charsets.UTF_8)
        try {
            val dek = decryptAead(keys.kek, meta.wrappedDek.nonceB64, meta.wrappedDek.ciphertextB64, aad)
            try {
                val pt = decryptAead(dek, nonceB64, ciphertextB64, aad)
                return String(pt, Charsets.UTF_8)
            } finally {
                dek.fill(0)
            }
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
        }
    }
}
