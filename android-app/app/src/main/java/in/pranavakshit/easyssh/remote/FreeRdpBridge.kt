package `in`.pranavakshit.easyssh.remote

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class FreeRdpSessionConfig(
    val localPort: Int,
    val username: String,
    val password: String = "",
    val domain: String = "",
    val width: Int = 1280,
    val height: Int = 720,
    val audio: Boolean = true,
    val mic: Boolean = false,
    val clipboard: Boolean = true,
    val driveShareDir: File? = null,
    val dynamicResize: Boolean = true,
    val multiMon: Boolean = false,
    val viewOnly: Boolean = false,
    val quality: String = "balanced",
)

/**
 * Direct JNI bridge to EasySSH's bundled FreeRDP 3.10.3 (Apache-2.0) stack:
 * `libcrypto.so`, `libssl.so`, `libcjson.so`, `libwinpr3.so`, `libfreerdp3.so`,
 * `libfreerdp-client3.so`, and `libeasyssh-freerdp.so`.
 *
 * Built per-ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) via `scripts/build-freerdp-android.sh`.
 * Operates exclusively over EasySSH's loopback SSH tunnel (`127.0.0.1:<localPort>`).
 */
object FreeRdpBridge {
    private const val TAG = "FreeRdpBridge"

    // FreeRDP mouse event flags (freerdp/input.h)
    private const val PTR_FLAGS_WHEEL = 0x0200
    private const val PTR_FLAGS_WHEEL_NEGATIVE = 0x0100
    private const val PTR_FLAGS_MOVE = 0x0800
    private const val PTR_FLAGS_DOWN = 0x8000
    private const val PTR_FLAGS_BUTTON1 = 0x1000
    private const val PTR_FLAGS_BUTTON2 = 0x2000
    private const val PTR_FLAGS_BUTTON3 = 0x4000

    private val _state = MutableStateFlow(RdConnState.IDLE)
    val state = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _frame = MutableStateFlow<Bitmap?>(null)
    val frame = _frame.asStateFlow()

    private val _frameGen = MutableStateFlow(0L)
    val frameGen = _frameGen.asStateFlow()

    private val _certFingerprint = MutableStateFlow<String?>(null)
    val certFingerprint = _certFingerprint.asStateFlow()

    private val _authUserHint = MutableStateFlow("")
    val authUserHint = _authUserHint.asStateFlow()

    @Volatile private var sessionHandle: Long = 0L
    @Volatile private var backingBitmap: Bitmap? = null
    @Volatile private var onClipboardCb: ((String) -> Unit)? = null
    @Volatile private var bridgeInitialized = false
    private val lock = Any()

    val isNativeBundled: Boolean by lazy {
        runCatching {
            // Load dependencies in topological order before JNI wrapper
            listOf("crypto", "ssl", "cjson", "winpr3", "freerdp3", "freerdp-client3").forEach { lib ->
                runCatching { System.loadLibrary(lib) }
            }
            System.loadLibrary("easyssh-freerdp")
            Log.i(TAG, "Loaded FreeRDP ${runCatching { nativeGetVersion() }.getOrDefault("3.x")}")
            true
        }.getOrElse { err ->
            Log.w(TAG, "Built-in FreeRDP native libs unavailable: ${err.message}")
            false
        }
    }

    val nativeVersion: String?
        get() = if (isNativeBundled) runCatching { nativeGetVersion() }.getOrNull() else null

