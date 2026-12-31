package `in`.pranavakshit.easyssh.ui.screens

import android.net.Uri
import android.view.WindowManager
import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.remote.FreeRdpBridge
import `in`.pranavakshit.easyssh.remote.FreeRdpSessionConfig
import `in`.pranavakshit.easyssh.remote.RdConnState
import `in`.pranavakshit.easyssh.remote.RdInputMode
import `in`.pranavakshit.easyssh.remote.RemoteDesktopChrome
import `in`.pranavakshit.easyssh.remote.RfbClient

@Composable
fun RemoteDesktopScreen(
    profile: ConnectionProfile,
    protocol: String, // "vnc" | "rdp"
    localPort: Int,
    remotePort: Int,
    clipboardPaused: Boolean,
    onToggleClipboardPaused: (Boolean) -> Unit,
    onCaptureClipboard: (String, String) -> Unit,
    onOpenClipboardHistory: () -> Unit,
    onSharedFolderPicked: (Uri) -> Unit,
    onRerunSetup: () -> Unit,
    onUserActivity: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val clipboard = LocalClipboardManager.current

    var viewOnly by remember { mutableStateOf(profile.remoteDesktop.viewOnly) }
    var audioOn by remember { mutableStateOf(profile.remoteDesktop.audio) }
    var micOn by remember { mutableStateOf(profile.remoteDesktop.mic) }
    var keepAwake by remember { mutableStateOf(profile.remoteDesktop.keepScreenAwake) }
    var inputMode by remember { mutableStateOf(RdInputMode.TRACKPAD) }
    var sharedUri by remember { mutableStateOf(profile.remoteDesktop.driveShareUri?.let { Uri.parse(it) }) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var vncPwInput by remember { mutableStateOf("") }

    DisposableEffect(keepAwake) {
        if (keepAwake) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    val rfb = remember(localPort, protocol) {
        if (protocol == "vnc") {
            RfbClient(port = localPort) { text ->
                if (!clipboardPaused) {
                    onCaptureClipboard(text, "${profile.name} (VNC)")
                    clipboard.setText(AnnotatedString(text))
                }
            }
        } else null
    }

    DisposableEffect(rfb, protocol, localPort) {
        if (rfb != null) {
            rfb.start(viewOnly = viewOnly)
        } else {
            FreeRdpBridge.startSession(
                FreeRdpSessionConfig(
                    localPort = localPort,
                    username = profile.username,
                    audio = audioOn,
                    mic = micOn,
                    clipboard = !clipboardPaused,
                    dynamicResize = profile.remoteDesktop.dynamicResize,
                    multiMon = profile.remoteDesktop.multiMon,
                    viewOnly = viewOnly,
                    quality = profile.remoteDesktop.quality,
                ),
            )
        }
        onDispose {
            rfb?.destroy()
            if (rfb == null) FreeRdpBridge.disconnect()
        }
    }

    val connState by (rfb?.state ?: FreeRdpBridge.state).collectAsState()
    val errorMsg by (rfb?.error ?: FreeRdpBridge.error).collectAsState()
    val frame by (rfb?.frame ?: FreeRdpBridge.frame).collectAsState()
    val deskName by (rfb?.desktopName ?: remember { kotlinx.coroutines.flow.MutableStateFlow(profile.name) }).collectAsState()

    RemoteDesktopChrome(
        title = deskName.ifBlank { profile.name },
        protocol = protocol,
        localPort = localPort,
        connState = connState,
        viewOnly = viewOnly,
        clipboardPaused = clipboardPaused,
        audioEnabled = audioOn,
        micEnabled = micOn,
        keepAwake = keepAwake,
        inputMode = inputMode,
        sharedFolderUri = sharedUri,
        onToggleViewOnly = { viewOnly = !viewOnly },
        onToggleClipboardPaused = { onToggleClipboardPaused(!clipboardPaused) },
        onOpenClipboardHistory = onOpenClipboardHistory,
        onPasteClipboard = {
            if (!clipboardPaused) {
                val txt = clipboard.getText()?.text.orEmpty()
                if (txt.isNotEmpty()) {
                    rfb?.sendClipboard(txt)
                    onCaptureClipboard(txt, "Local → ${protocol.uppercase()}")
                }
            }
        },
        onToggleAudio = { audioOn = !audioOn },
        onToggleMic = { micOn = it },
        onToggleKeepAwake = { keepAwake = !keepAwake },
        onInputModeChange = { inputMode = it },
        onSharedFolderPicked = {
            sharedUri = it
            onSharedFolderPicked(it)
        },
        onScreenshot = { /* Bitmap snapshot hook */ },
        onOpenExternal = {
            if (protocol == "vnc") FreeRdpBridge.openExternalVnc(context, localPort)
            else FreeRdpBridge.openExternalRdp(context, localPort, profile.username)
        },
        onCopyTunnelCmd = {
            val cmd = "ssh -N -L 127.0.0.1:$localPort:127.0.0.1:$remotePort ${profile.username}@${profile.host} -p ${profile.port}"
            clipboard.setText(AnnotatedString(cmd))
        },
        onRerunSetup = onRerunSetup,
        onSendKey = { sym, down ->
            onUserActivity()
            if (!viewOnly) rfb?.sendKey(sym, down)
        },
        onCtrlAltDel = {
            onUserActivity()
            if (!viewOnly) rfb?.sendCtrlAltDel()
        },
        onDisconnect = {
            rfb?.disconnect()
            if (rfb == null) FreeRdpBridge.disconnect()
            onDisconnect()
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(viewOnly, frame) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        onUserActivity()
                        scale = (scale * zoom).coerceIn(1f, 4f)
                        if (scale > 1f) {
                            offsetX += pan.x
                            offsetY += pan.y
                        } else {
                            offsetX = 0f
                            offsetY = 0f
                        }
                    }
                }
                .pointerInput(viewOnly, frame, inputMode) {
                    detectTapGestures(
                        onTap = { pos ->
                            onUserActivity()
                            val bmp = frame ?: return@detectTapGestures
                            if (!viewOnly && rfb != null && size.width > 0 && size.height > 0) {
                                val rx = (pos.x / size.width * bmp.width).toInt()
                                val ry = (pos.y / size.height * bmp.height).toInt()
                                rfb.sendPointer(rx, ry, 1)
                                rfb.sendPointer(rx, ry, 0)
                            }
                        },
                        onLongPress = { pos ->
                            onUserActivity()
                            val bmp = frame ?: return@detectTapGestures
                            if (!viewOnly && rfb != null && size.width > 0 && size.height > 0) {
                                val rx = (pos.x / size.width * bmp.width).toInt()
                                val ry = (pos.y / size.height * bmp.height).toInt()
                                rfb.sendPointer(rx, ry, 4) // right-click
                                rfb.sendPointer(rx, ry, 0)
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (frame != null) {
                Image(
                    bitmap = frame!!.asImageBitmap(),
                    contentDescription = "Remote Desktop Stream",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offsetX,
                            translationY = offsetY,
                        ),
                )
            } else if (errorMsg != null) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(errorMsg!!, color = Color(0xFFF85149))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (protocol == "vnc") FreeRdpBridge.openExternalVnc(context, localPort)
                            else FreeRdpBridge.openExternalRdp(context, localPort, profile.username)
                        }) { Text("Open in External App") }
                        if (rfb != null) {
                            OutlinedButton(onClick = { rfb.start(viewOnly = viewOnly) }) { Text("Retry") }
                        }
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(color = Color(0xFF58A6FF))
                    Text("Connecting ${protocol.uppercase()} on 127.0.0.1:$localPort…", color = Color.White)
                }
            }
        }
    }

    if (connState == RdConnState.AUTH_REQUIRED) {
        AlertDialog(
            onDismissRequest = {
                rfb?.submitPassword(null)
                onDisconnect()
            },
            title = { Text("VNC Password Required") },
            text = {
                OutlinedTextField(
                    value = vncPwInput,
                    onValueChange = { vncPwInput = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    rfb?.submitPassword(null)
                    onDisconnect()
                }) { Text("Cancel") }
            },
            confirmButton = {
                Button(onClick = {
                    rfb?.submitPassword(vncPwInput)
                    vncPwInput = ""
                }) { Text("Connect") }
            },
        )
    }
}
