package `in`.pranavakshit.easyssh.data

import android.content.Context
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val scrollbackLines: Int = 10_000,
    val monitorIntervalSecs: Int = 2,
    val sftpPollSecs: Int = 3,
    val clipboardClearSecs: Int = 30,
    val syncServerUrl: String = "https://api.pranavakshit.in/easyssh",
    val biometricLockEnabled: Boolean = false,
    val appLockTimeoutSecs: Int = 0,
    val autoDisconnectMins: Int = 0,
    val flagSecureEnabled: Boolean = true,
    val customEnvTags: List<CustomEnvTag> = emptyList(),
    val remoteDesktopDefaults: RemoteDesktopPrefs = RemoteDesktopPrefs(),
    val acceptedLegalVersion: String? = null,
    val keepScreenAwakeTerminal: Boolean = false,
)

class PreferencesManager(context: Context) {
    private val prefs = context.getSharedPreferences("easyssh_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    private val _flow = MutableStateFlow(load())
    val flow = _flow.asStateFlow()

    private fun load(): AppPreferences {
        val raw = prefs.getString("app_prefs", null) ?: return AppPreferences()
        val parsed = runCatching { gson.fromJson(raw, AppPreferences::class.java) }.getOrNull() ?: return AppPreferences()
        @Suppress("USELESS_ELVIS")
        return AppPreferences(
            themeMode = parsed.themeMode ?: ThemeMode.SYSTEM,
            scrollbackLines = if (parsed.scrollbackLines > 0) parsed.scrollbackLines else 10_000,
            monitorIntervalSecs = if (parsed.monitorIntervalSecs > 0) parsed.monitorIntervalSecs else 2,
            sftpPollSecs = if (parsed.sftpPollSecs > 0) parsed.sftpPollSecs else 3,
            clipboardClearSecs = parsed.clipboardClearSecs.coerceAtLeast(0),
            syncServerUrl = (parsed.syncServerUrl ?: "").ifBlank { "https://api.pranavakshit.in/easyssh" },
            biometricLockEnabled = parsed.biometricLockEnabled,
            appLockTimeoutSecs = parsed.appLockTimeoutSecs.coerceAtLeast(0),
            autoDisconnectMins = parsed.autoDisconnectMins.coerceAtLeast(0),
            flagSecureEnabled = parsed.flagSecureEnabled,
            customEnvTags = parsed.customEnvTags ?: emptyList(),
            remoteDesktopDefaults = parsed.remoteDesktopDefaults ?: RemoteDesktopPrefs(),
            acceptedLegalVersion = parsed.acceptedLegalVersion,
            keepScreenAwakeTerminal = parsed.keepScreenAwakeTerminal,
        )
    }

    fun update(next: AppPreferences) {
        prefs.edit().putString("app_prefs", gson.toJson(next)).apply()
        _flow.value = next
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        _flow.value = AppPreferences()
    }
}
