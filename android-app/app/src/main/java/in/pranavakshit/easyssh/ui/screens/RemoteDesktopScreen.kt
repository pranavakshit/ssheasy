package `in`.pranavakshit.easyssh.ui.screens

import android.net.Uri
import android.view.WindowManager
import android.widget.Toast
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.remote.FreeRdpBridge
import `in`.pranavakshit.easyssh.remote.FreeRdpSessionConfig
import `in`.pranavakshit.easyssh.remote.RdConnState
import `in`.pranavakshit.easyssh.remote.RdInputMode
import `in`.pranavakshit.easyssh.remote.RemoteDesktopChrome
import `in`.pranavakshit.easyssh.remote.RfbClient
import `in`.pranavakshit.easyssh.remote.SafFolderSyncHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    val scope = rememberCoroutineScope()
    var surfaceSize by remember { mutableStateOf(IntSize.Zero) }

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
    var rdpUserInput by remember { mutableStateOf(profile.username) }
    var rdpPassInput by remember { mutableStateOf("") }
    var rdpDomainInput by remember { mutableStateOf("") }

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

    LaunchedEffect(clipboardPaused, rfb) {
        if (rfb == null) FreeRdpBridge.setClipboardEnabled(!clipboardPaused)
    }

    LaunchedEffect(viewOnly, rfb) {
        if (rfb == null) FreeRdpBridge.setViewOnly(viewOnly)
    }

    LaunchedEffect(sharedUri) {
        val uri = sharedUri ?: return@LaunchedEffect
        val count = SafFolderSyncHelper.pullFromSaf(context, uri)
        if (count > 0) {
            Toast.makeText(context, "Staged $count file(s) for RDP drive share", Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(rfb, protocol, localPort) {
        if (rfb != null) {
            rfb.start(viewOnly = viewOnly)
        } else {
            val driveDir = SafFolderSyncHelper.stagingDir(context)
            FreeRdpBridge.startSession(
                cfg = FreeRdpSessionConfig(
                    localPort = localPort,
                    username = profile.username,
                    audio = audioOn,
                    mic = micOn,
                    clipboard = !clipboardPaused,
                    driveShareDir = if (sharedUri != null) driveDir else null,
                    dynamicResize = profile.remoteDesktop.dynamicResize,
                    multiMon = profile.remoteDesktop.multiMon,
                    viewOnly = viewOnly,
                    quality = profile.remoteDesktop.quality,
                ),
                onClipboardReceived = { text ->
                    if (!clipboardPaused) {
                        onCaptureClipboard(text, "${profile.name} (RDP)")
                        clipboard.setText(AnnotatedString(text))
                    }
                },
            )
        }
        onDispose {
            rfb?.destroy()
            if (rfb == null) {
                val uri = sharedUri
                val appCtx = context.applicationContext
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    FreeRdpBridge.disconnect()
                    if (uri != null) SafFolderSyncHelper.pushToSaf(appCtx, uri)
                }
            }
        }
    }

    val connState by (rfb?.state ?: FreeRdpBridge.state).collectAsState()
    val errorMsg by (rfb?.error ?: FreeRdpBridge.error).collectAsState()
    val frame by (rfb?.frame ?: FreeRdpBridge.frame).collectAsState()
    val frameGen by FreeRdpBridge.frameGen.collectAsState()
    val authHint by FreeRdpBridge.authUserHint.collectAsState()
    val deskName by (rfb?.desktopName ?: remember { kotlinx.coroutines.flow.MutableStateFlow(profile.name) }).collectAsState()

    LaunchedEffect(authHint) {
        if (authHint.isNotBlank()) rdpUserInput = authHint
    }

    LaunchedEffect(surfaceSize, connState, rfb) {
        if (rfb == null && connState == RdConnState.CONNECTED && profile.remoteDesktop.dynamicResize &&
            surfaceSize.width >= 320 && surfaceSize.height >= 240
        ) {
            delay(450)
            FreeRdpBridge.resize(surfaceSize.width, surfaceSize.height)
        }
    }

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
                    if (rfb != null) rfb.sendClipboard(txt) else FreeRdpBridge.sendClipboard(txt)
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
        onScreenshot = {
            val bmp = frame
            if (bmp != null) {
                scope.launch {
                    val saved = SafFolderSyncHelper.saveScreenshot(context, bmp, profile.name)
                    Toast.makeText(
                        context,
                        if (saved != null) "Screenshot saved to Pictures/EasySSH" else "Failed to save screenshot",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        },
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
            if (!viewOnly) {
                if (rfb != null) rfb.sendKey(sym, down) else FreeRdpBridge.sendKeysym(sym, down)
            }
        },
        onCtrlAltDel = {
            onUserActivity()
            if (!viewOnly) {
                if (rfb != null) rfb.sendCtrlAltDel() else FreeRdpBridge.sendCtrlAltDel()
            }
        },
        onDisconnect = {
            rfb?.disconnect()
            if (rfb == null) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    FreeRdpBridge.disconnect()
                }
            }
            onDisconnect()
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { surfaceSize = it }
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
                            if (!viewOnly && size.width > 0 && size.height > 0) {
                                val rx = (pos.x / size.width * bmp.width).toInt()
                                val ry = (pos.y / size.height * bmp.height).toInt()
                                if (rfb != null) {
                                    rfb.sendPointer(rx, ry, 1)
                                    rfb.sendPointer(rx, ry, 0)
                                } else {
                                    FreeRdpBridge.sendPointerClick(rx, ry, 1)
                                }
                            }
                        },
                        onLongPress = { pos ->
                            onUserActivity()
                            val bmp = frame ?: return@detectTapGestures
                            if (!viewOnly && size.width > 0 && size.height > 0) {
                                val rx = (pos.x / size.width * bmp.width).toInt()
                                val ry = (pos.y / size.height * bmp.height).toInt()
                                if (rfb != null) {
                                    rfb.sendPointer(rx, ry, 4) // right-click
                                    rfb.sendPointer(rx, ry, 0)
                                } else {
                                    FreeRdpBridge.sendPointerClick(rx, ry, 4)
                                }
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (frame != null) {
                // Reading frameGen guarantees recomposition after in-place native Bitmap updates
                @Suppress("UNUSED_VARIABLE")
                val tick = if (rfb == null) frameGen else 0L
                Image(
                    bitmap = remember(frame, tick) { frame!!.asImageBitmap() },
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

    if (connState == RdConnState.AUTH_REQUIRED && rfb != null) {
        AlertDialog(
            onDismissRequest = {
                rfb.submitPassword(null)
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
                    rfb.submitPassword(null)
                    onDisconnect()
                }) { Text("Cancel") }
            },
            confirmButton = {
                Button(onClick = {
                    rfb.submitPassword(vncPwInput)
                    vncPwInput = ""
                }) { Text("Connect") }
            },
        )
    }

    if (connState == RdConnState.AUTH_REQUIRED && rfb == null) {
        AlertDialog(
            onDismissRequest = {
                FreeRdpBridge.cancelAuth()
                onDisconnect()
            },
            title = { Text("RDP Sign-In Required") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = rdpUserInput,
                        onValueChange = { rdpUserInput = it },
                        label = { Text("Username") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = rdpPassInput,
                        onValueChange = { rdpPassInput = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    OutlinedTextField(
                        value = rdpDomainInput,
                        onValueChange = { rdpDomainInput = it },
                        label = { Text("Domain (optional)") },
                        singleLine = true,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    FreeRdpBridge.cancelAuth()
                    onDisconnect()
                }) { Text("Cancel") }
            },
            confirmButton = {
                Button(onClick = {
                    FreeRdpBridge.submitAuth(rdpUserInput, rdpPassInput, rdpDomainInput)
                    rdpPassInput = ""
                }) { Text("Sign In") }
            },
        )
    }
}
