package `in`.pranavakshit.easyssh.data

import android.content.Context
import `in`.pranavakshit.easyssh.security.CryptoManager

data class PersistedAuthMeta(
    val refreshToken: String?,
    val trustedDeviceToken: String?,
    val vaultSyncSecret: String?,
    val email: String?,
    val recoveryMode: String,
    val totpEnabled: Boolean,
    val deletionRequestedAt: String?,
    val deletionScheduledAt: String?,
)

data class AndroidSyncMeta(
    val lastSyncedHash: String? = null,
    val lastSyncedCloudVersion: Long? = null,
    val lastSyncedAtUtc: String? = null,
    val localSavedAtUtc: String? = null,
    val localSavedTzOffsetMinutes: Int? = null,
    val localSavedTzName: String? = null,
    val localDirty: Boolean = false,
)

/**
 * Stores refresh token, 30-day trusted-2FA device token, and vault sync secret
 * encrypted with Android Keystore AES-256-GCM. Access tokens stay strictly in RAM only.
 */
class AuthSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_auth", Context.MODE_PRIVATE)

    fun load(): PersistedAuthMeta {
        val rt = prefs.getString(KEY_REFRESH, null)?.let { CryptoManager.decrypt(it) }?.takeIf { it.isNotBlank() }
        val td = prefs.getString(KEY_TRUSTED_2FA, null)?.let { CryptoManager.decrypt(it) }?.takeIf { it.isNotBlank() }
        val vs = prefs.getString(KEY_VAULT_SYNC, null)?.let { CryptoManager.decrypt(it) }?.takeIf { it.isNotBlank() }
        return PersistedAuthMeta(
            refreshToken = rt,
            trustedDeviceToken = td,
            vaultSyncSecret = vs,
            email = prefs.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() },
            recoveryMode = prefs.getString(KEY_RECOVERY_MODE, "easy_recovery") ?: "easy_recovery",
            totpEnabled = prefs.getBoolean(KEY_TOTP_ENABLED, false),
            deletionRequestedAt = prefs.getString(KEY_DEL_REQ_AT, null)?.takeIf { it.isNotBlank() },
            deletionScheduledAt = prefs.getString(KEY_DEL_SCHED_AT, null)?.takeIf { it.isNotBlank() },
        )
    }

    fun getTrusted2faToken(): String? =
        prefs.getString(KEY_TRUSTED_2FA, null)
            ?.let { CryptoManager.decrypt(it) }
            ?.takeIf { it.isNotBlank() }

    fun getRefreshToken(): String? =
        prefs.getString(KEY_REFRESH, null)
            ?.let { CryptoManager.decrypt(it) }
            ?.takeIf { it.isNotBlank() }

    fun getSyncSecret(): String? =
        prefs.getString(KEY_VAULT_SYNC, null)
            ?.let { CryptoManager.decrypt(it) }
            ?.takeIf { it.isNotBlank() }

    fun saveSyncSecret(secret: String?) {
        val ed = prefs.edit()
        if (secret.isNullOrEmpty()) ed.remove(KEY_VAULT_SYNC)
        else ed.putString(KEY_VAULT_SYNC, CryptoManager.encrypt(secret))
        ed.apply()
    }

    fun saveSession(
        refreshToken: String?,
        trustedDeviceToken: String?,
        email: String,
        recoveryMode: String,
        totpEnabled: Boolean,
        deletionRequestedAt: String? = null,
        deletionScheduledAt: String? = null,
    ) {
        val ed = prefs.edit()
        if (!refreshToken.isNullOrBlank()) {
            ed.putString(KEY_REFRESH, CryptoManager.encrypt(refreshToken))
        }
        if (!trustedDeviceToken.isNullOrBlank()) {
            ed.putString(KEY_TRUSTED_2FA, CryptoManager.encrypt(trustedDeviceToken))
        }
        ed.putString(KEY_EMAIL, email)
        ed.putString(KEY_RECOVERY_MODE, recoveryMode)
        ed.putBoolean(KEY_TOTP_ENABLED, totpEnabled)
        if (!deletionRequestedAt.isNullOrBlank()) ed.putString(KEY_DEL_REQ_AT, deletionRequestedAt) else ed.remove(KEY_DEL_REQ_AT)
        if (!deletionScheduledAt.isNullOrBlank()) ed.putString(KEY_DEL_SCHED_AT, deletionScheduledAt) else ed.remove(KEY_DEL_SCHED_AT)
        ed.apply()
    }

    fun updateUserMeta(
        email: String,
        recoveryMode: String,
        totpEnabled: Boolean,
        deletionRequestedAt: String? = null,
        deletionScheduledAt: String? = null,
    ) {
        val ed = prefs.edit()
            .putString(KEY_EMAIL, email)
            .putString(KEY_RECOVERY_MODE, recoveryMode)
            .putBoolean(KEY_TOTP_ENABLED, totpEnabled)
        if (!deletionRequestedAt.isNullOrBlank()) ed.putString(KEY_DEL_REQ_AT, deletionRequestedAt) else ed.remove(KEY_DEL_REQ_AT)
        if (!deletionScheduledAt.isNullOrBlank()) ed.putString(KEY_DEL_SCHED_AT, deletionScheduledAt) else ed.remove(KEY_DEL_SCHED_AT)
        ed.apply()
    }

    fun getSyncMeta(): AndroidSyncMeta {
        val ver = if (prefs.contains(KEY_LAST_SYNC_VER)) prefs.getLong(KEY_LAST_SYNC_VER, 0L) else null
        val off = if (prefs.contains(KEY_LOCAL_SAVED_OFFSET)) prefs.getInt(KEY_LOCAL_SAVED_OFFSET, 0) else null
        return AndroidSyncMeta(
            lastSyncedHash = prefs.getString(KEY_LAST_SYNC_HASH, null),
            lastSyncedCloudVersion = ver,
            lastSyncedAtUtc = prefs.getString(KEY_LAST_SYNC_AT, null),
            localSavedAtUtc = prefs.getString(KEY_LOCAL_SAVED_AT, null),
            localSavedTzOffsetMinutes = off,
            localSavedTzName = prefs.getString(KEY_LOCAL_SAVED_TZ, null),
            localDirty = prefs.getBoolean(KEY_LOCAL_DIRTY, false),
        )
    }

    fun touchLocalChange(utcIso: String, offsetMins: Int, tzName: String, syncCommit: Boolean = false) {
        val ed = prefs.edit()
            .putString(KEY_LOCAL_SAVED_AT, utcIso)
            .putInt(KEY_LOCAL_SAVED_OFFSET, offsetMins)
            .putString(KEY_LOCAL_SAVED_TZ, tzName)
            .putBoolean(KEY_LOCAL_DIRTY, true)
        if (syncCommit) ed.commit() else ed.apply()
    }

    fun markSynced(
        hash: String,
        cloudVersion: Long,
        syncedAtUtc: String,
        localSavedAtUtc: String? = null,
        localOffsetMins: Int? = null,
        localTzName: String? = null,
    ) {
        val ed = prefs.edit()
            .putString(KEY_LAST_SYNC_HASH, hash)
            .putLong(KEY_LAST_SYNC_VER, cloudVersion)
            .putString(KEY_LAST_SYNC_AT, syncedAtUtc)
            .putBoolean(KEY_LOCAL_DIRTY, false)
        if (localSavedAtUtc != null) ed.putString(KEY_LOCAL_SAVED_AT, localSavedAtUtc)
        if (localOffsetMins != null) ed.putInt(KEY_LOCAL_SAVED_OFFSET, localOffsetMins)
        if (localTzName != null) ed.putString(KEY_LOCAL_SAVED_TZ, localTzName)
        ed.apply()
    }

    fun clearSession(clearTrusted2fa: Boolean = false) {
        val ed = prefs.edit()
            .remove(KEY_REFRESH)
            .remove(KEY_VAULT_SYNC)
            .remove(KEY_EMAIL)
            .remove(KEY_RECOVERY_MODE)
            .remove(KEY_TOTP_ENABLED)
            .remove(KEY_DEL_REQ_AT)
            .remove(KEY_DEL_SCHED_AT)
            .remove(KEY_LAST_SYNC_HASH)
            .remove(KEY_LAST_SYNC_VER)
            .remove(KEY_LAST_SYNC_AT)
            .remove(KEY_LOCAL_DIRTY)
        if (clearTrusted2fa) {
            ed.remove(KEY_TRUSTED_2FA)
        }
        ed.apply()
    }

    fun clearTrusted2faOnly() {
        prefs.edit().remove(KEY_TRUSTED_2FA).apply()
    }

    fun clearAll() {
        prefs.edit().clear().commit()
    }

    companion object {
        private const val KEY_REFRESH = "encrypted_refresh_token"
        private const val KEY_TRUSTED_2FA = "encrypted_trusted_2fa_token"
        private const val KEY_VAULT_SYNC = "encrypted_vault_sync_secret"
        private const val KEY_EMAIL = "user_email"
        private const val KEY_RECOVERY_MODE = "recovery_mode"
        private const val KEY_TOTP_ENABLED = "totp_enabled"
        private const val KEY_DEL_REQ_AT = "deletion_requested_at"
        private const val KEY_DEL_SCHED_AT = "deletion_scheduled_at"
        private const val KEY_LAST_SYNC_HASH = "last_synced_hash"
        private const val KEY_LAST_SYNC_VER = "last_synced_cloud_version"
        private const val KEY_LAST_SYNC_AT = "last_synced_at_utc"
        private const val KEY_LOCAL_SAVED_AT = "local_saved_at_utc"
        private const val KEY_LOCAL_SAVED_OFFSET = "local_saved_tz_offset_mins"
        private const val KEY_LOCAL_SAVED_TZ = "local_saved_tz_name"
        private const val KEY_LOCAL_DIRTY = "local_dirty"
    }
}
