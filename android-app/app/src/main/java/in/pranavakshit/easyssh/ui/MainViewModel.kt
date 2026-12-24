package `in`.pranavakshit.easyssh.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.JsonObject
import `in`.pranavakshit.easyssh.data.AppPreferences
import `in`.pranavakshit.easyssh.data.AuthMethod
import `in`.pranavakshit.easyssh.data.AuthSessionStore
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.data.EnvTag
import `in`.pranavakshit.easyssh.data.HostKeyVerificationResult
import `in`.pranavakshit.easyssh.data.KeyManager
import `in`.pranavakshit.easyssh.data.KnownHostsStore
import `in`.pranavakshit.easyssh.data.PreferencesManager
import `in`.pranavakshit.easyssh.data.ProfileManager
import `in`.pranavakshit.easyssh.data.StoredKeyRecord
import `in`.pranavakshit.easyssh.security.CryptoManager
import `in`.pranavakshit.easyssh.services.HandshakeStep
import `in`.pranavakshit.easyssh.services.KeepAliveService
import `in`.pranavakshit.easyssh.services.SessionHub
import `in`.pranavakshit.easyssh.services.SshService
import `in`.pranavakshit.easyssh.terminal.AnsiParser
import `in`.pranavakshit.easyssh.terminal.TerminalBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val profileManager = ProfileManager(application)
    private val keyManager = KeyManager(application)
    private val prefsManager = PreferencesManager(application)
    val authStore = AuthSessionStore(application)
    private val authGson = Gson()
    private val refreshMutex = Mutex()
    val knownHosts = KnownHostsStore(application)
    val profiles = profileManager.profilesFlow
    val keys = keyManager.keysFlow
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

    private val _vaultVersion = MutableStateFlow(0L)
    val vaultVersion = _vaultVersion.asStateFlow()

    private val _snapshotCount = MutableStateFlow(0)
    val snapshotCount = _snapshotCount.asStateFlow()

    private val _vaultPass = MutableStateFlow("")
    val vaultPass = _vaultPass.asStateFlow()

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

    val terminalBuffer = TerminalBuffer(80, 24, 5000)
    private val ansiParser = AnsiParser(terminalBuffer)

    private val _terminalVersion = MutableStateFlow(0L)
    val terminalVersion = _terminalVersion.asStateFlow()

    private var terminalOutputStream: OutputStream? = null

    init {
        KeepAliveService.onDisconnectRequested = {
            disconnect()
        }
        viewModelScope.launch {
            try {
                tryRefreshSessionSync()
            } finally {
                _authChecking.value = false
            }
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
            setRequestProperty("X-EasySSH-Client", "easyssh-android/1.1")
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
        if (!at.isNullOrBlank() && userEmail.isNotBlank()) {
            authStore.saveSession(rt, td, userEmail, mode, totp)
            _accessToken.value = at
            _signedInEmail.value = userEmail
            _recoveryMode.value = mode
            _totpEnabled.value = totp
            _offlineMode.value = false
            if (!setVaultPasswordFrom.isNullOrEmpty()) {
                _vaultPass.value = setVaultPasswordFrom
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
                refreshVaultMetaInternal()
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
                        refreshVaultMetaInternal()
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
                    refreshVaultMetaInternal()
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
                    refreshVaultMetaInternal()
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
            _vaultPass.value = ""
            _vaultVersion.value = 0L
            _snapshotCount.value = 0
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
            val (code, _) = apiCall("DELETE", "/v1/account")
            if (code in 200..299) {
                authStore.clearSession(clearTrusted2fa = true)
                _accessToken.value = null
                _signedInEmail.value = null
                _vaultPass.value = ""
                _vaultVersion.value = 0L
                _snapshotCount.value = 0
                _offlineMode.value = false
                _authMessage.value = "Account permanently deleted."
            }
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
        envTag: EnvTag = EnvTag.DEV,
        notes: String = "",
        jumpHostId: String? = null,
        useSudoForOps: Boolean = false,
        macAddress: String? = null,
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
                envTag = envTag,
                notes = notes,
                jumpHostId = jumpHostId,
                useSudoForOps = useSudoForOps,
                macAddress = macAddress,
            )
        )
    }

    fun updateProfile(profile: ConnectionProfile, newPassword: String? = null, newPassphrase: String? = null) {
        val updated = profile.copy(
            encryptedPassword = if (newPassword != null) CryptoManager.encrypt(newPassword) else profile.encryptedPassword,
            encryptedPassphrase = if (newPassphrase != null) CryptoManager.encrypt(newPassphrase) else profile.encryptedPassphrase,
            passphrase = null
        )
        profileManager.updateProfile(updated)
    }

    fun deleteProfile(id: String) {
        profileManager.deleteProfile(id)
    }

    fun generateEd25519Key(name: String) {
        viewModelScope.launch(Dispatchers.Default) {
            keyManager.generateEd25519(name)
        }
    }

    fun deleteKey(id: String) {
        keyManager.deleteKey(id)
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

    private var lastDirSig = ""

    fun loadFiles(path: String, silent: Boolean = false) {
        viewModelScope.launch {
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

    fun disconnect() {
        manualDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        _isReconnecting.value = false
        _exitReason.value = null
        _reconnectAttempt.value = 0
        _reconnectNextInSecs.value = null
        _reconnectExhausted.value = false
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
    }

    fun factoryResetLocalData(context: Context) {
        disconnect()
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
        val profilesOut = profiles.value.map { p ->
            val pwd = if (p.encryptedPassword.isNotEmpty()) runCatching { CryptoManager.decrypt(p.encryptedPassword) }.getOrNull() else null
            val pass = if (p.encryptedPassphrase.isNotEmpty()) runCatching { CryptoManager.decrypt(p.encryptedPassphrase) }.getOrNull() else null
            if (!pwd.isNullOrEmpty() || !pass.isNullOrEmpty()) {
                secrets[p.id] = mapOf("password" to pwd, "passphrase" to pass)
            }
            mapOf(
                "id" to p.id,
                "name" to p.name,
                "host" to p.host,
                "port" to p.port,
                "username" to p.username,
                "authMethod" to if (p.authMethod == AuthMethod.PASSWORD) "password" else "private_key",
                "group" to p.group,
                "envTag" to p.envTag.name.lowercase(),
                "notes" to p.notes,
                "jumpHostId" to p.jumpHostId,
                "useSudoForOps" to p.useSudoForOps,
                "keyId" to p.keyId,
                "privateKeyPath" to p.keyFilePath,
                "macAddress" to p.macAddress,
                "keepXrdpRunning" to p.keepXrdpRunning,
                "lastConnected" to if (p.lastConnected > 0L) java.time.Instant.ofEpochMilli(p.lastConnected).toString() else null,
                "updatedAt" to java.time.Instant.ofEpochMilli(p.updatedAt).toString(),
                "deleted" to p.deleted,
            )
        }
        val keysOut = keys.value.map { k ->
            val pem = if (k.encryptedPrivatePem.isNotEmpty()) runCatching { CryptoManager.decrypt(k.encryptedPrivatePem) }.getOrDefault("") else ""
            val pass = if (k.encryptedPassphrase.isNotEmpty()) runCatching { CryptoManager.decrypt(k.encryptedPassphrase) }.getOrNull() else null
            mapOf(
                "id" to k.id,
                "name" to k.name,
                "keyType" to k.keyType,
                "privatePem" to pem,
                "publicKey" to k.publicKey,
                "passphrase" to pass,
                "fingerprint" to k.fingerprint,
                "warning" to k.warning,
                "updatedAt" to java.time.Instant.ofEpochMilli(k.updatedAt).toString(),
                "deleted" to false,
            )
        }
        return gson.toJson(
            mapOf(
                "schemaVersion" to 1,
                "exportedAt" to java.time.Instant.now().toString(),
                "profiles" to profilesOut,
                "secrets" to secrets,
                "keys" to keysOut,
            )
        )
    }

    fun mergeVaultPayloadJson(rawJson: String): Int {
        val gson = com.google.gson.Gson()
        val root = gson.fromJson(rawJson, com.google.gson.JsonObject::class.java)
            ?: throw IllegalArgumentException("Invalid vault JSON")
        val secretsObj = root.getAsJsonObject("secrets")
        val existingIds = profiles.value.map { it.id }.toSet()
        var merged = 0

        root.getAsJsonArray("profiles")?.forEach { elem ->
            val o = elem.asJsonObject
            val id = o.get("id")?.asString ?: return@forEach
            val deleted = o.get("deleted")?.asBoolean == true
            if (deleted) {
                profileManager.deleteProfile(id)
                return@forEach
            }
            val sec = secretsObj?.getAsJsonObject(id)
            val pwd = sec?.get("password")?.takeUnless { it.isJsonNull }?.asString
            val pass = sec?.get("passphrase")?.takeUnless { it.isJsonNull }?.asString
            val auth = if (o.get("authMethod")?.asString == "password") AuthMethod.PASSWORD else AuthMethod.PRIVATE_KEY
            val env = when (o.get("envTag")?.asString?.lowercase()) {
                "prod" -> EnvTag.PROD
                "staging" -> EnvTag.STAGING
                else -> EnvTag.DEV
            }
            val profile = ConnectionProfile(
                id = id,
                name = o.get("name")?.asString ?: "Host",
                host = o.get("host")?.asString ?: return@forEach,
                port = o.get("port")?.asInt ?: 22,
                username = o.get("username")?.asString ?: "root",
                authMethod = auth,
                keyId = o.get("keyId")?.takeUnless { it.isJsonNull }?.asString,
                keyFilePath = o.get("privateKeyPath")?.takeUnless { it.isJsonNull }?.asString ?: "",
                encryptedPassword = if (!pwd.isNullOrEmpty()) CryptoManager.encrypt(pwd) else "",
                encryptedPassphrase = if (!pass.isNullOrEmpty()) CryptoManager.encrypt(pass) else "",
                group = o.get("group")?.takeUnless { it.isJsonNull }?.asString ?: "",
                envTag = env,
                notes = o.get("notes")?.takeUnless { it.isJsonNull }?.asString ?: "",
                jumpHostId = o.get("jumpHostId")?.takeUnless { it.isJsonNull }?.asString,
                useSudoForOps = o.get("useSudoForOps")?.asBoolean ?: false,
                macAddress = o.get("macAddress")?.takeUnless { it.isJsonNull }?.asString,
                keepXrdpRunning = o.get("keepXrdpRunning")?.asBoolean ?: false,
            )
            if (id in existingIds) profileManager.updateProfile(profile) else profileManager.addProfile(profile)
            merged++
        }

        val existingKeyIds = keys.value.map { it.id }.toSet()
        root.getAsJsonArray("keys")?.forEach { elem ->
            val o = elem.asJsonObject
            val id = o.get("id")?.asString ?: return@forEach
            val pem = o.get("privatePem")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            if (pem.isEmpty() || id in existingKeyIds) return@forEach
            val name = o.get("name")?.asString ?: "Imported Key"
            val pub = o.get("publicKey")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            val pass = o.get("passphrase")?.takeUnless { it.isJsonNull }?.asString
            keyManager.importKey(name, pem, pub, pass)
            merged++
        }
        return merged
    }
}
