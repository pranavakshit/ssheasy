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
)

/**
 * Stores SSH keys encrypted with Android Keystore AES-256-GCM.
 * Materializes a private temp file only for the duration of SSH auth and wipes/deletes it after.
 */
class KeyManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_keys", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val _keysFlow = MutableStateFlow<List<StoredKeyRecord>>(emptyList())
    val keysFlow = _keysFlow.asStateFlow()

    init {
        load()
    }

    private fun load() {
        val raw = prefs.getString("keys", "[]") ?: "[]"
        val type = object : TypeToken<List<StoredKeyRecord>>() {}.type
        _keysFlow.value = runCatching { gson.fromJson<List<StoredKeyRecord>>(raw, type) }.getOrNull() ?: emptyList()
    }

    private fun save(list: List<StoredKeyRecord>) {
        prefs.edit().putString("keys", gson.toJson(list)).apply()
        _keysFlow.value = list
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
        save(_keysFlow.value + rec)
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
        save(_keysFlow.value + rec)
        return rec
    }

    fun deleteKey(id: String) {
        save(_keysFlow.value.filterNot { it.id == id })
    }

    fun find(id: String?): StoredKeyRecord? = if (id == null) null else _keysFlow.value.find { it.id == id }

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
        _keysFlow.value = emptyList()
    }
}
