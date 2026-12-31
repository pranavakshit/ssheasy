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
        return parsed.copy(
            syncServerUrl = parsed.syncServerUrl.ifBlank { "https://api.pranavakshit.in/easyssh" },
            customEnvTags = parsed.customEnvTags ?: emptyList(),
            remoteDesktopDefaults = parsed.remoteDesktopDefaults ?: RemoteDesktopPrefs(),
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
