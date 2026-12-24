package `in`.pranavakshit.easyssh.data

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.security.MessageDigest
import java.security.PublicKey

data class KnownHostEntry(
    val hostKeyId: String,
    val keyType: String,
    val fingerprintSha256: String,
    val firstSeenEpochMs: Long,
    val lastSeenEpochMs: Long
)

sealed class HostKeyVerificationResult {
    object Trusted : HostKeyVerificationResult()
    data class Unknown(val hostKeyId: String, val keyType: String, val fingerprintSha256: String) : HostKeyVerificationResult()
    data class Changed(
        val hostKeyId: String,
        val keyType: String,
        val expectedFingerprint: String,
        val presentedFingerprint: String
    ) : HostKeyVerificationResult()
}

/**
 * Trust-On-First-Use (TOFU) host key store replacing PromiscuousVerifier.
 */
class KnownHostsStore(context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_known_hosts", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val entries = mutableListOf<KnownHostEntry>()

    init {
        load()
    }

    private fun load() {
        val json = prefs.getString("entries", "[]") ?: "[]"
        val type = object : TypeToken<List<KnownHostEntry>>() {}.type
        val parsed: List<KnownHostEntry> = gson.fromJson(json, type) ?: emptyList()
        entries.clear()
        entries.addAll(parsed)
    }

    private fun save() {
        prefs.edit().putString("entries", gson.toJson(entries)).apply()
    }

    fun allEntries(): List<KnownHostEntry> = entries.toList()

    fun verify(host: String, port: Int, keyType: String, fingerprintSha256: String): HostKeyVerificationResult {
        val id = hostKeyId(host, port)
        val existing = entries.find { it.hostKeyId == id }
        return if (existing == null) {
            HostKeyVerificationResult.Unknown(id, keyType, fingerprintSha256)
        } else if (existing.fingerprintSha256 == fingerprintSha256 && existing.keyType == keyType) {
            val idx = entries.indexOf(existing)
            entries[idx] = existing.copy(lastSeenEpochMs = System.currentTimeMillis())
            save()
            HostKeyVerificationResult.Trusted
        } else {
            HostKeyVerificationResult.Changed(id, keyType, existing.fingerprintSha256, fingerprintSha256)
        }
    }

    fun trust(host: String, port: Int, keyType: String, fingerprintSha256: String) {
        val id = hostKeyId(host, port)
        val now = System.currentTimeMillis()
        val idx = entries.indexOfFirst { it.hostKeyId == id }
        if (idx >= 0) {
            entries[idx] = entries[idx].copy(
                keyType = keyType,
                fingerprintSha256 = fingerprintSha256,
                lastSeenEpochMs = now
            )
        } else {
            entries.add(KnownHostEntry(id, keyType, fingerprintSha256, now, now))
        }
        save()
    }

    fun remove(host: String, port: Int) {
        val id = hostKeyId(host, port)
        if (entries.removeAll { it.hostKeyId == id }) save()
    }

    fun clearAll() {
        entries.clear()
        prefs.edit().clear().apply()
    }

    companion object {
        fun hostKeyId(host: String, port: Int): String = "${host.trim().lowercase()}:$port"

        fun sha256Fingerprint(encodedPublicKey: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(encodedPublicKey)
            return "SHA256:" + Base64.encodeToString(digest, Base64.NO_PADDING or Base64.NO_WRAP)
        }

        fun sha256Fingerprint(key: PublicKey): String = sha256Fingerprint(key.encoded)
    }
}
