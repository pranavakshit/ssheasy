package `in`.pranavakshit.easyssh.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import `in`.pranavakshit.easyssh.security.CryptoManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists profiles in private SharedPreferences with passwords & passphrases
 * encrypted via Android Keystore (AES-256-GCM). Maintains 30-day Recycle Bin tombstones
 * before auto-purging to prevent zombie resurrection during cloud sync.
 */
class ProfileManager(context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_profiles", Context.MODE_PRIVATE)
    private val legacyPrefs = context.getSharedPreferences("ssh_profiles", Context.MODE_PRIVATE)
    private val gson = Gson()

    private var backingList: List<ConnectionProfile> = emptyList()

    private val _profilesFlow = MutableStateFlow<List<ConnectionProfile>>(emptyList())
    val profilesFlow = _profilesFlow.asStateFlow()

    private val _recycleFlow = MutableStateFlow<List<ConnectionProfile>>(emptyList())
    val recycleFlow = _recycleFlow.asStateFlow()

    init {
        loadProfiles()
    }

    private fun pruneExpired(list: List<ConnectionProfile>): List<ConnectionProfile> {
        val now = System.currentTimeMillis()
        val purgeAfterMs = 180L * 86_400_000L // Days 0–30 Recycle Bin, Days 31–180 Extended Archive, Day 181 purge
        val dropAfterMs = 210L * 86_400_000L
        return list.mapNotNull { p ->
            if (!p.deleted) return@mapNotNull p
            val ts = if (p.deletedAt > 0L) p.deletedAt else p.updatedAt
            val age = (now - ts).coerceAtLeast(0L)
            when {
                age > dropAfterMs -> null
                age > purgeAfterMs && !p.purged -> p.copy(
                    purged = true,
                    encryptedPassword = "",
                    encryptedPassphrase = "",
                    passphrase = null,
                )
                else -> p
            }
        }
    }

    private fun loadProfiles() {
        val currentJson = prefs.getString("profiles", null)
        val rawJson = currentJson ?: legacyPrefs.getString("profiles", "[]") ?: "[]"
        val type = object : TypeToken<List<ConnectionProfile>>() {}.type
        val parsed: List<ConnectionProfile> = runCatching { gson.fromJson<List<ConnectionProfile>>(rawJson, type) }.getOrNull() ?: emptyList()

        var migrated = currentJson == null && parsed.isNotEmpty()
        val sanitized = parsed.map { raw ->
            @Suppress("USELESS_ELVIS")
            val normTag = EnvTags.normalizeTag(raw.envTag ?: "none")
            @Suppress("USELESS_ELVIS")
            val safeRd = raw.remoteDesktop ?: RemoteDesktopPrefs()
            @Suppress("USELESS_ELVIS")
            val safeAuth = raw.authMethod ?: AuthMethod.PRIVATE_KEY
            val safeEncPw = if (!raw.passphrase.isNullOrEmpty() && raw.encryptedPassphrase.isNullOrEmpty()) {
                migrated = true
                CryptoManager.encrypt(raw.passphrase)
            } else {
                raw.encryptedPassphrase ?: ""
            }
            if (normTag != raw.envTag || raw.passphrase != null || raw.remoteDesktop == null) {
                migrated = true
            }
            ConnectionProfile(
                id = raw.id ?: java.util.UUID.randomUUID().toString(),
                name = raw.name ?: "Host",
                host = raw.host ?: "",
                port = if (raw.port in 1..65535) raw.port else 22,
                username = raw.username ?: "ubuntu",
                authMethod = safeAuth,
                keyId = raw.keyId,
                keyFilePath = raw.keyFilePath ?: "",
                encryptedPassword = raw.encryptedPassword ?: "",
                encryptedPassphrase = safeEncPw,
                passphrase = null,
                group = raw.group ?: "",
                envTag = normTag,
                notes = raw.notes ?: "",
                jumpHostId = raw.jumpHostId,
                useSudoForOps = raw.useSudoForOps,
                macAddress = raw.macAddress,
                keepXrdpRunning = raw.keepXrdpRunning,
                remoteDesktop = safeRd,
                lastConnected = raw.lastConnected,
                updatedAt = if (raw.updatedAt > 0L) raw.updatedAt else System.currentTimeMillis(),
                deleted = raw.deleted,
                deletedAt = raw.deletedAt,
                purged = raw.purged,
            )
        }
        backingList = pruneExpired(sanitized)
        publishFlows()
        if (migrated) {
            persist(syncCommit = false)
            legacyPrefs.edit().clear().apply()
        }
    }

    private fun publishFlows() {
        _profilesFlow.value = backingList
            .filter { !it.deleted && !it.purged }
            .sortedByDescending { it.lastConnected }
        _recycleFlow.value = backingList
            .filter { it.deleted && !it.purged }
            .sortedByDescending { if (it.deletedAt > 0L) it.deletedAt else it.updatedAt }
    }

    @Synchronized
    private fun persist(syncCommit: Boolean = false) {
        backingList = pruneExpired(backingList)
        publishFlows()
        val editor = prefs.edit().putString("profiles", gson.toJson(backingList))
        if (syncCommit) editor.commit() else editor.apply()
    }

    fun allProfilesSnapshot(): List<ConnectionProfile> = backingList

    fun flushCommit() {
        persist(syncCommit = true)
    }

    fun addProfile(profile: ConnectionProfile) {
        val now = System.currentTimeMillis()
        backingList = backingList.filterNot { it.id == profile.id } + profile.copy(
            passphrase = null,
            updatedAt = now,
            deleted = false,
            deletedAt = 0L,
            purged = false,
        )
        persist()
    }

    fun updateProfile(profile: ConnectionProfile) {
        val now = System.currentTimeMillis()
        val exists = backingList.any { it.id == profile.id }
        backingList = if (exists) {
            backingList.map {
                if (it.id == profile.id) profile.copy(passphrase = null, updatedAt = now) else it
            }
        } else {
            backingList + profile.copy(passphrase = null, updatedAt = now)
        }
        persist()
    }

    fun markConnected(id: String) {
        val now = System.currentTimeMillis()
        backingList = backingList.map {
            if (it.id == id && !it.deleted) it.copy(lastConnected = now, updatedAt = now) else it
        }
        persist()
    }

    fun deleteProfile(id: String) {
        val now = System.currentTimeMillis()
        backingList = backingList.map {
            if (it.id == id) it.copy(deleted = true, deletedAt = now, updatedAt = now, purged = false) else it
        }
        persist()
    }

    fun restoreProfile(id: String) {
        val now = System.currentTimeMillis()
        backingList = backingList.map {
            if (it.id == id && !it.purged) it.copy(deleted = false, deletedAt = 0L, updatedAt = now) else it
        }
        persist()
    }

    fun purgeProfile(id: String) {
        val now = System.currentTimeMillis()
        backingList = backingList.map {
            if (it.id == id) {
                it.copy(
                    deleted = true,
                    purged = true,
                    deletedAt = now,
                    updatedAt = now,
                    encryptedPassword = "",
                    encryptedPassphrase = "",
                    passphrase = null,
                )
            } else {
                it
            }
        }
        persist()
    }

    fun reassignTagToNone(tagName: String): Int {
        val norm = EnvTags.normalizeCustomName(tagName)
        val now = System.currentTimeMillis()
        var moved = 0
        backingList = backingList.map {
            if (!it.purged && EnvTags.normalizeTag(it.envTag) == norm) {
                moved++
                it.copy(envTag = "none", updatedAt = now)
            } else it
        }
        if (moved > 0) persist()
        return moved
    }

    fun replaceAllFromSync(list: List<ConnectionProfile>) {
        backingList = list
        persist(syncCommit = true)
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        legacyPrefs.edit().clear().apply()
        backingList = emptyList()
        publishFlows()
    }
}
