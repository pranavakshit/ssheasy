package `in`.pranavakshit.easyssh.security

import android.util.Base64
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.SecureRandom

data class GeneratedKeyPair(
    val privatePem: String,
    val publicKey: String,
    val fingerprint: String,
)

/**
 * Generates real OpenSSH-format Ed25519 keys offline using BouncyCastle (already bundled).
 * Zero external network calls; zeroizes raw key byte buffers immediately after encoding.
 */
object SshKeyGenerator {
    private fun writeSshString(out: DataOutputStream, bytes: ByteArray) {
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun wrap70(b64: String): String = b64.chunked(70).joinToString("\n")

    fun sha256Fingerprint(pubLine: String): String {
        val parts = pubLine.trim().split(Regex("\\s+"))
        if (parts.size < 2) return "SHA256:unknown"
        return runCatching {
            val raw = Base64.decode(parts[1], Base64.DEFAULT)
            val digest = MessageDigest.getInstance("SHA-256").digest(raw)
            "SHA256:" + Base64.encodeToString(digest, Base64.NO_PADDING or Base64.NO_WRAP)
        }.getOrDefault("SHA256:unknown")
    }

    fun detectWeakKeyWarning(pubOrPem: String): String? {
        val lower = pubOrPem.lowercase()
        if (lower.contains("ssh-dss") || lower.contains("dsa private key")) {
            return "Legacy DSA key detected — migrate to Ed25519."
        }
        if (lower.contains("ssh-rsa")) {
            val b64 = pubOrPem.trim().split(Regex("\\s+")).getOrNull(1) ?: ""
            if (b64.isNotEmpty() && b64.length < 360) {
                return "Possible weak RSA key (< 2048-bit) — recommend Ed25519."
            }
        }
        return null
    }

    fun generateEd25519(comment: String): GeneratedKeyPair {
        val rng = SecureRandom()
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(rng))
        val pair = gen.generateKeyPair()
        val priv = pair.private as Ed25519PrivateKeyParameters
        val pub = pair.public as Ed25519PublicKeyParameters

        val seed = priv.encoded
        val pubRaw = pub.encoded
        val keyType = "ssh-ed25519".toByteArray(Charsets.UTF_8)
        val commentClean = comment.trim().ifEmpty { "easyssh-android" }
        val commentBytes = commentClean.toByteArray(Charsets.UTF_8)

        try {
            val pubBos = ByteArrayOutputStream()
            DataOutputStream(pubBos).use { dos ->
                writeSshString(dos, keyType)
                writeSshString(dos, pubRaw)
            }
            val pubBlob = pubBos.toByteArray()
            val publicKey = "ssh-ed25519 ${Base64.encodeToString(pubBlob, Base64.NO_WRAP)} $commentClean"

            val check = ByteArray(4)
            rng.nextBytes(check)
            val privBlockBos = ByteArrayOutputStream()
            DataOutputStream(privBlockBos).use { dos ->
                dos.write(check)
                dos.write(check)
                writeSshString(dos, keyType)
                writeSshString(dos, pubRaw)
                val privAndPub = seed + pubRaw
                writeSshString(dos, privAndPub)
                privAndPub.fill(0)
                writeSshString(dos, commentBytes)
                val padLen = (8 - (privBlockBos.size() % 8)) % 8
                for (i in 1..padLen) dos.write(i)
            }

            val envBos = ByteArrayOutputStream()
            DataOutputStream(envBos).use { dos ->
                dos.write("openssh-key-v1\u0000".toByteArray(Charsets.UTF_8))
                writeSshString(dos, "none".toByteArray(Charsets.UTF_8))
                writeSshString(dos, "none".toByteArray(Charsets.UTF_8))
                writeSshString(dos, ByteArray(0))
                dos.writeInt(1)
                writeSshString(dos, pubBlob)
                writeSshString(dos, privBlockBos.toByteArray())
            }

            val privB64 = Base64.encodeToString(envBos.toByteArray(), Base64.NO_WRAP)
            val privatePem = "-----BEGIN OPENSSH PRIVATE KEY-----\n${wrap70(privB64)}\n-----END OPENSSH PRIVATE KEY-----\n"
            return GeneratedKeyPair(
                privatePem = privatePem,
                publicKey = publicKey,
                fingerprint = sha256Fingerprint(publicKey),
            )
        } finally {
            seed.fill(0)
        }
    }
}