    fun startSession(
        cfg: FreeRdpSessionConfig,
        onClipboardReceived: (String) -> Unit = {},
    ): Boolean {
        if (!isNativeBundled) {
            _state.value = RdConnState.ERROR
            _error.value =
                "Built-in FreeRDP native libs (.so) are not bundled in this build yet. " +
                "Tap External App to open the live encrypted tunnel 127.0.0.1:${cfg.localPort}."
            return false
        }
        synchronized(lock) {
            if (!bridgeInitialized) {
                nativeInitBridge()
                bridgeInitialized = true
            }
            if (sessionHandle != 0L) {
                val old = sessionHandle
                sessionHandle = 0L
                nativeDisconnect(old)
            }
            onClipboardCb = onClipboardReceived
            _error.value = null
            _certFingerprint.value = null
            _frame.value = null
            _state.value = RdConnState.CONNECTING
            val handle = nativeConnect(
                localPort = cfg.localPort,
                username = cfg.username,
                password = cfg.password,
                domain = cfg.domain,
                width = cfg.width,
                height = cfg.height,
                audio = cfg.audio,
                mic = cfg.mic,
                clipboard = cfg.clipboard,
                driveSharePath = cfg.driveShareDir?.absolutePath.orEmpty(),
                dynamicResize = cfg.dynamicResize,
                multiMon = cfg.multiMon,
                viewOnly = cfg.viewOnly,
                quality = cfg.quality,
            )
            sessionHandle = handle
            if (handle == 0L) {
                _state.value = RdConnState.ERROR
                _error.value = "Failed to launch FreeRDP native thread."
                return false
            }
            return true
        }
    }

