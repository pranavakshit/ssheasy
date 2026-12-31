package `in`.pranavakshit.easyssh.services

import android.content.Context
import `in`.pranavakshit.easyssh.data.AuthMethod
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.data.HostKeyVerificationResult
import `in`.pranavakshit.easyssh.data.KnownHostsStore
import `in`.pranavakshit.easyssh.security.CryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.PublicKey
import java.security.Security
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class HandshakeStep(
    val step: Int,
    val label: String,
    val state: StepState,
    val elapsedMs: Long? = null
)

enum class StepState { PENDING, ACTIVE, DONE, ERROR }

class HostKeyRejectedException(message: String) : Exception(message)

class SshService {

    init {
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }

    private data class ActiveForward(
        val id: String,
        val localPort: Int,
        val remoteHost: String,
        val remotePort: Int,
        val serverSocket: ServerSocket,
        val forwarder: LocalPortForwarder,
    )

    private var sshClient: SSHClient? = null
    private var sftpClient: SFTPClient? = null
    private var shellSession: Session? = null
    private var shellChannel: Session.Shell? = null
    private val activeForwards = ConcurrentHashMap<String, ActiveForward>()

    val isConnected: Boolean
        get() = sshClient?.isConnected == true && sshClient?.isAuthenticated == true

    /**
     * Connects to the SSH host with real TOFU known_hosts verification,
     * 4-step progress callbacks, keepalive pings, and fail-fast auth (no Fail2Ban retry loops).
     */
    suspend fun connect(
        profile: ConnectionProfile,
        context: Context,
        knownHosts: KnownHostsStore,
        onProgress: (List<HandshakeStep>) -> Unit,
        onHostKeyPrompt: suspend (HostKeyVerificationResult) -> Boolean
    ): Long = withContext(Dispatchers.IO) {
        val steps = mutableListOf(
            HandshakeStep(1, "TCP socket (${profile.host}:${profile.port})", StepState.ACTIVE),
            HandshakeStep(2, "Verify host key (TOFU)", StepState.PENDING),
            HandshakeStep(3, "Authenticate (${if (profile.authMethod == AuthMethod.PASSWORD) "password" else "private key"})", StepState.PENDING),
            HandshakeStep(4, "Open SFTP & PTY subsystem", StepState.PENDING)
        )
        fun emit() = onProgress(steps.toList())
        emit()

        val client = SSHClient()
        client.connectTimeout = 15_000
        client.timeout = 0
        client.connection.keepAlive.keepAliveInterval = 5

        var hostKeyVerified = false
        var rejectedReason: String? = null
        val tTcpStart = System.currentTimeMillis()

        client.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val tcpMs = System.currentTimeMillis() - tTcpStart
                steps[0] = steps[0].copy(state = StepState.DONE, elapsedMs = tcpMs)
                steps[1] = steps[1].copy(state = StepState.ACTIVE)
                emit()

                val keyType = key.algorithm ?: "ssh-key"
                val fp = KnownHostsStore.sha256Fingerprint(key)
                val status = knownHosts.verify(profile.host, profile.port, keyType, fp)
                val accepted = when (status) {
                    is HostKeyVerificationResult.Trusted -> true
                    is HostKeyVerificationResult.Unknown,
                    is HostKeyVerificationResult.Changed -> {
                        val userApproved = kotlinx.coroutines.runBlocking { onHostKeyPrompt(status) }
                        if (userApproved) {
                            knownHosts.trust(profile.host, profile.port, keyType, fp)
                        } else {
                            rejectedReason = if (status is HostKeyVerificationResult.Changed) {
                                "Host key CHANGED for ${profile.host}:${profile.port} — connection aborted."
                            } else {
                                "Host key rejected by user."
                            }
                        }
                        userApproved
                    }
                }
                hostKeyVerified = accepted
                steps[1] = steps[1].copy(
                    state = if (accepted) StepState.DONE else StepState.ERROR,
                    elapsedMs = System.currentTimeMillis() - tTcpStart
                )
                emit()
                return accepted
            }

