package `in`.pranavakshit.easyssh.remote

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.app.PictureInPictureParams
import android.app.Activity
import android.util.Rational
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import `in`.pranavakshit.easyssh.ui.components.easySshFocusRing
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily

enum class RdInputMode(val label: String) {
    TRACKPAD("Trackpad"),
    DIRECT("Direct Touch"),
}

/**
 * Shared full-parity toolbar & extra-key chrome rendered around BOTH EasySSH's
 * built-in FreeRDP viewer and built-in VNC/RFB engine.
 */
@Composable
fun RemoteDesktopChrome(
    title: String,
    protocol: String,
    localPort: Int,
    connState: RdConnState,
    viewOnly: Boolean,
    clipboardPaused: Boolean,
    audioEnabled: Boolean,
    micEnabled: Boolean,
    keepAwake: Boolean,
    inputMode: RdInputMode,
    sharedFolderUri: Uri?,
    onToggleViewOnly: () -> Unit,
    onToggleClipboardPaused: () -> Unit,
    onOpenClipboardHistory: () -> Unit,
    onPasteClipboard: () -> Unit,
    onToggleAudio: () -> Unit,
    onToggleMic: (Boolean) -> Unit,
    onToggleKeepAwake: () -> Unit,
    onInputModeChange: (RdInputMode) -> Unit,
    onSharedFolderPicked: (Uri) -> Unit,
    onScreenshot: () -> Unit,
    onOpenExternal: () -> Unit,
    onCopyTunnelCmd: () -> Unit,
    onRerunSetup: () -> Unit,
    onSendKey: (keysym: Int, down: Boolean) -> Unit,
    onCtrlAltDel: () -> Unit,
    onDisconnect: () -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val clip = LocalClipboardManager.current
    var showKeysBar by remember { mutableStateOf(true) }
    var landscape by remember { mutableStateOf(false) }

    // SAF folder picker: user can select an existing folder OR create a new folder!
    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            onSharedFolderPicked(uri)
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) onToggleMic(true)
    }

    Column(modifier = Modifier.fillMaxSize().background(Color(0xFF0D1117))) {
        // Top live status + action strip
        Surface(color = Color(0xFF161B22), tonalElevation = 2.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val badgeColor = when (connState) {
                    RdConnState.CONNECTED -> Color(0xFF3FB950)
                    RdConnState.CONNECTING, RdConnState.RECONNECTING -> Color(0xFFD29922)
                    else -> Color(0xFFF85149)
                }
                Surface(shape = RoundedCornerShape(999.dp), color = badgeColor.copy(alpha = 0.2f)) {
                    Text(
                        text = "${protocol.uppercase()} · ${if (connState == RdConnState.CONNECTED) "LIVE :$localPort" else connState.name}",
                        color = badgeColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(title, color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)

                FilterChip(
                    selected = inputMode == RdInputMode.TRACKPAD,
                    onClick = {
                        onInputModeChange(if (inputMode == RdInputMode.TRACKPAD) RdInputMode.DIRECT else RdInputMode.TRACKPAD)
                    },
                    label = { Text(inputMode.label, maxLines = 1) },
                    modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                )
                IconButton(onClick = onToggleViewOnly, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(
                        if (viewOnly) Icons.Default.Visibility else Icons.Default.TouchApp,
                        contentDescription = "View Only",
                        tint = if (viewOnly) Color(0xFFD29922) else Color.White,
                    )
                }
                IconButton(onClick = onToggleClipboardPaused, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(
                        Icons.Default.ContentPaste,
                        contentDescription = "Clipboard kill-switch",
                        tint = if (clipboardPaused) Color(0xFFF85149) else Color.White,
                    )
                }
                IconButton(onClick = onOpenClipboardHistory, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(Icons.Default.History, contentDescription = "Clipboard History", tint = Color.White)
                }
                TextButton(enabled = !clipboardPaused, onClick = onPasteClipboard) {
                    Text("Paste", color = Color(0xFF58A6FF))
                }
                IconButton(onClick = { folderPicker.launch(sharedFolderUri) }, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(
                        Icons.Default.FolderShared,
                        contentDescription = "Pick or create shared folder",
                        tint = if (sharedFolderUri != null) Color(0xFF3FB950) else Color.White,
                    )
                }
                IconButton(onClick = onToggleAudio, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(
                        if (audioEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                        contentDescription = "Audio",
                        tint = Color.White,
                    )
                }
                IconButton(
                    onClick = {
                        if (micEnabled) {
                            onToggleMic(false)
                        } else {
                            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            if (granted) onToggleMic(true) else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                ) {
                    Icon(
                        if (micEnabled) Icons.Default.Mic else Icons.Default.MicOff,
                        contentDescription = "Opt-in Microphone",
                        tint = if (micEnabled) Color(0xFF3FB950) else Color.White,
                    )
                }
                IconButton(onClick = onToggleKeepAwake, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(
                        Icons.Default.LightMode,
                        contentDescription = "Keep screen awake",
                        tint = if (keepAwake) Color(0xFFD29922) else Color.White,
                    )
                }
                IconButton(onClick = onScreenshot, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = "Screenshot", tint = Color.White)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity != null) {
                    IconButton(
                        onClick = {
                            runCatching {
                                activity.enterPictureInPictureMode(
                                    PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational(16, 9))
                                        .build(),
                                )
                            }
                        },
                        modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                    ) {
                        Icon(Icons.Default.PictureInPictureAlt, contentDescription = "PiP", tint = Color.White)
                    }
                }
                IconButton(
                    onClick = {
                        landscape = !landscape
                        activity?.requestedOrientation = if (landscape) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    },
                    modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                ) {
                    Icon(Icons.Default.ScreenRotation, contentDescription = "Rotate", tint = Color.White)
                }
                IconButton(onClick = onCopyTunnelCmd, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy Tunnel Cmd", tint = Color.White)
                }
                IconButton(onClick = onRerunSetup, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(Icons.Default.Build, contentDescription = "Re-run setup", tint = Color.White)
                }
                TextButton(onClick = onOpenExternal) { Text("External App", color = Color(0xFF58A6FF)) }
                IconButton(onClick = { showKeysBar = !showKeysBar }, modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp))) {
                    Icon(Icons.Default.Keyboard, contentDescription = "Toggle key bar", tint = Color.White)
                }
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF85149), contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    onClick = onDisconnect,
                ) {
                    Text("Disconnect", maxLines = 1)
                }
            }
        }

        // Main remote desktop surface
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            content()
        }

        // Extra-key bar
        if (showKeysBar && !viewOnly) {
            Surface(color = Color(0xFF161B22)) {
                val keys = listOf(
                    "ESC" to 0xFF1B, "TAB" to 0xFF09, "CTRL" to 0xFFE3, "ALT" to 0xFFE9,
                    "WIN" to 0xFFEB, "SHIFT" to 0xFFE1,
                    "←" to 0xFF51, "↑" to 0xFF52, "↓" to 0xFF54, "→" to 0xFF53,
                    "F1" to 0xFFBE, "F2" to 0xFFBF, "F3" to 0xFFC0, "F4" to 0xFFC1,
                    "F5" to 0xFFC2, "F6" to 0xFFC3, "F7" to 0xFFC4, "F8" to 0xFFC5,
                    "F9" to 0xFFC6, "F10" to 0xFFC7, "F11" to 0xFFC8, "F12" to 0xFFC9,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    keys.forEach { (label, sym) ->
                        OutlinedButton(
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            onClick = {
                                onSendKey(sym, true)
                                onSendKey(sym, false)
                            },
                            modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                        ) {
                            Text(label, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = Color.White)
                        }
                    }
                    OutlinedButton(
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        onClick = onCtrlAltDel,
                        modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                    ) {
                        Text("Ctrl+Alt+Del", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = Color(0xFFF85149))
                    }
                }
            }
        }
    }
}
