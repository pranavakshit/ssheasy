package `in`.pranavakshit.easyssh.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import `in`.pranavakshit.easyssh.data.AppPreferences
import `in`.pranavakshit.easyssh.data.AuthMethod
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
import net.schmizz.sshj.sftp.RemoteResourceInfo
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val profileManager = ProfileManager(application)
    private val keyManager = KeyManager(application)
    private val prefsManager = PreferencesManager(application)
    val knownHosts = KnownHostsStore(application)
    val profiles = profileManager.profilesFlow
    val keys = keyManager.keysFlow
    val preferences = prefsManager.flow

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
                startTerminalSession()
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

    fun clearError() {
        _connectionError.value = null
    }

    private fun startTerminalSession() {
        terminalBuffer.clearAll()
        _terminalVersion.value += 1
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
            } catch (_: Exception) {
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