    fun submitAuth(username: String, password: String, domain: String = "") {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeSubmitAuth(h, username, password, domain, false)
        }
    }

    fun cancelAuth() {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeSubmitAuth(h, "", "", "", true)
        }
    }

    fun sendPointerClick(x: Int, y: Int, buttonMask: Int) {
        val h = sessionHandle
        if (h == 0L || !isNativeBundled) return
        val flag = when (buttonMask) {
            2 -> PTR_FLAGS_BUTTON3 // middle
            4 -> PTR_FLAGS_BUTTON2 // right
            else -> PTR_FLAGS_BUTTON1 // left
        }
        nativeSendMouse(h, x, y, PTR_FLAGS_DOWN or flag)
        nativeSendMouse(h, x, y, flag)
    }

    fun sendPointerMove(x: Int, y: Int) {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeSendMouse(h, x, y, PTR_FLAGS_MOVE)
        }
    }

    fun sendWheel(x: Int, y: Int, deltaY: Int) {
        val h = sessionHandle
        if (h == 0L || !isNativeBundled || deltaY == 0) return
        val steps = kotlin.math.abs(deltaY).coerceIn(1, 0xFF)
        val flags = PTR_FLAGS_WHEEL or (if (deltaY < 0) PTR_FLAGS_WHEEL_NEGATIVE else 0) or steps
        nativeSendMouse(h, x, y, flags)
    }

    fun sendKeysym(keysym: Int, down: Boolean) {
        val h = sessionHandle
        if (h == 0L || !isNativeBundled) return
        val mapped = keysymToRdpScancode(keysym)
        if (mapped != null) {
            nativeSendKeyScancode(h, mapped.first, down, mapped.second)
        } else if (keysym in 0x20..0xFFFF) {
            nativeSendUnicode(h, keysym, down)
        }
    }

    fun sendCtrlAltDel() {
        val h = sessionHandle
        if (h == 0L || !isNativeBundled) return
        nativeSendKeyScancode(h, 0x1D, true, false)  // LCtrl
        nativeSendKeyScancode(h, 0x38, true, false)  // LAlt
        nativeSendKeyScancode(h, 0x53, true, true)   // Delete (extended)
        nativeSendKeyScancode(h, 0x53, false, true)
        nativeSendKeyScancode(h, 0x38, false, false)
        nativeSendKeyScancode(h, 0x1D, false, false)
    }

    fun sendClipboard(text: String) {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeSendClipboard(h, text)
        }
    }

    fun setClipboardEnabled(enabled: Boolean) {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeSetClipboardEnabled(h, enabled)
        }
    }

    fun setViewOnly(viewOnly: Boolean) {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeSetViewOnly(h, viewOnly)
        }
    }

    fun resize(width: Int, height: Int) {
        val h = sessionHandle
        if (h != 0L && isNativeBundled) {
            nativeResize(h, width, height)
        }
    }

    fun disconnect() {
        val h: Long
        synchronized(lock) {
            h = sessionHandle
            sessionHandle = 0L
            onClipboardCb = null
        }
        if (h != 0L && isNativeBundled) {
            nativeDisconnect(h)
        }
        _state.value = RdConnState.DISCONNECTED
    }

    fun openExternalRdp(context: Context, localPort: Int, username: String): Boolean {
        val uri = Uri.parse(
            "rdp://full%20address=s:127.0.0.1:$localPort&username=s:${Uri.encode(username)}",
        )
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun openExternalVnc(context: Context, localPort: Int): Boolean {
        val uri = Uri.parse("vnc://127.0.0.1:$localPort")
        return runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    // ---- Callbacks invoked from native C thread (kept by proguard-rules.pro) ----

    @Suppress("unused")
    private fun onNativeState(ordinal: Int) {
        val values = RdConnState.entries
        if (ordinal in values.indices) {
            _state.value = values[ordinal]
        }
    }

    @Suppress("unused")
    private fun onNativeError(msg: String) {
        _error.value = msg
    }

    @Suppress("unused")
    private fun onNativeAllocateBitmap(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        backingBitmap = bmp
        _frame.value = bmp
        return bmp
    }

    @Suppress("unused")
    private fun onNativeFrameUpdated(gen: Long) {
        _frameGen.value = gen
    }

    @Suppress("unused")
    private fun onNativeClipboard(text: String) {
        val cb = onClipboardCb ?: return
        Handler(Looper.getMainLooper()).post { cb(text) }
    }

    @Suppress("unused")
    private fun onNativeAuthRequested(userHint: String) {
        _authUserHint.value = userHint
    }

    @Suppress("unused")
    private fun onNativeCertInfo(fingerprint: String) {
        _certFingerprint.value = fingerprint
    }

    private fun keysymToRdpScancode(keysym: Int): Pair<Int, Boolean>? = when (keysym) {
        0xFF1B -> 0x01 to false // ESC
        0xFF09 -> 0x0F to false // TAB
        0xFFE1 -> 0x2A to false // LShift
        0xFFE3 -> 0x1D to false // LCtrl
        0xFFE9 -> 0x38 to false // LAlt
        0xFFEB -> 0x5B to true  // LWin
        0xFF51 -> 0x4B to true  // Left
        0xFF52 -> 0x48 to true  // Up
        0xFF53 -> 0x4D to true  // Right
        0xFF54 -> 0x50 to true  // Down
        0xFF08 -> 0x0E to false // Backspace
        0xFF0D -> 0x1C to false // Return
        0xFFFF -> 0x53 to true  // Delete
        0xFFBE -> 0x3B to false // F1
        0xFFBF -> 0x3C to false // F2
        0xFFC0 -> 0x3D to false // F3
        0xFFC1 -> 0x3E to false // F4
        0xFFC2 -> 0x3F to false // F5
        0xFFC3 -> 0x40 to false // F6
        0xFFC4 -> 0x41 to false // F7
        0xFFC5 -> 0x42 to false // F8
        0xFFC6 -> 0x43 to false // F9
        0xFFC7 -> 0x44 to false // F10
        0xFFC8 -> 0x57 to false // F11
        0xFFC9 -> 0x58 to false // F12
        else -> null
    }

    // ---- Native JNI declarations ----
    private external fun nativeGetVersion(): String
    private external fun nativeInitBridge()
    private external fun nativeConnect(
        localPort: Int,
        username: String,
        password: String,
        domain: String,
        width: Int,
        height: Int,
        audio: Boolean,
        mic: Boolean,
        clipboard: Boolean,
        driveSharePath: String,
        dynamicResize: Boolean,
        multiMon: Boolean,
        viewOnly: Boolean,
        quality: String,
    ): Long
    private external fun nativeSubmitAuth(handle: Long, username: String, password: String, domain: String, cancelled: Boolean)
    private external fun nativeDisconnect(handle: Long)
    private external fun nativeSendMouse(handle: Long, x: Int, y: Int, flags: Int)
    private external fun nativeSendKeyScancode(handle: Long, scancode: Int, down: Boolean, extended: Boolean)
    private external fun nativeSendUnicode(handle: Long, codepoint: Int, down: Boolean)
    private external fun nativeSetClipboardEnabled(handle: Long, enabled: Boolean)
    private external fun nativeSetViewOnly(handle: Long, viewOnly: Boolean)
    private external fun nativeSendClipboard(handle: Long, text: String)
    private external fun nativeResize(handle: Long, width: Int, height: Int)
}
