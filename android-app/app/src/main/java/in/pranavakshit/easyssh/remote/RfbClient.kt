package `in`.pranavakshit.easyssh.remote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

enum class RdConnState { IDLE, CONNECTING, AUTH_REQUIRED, CONNECTED, RECONNECTING, DISCONNECTED, ERROR }

/**
 * Pure-Kotlin RFB 3.3/3.7/3.8 (VNC) client operating exclusively over EasySSH's
 * loopback SSH port forward (127.0.0.1:<localPort>). Supports None & classic
 * VNC DES auth (RFC 6143), Raw/CopyRect/DesktopSize encodings, pointer/key/scroll,
 * and bidirectional clipboard.
 */
class RfbClient(
    private val host: String = "127.0.0.1",
    private val port: Int,
    private val onClipboardReceived: (String) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: Socket? = null
    private var out: DataOutputStream? = null
    private var job: Job? = null
    @Volatile private var closed = false
    @Volatile private var pendingPassword: String? = null
    @Volatile private var passwordDeferred: CompletableDeferred<String?>? = null

    private val _state = MutableStateFlow(RdConnState.IDLE)
    val state = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _desktopName = MutableStateFlow("")
    val desktopName = _desktopName.asStateFlow()

    private val _frame = MutableStateFlow<Bitmap?>(null)
    val frame = _frame.asStateFlow()

    private var fbWidth = 0
    private var fbHeight = 0
    private var backingBitmap: Bitmap? = null
    private var backingCanvas: Canvas? = null
    private val writeLock = Any()

    fun start(initialPassword: String? = null, viewOnly: Boolean = false) {
        closed = false
        pendingPassword = initialPassword
        job?.cancel()
        job = scope.launch { runSession(viewOnly) }
    }

    fun submitPassword(pw: String?) {
        pendingPassword = pw
        passwordDeferred?.complete(pw)
    }

    private fun reverseBits(b: Int): Byte {
        var x = b and 0xFF
        var r = 0
        for (i in 0 until 8) {
            r = (r shl 1) or (x and 1)
            x = x shr 1
        }
        return r.toByte()
    }

    private fun encryptVncChallenge(password: String, challenge: ByteArray): ByteArray {
        val keyBytes = ByteArray(8)
        val raw = password.toByteArray(Charsets.ISO_8859_1)
        for (i in 0 until minOf(8, raw.size)) keyBytes[i] = reverseBits(raw[i].toInt())
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "DES"))
        return cipher.doFinal(challenge)
    }

    private suspend fun runSession(viewOnly: Boolean) {
        _state.value = RdConnState.CONNECTING
        _error.value = null
        try {
            val s = Socket()
            s.connect(InetSocketAddress(host, port), 8000)
            s.tcpNoDelay = true
            socket = s
            val input = DataInputStream(BufferedInputStream(s.getInputStream(), 65536))
            val output = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 16384))
            out = output

            val serverVerBytes = ByteArray(12)
            input.readFully(serverVerBytes)
            val serverVer = String(serverVerBytes, Charsets.US_ASCII)
            val minor = serverVer.substringAfter('.', "003").trim().toIntOrNull() ?: 3
            val chosen = if (minor >= 8) "RFB 003.008\n" else if (minor >= 7) "RFB 003.007\n" else "RFB 003.003\n"
            output.write(chosen.toByteArray(Charsets.US_ASCII))
            output.flush()

            val secType = if (minor >= 7) {
                val nTypes = input.readUnsignedByte()
                if (nTypes == 0) {
                    val msgLen = input.readInt()
                    val msg = ByteArray(msgLen.coerceIn(0, 1024))
                    input.readFully(msg)
                    throw IllegalStateException(String(msg, Charsets.UTF_8))
                }
                val types = IntArray(nTypes) { input.readUnsignedByte() }
                val pick = when {
                    1 in types -> 1
                    2 in types -> 2
                    else -> throw IllegalStateException("Server requires unsupported VNC auth (types: ${types.joinToString()}).")
                }
                output.writeByte(pick)
                output.flush()
                pick
            } else {
                input.readInt()
            }

            if (secType == 2) {
                val challenge = ByteArray(16)
                input.readFully(challenge)
                var pw = pendingPassword
                if (pw == null) {
                    _state.value = RdConnState.AUTH_REQUIRED
                    val def = CompletableDeferred<String?>()
                    passwordDeferred = def
                    pw = def.await()
                    passwordDeferred = null
                }
                if (pw == null) throw IllegalStateException("VNC password required.")
                pendingPassword = null
                output.write(encryptVncChallenge(pw, challenge))
                output.flush()
            }

            if (minor >= 8 || secType == 2) {
                val res = input.readInt()
                if (res != 0) {
                    val reason = if (minor >= 8) {
                        val len = input.readInt()
                        val b = ByteArray(len.coerceIn(0, 512))
                        input.readFully(b)
                        String(b, Charsets.UTF_8)
                    } else "VNC authentication failed"
                    throw IllegalStateException(reason)
                }
            }

            // ClientInit: shared = 1
            output.writeByte(1)
            output.flush()

            fbWidth = input.readUnsignedShort()
            fbHeight = input.readUnsignedShort()
            val pf = ByteArray(16)
            input.readFully(pf)
            val nameLen = input.readInt()
            val nameBytes = ByteArray(nameLen.coerceIn(0, 2048))
            input.readFully(nameBytes)
            _desktopName.value = String(nameBytes, Charsets.UTF_8)

            // Request 32-bit little-endian true-color BGRX format
            synchronized(writeLock) {
                output.writeByte(0) // SetPixelFormat
                output.write(ByteArray(3))
                output.writeByte(32) // bpp
                output.writeByte(24) // depth
                output.writeByte(0)  // big-endian = 0
                output.writeByte(1)  // true-color = 1
                output.writeShort(255)
                output.writeShort(255)
                output.writeShort(255)
                output.writeByte(16) // red shift
                output.writeByte(8)  // green shift
                output.writeByte(0)  // blue shift
                output.write(ByteArray(3))

                // SetEncodings: Raw (0), CopyRect (1), DesktopSize (-223)
                output.writeByte(2)
                output.writeByte(0)
                output.writeShort(3)
                output.writeInt(0)
                output.writeInt(1)
                output.writeInt(-223)
                output.flush()
            }

            ensureBitmap(fbWidth, fbHeight)
            _state.value = RdConnState.CONNECTED
            requestUpdate(incremental = false)

            while (!closed && currentCoroutineContext().isActive) {
                val msgType = input.readUnsignedByte()
                when (msgType) {
                    0 -> { // FramebufferUpdate
                        input.readUnsignedByte() // padding
                        val numRects = input.readUnsignedShort()
                        for (i in 0 until numRects) {
                            val x = input.readUnsignedShort()
                            val y = input.readUnsignedShort()
                            val w = input.readUnsignedShort()
                            val h = input.readUnsignedShort()
                            val enc = input.readInt()
                            when (enc) {
                                0 -> { // Raw 32-bit BGRX
                                    val pxCount = w * h
                                    val raw = ByteArray(pxCount * 4)
                                    input.readFully(raw)
                                    val argb = IntArray(pxCount)
                                    var o = 0
                                    for (p in 0 until pxCount) {
                                        val b = raw[o].toInt() and 0xFF
                                        val g = raw[o + 1].toInt() and 0xFF
                                        val r = raw[o + 2].toInt() and 0xFF
                                        argb[p] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                                        o += 4
                                    }
                                    backingBitmap?.let { bmp ->
                                        if (x + w <= bmp.width && y + h <= bmp.height && w > 0 && h > 0) {
                                            bmp.setPixels(argb, 0, w, x, y, w, h)
                                        }
                                    }
                                }
                                1 -> { // CopyRect
                                    val srcX = input.readUnsignedShort()
                                    val srcY = input.readUnsignedShort()
                                    backingBitmap?.let { bmp ->
                                        val src = Rect(srcX, srcY, srcX + w, srcY + h)
                                        val dst = Rect(x, y, x + w, y + h)
                                        backingCanvas?.drawBitmap(bmp, src, dst, null)
                                    }
                                }
                                -223 -> { // DesktopSize pseudo-encoding
                                    ensureBitmap(w, h)
                                }
                                else -> throw IllegalStateException("Unsupported VNC encoding: $enc")
                            }
                        }
                        backingBitmap?.let { bmp ->
                            _frame.value = bmp.copy(Bitmap.Config.ARGB_8888, false)
                        }
                        requestUpdate(incremental = true)
                    }
                    2 -> { /* Bell — ignored silently */ }
                    3 -> { // ServerCutText
                        input.skipBytes(3)
                        val len = input.readInt().coerceIn(0, 1_048_576)
                        val b = ByteArray(len)
                        input.readFully(b)
                        val txt = String(b, Charsets.ISO_8859_1)
                        if (txt.isNotEmpty()) onClipboardReceived(txt)
                    }
                    else -> { /* ignore unknown server msg */ }
                }
            }
        } catch (e: Exception) {
            if (!closed) {
                _error.value = e.message ?: "VNC connection closed"
                _state.value = RdConnState.ERROR
            }
        } finally {
            closeSocket()
            if (closed) _state.value = RdConnState.DISCONNECTED
        }
    }

    private fun ensureBitmap(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        fbWidth = w
        fbHeight = h
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(13, 17, 23))
        backingBitmap = bmp
        backingCanvas = Canvas(bmp)
    }

    fun requestUpdate(incremental: Boolean) {
        val o = out ?: return
        val w = fbWidth
        val h = fbHeight
        if (w <= 0 || h <= 0) return
        scope.launch {
            runCatching {
                synchronized(writeLock) {
                    o.writeByte(3)
                    o.writeByte(if (incremental) 1 else 0)
                    o.writeShort(0)
                    o.writeShort(0)
                    o.writeShort(w)
                    o.writeShort(h)
                    o.flush()
                }
            }
        }
    }

    fun sendPointer(x: Int, y: Int, buttonMask: Int) {
        val o = out ?: return
        val cx = x.coerceIn(0, maxOf(0, fbWidth - 1))
        val cy = y.coerceIn(0, maxOf(0, fbHeight - 1))
        scope.launch {
            runCatching {
                synchronized(writeLock) {
                    o.writeByte(5)
                    o.writeByte(buttonMask)
                    o.writeShort(cx)
                    o.writeShort(cy)
                    o.flush()
                }
            }
        }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        val o = out ?: return
        scope.launch {
            runCatching {
                synchronized(writeLock) {
                    o.writeByte(4)
                    o.writeByte(if (down) 1 else 0)
                    o.writeShort(0)
                    o.writeInt(keysym)
                    o.flush()
                }
            }
        }
    }

    fun sendCtrlAltDel() {
        val ctrl = 0xFFE3
        val alt = 0xFFE9
        val del = 0xFFFF
        sendKey(ctrl, true); sendKey(alt, true); sendKey(del, true)
        sendKey(del, false); sendKey(alt, false); sendKey(ctrl, false)
    }

    fun sendClipboard(text: String) {
        val o = out ?: return
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        scope.launch {
            runCatching {
                synchronized(writeLock) {
                    o.writeByte(6)
                    o.write(ByteArray(3))
                    o.writeInt(bytes.size)
                    o.write(bytes)
                    o.flush()
                }
            }
        }
    }

    private fun closeSocket() {
        runCatching { out?.close() }
        runCatching { socket?.close() }
        out = null
        socket = null
    }

    fun disconnect() {
        closed = true
        passwordDeferred?.complete(null)
        job?.cancel()
        closeSocket()
        _state.value = RdConnState.DISCONNECTED
    }

    fun destroy() {
        disconnect()
        scope.cancel()
    }
}
