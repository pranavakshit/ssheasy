package `in`.pranavakshit.easyssh.data

import android.content.Context
import `in`.pranavakshit.easyssh.security.CryptoManager

data class PersistedAuthMeta(
    val refreshToken: String?,
    val trustedDeviceToken: String?,
    val email: String?,
    val recoveryMode: String,
    val totpEnabled: Boolean,
)

/**
 * Stores refresh token and 30-day trusted-2FA device token encrypted with
 * Android Keystore AES-256-GCM. Access tokens stay strictly in RAM only.
 */
class AuthSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_auth", Context.MODE_PRIVATE)

    fun load(): PersistedAuthMeta {
        val rtEnc = prefs.getString(KEY_REFRESH, null)
        val tdEnc = prefs.getString(KEY_TRUSTED_2FA, null)
        val rt = rtEnc?.let { CryptoManager.decrypt(it) }?.takeIf { it.isNotBlank() }
        val td = tdEnc?.let { CryptoManager.decrypt(it) }?.takeIf { it.isNotBlank() }
        return PersistedAuthMeta(
            refreshToken = rt,
            trustedDeviceToken = td,
            email = prefs.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() },
            recoveryMode = prefs.getString(KEY_RECOVERY_MODE, "easy_recovery") ?: "easy_recovery",
            totpEnabled = prefs.getBoolean(KEY_TOTP_ENABLED, false),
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

    fun saveSession(
        refreshToken: String?,
        trustedDeviceToken: String?,
        email: String,
        recoveryMode: String,
        totpEnabled: Boolean,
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
        ed.apply()
    }

    fun updateUserMeta(email: String, recoveryMode: String, totpEnabled: Boolean) {
        prefs.edit()
            .putString(KEY_EMAIL, email)
            .putString(KEY_RECOVERY_MODE, recoveryMode)
            .putBoolean(KEY_TOTP_ENABLED, totpEnabled)
            .apply()
    }

    fun clearSession(clearTrusted2fa: Boolean = false) {
        val ed = prefs.edit()
            .remove(KEY_REFRESH)
            .remove(KEY_EMAIL)
            .remove(KEY_RECOVERY_MODE)
            .remove(KEY_TOTP_ENABLED)
        if (clearTrusted2fa) {
            ed.remove(KEY_TRUSTED_2FA)
        }
        ed.apply()
    }

    fun clearTrusted2faOnly() {
        prefs.edit().remove(KEY_TRUSTED_2FA).apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val KEY_REFRESH = "encrypted_refresh_token"
        private const val KEY_TRUSTED_2FA = "encrypted_trusted_2fa_token"
        private const val KEY_EMAIL = "user_email"
        private const val KEY_RECOVERY_MODE = "recovery_mode"
        private const val KEY_TOTP_ENABLED = "totp_enabled"
    }
}
