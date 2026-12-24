package `in`.pranavakshit.easyssh.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import `in`.pranavakshit.easyssh.security.CryptoManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists profiles in private SharedPreferences with passwords & passphrases
 * encrypted via Android Keystore (AES-256-GCM).
 * Automatically migrates any legacy plaintext passphrases on first load.
 */
class ProfileManager(context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_profiles", Context.MODE_PRIVATE)
    private val legacyPrefs = context.getSharedPreferences("ssh_profiles", Context.MODE_PRIVATE)
    private val gson = Gson()

    private val _profilesFlow = MutableStateFlow<List<ConnectionProfile>>(emptyList())
    val profilesFlow = _profilesFlow.asStateFlow()

    init {
        loadProfiles()
    }

    private fun loadProfiles() {
        val currentJson = prefs.getString("profiles", null)
        val rawJson = currentJson ?: legacyPrefs.getString("profiles", "[]") ?: "[]"
        val type = object : TypeToken<List<ConnectionProfile>>() {}.type
        val parsed: List<ConnectionProfile> = gson.fromJson(rawJson, type) ?: emptyList()

        var migrated = currentJson == null && parsed.isNotEmpty()
        val sanitized = parsed.map { p ->
            if (!p.passphrase.isNullOrEmpty() && p.encryptedPassphrase.isEmpty()) {
                migrated = true
                p.copy(
                    encryptedPassphrase = CryptoManager.encrypt(p.passphrase),
                    passphrase = null
                )
            } else if (p.passphrase != null) {
                migrated = true
                p.copy(passphrase = null)
            } else {
                p
            }
        }
        val active = sanitized.filterNot { it.deleted }.sortedByDescending { it.lastConnected }
        _profilesFlow.value = active
        if (migrated) {
            saveProfiles(sanitized)
            // Scrub legacy plaintext prefs after successful encrypted migration
            legacyPrefs.edit().clear().apply()
        }
    }

    fun addProfile(profile: ConnectionProfile) {
        val list = _profilesFlow.value.toMutableList()
        list.add(profile.copy(passphrase = null, updatedAt = System.currentTimeMillis()))
        saveProfiles(list)
    }

    fun updateProfile(profile: ConnectionProfile) {
        val list = _profilesFlow.value.map {
            if (it.id == profile.id) profile.copy(passphrase = null, updatedAt = System.currentTimeMillis()) else it
        }
        saveProfiles(list)
    }

    fun markConnected(id: String) {
        val now = System.currentTimeMillis()
        val list = _profilesFlow.value.map {
            if (it.id == id) it.copy(lastConnected = now, updatedAt = now) else it
        }
        saveProfiles(list)
    }

    fun deleteProfile(id: String) {
        val list = _profilesFlow.value.filterNot { it.id == id }
        saveProfiles(list)
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        legacyPrefs.edit().clear().apply()
        _profilesFlow.value = emptyList()
    }

    private fun saveProfiles(list: List<ConnectionProfile>) {
        val sorted = list.filterNot { it.deleted }.sortedByDescending { it.lastConnected }
        prefs.edit().putString("profiles", gson.toJson(sorted)).apply()
        _profilesFlow.value = sorted
    }
}
