package `in`.pranavakshit.easyssh.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import `in`.pranavakshit.easyssh.security.CryptoManager
import `in`.pranavakshit.easyssh.security.SshKeyGenerator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

data class StoredKeyRecord(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val keyType: String,
    val publicKey: String,
    val encryptedPrivatePem: String,
    val encryptedPassphrase: String = "",
    val fingerprint: String,
    val warning: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
    val deletedAt: Long = 0L,
    val purged: Boolean = false,
)

/**
 * Stores SSH keys encrypted with Android Keystore AES-256-GCM.
 * Maintains 30-day Recycle Bin tombstones and scrubs private material upon purge.
 */
class KeyManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_keys", Context.MODE_PRIVATE)
    private val gson = Gson()
    private var backingList: List<StoredKeyRecord> = emptyList()

    private val _keysFlow = MutableStateFlow<List<StoredKeyRecord>>(emptyList())
    val keysFlow = _keysFlow.asStateFlow()

    private val _recycleFlow = MutableStateFlow<List<StoredKeyRecord>>(emptyList())
    val recycleFlow = _recycleFlow.asStateFlow()

    init {
        load()
    }

    private fun pruneExpired(list: List<StoredKeyRecord>): List<StoredKeyRecord> {
        val now = System.currentTimeMillis()
        val purgeAfterMs = 180L * 86_400_000L // Days 0–30 Recycle Bin, Days 31–180 Extended Archive, Day 181 purge
        val dropAfterMs = 210L * 86_400_000L
        return list.mapNotNull { k ->
            if (!k.deleted) return@mapNotNull k
            val ts = if (k.deletedAt > 0L) k.deletedAt else k.updatedAt
            val age = (now - ts).coerceAtLeast(0L)
            when {
                age > dropAfterMs -> null
                age > purgeAfterMs && !k.purged -> k.copy(
                    purged = true,
                    encryptedPrivatePem = "",
                    publicKey = "",
                    encryptedPassphrase = "",
                )
                else -> k
            }
        }
    }

    private fun load() {
        val raw = prefs.getString("keys", "[]") ?: "[]"
        val type = object : TypeToken<List<StoredKeyRecord>>() {}.type
        val parsed = runCatching { gson.fromJson<List<StoredKeyRecord>>(raw, type) }.getOrNull() ?: emptyList()
        backingList = pruneExpired(parsed)
        publishFlows()
    }

    private fun publishFlows() {
        _keysFlow.value = backingList.filter { !it.deleted && !it.purged }
        _recycleFlow.value = backingList
            .filter { it.deleted && !it.purged }
            .sortedByDescending { if (it.deletedAt > 0L) it.deletedAt else it.updatedAt }
    }

    @Synchronized
    private fun save(list: List<StoredKeyRecord>, syncCommit: Boolean = false) {
        backingList = pruneExpired(list)
        publishFlows()
        val ed = prefs.edit().putString("keys", gson.toJson(backingList))
        if (syncCommit) ed.commit() else ed.apply()
    }

    fun allKeysSnapshot(): List<StoredKeyRecord> = backingList

    fun flushCommit() {
        save(backingList, syncCommit = true)
    }

    fun generateEd25519(name: String): StoredKeyRecord {
        val kp = SshKeyGenerator.generateEd25519(name)
        val rec = StoredKeyRecord(
            name = name,
            keyType = "ssh-ed25519",
            publicKey = kp.publicKey,
            encryptedPrivatePem = CryptoManager.encrypt(kp.privatePem),
            fingerprint = kp.fingerprint,
        )
        save(backingList + rec)
        return rec
    }

    fun importKey(name: String, privatePem: String, publicKey: String, passphrase: String?): StoredKeyRecord {
        val type = publicKey.trim().split(Regex("\\s+")).firstOrNull().orEmpty().ifEmpty { "ssh-key" }
        val rec = StoredKeyRecord(
            name = name,
            keyType = type,
            publicKey = publicKey.trim(),
            encryptedPrivatePem = CryptoManager.encrypt(privatePem),
            encryptedPassphrase = CryptoManager.encrypt(passphrase),
            fingerprint = if (publicKey.isNotBlank()) SshKeyGenerator.sha256Fingerprint(publicKey) else "SHA256:imported",
            warning = SshKeyGenerator.detectWeakKeyWarning("$publicKey\n$privatePem"),
        )
        save(backingList + rec)
        return rec
    }

    fun importOrReplaceFromSync(rec: StoredKeyRecord) {
        save(backingList.filterNot { it.id == rec.id } + rec)
    }

    fun replaceAllFromSync(list: List<StoredKeyRecord>) {
        save(list, syncCommit = true)
    }

    fun deleteKey(id: String) {
        val now = System.currentTimeMillis()
        save(backingList.map {
            if (it.id == id) it.copy(deleted = true, deletedAt = now, updatedAt = now, purged = false) else it
        })
    }

    fun restoreKey(id: String) {
        val now = System.currentTimeMillis()
        save(backingList.map {
            if (it.id == id && !it.purged) it.copy(deleted = false, deletedAt = 0L, updatedAt = now) else it
        })
    }

    fun purgeKey(id: String) {
        val now = System.currentTimeMillis()
        save(backingList.map {
            if (it.id == id) {
                it.copy(
                    deleted = true,
                    purged = true,
                    deletedAt = now,
                    updatedAt = now,
                    encryptedPrivatePem = "",
                    publicKey = "",
                    encryptedPassphrase = "",
                )
            } else {
                it
            }
        })
    }

    fun find(id: String?): StoredKeyRecord? =
        if (id == null) null else backingList.find { it.id == id && !it.deleted && !it.purged }

    fun writeTempKeyFile(id: String): File? {
        val rec = find(id) ?: return null
        val pem = CryptoManager.decrypt(rec.encryptedPrivatePem)
        val f = File(context.cacheDir, "tmp_key_${UUID.randomUUID()}")
        f.writeText(pem, Charsets.UTF_8)
        f.setReadable(false, false)
        f.setReadable(true, true)
        return f
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        backingList = emptyList()
        publishFlows()
    }
}
