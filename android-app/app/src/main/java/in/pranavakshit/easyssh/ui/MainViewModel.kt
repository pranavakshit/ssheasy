package `in`.pranavakshit.easyssh.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.JsonObject
import `in`.pranavakshit.easyssh.BuildConfig
import `in`.pranavakshit.easyssh.data.AndroidSyncMeta
import `in`.pranavakshit.easyssh.data.AppPreferences
import `in`.pranavakshit.easyssh.data.AuthMethod
import `in`.pranavakshit.easyssh.data.AuthSessionStore
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.data.CustomEnvTag
import `in`.pranavakshit.easyssh.data.CustomTagColor
import `in`.pranavakshit.easyssh.data.EnvTags
import `in`.pranavakshit.easyssh.data.HostKeyVerificationResult
import `in`.pranavakshit.easyssh.data.KeyManager
import `in`.pranavakshit.easyssh.data.KnownHostsStore
import `in`.pranavakshit.easyssh.data.PreferencesManager
import `in`.pranavakshit.easyssh.data.ProfileManager
import `in`.pranavakshit.easyssh.data.RemoteDesktopPrefs
import `in`.pranavakshit.easyssh.data.StoredKeyRecord
import `in`.pranavakshit.easyssh.ui.components.ClipboardItem
import `in`.pranavakshit.easyssh.ui.components.LegalMetaInfo
import `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto
import `in`.pranavakshit.easyssh.security.CryptoManager
import `in`.pranavakshit.easyssh.security.VaultSummary
import `in`.pranavakshit.easyssh.services.HandshakeStep
import `in`.pranavakshit.easyssh.services.KeepAliveService
import `in`.pranavakshit.easyssh.services.SessionHub
import `in`.pranavakshit.easyssh.services.SshService
import `in`.pranavakshit.easyssh.terminal.AnsiParser
import `in`.pranavakshit.easyssh.terminal.TerminalBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.sftp.RemoteResourceInfo
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class AndroidSyncStage {
    IDLE,
    SYNCING,
    SYNCED,
    CONFLICT,
    NEEDS_UNLOCK,
    ERROR,
}

data class AndroidSyncConflict(
    val cloudVersion: Long,
    val localSummary: VaultSummary,
    val cloudSummary: VaultSummary,
    val cloudPayloadJson: String,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val profileManager = ProfileManager(application)
    private val keyManager = KeyManager(application)
    private val prefsManager = PreferencesManager(application)
    val authStore = AuthSessionStore(application)
    private val authGson = Gson()
    private val refreshMutex = Mutex()
    private val syncMutex = Mutex()
    val knownHosts = KnownHostsStore(application)
    val profiles = profileManager.profilesFlow
    val recycleProfiles = profileManager.recycleFlow
    val keys = keyManager.keysFlow
    val recycleKeys = keyManager.recycleFlow
    val preferences = prefsManager.flow

    // ---- Persistent Account / Auth / Vault State (RAM access token + Keystore refresh/2FA trust) ----
    private val _authChecking = MutableStateFlow(true)
    val authChecking = _authChecking.asStateFlow()

    private val _offlineMode = MutableStateFlow(false)
    val offlineMode = _offlineMode.asStateFlow()

    private val _accessToken = MutableStateFlow<String?>(null)
    val accessToken = _accessToken.asStateFlow()

    private val _signedInEmail = MutableStateFlow<String?>(null)
    val signedInEmail = _signedInEmail.asStateFlow()

    private val _recoveryMode = MutableStateFlow("easy_recovery")
    val recoveryMode = _recoveryMode.asStateFlow()

    private val _totpEnabled = MutableStateFlow(false)
    val totpEnabled = _totpEnabled.asStateFlow()

    private val _deletionRequestedAt = MutableStateFlow<String?>(null)
    val deletionRequestedAt = _deletionRequestedAt.asStateFlow()

    private val _deletionScheduledAt = MutableStateFlow<String?>(null)
    val deletionScheduledAt = _deletionScheduledAt.asStateFlow()

    private val _selfCancelAllowed = MutableStateFlow(true)
    val selfCancelAllowed = _selfCancelAllowed.asStateFlow()

    private val _isOwner = MutableStateFlow(false)
    val isOwner = _isOwner.asStateFlow()

    private val _neverDeleteApproved = MutableStateFlow(false)
    val neverDeleteApproved = _neverDeleteApproved.asStateFlow()

    private val _inactivityDeleteDays = MutableStateFlow<Int?>(365)
    val inactivityDeleteDays = _inactivityDeleteDays.asStateFlow()

    private val _lastActivityAt = MutableStateFlow<String?>(null)
    val lastActivityAt = _lastActivityAt.asStateFlow()

    private val _retentionRequestsRemaining = MutableStateFlow(5)
    val retentionRequestsRemaining = _retentionRequestsRemaining.asStateFlow()

    private val _acceptedLegalVersion = MutableStateFlow<String?>(null)
    val acceptedLegalVersion = _acceptedLegalVersion.asStateFlow()

    private val _pendingLegalMeta = MutableStateFlow<LegalMetaInfo?>(null)
    val pendingLegalMeta = _pendingLegalMeta.asStateFlow()

    private val _legalAckBusy = MutableStateFlow(false)
    val legalAckBusy = _legalAckBusy.asStateFlow()

    private val _appLocked = MutableStateFlow(prefsManager.flow.value.biometricLockEnabled)
    val appLocked = _appLocked.asStateFlow()

    private val _clipboardHistory = MutableStateFlow<List<ClipboardItem>>(emptyList())
    val clipboardHistory = _clipboardHistory.asStateFlow()

    private val _clipboardKillSwitch = MutableStateFlow(false)
    val clipboardKillSwitch = _clipboardKillSwitch.asStateFlow()

    private val _remoteIdleWarnSecs = MutableStateFlow<Int?>(null)
    val remoteIdleWarnSecs = _remoteIdleWarnSecs.asStateFlow()

    @Volatile
    private var lastRemoteActivityMs: Long = System.currentTimeMillis()
    @Volatile
    private var backgroundedAtMs: Long? = null

    private val _activeRemoteDesktop = MutableStateFlow<Triple<String, Int, Int>?>(null) // protocol, localPort, remotePort
    val activeRemoteDesktop = _activeRemoteDesktop.asStateFlow()

    private val _vaultVersion = MutableStateFlow(0L)
    val vaultVersion = _vaultVersion.asStateFlow()

    private val _snapshotCount = MutableStateFlow(0)
    val snapshotCount = _snapshotCount.asStateFlow()

    private val _vaultPass = MutableStateFlow("")
    val vaultPass = _vaultPass.asStateFlow()

    private val _syncStage = MutableStateFlow(AndroidSyncStage.IDLE)
    val syncStage = _syncStage.asStateFlow()

    private val _lastSyncedAtUtc = MutableStateFlow<String?>(authStore.getSyncMeta().lastSyncedAtUtc)
    val lastSyncedAtUtc = _lastSyncedAtUtc.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError = _syncError.asStateFlow()

    private val _syncConflict = MutableStateFlow<AndroidSyncConflict?>(null)
    val syncConflict = _syncConflict.asStateFlow()

    private val _challengeId = MutableStateFlow<String?>(null)
    val challengeId = _challengeId.asStateFlow()

    private val _totpSecret = MutableStateFlow<String?>(null)
    val totpSecret = _totpSecret.asStateFlow()

    private val _totpOtpauthUrl = MutableStateFlow<String?>(null)
    val totpOtpauthUrl = _totpOtpauthUrl.asStateFlow()

    private val _backupCodes = MutableStateFlow<List<String>?>(null)
    val backupCodes = _backupCodes.asStateFlow()

    private val _authBusy = MutableStateFlow(false)
    val authBusy = _authBusy.asStateFlow()

    private val _authMessage = MutableStateFlow<String?>(null)
    val authMessage = _authMessage.asStateFlow()

    @Volatile
    private var pendingLoginPassword: String = ""

    val sshService: SshService get() = SessionHub.sshService

    private val _isConnected = MutableStateFlow(false)
    val isConnected = _isConnected.asStateFlow()

    private val _isConnecting = MutableStateFlow(false)
    val isConnecting = _isConnecting.asStateFlow()

    private val _activeProfile = MutableStateFlow<ConnectionProfile?>(null)
    val activeProfile = _activeProfile.asStateFlow()

    private val _rttMs = MutableStateFlow<Long?>(null)
    val rttMs = _rttMs.asStateFlow()

    private val _handshakeSteps = MutableStateFlow<List<HandshakeStep>>(emptyList())
    val handshakeSteps = _handshakeSteps.asStateFlow()

    private val _hostKeyPrompt = MutableStateFlow<HostKeyVerificationResult?>(null)
    val hostKeyPrompt = _hostKeyPrompt.asStateFlow()
    private var hostKeyDecision: CompletableDeferred<Boolean>? = null

    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError = _connectionError.asStateFlow()

    private val _exitReason = MutableStateFlow<String?>(null)
    val exitReason = _exitReason.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting = _isReconnecting.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    val reconnectAttempt = _reconnectAttempt.asStateFlow()

    private val _reconnectNextInSecs = MutableStateFlow<Int?>(null)
    val reconnectNextInSecs = _reconnectNextInSecs.asStateFlow()

    private val _reconnectExhausted = MutableStateFlow(false)
    val reconnectExhausted = _reconnectExhausted.asStateFlow()

    private val reconnectDelaysSecs = listOf(1, 2, 4, 8, 16, 32)
    private var reconnectJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var manualDisconnect = false

    private fun isNonRetryableError(msg: String?): Boolean {
        if (msg.isNullOrBlank()) return false
        return Regex(
            """auth(entication)?\s*(rejected|failed)|permission denied|invalid\s+(password|credentials|passphrase)|wrong\s+passphrase|host key mismatch""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(msg)
    }

    private val _currentPath = MutableStateFlow(".")
    val currentPath = _currentPath.asStateFlow()

    private val _files = MutableStateFlow<List<RemoteResourceInfo>>(emptyList())
    val files = _files.asStateFlow()

    private val _filesLoading = MutableStateFlow(false)
    val filesLoading = _filesLoading.asStateFlow()

    private val _rdpTunnel = MutableStateFlow<Pair<String, Int>?>(null)
    val rdpTunnel = _rdpTunnel.asStateFlow()

    val terminalBuffer = TerminalBuffer(80, 24, 5000)
    private val ansiParser = AnsiParser(terminalBuffer)

    private val _terminalVersion = MutableStateFlow(0L)
    val terminalVersion = _terminalVersion.asStateFlow()

    private var terminalOutputStream: OutputStream? = null

    init {
        KeepAliveService.onDisconnectRequested = {
            disconnect()
        }
        SessionHub.setAppLocked(_appLocked.value)
        viewModelScope.launch {
            try {
                if (tryRefreshSessionSync() && _deletionScheduledAt.value == null) {
                    syncNowInternal("launch")
                    loadRetentionAndLegalMeta()
                }
            } finally {
                _authChecking.value = false
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                val mins = preferences.value.autoDisconnectMins
                val hasActive = _isConnected.value || _activeRemoteDesktop.value != null
                if (mins <= 0 || !hasActive) {
                    _remoteIdleWarnSecs.value = null
                    continue
                }
                val remMs = mins * 60_000L - (System.currentTimeMillis() - lastRemoteActivityMs)
                if (remMs <= 0L) {
                    _remoteIdleWarnSecs.value = null
                    disconnect(syncAfter = true)
                    _authMessage.value = "Auto-disconnected idle session after ${mins} min."
                } else if (remMs <= 60_000L) {
                    _remoteIdleWarnSecs.value = ((remMs + 999L) / 1000L).toInt()
                } else {
                    _remoteIdleWarnSecs.value = null
                }
            }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(30L * 60_000L)
                if (_accessToken.value != null && _deletionScheduledAt.value == null) {
                    syncNowInternal("interval")
                }
            }
        }
    }

    fun bumpRemoteActivity() {
        lastRemoteActivityMs = System.currentTimeMillis()
        _remoteIdleWarnSecs.value = null
    }

    fun onAppBackgrounded() {
        backgroundedAtMs = System.currentTimeMillis()
    }

    fun onAppResumed() {
        val bg = backgroundedAtMs ?: return
        backgroundedAtMs = null
        if (preferences.value.biometricLockEnabled) {
            val timeoutMs = preferences.value.appLockTimeoutSecs * 1000L
            if (System.currentTimeMillis() - bg >= timeoutMs) {
                _appLocked.value = true
                SessionHub.setAppLocked(true)
            }
        }
    }

    fun unlockApp() {
        _appLocked.value = false
        SessionHub.setAppLocked(false)
    }

    fun captureClipboard(text: String, source: String) {
        if (text.isEmpty() || _clipboardKillSwitch.value) return
        val next = listOf(ClipboardItem(System.nanoTime(), text, source, System.currentTimeMillis())) + _clipboardHistory.value.take(9)
        _clipboardHistory.value = next
    }

    fun removeClipboardItem(id: Long) {
        _clipboardHistory.value = _clipboardHistory.value.filterNot { it.id == id }
    }

    fun clearClipboardHistory() {
        _clipboardHistory.value = emptyList()
    }

    fun setClipboardKillSwitch(paused: Boolean) {
        _clipboardKillSwitch.value = paused
    }

    fun setActiveRemoteDesktop(protocol: String, localPort: Int, remotePort: Int) {
        lastRemoteActivityMs = System.currentTimeMillis()
        _activeRemoteDesktop.value = Triple(protocol, localPort, remotePort)
    }

    fun clearActiveRemoteDesktop() {
        _activeRemoteDesktop.value = null
        closeRdpTunnel()
    }

    fun loadRetentionAndLegalMeta() {
        viewModelScope.launch {
            runCatching {
                val (code, json) = apiCall("GET", "/v1/account/retention")
                if (code in 200..299) {
                    json.getAsJsonObject("user")?.let { applyUserMetaJson(it) }
                    json.get("retentionRequestsRemaining")?.takeUnless { it.isJsonNull }?.asInt?.let {
                        _retentionRequestsRemaining.value = it
                    }
                }
            }
            runCatching {
                val (code, json) = rawApiCall("GET", "/v1/legal/meta", null, null)
                if (code in 200..299) {
                    val ver = json.get("legalVersion")?.asString ?: return@runCatching
                    val accepted = _acceptedLegalVersion.value ?: preferences.value.acceptedLegalVersion
                    if (accepted != ver) {
                        val bullets = json.getAsJsonArray("summaryBullets")?.map { it.asString } ?: emptyList()
                        val urls = json.getAsJsonObject("urls")
                        _pendingLegalMeta.value = LegalMetaInfo(
                            legalVersion = ver,
                            updatedAt = json.get("updatedAt")?.asString.orEmpty(),
                            summaryBullets = bullets,
                            privacyUrl = urls?.get("privacy")?.asString ?: "https://easyssh.pranavakshit.in/privacy",
                            eulaUrl = urls?.get("eula")?.asString ?: "https://easyssh.pranavakshit.in/eula",
                            tncUrl = urls?.get("tnc")?.asString ?: "https://easyssh.pranavakshit.in/tnc",
                        )
                    }
                }
            }
        }
    }

    private fun applyUserMetaJson(u: JsonObject) {
        u.get("selfCancelAllowed")?.takeUnless { it.isJsonNull }?.asBoolean?.let { _selfCancelAllowed.value = it }
        u.get("isOwner")?.takeUnless { it.isJsonNull }?.asBoolean?.let { _isOwner.value = it }
        u.get("neverDeleteApproved")?.takeUnless { it.isJsonNull }?.asBoolean?.let { _neverDeleteApproved.value = it }
        val daysEl = u.get("inactivityDeleteDays")
        _inactivityDeleteDays.value = if (daysEl == null || daysEl.isJsonNull) null else runCatching { daysEl.asInt }.getOrNull()
        _lastActivityAt.value = u.get("lastActivityAt")?.takeUnless { it.isJsonNull }?.asString
        _acceptedLegalVersion.value = u.get("acceptedLegalVersion")?.takeUnless { it.isJsonNull }?.asString
    }

    fun acknowledgePendingLegal() {
        val meta = _pendingLegalMeta.value ?: return
        _legalAckBusy.value = true
        viewModelScope.launch {
            runCatching {
                if (_accessToken.value != null) {
                    apiCall("POST", "/v1/legal/acknowledge", authGson.toJson(mapOf("version" to meta.legalVersion)))
                }
                _acceptedLegalVersion.value = meta.legalVersion
                updatePreferences(preferences.value.copy(acceptedLegalVersion = meta.legalVersion))
                _pendingLegalMeta.value = null
            }
            _legalAckBusy.value = false
        }
    }

    fun updateInactivityDays(days: Int?) {
        viewModelScope.launch {
            val body = authGson.toJson(mapOf("inactivityDeleteDays" to days))
            val (code, json) = apiCall("PUT", "/v1/account/retention", body)
            if (code in 200..299) {
                json.getAsJsonObject("user")?.let { applyUserMetaJson(it) }
                _authMessage.value = if (days == null) "Updated to Never delete." else "Inactivity auto-delete set to $days days."
            } else {
                _authMessage.value = json.get("error")?.asString ?: "Could not update retention."
            }
        }
    }

    fun submitRetentionRequest(kind: String, targetDays: Int? = null, note: String = "") {
        viewModelScope.launch {
            val payload = mutableMapOf<String, Any?>("kind" to kind, "note" to note.trim())
            if (targetDays != null) payload["targetDays"] = targetDays
            val (code, json) = apiCall("POST", "/v1/account/retention/request", authGson.toJson(payload))
            if (code in 200..299) {
                json.get("retentionRequestsRemaining")?.takeUnless { it.isJsonNull }?.asInt?.let {
                    _retentionRequestsRemaining.value = it
                }
                _authMessage.value = if (json.get("autoApprovedOwner")?.asBoolean == true) {
                    "Updated immediately for owner account."
                } else {
                    "Request submitted for review."
                }
                loadRetentionAndLegalMeta()
            } else {
                _authMessage.value = json.get("error")?.asString ?: "Request failed ($code)."
            }
        }
    }

    suspend fun verifyAppLockPassword(password: String): String? {
        val mail = _signedInEmail.value ?: return "No signed-in account available."
        val payload = authGson.toJson(mapOf("email" to mail, "password" to password, "deviceLabel" to "EasySSH Android Unlock"))
        val (code, json) = rawApiCall("POST", "/v1/auth/login", payload, null)
        return if (code in 200..299) {
            applyAuthPayload(json)
            null
        } else {
            json.get("error")?.asString ?: "Incorrect account password."
        }
    }

    suspend fun fetchPasskeyUnlockOptions(): Pair<String, String>? {
        val mail = _signedInEmail.value
        val body = if (!mail.isNullOrBlank()) authGson.toJson(mapOf("email" to mail)) else "{}"
        val (code, json) = rawApiCall("POST", "/v1/auth/passkey/unlock/options", body, _accessToken.value)
        if (code !in 200..299) return null
        val chId = json.get("challengeId")?.asString ?: return null
        val pkJson = json.getAsJsonObject("publicKey")?.toString() ?: return null
        return chId to pkJson
    }

    suspend fun verifyPasskeyUnlockResponse(challengeId: String, responseJson: String): String? {
        val obj = runCatching { authGson.fromJson(responseJson, JsonObject::class.java) }.getOrNull() ?: return "Invalid passkey response."
        val resp = obj.getAsJsonObject("response") ?: return "Missing assertion response."
        val payload = authGson.toJson(
            mapOf(
                "challengeId" to challengeId,
                "credentialId" to obj.get("id")?.asString.orEmpty(),
                "clientDataJson" to resp.get("clientDataJSON")?.asString.orEmpty(),
                "authenticatorData" to resp.get("authenticatorData")?.asString.orEmpty(),
                "signature" to resp.get("signature")?.asString.orEmpty(),
                "deviceLabel" to "EasySSH Android Passkey",
            ),
        )
        val (code, json) = rawApiCall("POST", "/v1/auth/passkey/unlock/verify", payload, null)
        return if (code in 200..299) {
            applyAuthPayload(json)
            null
        } else {
            json.get("error")?.asString ?: "Passkey verification failed."
        }
    }

    fun addCustomEnvTag(name: String, colorId: String): String? {
        val norm = EnvTags.normalizeCustomName(name)
        if (!EnvTags.isValidCustomName(norm)) return "1–24 chars (letters, numbers, spaces, _, -); reserved names blocked."
        val current = preferences.value.customEnvTags
        if (current.size >= EnvTags.MAX_CUSTOM) return "All ${EnvTags.MAX_CUSTOM} unique custom color slots are in use."
        if (current.any { it.name.equals(norm, ignoreCase = true) }) return "Tag already exists."
        val color = CustomTagColor.fromId(colorId).id
        if (current.any { CustomTagColor.fromId(it.color).id == color }) return "Color swatch is already used by another tag."
        updatePreferences(preferences.value.copy(customEnvTags = current + CustomEnvTag(norm, color)))
        touchLocalSyncChange()
        return null
    }

    fun deleteCustomEnvTag(name: String): Int {
        val norm = EnvTags.normalizeCustomName(name)
        val next = preferences.value.customEnvTags.filterNot { it.name.equals(norm, ignoreCase = true) }
        updatePreferences(preferences.value.copy(customEnvTags = next))
        val moved = profileManager.reassignTagToNone(norm)
        touchLocalSyncChange()
        return moved
    }

    fun hostCountsByTag(): Map<String, Int> {
        val map = HashMap<String, Int>()
        profiles.value.forEach { p ->
            val key = EnvTags.normalizeTag(p.envTag)
            map[key] = (map[key] ?: 0) + 1
        }
        return map
    }

    fun flushLocalSync() {
        profileManager.flushCommit()
        keyManager.flushCommit()
    }

    private fun touchLocalSyncChange(commit: Boolean = false) {
        val nowIso = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
        authStore.touchLocalChange(
            utcIso = nowIso,
            offsetMins = CrossPlatformVaultCrypto.currentTzOffsetMinutes(),
            tzName = CrossPlatformVaultCrypto.currentTzName(),
            syncCommit = commit,
        )
    }

    fun syncNow(reason: String = "manual") {
        viewModelScope.launch {
            syncNowInternal(reason)
        }
    }

    suspend fun syncForExit(): AndroidSyncStage = syncNowInternal("exit")

    fun unlockAndSync(password: String) {
        if (password.isBlank()) return
        _vaultPass.value = password
        authStore.saveSyncSecret(password)
        viewModelScope.launch {
            val st = syncNowInternal("unlock")
            if (st == AndroidSyncStage.SYNCED) {
                _authMessage.value = "Auto-sync unlocked and synced."
            }
        }
    }

    fun resolveSyncConflict(keepLocal: Boolean) {
        val conflict = _syncConflict.value ?: return
        val email = _signedInEmail.value ?: return
        val pass = authStore.getSyncSecret() ?: _vaultPass.value.takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            if (!keepLocal) {
                _syncStage.value = AndroidSyncStage.SYNCING
                replaceVaultPayloadJson(conflict.cloudPayloadJson, conflict.cloudVersion)
                _vaultVersion.value = conflict.cloudVersion
                _syncConflict.value = null
                _lastSyncedAtUtc.value = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                _syncError.value = null
                _syncStage.value = AndroidSyncStage.SYNCED
                _authMessage.value = "Kept cloud version (v${conflict.cloudVersion})."
                return@launch
            }
            if (pass.isNullOrEmpty()) {
                _syncStage.value = AndroidSyncStage.NEEDS_UNLOCK
                _authMessage.value = "Enter your account password in Account & Sync to push local changes."
                return@launch
            }
            _syncStage.value = AndroidSyncStage.SYNCING
            runCatching {
                val body = withContext(Dispatchers.Default) {
                    CrossPlatformVaultCrypto.buildCloudPushBodyJson(
                        exportVaultPayloadJson(),
                        email,
                        pass,
                        conflict.cloudVersion,
                        _recoveryMode.value,
                    )
                }
                val (code, json) = apiCall("PUT", "/v1/vault", body)
                if (code == 409) {
                    _syncConflict.value = null
                    syncNowInternal("manual")
                    return@launch
                }
                if (code !in 200..299) error(json.get("error")?.asString ?: "Push failed ($code)")
                val ver = json.get("version")?.asLong ?: (conflict.cloudVersion + 1)
                val nowUtc = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                authStore.markSynced(conflict.localSummary.hash, ver, nowUtc)
                _vaultVersion.value = ver
                _lastSyncedAtUtc.value = nowUtc
                _syncConflict.value = null
                _syncError.value = null
                _syncStage.value = AndroidSyncStage.SYNCED
                _authMessage.value = "Kept local version and updated cloud (v$ver)."
            }.onFailure {
                _syncError.value = it.message
                _syncStage.value = AndroidSyncStage.ERROR
            }
        }
    }

    private suspend fun syncNowInternal(reason: String): AndroidSyncStage = syncMutex.withLock {
        val mail = _signedInEmail.value ?: return@withLock AndroidSyncStage.IDLE
        if (_accessToken.value == null || _deletionScheduledAt.value != null) {
            return@withLock AndroidSyncStage.IDLE
        }
        flushLocalSync()
        val secret = authStore.getSyncSecret() ?: _vaultPass.value.takeIf { it.isNotEmpty() }
        if (secret.isNullOrEmpty()) {
            _syncStage.value = AndroidSyncStage.NEEDS_UNLOCK
            return@withLock AndroidSyncStage.NEEDS_UNLOCK
        }

        _syncStage.value = AndroidSyncStage.SYNCING
        _syncError.value = null
        return@withLock runCatching {
            val localPayload = withContext(Dispatchers.Default) { exportVaultPayloadJson() }
            val localSummary = withContext(Dispatchers.Default) {
                CrossPlatformVaultCrypto.summarizeVaultJson(
                    localPayload,
                    authStore.getSyncMeta().localSavedAtUtc,
                )
            }
            val meta: AndroidSyncMeta = authStore.getSyncMeta()

            val (getCode, getJson) = apiCall("GET", "/v1/vault")
            if (getCode !in 200..299) error(getJson.get("error")?.asString ?: "Vault fetch failed ($getCode)")
            val snapCount = getJson.getAsJsonArray("snapshots")?.size() ?: 0
            _snapshotCount.value = snapCount
            val cloudVault = getJson.get("vault")?.takeUnless { it.isJsonNull }?.asJsonObject

            if (cloudVault == null) {
                val hasLocal = localSummary.activeHosts > 0 || localSummary.activeKeys > 0 || localSummary.recycleBinCount > 0
                if (!hasLocal) {
                    val nowUtc = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                    authStore.markSynced(localSummary.hash, 0L, nowUtc)
                    _vaultVersion.value = 0L
                    _lastSyncedAtUtc.value = nowUtc
                    _syncConflict.value = null
                    _syncStage.value = AndroidSyncStage.SYNCED
                    return@runCatching AndroidSyncStage.SYNCED
                }
                val body = withContext(Dispatchers.Default) {
                    CrossPlatformVaultCrypto.buildCloudPushBodyJson(localPayload, mail, secret, 0L, _recoveryMode.value)
                }
                val (putCode, putJson) = apiCall("PUT", "/v1/vault", body)
                if (putCode !in 200..299) error(putJson.get("error")?.asString ?: "Vault push failed ($putCode)")
                val ver = putJson.get("version")?.asLong ?: 1L
                val nowUtc = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                authStore.markSynced(localSummary.hash, ver, nowUtc)
                _vaultVersion.value = ver
                _snapshotCount.value = maxOf(snapCount, 1)
                _lastSyncedAtUtc.value = nowUtc
                _syncConflict.value = null
                _syncStage.value = AndroidSyncStage.SYNCED
                return@runCatching AndroidSyncStage.SYNCED
            }

            val cloudVer = cloudVault.get("version")?.asLong ?: 1L
            val serverUpdatedAt = cloudVault.get("updatedAt")?.takeUnless { it.isJsonNull }?.asString
            val cloudPt = withContext(Dispatchers.Default) {
                CrossPlatformVaultCrypto.decryptCloudPullJson(
                    cloudVault.get("ciphertextB64").asString,
                    cloudVault.get("nonceB64").asString,
                    cloudVault.get("kdfSaltB64").asString,
                    cloudVault.get("clientWrappedDekB64").asString,
                    mail,
                    secret,
                )
            }
            val cloudSummary = withContext(Dispatchers.Default) {
                CrossPlatformVaultCrypto.summarizeVaultJson(cloudPt, serverUpdatedAt)
            }

            if (localSummary.hash == cloudSummary.hash) {
                val nowUtc = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                authStore.markSynced(localSummary.hash, cloudVer, nowUtc)
                _vaultVersion.value = cloudVer
                _lastSyncedAtUtc.value = nowUtc
                _syncConflict.value = null
                _syncStage.value = AndroidSyncStage.SYNCED
                return@runCatching AndroidSyncStage.SYNCED
            }

            val lastHash = meta.lastSyncedHash
            val lastVer = meta.lastSyncedCloudVersion
            val localEmpty = localSummary.activeHosts == 0 && localSummary.activeKeys == 0 && localSummary.recycleBinCount == 0
            val localClean = !meta.localDirty || (lastHash != null && localSummary.hash == lastHash)

            if ((localEmpty && !meta.localDirty) || (localClean && cloudVer != lastVer)) {
                replaceVaultPayloadJson(cloudPt, cloudVer)
                _vaultVersion.value = cloudVer
                _lastSyncedAtUtc.value = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                _syncConflict.value = null
                _syncStage.value = AndroidSyncStage.SYNCED
                return@runCatching AndroidSyncStage.SYNCED
            }

            if (lastVer != null && cloudVer == lastVer) {
                val body = withContext(Dispatchers.Default) {
                    CrossPlatformVaultCrypto.buildCloudPushBodyJson(localPayload, mail, secret, cloudVer, _recoveryMode.value)
                }
                val (putCode, putJson) = apiCall("PUT", "/v1/vault", body)
                if (putCode != 409) {
                    if (putCode !in 200..299) error(putJson.get("error")?.asString ?: "Vault push failed ($putCode)")
                    val nextVer = putJson.get("version")?.asLong ?: (cloudVer + 1L)
                    val nowUtc = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                    authStore.markSynced(localSummary.hash, nextVer, nowUtc)
                    _vaultVersion.value = nextVer
                    _lastSyncedAtUtc.value = nowUtc
                    _syncConflict.value = null
                    _syncStage.value = AndroidSyncStage.SYNCED
                    return@runCatching AndroidSyncStage.SYNCED
                }
            }

            _vaultVersion.value = cloudVer
            _syncConflict.value = AndroidSyncConflict(cloudVer, localSummary, cloudSummary, cloudPt)
            _syncStage.value = AndroidSyncStage.CONFLICT
            AndroidSyncStage.CONFLICT
        }.getOrElse { err ->
            val msg = err.message ?: "Sync failed ($reason)"
            val unlock = Regex("decrypt|tag|key|password", RegexOption.IGNORE_CASE).containsMatchIn(msg)
            _syncError.value = msg
            _syncStage.value = if (unlock) AndroidSyncStage.NEEDS_UNLOCK else AndroidSyncStage.ERROR
            _syncStage.value
        }
    }

    private fun apiBase(): String = preferences.value.syncServerUrl.trimEnd('/')

    fun consumeAuthMessage() {
        _authMessage.value = null
    }

    fun setVaultPass(value: String) {
        _vaultPass.value = value
    }

    fun continueOffline() {
        _offlineMode.value = true
    }

    fun cancel2faChallenge() {
        _challengeId.value = null
        pendingLoginPassword = ""
    }

    fun dismissTotpSetup() {
        _totpSecret.value = null
        _totpOtpauthUrl.value = null
    }

    fun dismissBackupCodes() {
        _backupCodes.value = null
    }

    private suspend fun rawApiCall(
        method: String,
        path: String,
        bodyJson: String? = null,
        bearer: String? = null,
    ): Pair<Int, JsonObject> = withContext(Dispatchers.IO) {
        val conn = (URL("${apiBase()}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("X-EasySSH-Client", "easyssh-android/${BuildConfig.VERSION_NAME}")
            bearer?.let { setRequestProperty("Authorization", "Bearer $it") }
            if (bodyJson != null) {
                doOutput = true
                outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.readText().orEmpty()
        val obj = runCatching { authGson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
        code to obj
    }

    private suspend fun apiCall(
        method: String,
        path: String,
        bodyJson: String? = null,
        retryOn401: Boolean = true,
    ): Pair<Int, JsonObject> {
        val res = rawApiCall(method, path, bodyJson, _accessToken.value)
        if (res.first == 401 && retryOn401 && path != "/v1/auth/refresh" && path != "/v1/auth/login") {
            if (tryRefreshSessionSync()) {
                return rawApiCall(method, path, bodyJson, _accessToken.value)
            }
        }
        return res
    }

    private fun applyAuthPayload(json: JsonObject, setVaultPasswordFrom: String? = null) {
        val at = json.get("accessToken")?.asString
        val rt = json.get("refreshToken")?.takeUnless { it.isJsonNull }?.asString
        val td = json.get("trustedDeviceToken")?.takeUnless { it.isJsonNull }?.asString
        val u = json.getAsJsonObject("user")
        val userEmail = u?.get("email")?.asString.orEmpty()
        val mode = u?.get("recoveryMode")?.asString ?: "easy_recovery"
        val totp = u?.get("totpEnabled")?.asBoolean ?: false
        val delReq = u?.get("deletionRequestedAt")?.takeUnless { it.isJsonNull }?.asString
        val delSched = u?.get("deletionScheduledAt")?.takeUnless { it.isJsonNull }?.asString
        if (!at.isNullOrBlank() && userEmail.isNotBlank()) {
            authStore.saveSession(rt, td, userEmail, mode, totp, delReq, delSched)
            _accessToken.value = at
            _signedInEmail.value = userEmail
            _recoveryMode.value = mode
            _totpEnabled.value = totp
            _deletionRequestedAt.value = delReq
            _deletionScheduledAt.value = delSched
            u?.let { applyUserMetaJson(it) }
            _offlineMode.value = false
            if (!setVaultPasswordFrom.isNullOrEmpty()) {
                _vaultPass.value = setVaultPasswordFrom
                authStore.saveSyncSecret(setVaultPasswordFrom)
            }
        }
    }

    private suspend fun tryRefreshSessionSync(): Boolean = refreshMutex.withLock {
        val rt = authStore.getRefreshToken() ?: return@withLock false
        return@withLock runCatching {
            val body = authGson.toJson(mapOf("refreshToken" to rt, "deviceLabel" to "EasySSH Android"))
            val (code, json) = rawApiCall("POST", "/v1/auth/refresh", body, null)
            if (code in 200..299) {
                applyAuthPayload(json)
                if (_deletionScheduledAt.value == null) {
                    refreshVaultMetaInternal()
                }
                true
            } else {
                if (code == 401) {
                    authStore.clearSession(clearTrusted2fa = false)
                    _accessToken.value = null
                    _signedInEmail.value = null
                }
                false
            }
        }.getOrDefault(false)
    }

    private suspend fun refreshVaultMetaInternal() {
        val (code, json) = apiCall("GET", "/v1/vault")
        if (code in 200..299) {
            val v = json.get("vault")?.takeUnless { it.isJsonNull }?.asJsonObject
            _vaultVersion.value = v?.get("version")?.asLong ?: 0L
            _snapshotCount.value = json.getAsJsonArray("snapshots")?.size() ?: 0
        }
    }

    fun login(email: String, password: String) {
        if (_authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val payload = mutableMapOf(
                    "email" to email.trim(),
                    "password" to password,
                    "deviceLabel" to "EasySSH Android",
                )
                authStore.getTrusted2faToken()?.let { payload["trustedDeviceToken"] = it }
                val (code, json) = rawApiCall("POST", "/v1/auth/login", authGson.toJson(payload), null)
                if (code in 200..299) {
                    if (json.get("requires2fa")?.asBoolean == true) {
                        pendingLoginPassword = password
                        _challengeId.value = json.get("challengeId")?.asString
                        _authMessage.value = "Enter your 6-digit authenticator code or backup code."
                    } else {
                        pendingLoginPassword = ""
                        applyAuthPayload(json, setVaultPasswordFrom = password)
                        if (_deletionScheduledAt.value == null) {
                            syncNowInternal("launch")
                        }
                        _authMessage.value = "Signed in to EasySSH Sync."
                    }
                } else {
                    _authMessage.value = json.get("error")?.asString ?: "Sign in failed ($code)"
                }
            }.onFailure {
                _authMessage.value = "Sign in failed: ${it.message}"
            }
            _authBusy.value = false
        }
    }

    fun register(email: String, password: String, easyRecovery: Boolean) {
        if (_authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val payload = mapOf(
                    "email" to email.trim(),
                    "password" to password,
                    "recoveryMode" to if (easyRecovery) "easy_recovery" else "zero_knowledge",
                    "deviceLabel" to "EasySSH Android",
                )
                val (code, json) = rawApiCall("POST", "/v1/auth/register", authGson.toJson(payload), null)
                if (code in 200..299) {
                    applyAuthPayload(json, setVaultPasswordFrom = password)
                    syncNowInternal("launch")
                    _authMessage.value = "Account created."
                } else {
                    _authMessage.value = json.get("error")?.asString ?: "Registration failed ($code)"
                }
            }.onFailure {
                _authMessage.value = "Registration failed: ${it.message}"
            }
            _authBusy.value = false
        }
    }

    fun verify2fa(otpCode: String, trustDevice30Days: Boolean) {
        val chId = _challengeId.value ?: return
        if (_authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val body = authGson.toJson(
                    mapOf(
                        "challengeId" to chId,
                        "code" to otpCode.trim(),
                        "deviceLabel" to "EasySSH Android",
                        "trustDevice30Days" to trustDevice30Days,
                    )
                )
                val (code, json) = rawApiCall("POST", "/v1/auth/login/2fa", body, null)
                if (code in 200..299) {
                    val pw = pendingLoginPassword
                    pendingLoginPassword = ""
                    _challengeId.value = null
                    applyAuthPayload(json, setVaultPasswordFrom = pw)
                    if (_deletionScheduledAt.value == null) {
                        syncNowInternal("launch")
                    }
                    _authMessage.value = if (trustDevice30Days) {
                        "2FA verified — this device is trusted for 30 days."
                    } else {
                        "2FA verified — signed in."
                    }
                } else {
                    _authMessage.value = json.get("error")?.asString ?: "2FA verification failed"
                }
            }.onFailure {
                _authMessage.value = "2FA verification failed: ${it.message}"
            }
            _authBusy.value = false
        }
    }

    fun forgotPassword(email: String) {
        if (_authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val (_, json) = rawApiCall(
                    "POST",
                    "/v1/auth/forgot-password",
                    authGson.toJson(mapOf("email" to email.trim())),
                    null,
                )
                _authMessage.value = json.get("message")?.asString ?: "Reset instructions sent if account exists."
            }.onFailure {
                _authMessage.value = "Request failed: ${it.message}"
            }
            _authBusy.value = false
        }
    }

    fun resetPassword(token: String, newPassword: String, onSuccess: () -> Unit) {
        if (_authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val body = authGson.toJson(mapOf("token" to token.trim(), "newPassword" to newPassword))
                val (code, json) = rawApiCall("POST", "/v1/auth/reset-password", body, null)
                if (code in 200..299) {
                    authStore.clearTrusted2faOnly()
                    val kept = json.get("vaultPreserved")?.asBoolean == true
                    _authMessage.value = if (kept) {
                        "Password reset! Easy Recovery vault preserved."
                    } else {
                        "Password reset! Use Recovery Key for prior Zero-Knowledge backups."
                    }
                    onSuccess()
                } else {
                    _authMessage.value = json.get("error")?.asString ?: "Reset failed"
                }
            }.onFailure {
                _authMessage.value = "Reset failed: ${it.message}"
            }
            _authBusy.value = false
        }
    }

    fun logout() {
        viewModelScope.launch {
            val rt = authStore.getRefreshToken()
            runCatching {
                val body = rt?.let { authGson.toJson(mapOf("refreshToken" to it)) }
                rawApiCall("POST", "/v1/auth/logout", body, null)
            }
            authStore.clearSession(clearTrusted2fa = false)
            _accessToken.value = null
            _signedInEmail.value = null
            _deletionRequestedAt.value = null
            _deletionScheduledAt.value = null
            _vaultPass.value = ""
            _vaultVersion.value = 0L
            _snapshotCount.value = 0
            _syncStage.value = AndroidSyncStage.IDLE
            _syncConflict.value = null
            _syncError.value = null
            _challengeId.value = null
            _totpSecret.value = null
            _totpOtpauthUrl.value = null
            _backupCodes.value = null
            _offlineMode.value = false
            pendingLoginPassword = ""
            _authMessage.value = "Signed out."
        }
    }

    fun pushCloudVault() {
        val mail = _signedInEmail.value ?: return
        val pass = _vaultPass.value
        if (pass.isEmpty() || _authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val body = withContext(Dispatchers.Default) {
                    `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto.buildCloudPushBodyJson(
                        exportVaultPayloadJson(),
                        mail,
                        pass,
                        _vaultVersion.value,
                        _recoveryMode.value,
                    )
                }
                val (code, json) = apiCall("PUT", "/v1/vault", body)
                when {
                    code == 409 -> _authMessage.value = "Newer cloud version exists — tap Pull first."
                    code in 200..299 -> {
                        _vaultVersion.value = json.get("version")?.asLong ?: (_vaultVersion.value + 1)
                        _authMessage.value = "Encrypted vault pushed (v${_vaultVersion.value})."
                    }
                    else -> _authMessage.value = json.get("error")?.asString ?: "Push failed ($code)"
                }
            }.onFailure { _authMessage.value = "Push failed: ${it.message}" }
            _authBusy.value = false
        }
    }

    fun pullCloudVault() {
        val mail = _signedInEmail.value ?: return
        val pass = _vaultPass.value
        if (pass.isEmpty() || _authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val (code, json) = apiCall("GET", "/v1/vault")
                if (code !in 200..299) error(json.get("error")?.asString ?: "Pull failed")
                val v = json.get("vault")?.takeUnless { it.isJsonNull }?.asJsonObject
                    ?: run {
                        _authMessage.value = "No cloud vault backup found yet."
                        return@launch
                    }
                val pt = withContext(Dispatchers.Default) {
                    `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto.decryptCloudPullJson(
                        v.get("ciphertextB64").asString,
                        v.get("nonceB64").asString,
                        v.get("kdfSaltB64").asString,
                        v.get("clientWrappedDekB64").asString,
                        mail,
                        pass,
                    )
                }
                val count = mergeVaultPayloadJson(pt)
                _vaultVersion.value = v.get("version").asLong
                _snapshotCount.value = json.getAsJsonArray("snapshots")?.size() ?: 0
                _authMessage.value = "Restored v${_vaultVersion.value} ($count item(s) merged)."
            }.onFailure { _authMessage.value = "Pull failed: ${it.message}" }
            _authBusy.value = false
        }
    }

    fun switchRecoveryMode(nextMode: String) {
        viewModelScope.launch {
            val body = """{"targetMode":"$nextMode","pruneSnapshots":false}"""
            val (code, json) = apiCall("PUT", "/v1/vault/recovery-mode", body)
            if (code in 200..299) {
                _recoveryMode.value = nextMode
                _signedInEmail.value?.let { authStore.updateUserMeta(it, nextMode, _totpEnabled.value) }
                _authMessage.value = "Switched to $nextMode"
            } else {
                _authMessage.value = json.get("error")?.asString ?: "Switch failed"
            }
        }
    }

    fun start2faSetup() {
        viewModelScope.launch {
            val (code, json) = apiCall("POST", "/v1/auth/2fa/setup")
            if (code in 200..299) {
                _totpSecret.value = json.get("secret")?.asString
                _totpOtpauthUrl.value = json.get("otpauthUrl")?.asString
            } else {
                _authMessage.value = json.get("error")?.asString ?: "2FA setup failed"
            }
        }
    }

    fun enable2fa(confirmCode: String) {
        viewModelScope.launch {
            val (code, json) = apiCall("POST", "/v1/auth/2fa/enable", authGson.toJson(mapOf("code" to confirmCode.trim())))
            if (code in 200..299) {
                _totpEnabled.value = true
                _signedInEmail.value?.let { authStore.updateUserMeta(it, _recoveryMode.value, true) }
                _totpSecret.value = null
                _totpOtpauthUrl.value = null
                val arr = json.getAsJsonArray("backupCodes")
                _backupCodes.value = arr?.map { it.asString } ?: emptyList()
                _authMessage.value = "2FA enabled! Save your 8 backup codes."
            } else {
                _authMessage.value = json.get("error")?.asString ?: "Invalid code"
            }
        }
    }

    fun disable2fa() {
        viewModelScope.launch {
            val (code, _) = apiCall("POST", "/v1/auth/2fa/disable")
            if (code in 200..299) {
                _totpEnabled.value = false
                authStore.clearTrusted2faOnly()
                _signedInEmail.value?.let { authStore.updateUserMeta(it, _recoveryMode.value, false) }
                _authMessage.value = "2FA disabled and trusted devices cleared."
            }
        }
    }

    fun revokeTrustedDevices() {
        viewModelScope.launch {
            val (code, json) = apiCall("DELETE", "/v1/auth/2fa/trusted-devices")
            if (code in 200..299) {
                authStore.clearTrusted2faOnly()
                val n = json.get("revoked")?.asInt ?: 0
                _authMessage.value = "Revoked $n trusted 2FA device(s)."
            } else {
                _authMessage.value = json.get("error")?.asString ?: "Failed to revoke trusted devices"
            }
        }
    }

    fun deleteAccountPermanently() {
        viewModelScope.launch {
            val (code, json) = apiCall("DELETE", "/v1/account")
            if (code in 200..299) {
                val reqAt = json.get("deletionRequestedAt")?.takeUnless { it.isJsonNull }?.asString
                    ?: CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())
                val schedAt = json.get("deletionScheduledAt")?.takeUnless { it.isJsonNull }?.asString
                    ?: CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis() + 180L * 86_400_000L)
                authStore.saveSyncSecret(null)
                authStore.clearTrusted2faOnly()
                _signedInEmail.value?.let {
                    authStore.updateUserMeta(it, _recoveryMode.value, _totpEnabled.value, reqAt, schedAt)
                }
                _deletionRequestedAt.value = reqAt
                _deletionScheduledAt.value = schedAt
                _selfCancelAllowed.value = true
                _vaultPass.value = ""
                _syncStage.value = AndroidSyncStage.IDLE
                _syncConflict.value = null
                _authMessage.value = "Account deletion scheduled (Days 0–30 self-cancel, Days 31–180 archive, Day 181 wipe)."
            }
        }
    }

    fun cancelAccountDeletion() {
        if (_authBusy.value) return
        _authBusy.value = true
        viewModelScope.launch {
            runCatching {
                val (code, json) = apiCall("POST", "/v1/account/cancel-deletion")
                if (code in 200..299) {
                    applyAuthPayload(json)
                    _authMessage.value = "Account deletion cancelled — account restored!"
                    syncNowInternal("launch")
                } else {
                    _authMessage.value = json.get("error")?.asString ?: "Could not cancel deletion ($code)"
                }
            }.onFailure {
                _authMessage.value = "Failed: ${it.message}"
            }
            _authBusy.value = false
        }
    }

    fun updatePreferences(next: AppPreferences) {
        prefsManager.update(next)
    }

    fun addProfile(
        name: String,
        host: String,
        port: Int = 22,
        username: String,
        authMethod: AuthMethod = AuthMethod.PRIVATE_KEY,
        password: String? = null,
        keyId: String? = null,
        keyPath: String = "",
        passphrase: String? = null,
        group: String = "",
        envTag: String = "none",
        notes: String = "",
        jumpHostId: String? = null,
        useSudoForOps: Boolean = false,
        macAddress: String? = null,
        remoteDesktop: RemoteDesktopPrefs = RemoteDesktopPrefs(),
    ) {
        profileManager.addProfile(
            ConnectionProfile(
                name = name,
                host = host,
                port = port,
                username = username,
                authMethod = authMethod,
                keyId = keyId,
                encryptedPassword = CryptoManager.encrypt(password),
                keyFilePath = keyPath,
                encryptedPassphrase = CryptoManager.encrypt(passphrase),
                group = group,
                envTag = EnvTags.normalizeTag(envTag),
                notes = notes,
                jumpHostId = jumpHostId,
                useSudoForOps = useSudoForOps,
                macAddress = macAddress,
                remoteDesktop = remoteDesktop,
            )
        )
        touchLocalSyncChange()
    }

    fun updateProfile(profile: ConnectionProfile, newPassword: String? = null, newPassphrase: String? = null) {
        val updated = profile.copy(
            encryptedPassword = if (newPassword != null) CryptoManager.encrypt(newPassword) else profile.encryptedPassword,
            encryptedPassphrase = if (newPassphrase != null) CryptoManager.encrypt(newPassphrase) else profile.encryptedPassphrase,
            passphrase = null
        )
        profileManager.updateProfile(updated)
        touchLocalSyncChange()
    }

    fun deleteProfile(id: String) {
        profileManager.deleteProfile(id)
        touchLocalSyncChange()
    }

    fun restoreProfile(id: String) {
        profileManager.restoreProfile(id)
        touchLocalSyncChange()
    }

    fun purgeProfile(id: String) {
        profileManager.purgeProfile(id)
        touchLocalSyncChange()
    }

    fun generateEd25519Key(name: String) {
        viewModelScope.launch(Dispatchers.Default) {
            keyManager.generateEd25519(name)
            touchLocalSyncChange()
        }
    }

    fun deleteKey(id: String) {
        keyManager.deleteKey(id)
        touchLocalSyncChange()
    }

    fun restoreKey(id: String) {
        keyManager.restoreKey(id)
        touchLocalSyncChange()
    }

    fun purgeKey(id: String) {
        keyManager.purgeKey(id)
        touchLocalSyncChange()
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun deployPublicKey(key: StoredKeyRecord, target: ConnectionProfile, context: Context, onResult: (String) -> Unit) {
        viewModelScope.launch {
            val deployer = SshService()
            val tmpKeyFile = if (target.authMethod == AuthMethod.PRIVATE_KEY && target.keyId != null) {
                keyManager.writeTempKeyFile(target.keyId)
            } else null
            val resolved = if (tmpKeyFile != null) target.copy(keyFilePath = tmpKeyFile.absolutePath) else target
            try {
                deployer.connect(
                    profile = resolved,
                    context = context,
                    knownHosts = knownHosts,
                    onProgress = {},
                    onHostKeyPrompt = { prompt ->
                        val deferred = CompletableDeferred<Boolean>()
                        hostKeyDecision = deferred
                        _hostKeyPrompt.value = prompt
                        deferred.await()
                    },
                )
                val pubClean = key.publicKey.trim().replace("\r", "").replace("\n", "")
                val qp = shellQuote(pubClean)
                val cmd = "mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && (grep -qxF $qp ~/.ssh/authorized_keys || printf '%s\\n' $qp >> ~/.ssh/authorized_keys) && chmod 600 ~/.ssh/authorized_keys && echo OK"
                val out = deployer.execCommand(cmd, timeoutSecs = 15)
                onResult(if (out.contains("OK")) "Public key deployed to ${target.username}@${target.host}" else "Deploy did not confirm OK")
            } catch (e: Exception) {
                onResult("Deploy failed: ${e.message}")
            } finally {
                deployer.disconnect()
                tmpKeyFile?.delete()
            }
        }
    }

    fun resolveHostKeyPrompt(trust: Boolean) {
        hostKeyDecision?.complete(trust)
        hostKeyDecision = null
        _hostKeyPrompt.value = null
    }

    fun connect(profile: ConnectionProfile, context: Context, onConnected: () -> Unit = {}) {
        if (_isConnecting.value) return
        if (_isConnected.value) {
            disconnect(syncAfter = false)
        }
        manualDisconnect = false
        reconnectJob?.cancel()
        _exitReason.value = null
        _isReconnecting.value = false
        _reconnectAttempt.value = 0
        _reconnectNextInSecs.value = null
        _reconnectExhausted.value = false
        viewModelScope.launch {
            _connectionError.value = null
            _isConnecting.value = true
            _handshakeSteps.value = emptyList()
            val tmpKeyFile: File? = if (profile.authMethod == AuthMethod.PRIVATE_KEY && profile.keyId != null) {
                keyManager.writeTempKeyFile(profile.keyId)
            } else null
            val resolved = if (tmpKeyFile != null) profile.copy(keyFilePath = tmpKeyFile.absolutePath) else profile
            try {
                val authMs = sshService.connect(
                    profile = resolved,
                    context = context,
                    knownHosts = knownHosts,
                    onProgress = { steps -> _handshakeSteps.value = steps },
                    onHostKeyPrompt = { result ->
                        val deferred = CompletableDeferred<Boolean>()
                        hostKeyDecision = deferred
                        _hostKeyPrompt.value = result
                        deferred.await()
                    }
                )
                profileManager.markConnected(profile.id)
                _activeProfile.value = profile
                _rttMs.value = authMs
                _isConnected.value = true
                SessionHub.setConnected(profile, authMs)
                runCatching { KeepAliveService.start(context, "${profile.name} (${profile.host})") }
                loadFiles(".")
                startTerminalSession(clearBuffer = true)
                onConnected()
                val rtt = sshService.measureRttMs()
                if (rtt > 0) {
                    _rttMs.value = rtt
                    SessionHub.updateRtt(rtt)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                _isConnected.value = false
                _activeProfile.value = null
                _connectionError.value = e.message ?: "Unknown connection error"
            } finally {
                tmpKeyFile?.delete()
                _isConnecting.value = false
            }
        }
    }

    fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        _isReconnecting.value = false
        _reconnectNextInSecs.value = null
    }

    fun reconnectNow() {
        val profile = _activeProfile.value ?: return
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            runReconnectAttempt(profile, attemptNum = 1, manual = true)
        }
    }

    private fun scheduleAutoReconnect(reason: String) {
        if (manualDisconnect) return
        val profile = _activeProfile.value ?: return
        _isConnected.value = false
        _exitReason.value = reason
        _reconnectExhausted.value = false
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            for (idx in reconnectDelaysSecs.indices) {
                if (manualDisconnect) return@launch
                val delaySecs = reconnectDelaysSecs[idx]
                val attemptNum = idx + 1
                _isReconnecting.value = true
                _reconnectAttempt.value = attemptNum
                for (rem in delaySecs downTo 1) {
                    if (manualDisconnect) return@launch
                    _reconnectNextInSecs.value = rem
                    kotlinx.coroutines.delay(1000L)
                }
                _reconnectNextInSecs.value = 0
                val ok = runReconnectAttempt(profile, attemptNum = attemptNum, manual = false)
                if (ok || manualDisconnect) return@launch
            }
            _isReconnecting.value = false
            _reconnectNextInSecs.value = null
            _reconnectExhausted.value = true
        }
    }

    private suspend fun runReconnectAttempt(profile: ConnectionProfile, attemptNum: Int, manual: Boolean): Boolean {
        _isReconnecting.value = true
        _reconnectAttempt.value = attemptNum
        val tmpKeyFile: File? = if (profile.authMethod == AuthMethod.PRIVATE_KEY && profile.keyId != null) {
            keyManager.writeTempKeyFile(profile.keyId)
        } else null
        val resolved = if (tmpKeyFile != null) profile.copy(keyFilePath = tmpKeyFile.absolutePath) else profile
        return try {
            val authMs = sshService.connect(
                profile = resolved,
                context = getApplication(),
                knownHosts = knownHosts,
                onProgress = { steps -> _handshakeSteps.value = steps },
                onHostKeyPrompt = { result ->
                    if (result is HostKeyVerificationResult.Changed || !manual) false else {
                        val deferred = CompletableDeferred<Boolean>()
                        hostKeyDecision = deferred
                        _hostKeyPrompt.value = result
                        deferred.await()
                    }
                }
            )
            _rttMs.value = authMs
            _isConnected.value = true
            _exitReason.value = null
            _isReconnecting.value = false
            _reconnectAttempt.value = 0
            _reconnectNextInSecs.value = null
            _reconnectExhausted.value = false
            SessionHub.setConnected(profile, authMs)
            startTerminalSession(clearBuffer = false)
            val msg = if (manual) {
                "\r\n\u001b[32m[EasySSH] Reconnected to ${profile.name}\u001b[0m\r\n"
            } else {
                "\r\n\u001b[32m[EasySSH] Reconnected (attempt $attemptNum/${reconnectDelaysSecs.size})\u001b[0m\r\n"
            }
            ansiParser.feed(msg)
            _terminalVersion.value += 1
            true
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            _exitReason.value = msg
            if (isNonRetryableError(msg)) {
                _isReconnecting.value = false
                _reconnectNextInSecs.value = null
                reconnectJob?.cancel()
                return true
            }
            if (manual) {
                _isReconnecting.value = false
                _reconnectNextInSecs.value = null
            }
            false
        } finally {
            tmpKeyFile?.delete()
        }
    }

    fun clearError() {
        _connectionError.value = null
    }

    private fun startTerminalSession(clearBuffer: Boolean = true) {
        if (clearBuffer) {
            terminalBuffer.clearAll()
            _terminalVersion.value += 1
        }
        viewModelScope.launch {
            val streams = sshService.startTerminal(terminalBuffer.cols, terminalBuffer.rows)
            if (streams != null) {
                val (inputStream, outputStream) = streams
                terminalOutputStream = outputStream
                readTerminalOutput(inputStream)
            }
        }
    }

    fun resizeTerminal(cols: Int, rows: Int) {
        terminalBuffer.resize(cols, rows)
        _terminalVersion.value += 1
        viewModelScope.launch(Dispatchers.IO) {
            sshService.resizeTerminal(cols, rows)
        }
    }

    private fun readTerminalOutput(inputStream: InputStream) {
        viewModelScope.launch(Dispatchers.IO) {
            var reason: String? = null
            try {
                val buffer = ByteArray(8192)
                var bytesRead: Int
                var lastEmit = 0L
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    val text = String(buffer, 0, bytesRead, Charsets.UTF_8)
                    ansiParser.feed(text)
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 16L) {
                        _terminalVersion.value += 1
                        lastEmit = now
                    }
                    if (inputStream.available() == 0) {
                        _terminalVersion.value += 1
                        lastEmit = now
                    }
                }
                reason = "Remote shell closed (EOF)"
            } catch (e: Exception) {
                reason = "SSH connection dropped: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"
            } finally {
                if (!manualDisconnect && reason != null) {
                    scheduleAutoReconnect(reason)
                }
            }
        }
    }

    fun sendTerminalCommand(command: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                terminalOutputStream?.write((command + "\n").toByteArray(Charsets.UTF_8))
                terminalOutputStream?.flush()
            } catch (_: Exception) {
            }
        }
    }

    fun sendRawBytes(bytes: ByteArray) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                terminalOutputStream?.write(bytes)
                terminalOutputStream?.flush()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun openRdpTunnel(remotePort: Int = 3389): Int {
        _rdpTunnel.value?.let { (_, port) -> return port }
        val (id, port) = sshService.startLocalForward("127.0.0.1", 0, "127.0.0.1", remotePort)
        _rdpTunnel.value = id to port
        return port
    }

    fun closeRdpTunnel() {
        _rdpTunnel.value?.let { (id, _) -> sshService.stopLocalForward(id) }
        _rdpTunnel.value = null
    }

    private var lastDirSig = ""

    fun loadFiles(path: String, silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) _filesLoading.value = true
            try {
                val resolved = if (path == "." || path == "~") {
                    runCatching { sshService.canonicalize(path) }.getOrDefault(path)
                } else path
                val fetchedFiles = sshService.listFiles(resolved)
                    .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                val sig = fetchedFiles.joinToString("|") { "${it.name}:${it.attributes.size}:${it.attributes.mtime}:${it.isDirectory}" }
                _currentPath.value = resolved
                if (!silent || sig != lastDirSig) {
                    lastDirSig = sig
                    _files.value = fetchedFiles
                }
            } catch (e: Exception) {
                if (!silent) _connectionError.value = "SFTP list failed: ${e.message}"
            } finally {
                if (!silent) _filesLoading.value = false
            }
        }
    }

    fun deleteFile(path: String) {
        viewModelScope.launch {
            try {
                sshService.deleteFile(path)
                loadFiles(_currentPath.value)
            } catch (e: Exception) {
                _connectionError.value = "Failed to delete: ${e.message}"
            }
        }
    }

    fun disconnect(syncAfter: Boolean = true) {
        manualDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        _isReconnecting.value = false
        _exitReason.value = null
        _reconnectAttempt.value = 0
        _reconnectNextInSecs.value = null
        _reconnectExhausted.value = false
        _rdpTunnel.value = null
        _activeRemoteDesktop.value = null
        _clipboardHistory.value = emptyList()
        _remoteIdleWarnSecs.value = null
        _filesLoading.value = false
        sshService.disconnect()
        SessionHub.clear()
        runCatching { KeepAliveService.stop(getApplication()) }
        _isConnected.value = false
        _activeProfile.value = null
        _rttMs.value = null
        _handshakeSteps.value = emptyList()
        _files.value = emptyList()
        terminalBuffer.clearAll()
        _terminalVersion.value += 1
        terminalOutputStream = null
        if (syncAfter && _accessToken.value != null && _deletionScheduledAt.value == null) {
            viewModelScope.launch { syncNowInternal("disconnect") }
        }
    }

    fun factoryResetLocalData(context: Context) {
        disconnect(syncAfter = false)
        profileManager.clearAll()
        keyManager.clearAll()
        prefsManager.clearAll()
        authStore.clearAll()
        knownHosts.clearAll()
        CryptoManager.clearKey()
        val keysDir = File(context.filesDir, "keys")
        if (keysDir.exists()) keysDir.deleteRecursively()
    }

    fun exportVaultPayloadJson(): String {
        val gson = com.google.gson.Gson()
        val secrets = mutableMapOf<String, Map<String, String?>>()
        val allProfiles = profileManager.allProfilesSnapshot()
        val allKeys = keyManager.allKeysSnapshot()
        val profilesOut = allProfiles.map { p ->
            if (!p.purged) {
                val pwd = if (p.encryptedPassword.isNotEmpty()) runCatching { CryptoManager.decrypt(p.encryptedPassword) }.getOrNull() else null
                val pass = if (p.encryptedPassphrase.isNotEmpty()) runCatching { CryptoManager.decrypt(p.encryptedPassphrase) }.getOrNull() else null
                if (!pwd.isNullOrEmpty() || !pass.isNullOrEmpty()) {
                    secrets[p.id] = mapOf("password" to pwd, "passphrase" to pass)
                }
            }
            mapOf(
                "id" to p.id,
                "name" to p.name,
                "host" to p.host,
                "port" to p.port,
                "username" to p.username,
                "authMethod" to if (p.authMethod == AuthMethod.PASSWORD) "password" else "private_key",
                "group" to p.group,
                "envTag" to EnvTags.normalizeTag(p.envTag),
                "notes" to p.notes,
                "jumpHostId" to p.jumpHostId,
                "useSudoForOps" to p.useSudoForOps,
                "keyId" to p.keyId,
                "privateKeyPath" to p.keyFilePath,
                "macAddress" to p.macAddress,
                "keepXrdpRunning" to p.keepXrdpRunning,
                "lastConnected" to if (p.lastConnected > 0L) CrossPlatformVaultCrypto.formatUtcIso(p.lastConnected) else null,
                "updatedAt" to CrossPlatformVaultCrypto.formatUtcIso(p.updatedAt),
                "deleted" to p.deleted,
                "deletedAt" to if (p.deletedAt > 0L) CrossPlatformVaultCrypto.formatUtcIso(p.deletedAt) else null,
                "purged" to p.purged,
            )
        }
        val keysOut = allKeys.map { k ->
            val pem = if (!k.purged && k.encryptedPrivatePem.isNotEmpty()) {
                runCatching { CryptoManager.decrypt(k.encryptedPrivatePem) }.getOrDefault("")
            } else ""
            val pass = if (!k.purged && k.encryptedPassphrase.isNotEmpty()) {
                runCatching { CryptoManager.decrypt(k.encryptedPassphrase) }.getOrNull()
            } else null
            mapOf(
                "id" to k.id,
                "name" to k.name,
                "keyType" to k.keyType,
                "privatePem" to pem,
                "publicKey" to k.publicKey,
                "passphrase" to pass,
                "fingerprint" to k.fingerprint,
                "warning" to k.warning,
                "updatedAt" to CrossPlatformVaultCrypto.formatUtcIso(k.updatedAt),
                "deleted" to k.deleted,
                "deletedAt" to if (k.deletedAt > 0L) CrossPlatformVaultCrypto.formatUtcIso(k.deletedAt) else null,
                "purged" to k.purged,
            )
        }
        val meta = authStore.getSyncMeta()
        return gson.toJson(
            mapOf(
                "schemaVersion" to 1,
                "exportedAt" to CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis()),
                "savedAtUtc" to (meta.localSavedAtUtc ?: CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis())),
                "savedTzOffsetMinutes" to (meta.localSavedTzOffsetMinutes ?: CrossPlatformVaultCrypto.currentTzOffsetMinutes()),
                "savedTzName" to (meta.localSavedTzName ?: CrossPlatformVaultCrypto.currentTzName()),
                "profiles" to profilesOut,
                "secrets" to secrets,
                "keys" to keysOut,
                "preferences" to mapOf(
                    "customEnvTags" to preferences.value.customEnvTags.map {
                        mapOf("name" to it.name, "color" to it.color)
                    },
                ),
            )
        )
    }

    private fun parseProfileListFromRoot(root: JsonObject): Pair<List<ConnectionProfile>, Int> {
        val secretsObj = root.getAsJsonObject("secrets")
        val out = ArrayList<ConnectionProfile>()
        var activeCount = 0
        root.getAsJsonArray("profiles")?.forEach { elem ->
            val o = elem.asJsonObject
            val id = o.get("id")?.asString ?: return@forEach
            val purged = o.get("purged")?.takeUnless { it.isJsonNull }?.asBoolean == true
            val deleted = (o.get("deleted")?.takeUnless { it.isJsonNull }?.asBoolean == true) || purged
            val sec = if (purged) null else secretsObj?.getAsJsonObject(id)
            val pwd = sec?.get("password")?.takeUnless { it.isJsonNull }?.asString
            val pass = sec?.get("passphrase")?.takeUnless { it.isJsonNull }?.asString
            val auth = if (o.get("authMethod")?.asString == "password") AuthMethod.PASSWORD else AuthMethod.PRIVATE_KEY
            val env = EnvTags.normalizeTag(o.get("envTag")?.takeUnless { it.isJsonNull }?.asString)
            val delAtMs = CrossPlatformVaultCrypto.parseUtcIsoMillis(o.get("deletedAt")?.takeUnless { it.isJsonNull }?.asString) ?: 0L
            val updMs = CrossPlatformVaultCrypto.parseUtcIsoMillis(o.get("updatedAt")?.takeUnless { it.isJsonNull }?.asString) ?: System.currentTimeMillis()
            val lastMs = CrossPlatformVaultCrypto.parseUtcIsoMillis(o.get("lastConnected")?.takeUnless { it.isJsonNull }?.asString) ?: 0L
            val profile = ConnectionProfile(
                id = id,
                name = o.get("name")?.takeUnless { it.isJsonNull }?.asString ?: "Host",
                host = o.get("host")?.takeUnless { it.isJsonNull }?.asString ?: if (purged) "" else return@forEach,
                port = o.get("port")?.takeUnless { it.isJsonNull }?.asInt ?: 22,
                username = o.get("username")?.takeUnless { it.isJsonNull }?.asString ?: "root",
                authMethod = auth,
                keyId = o.get("keyId")?.takeUnless { it.isJsonNull }?.asString,
                keyFilePath = o.get("privateKeyPath")?.takeUnless { it.isJsonNull }?.asString ?: "",
                encryptedPassword = if (!purged && !pwd.isNullOrEmpty()) CryptoManager.encrypt(pwd) else "",
                encryptedPassphrase = if (!purged && !pass.isNullOrEmpty()) CryptoManager.encrypt(pass) else "",
                group = o.get("group")?.takeUnless { it.isJsonNull }?.asString ?: "",
                envTag = env,
                notes = o.get("notes")?.takeUnless { it.isJsonNull }?.asString ?: "",
                jumpHostId = o.get("jumpHostId")?.takeUnless { it.isJsonNull }?.asString,
                useSudoForOps = o.get("useSudoForOps")?.takeUnless { it.isJsonNull }?.asBoolean ?: false,
                macAddress = o.get("macAddress")?.takeUnless { it.isJsonNull }?.asString,
                keepXrdpRunning = o.get("keepXrdpRunning")?.takeUnless { it.isJsonNull }?.asBoolean ?: false,
                lastConnected = lastMs,
                updatedAt = updMs,
                deleted = deleted,
                deletedAt = delAtMs,
                purged = purged,
            )
            if (!deleted && !purged) activeCount++
            out.add(profile)
        }
        return out to activeCount
    }

    private fun parseKeysListFromRoot(root: JsonObject): Pair<List<StoredKeyRecord>, Int> {
        val out = ArrayList<StoredKeyRecord>()
        var activeCount = 0
        root.getAsJsonArray("keys")?.forEach { elem ->
            val o = elem.asJsonObject
            val id = o.get("id")?.asString ?: return@forEach
            val purged = o.get("purged")?.takeUnless { it.isJsonNull }?.asBoolean == true
            val deleted = (o.get("deleted")?.takeUnless { it.isJsonNull }?.asBoolean == true) || purged
            val pem = if (purged) "" else o.get("privatePem")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            if (!purged && pem.isEmpty()) return@forEach
            val name = o.get("name")?.takeUnless { it.isJsonNull }?.asString ?: "Imported Key"
            val keyType = o.get("keyType")?.takeUnless { it.isJsonNull }?.asString ?: "ssh-ed25519"
            val pub = if (purged) "" else o.get("publicKey")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            val pass = if (purged) null else o.get("passphrase")?.takeUnless { it.isJsonNull }?.asString
            val fp = o.get("fingerprint")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            val warn = o.get("warning")?.takeUnless { it.isJsonNull }?.asString
            val delAtMs = CrossPlatformVaultCrypto.parseUtcIsoMillis(o.get("deletedAt")?.takeUnless { it.isJsonNull }?.asString) ?: 0L
            val updMs = CrossPlatformVaultCrypto.parseUtcIsoMillis(o.get("updatedAt")?.takeUnless { it.isJsonNull }?.asString) ?: System.currentTimeMillis()
            val rec = StoredKeyRecord(
                id = id,
                name = name,
                keyType = keyType,
                publicKey = pub,
                encryptedPrivatePem = if (purged) "" else CryptoManager.encrypt(pem),
                encryptedPassphrase = if (!purged && !pass.isNullOrEmpty()) CryptoManager.encrypt(pass) else "",
                fingerprint = fp,
                warning = warn,
                updatedAt = updMs,
                deleted = deleted,
                deletedAt = delAtMs,
                purged = purged,
            )
            if (!deleted && !purged) activeCount++
            out.add(rec)
        }
        return out to activeCount
    }

    fun replaceVaultPayloadJson(rawJson: String, cloudVersion: Long): Int {
        val root = authGson.fromJson(rawJson, JsonObject::class.java)
            ?: throw IllegalArgumentException("Invalid vault JSON")
        val (pList, pActive) = parseProfileListFromRoot(root)
        val (kList, kActive) = parseKeysListFromRoot(root)
        profileManager.replaceAllFromSync(pList)
        keyManager.replaceAllFromSync(kList)
        val summary = CrossPlatformVaultCrypto.summarizeVaultJson(rawJson, null)
        authStore.markSynced(
            hash = summary.hash,
            cloudVersion = cloudVersion,
            syncedAtUtc = CrossPlatformVaultCrypto.formatUtcIso(System.currentTimeMillis()),
            localSavedAtUtc = summary.savedAtUtc,
            localOffsetMins = summary.savedTzOffsetMinutes,
            localTzName = summary.savedTzName,
        )
        return pActive + kActive
    }

    fun mergeVaultPayloadJson(rawJson: String): Int {
        val root = authGson.fromJson(rawJson, JsonObject::class.java)
            ?: throw IllegalArgumentException("Invalid vault JSON")
        val (pList, _) = parseProfileListFromRoot(root)
        val (kList, _) = parseKeysListFromRoot(root)
        val existingIds = profileManager.allProfilesSnapshot().map { it.id }.toSet()
        var merged = 0
        for (p in pList) {
            if (p.purged) profileManager.purgeProfile(p.id)
            else if (p.deleted) profileManager.deleteProfile(p.id)
            else if (p.id in existingIds) profileManager.updateProfile(p)
            else profileManager.addProfile(p)
            merged++
        }
        for (k in kList) {
            keyManager.importOrReplaceFromSync(k)
            merged++
        }
        touchLocalSyncChange(commit = true)
        return merged
    }
}