            override fun findExistingAlgorithms(hostname: String, port: Int): MutableList<String> = mutableListOf()
        })

        try {
            client.connect(profile.host, profile.port)
            if (!hostKeyVerified && rejectedReason != null) {
                throw HostKeyRejectedException(rejectedReason!!)
            }

            val tAuthStart = System.currentTimeMillis()
            steps[2] = steps[2].copy(state = StepState.ACTIVE)
            emit()

            when (profile.authMethod) {
                AuthMethod.PASSWORD -> {
                    val password = CryptoManager.decrypt(profile.encryptedPassword).toCharArray()
                    try {
                        client.authPassword(profile.username, password)
                    } finally {
                        password.fill('\u0000')
                    }
                }
                AuthMethod.PRIVATE_KEY -> {
                    val keyFile = File(profile.keyFilePath)
                    if (!keyFile.exists()) {
                        throw Exception("Private key file not found at ${profile.keyFilePath}")
                    }
                    val passStr = CryptoManager.decrypt(profile.encryptedPassphrase)
                    val keyProvider = if (passStr.isEmpty()) {
                        client.loadKeys(keyFile.absolutePath)
                    } else {
                        val chars = passStr.toCharArray()
                        try {
                            client.loadKeys(keyFile.absolutePath, chars)
                        } finally {
                            chars.fill('\u0000')
                        }
                    }
                    client.authPublickey(profile.username, keyProvider)
                }
            }

            val authMs = System.currentTimeMillis() - tAuthStart
            steps[2] = steps[2].copy(state = StepState.DONE, elapsedMs = authMs)
            steps[3] = steps[3].copy(state = StepState.ACTIVE)
            emit()

            val tSubStart = System.currentTimeMillis()
            val sftp = client.newSFTPClient()
            sshClient = client
            sftpClient = sftp

            steps[3] = steps[3].copy(state = StepState.DONE, elapsedMs = System.currentTimeMillis() - tSubStart)
            emit()
            return@withContext authMs
        } catch (e: Exception) {
            val activeIdx = steps.indexOfFirst { it.state == StepState.ACTIVE }
            if (activeIdx >= 0) {
                steps[activeIdx] = steps[activeIdx].copy(state = StepState.ERROR)
                emit()
            }
            try { client.disconnect() } catch (_: Exception) {}
            throw e
        }
    }

    suspend fun startTerminal(cols: Int = 80, rows: Int = 24): Pair<InputStream, OutputStream>? = withContext(Dispatchers.IO) {
        if (!isConnected) return@withContext null
        try {
            val session = sshClient?.startSession() ?: return@withContext null
            session.allocatePTY("xterm-256color", cols, rows, cols * 10, rows * 18, emptyMap())
            val shell = session.startShell()
            shellSession = session
            shellChannel = shell
            return@withContext shell.inputStream to shell.outputStream
        } catch (e: Exception) {
            e.printStackTrace()
            return@withContext null
        }
    }

    fun resizeTerminal(cols: Int, rows: Int) {
        try {
            shellChannel?.changeWindowDimensions(cols, rows, cols * 10, rows * 18)
        } catch (_: Exception) {
        }
    }

    /** Executes an isolated command on a dedicated exec channel (never touches interactive PTY). */
    suspend fun execCommand(command: String, timeoutSecs: Long = 15): String = withContext(Dispatchers.IO) {
        val client = sshClient ?: throw Exception("Not connected")
        val session = client.startSession()
        return@withContext try {
            val cmd = session.exec(command)
            val output = cmd.inputStream.bufferedReader(Charsets.UTF_8).readText()
            cmd.join(timeoutSecs, TimeUnit.SECONDS)
            output
        } finally {
            try { session.close() } catch (_: Exception) {}
        }
    }

    suspend fun listFiles(path: String = "."): List<RemoteResourceInfo> = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        return@withContext sftpClient?.ls(path) ?: emptyList()
    }

    suspend fun canonicalize(path: String): String = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        sftpClient?.canonicalize(path) ?: path
    }

    suspend fun mkdir(path: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        sftpClient?.mkdirs(path)
    }

    suspend fun rename(oldPath: String, newPath: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        sftpClient?.rename(oldPath, newPath)
    }

    suspend fun chmod(path: String, octal: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        val mode = octal.trim().toInt(8)
        sftpClient?.chmod(path, mode)
    }

    suspend fun readTextFile(path: String): String = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        val sftp = sftpClient ?: throw Exception("SFTP not open")
        val rf = sftp.open(path)
        try {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var offset = 0L
            while (true) {
                val n = rf.read(offset, buf, 0, buf.size)
                if (n <= 0) break
                if (out.size() + n > 2 * 1024 * 1024) {
                    throw Exception("File exceeds 2 MB inline editor limit")
                }
                out.write(buf, 0, n)
                offset += n
            }
            out.toString(Charsets.UTF_8.name())
        } finally {
            runCatching { rf.close() }
        }
    }

    suspend fun writeTextFile(path: String, content: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        val tmp = File.createTempFile("easyssh_edit_", ".tmp")
        try {
            tmp.writeText(content, Charsets.UTF_8)
            sftpClient?.put(tmp.absolutePath, path)
        } finally {
            tmp.delete()
        }
    }

    suspend fun deleteFile(path: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        val stat = sftpClient?.stat(path)
        if (stat?.type == FileMode.Type.DIRECTORY) {
            if (path == "/" || path == "/home" || path == "/root") {
                throw Exception("Refusing to delete critical root directory")
            }
            val q = "'" + path.replace("'", "'\\''") + "'"
            execCommand("rm -rf -- $q", timeoutSecs = 30)
        } else {
            sftpClient?.rm(path)
        }
    }

    suspend fun uploadFile(localPath: String, remotePath: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        sftpClient?.put(localPath, remotePath)
    }

    suspend fun downloadFile(remotePath: String, localPath: String) = withContext(Dispatchers.IO) {
        if (!isConnected) throw Exception("Not connected")
        sftpClient?.get(remotePath, localPath)
    }

    suspend fun measureRttMs(): Long = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            execCommand("true", timeoutSecs = 5)
            (System.currentTimeMillis() - start).coerceAtLeast(1L)
        } catch (_: Exception) {
            -1L
        }
    }

    suspend fun startLocalForward(
        bindHost: String = "127.0.0.1",
        localPort: Int = 0,
        remoteHost: String,
        remotePort: Int,
    ): Pair<String, Int> = withContext(Dispatchers.IO) {
        val client = sshClient ?: throw Exception("Not connected")
        if (!isConnected) throw Exception("SSH session is not authenticated")
        activeForwards.values.firstOrNull {
            it.remoteHost == remoteHost && it.remotePort == remotePort && !it.serverSocket.isClosed
        }?.let { return@withContext it.id to it.localPort }

        val ss = ServerSocket(localPort, 50, InetAddress.getByName(bindHost))
        val boundPort = ss.localPort
        val id = UUID.randomUUID().toString()
        val params = Parameters(bindHost, boundPort, remoteHost, remotePort)
        val forwarder = client.newLocalPortForwarder(params, ss)
        val entry = ActiveForward(id, boundPort, remoteHost, remotePort, ss, forwarder)
        activeForwards[id] = entry

        Thread({
            try {
                forwarder.listen()
            } catch (_: Exception) {
                // Expected when socket/forwarder closes
            } finally {
                activeForwards.remove(id)
                runCatching { ss.close() }
            }
        }, "easyssh-fwd-$boundPort").apply {
            isDaemon = true
            start()
        }
        id to boundPort
    }

    fun stopLocalForward(tunnelId: String) {
        activeForwards.remove(tunnelId)?.let { entry ->
            runCatching { entry.forwarder.close() }
            runCatching { entry.serverSocket.close() }
        }
    }

    fun stopAllLocalForwards() {
        val ids = activeForwards.keys.toList()
        ids.forEach { stopLocalForward(it) }
    }

    fun disconnect() {
        stopAllLocalForwards()
        try { shellChannel?.close() } catch (_: Exception) {}
        try { shellSession?.close() } catch (_: Exception) {}
        try { sftpClient?.close() } catch (_: Exception) {}
        try { sshClient?.disconnect() } catch (_: Exception) {}
        shellChannel = null
        shellSession = null
        sftpClient = null
        sshClient = null
    }
}
