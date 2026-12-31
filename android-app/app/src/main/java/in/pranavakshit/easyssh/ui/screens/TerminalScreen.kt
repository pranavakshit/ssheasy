package `in`.pranavakshit.easyssh.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import kotlin.math.floor
import kotlin.math.max

/** Resolves a [TerminalBuffer] cell color index to a Compose [Color]. */
private fun resolveTermColor(code: Int, palette: List<Color>, defaultColor: Color): Color {
    if (code < 0) return defaultColor
    if (code >= 0x1000000) {
        val r = (code shr 16) and 0xFF
        val g = (code shr 8) and 0xFF
        val b = code and 0xFF
        return Color(r, g, b)
    }
    if (code < 16) return palette.getOrElse(code) { defaultColor }
    if (code < 232) {
        val idx = code - 16
        val levels = intArrayOf(0, 95, 135, 175, 215, 255)
        val r = levels[idx / 36]
        val g = levels[(idx % 36) / 6]
        val b = levels[idx % 6]
        return Color(r, g, b)
    }
    val gray = (code - 232) * 10 + 8
    return Color(gray, gray, gray)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(viewModel: MainViewModel, onDisconnect: () -> Unit) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val exitReason by viewModel.exitReason.collectAsState()
    val isReconnecting by viewModel.isReconnecting.collectAsState()
    val reconnectAttempt by viewModel.reconnectAttempt.collectAsState()
    val reconnectNextInSecs by viewModel.reconnectNextInSecs.collectAsState()
    val reconnectExhausted by viewModel.reconnectExhausted.collectAsState()
    val rttMs by viewModel.rttMs.collectAsState()
    val version by viewModel.terminalVersion.collectAsState()
    val prefs by viewModel.preferences.collectAsState()
    val extra = LocalEasySSHColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val activity = context as? android.app.Activity

    DisposableEffect(prefs.keepScreenAwakeTerminal) {
        if (prefs.keepScreenAwakeTerminal) {
            activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    var fontSp by remember { mutableFloatStateOf(12f) }
    var ctrlSticky by remember { mutableStateOf(false) }
    var altSticky by remember { mutableStateOf(false) }
    var imeSeed by remember { mutableStateOf(" ") }
    var copiedToast by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    val textPaint = remember(fontSp, density) {
        Paint().apply {
            isAntiAlias = true
            typeface = Typeface.MONOSPACE
            textSize = with(density) { fontSp.sp.toPx() }
        }
    }
    val cellW = remember(textPaint) { max(6f, textPaint.measureText("M")) }
    val cellH = remember(textPaint) {
        val fm = textPaint.fontMetrics
        max(12f, fm.descent - fm.ascent + 2f)
    }
    val baselineOffset = remember(textPaint) { -textPaint.fontMetrics.ascent + 1f }

    fun sendBytesWithMods(raw: ByteArray) {
        viewModel.bumpRemoteActivity()
        if (raw.size == 1 && (ctrlSticky || altSticky)) {
            var b = raw[0].toInt() and 0xFF
            if (ctrlSticky && b in 64..127) {
                b = b and 0x1F
            }
            val payload = if (altSticky) byteArrayOf(0x1B, b.toByte()) else byteArrayOf(b.toByte())
            viewModel.sendRawBytes(payload)
            ctrlSticky = false
            altSticky = false
        } else {
            viewModel.sendRawBytes(raw)
        }
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(activeProfile?.name ?: "Terminal", maxLines = 1)
                        activeProfile?.let { EnvTagBadge(it.envTag, prefs.customEnvTags) }
                        if (isConnected) {
                            rttMs?.let {
                                Text(
                                    "${it}ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else if (isReconnecting) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = extra.warning.copy(alpha = 0.18f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, extra.warning.copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    text = if ((reconnectNextInSecs ?: 0) > 0) "Reconnecting (${reconnectNextInSecs}s)" else "Reconnecting…",
                                    color = extra.warning,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = extra.danger.copy(alpha = 0.18f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, extra.danger.copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    text = "Disconnected",
                                    color = extra.danger,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("EasySSH Terminal", viewModel.terminalBuffer.snapshotVisibleText()))
                        copiedToast = true
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy visible screen")
                    }
                    Button(
                        onClick = onDisconnect,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = extra.danger,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.padding(end = 6.dp),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .background(extra.terminalBg),
        ) {
            // Hidden direct IME bridge streaming character-by-character (Tab, Backspace, Enter, letters)
            if (!isConnected) {
                Surface(
                    color = if (isReconnecting) extra.warning.copy(alpha = 0.16f) else extra.danger.copy(alpha = 0.16f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val headline = if (isReconnecting) "Reconnecting" else "Disconnected"
                        val suffix = when {
                            isReconnecting && reconnectAttempt > 0 && (reconnectNextInSecs ?: 0) > 0 ->
                                " (attempt $reconnectAttempt/6 in ${reconnectNextInSecs}s)"
                            isReconnecting && reconnectAttempt > 0 ->
                                " (attempt $reconnectAttempt/6…)"
                            reconnectExhausted ->
                                " (auto-reconnect stopped after 6 attempts)"
                            else -> ""
                        }
                        val detail = exitReason?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
                        Text(
                            text = "$headline$detail$suffix",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isReconnecting) extra.warning else extra.danger,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (isReconnecting) {
                                OutlinedButton(
                                    onClick = { viewModel.cancelReconnect() },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                ) { Text("Cancel", style = MaterialTheme.typography.labelSmall) }
                            }
                            Button(
                                onClick = { viewModel.reconnectNow() },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) { Text("Reconnect Now", style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
            BasicTextField(
                value = imeSeed,
                onValueChange = { next ->
                    when {
                        next.isEmpty() -> viewModel.sendRawBytes(byteArrayOf(0x7F))
                        next.length > imeSeed.length -> {
                            val added = next.substring(imeSeed.length)
                            for (ch in added) {
                                when (ch) {
                                    '\n' -> viewModel.sendRawBytes(byteArrayOf('\r'.code.toByte()))
                                    else -> sendBytesWithMods(ch.toString().toByteArray(Charsets.UTF_8))
                                }
                            }
                        }
                        else -> viewModel.sendRawBytes(byteArrayOf(0x7F))
                    }
                    imeSeed = " "
                },
                cursorBrush = SolidColor(Color.Transparent),
                modifier = Modifier
                    .size(1.dp)
                    .focusRequester(focusRequester),
            )

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clickable { runCatching { focusRequester.requestFocus() } }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) {
                                fontSp = (fontSp * zoom).coerceIn(8f, 22f)
                            }
                        }
                    },
            ) {
                val cols = max(20, floor(constraints.maxWidth / cellW).toInt())
                val rows = max(6, floor(constraints.maxHeight / cellH).toInt())

                LaunchedEffect(cols, rows) {
                    viewModel.resizeTerminal(cols, rows)
                }

                // Read version tick to redraw Canvas smoothly on incoming SSH output
                val _tick = version
                val cursorColor = MaterialTheme.colorScheme.primary
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(color = extra.terminalBg)
                    val buf = viewModel.terminalBuffer
                    synchronized(buf.lock) {
                        val grid = buf.activeGrid()
                        val drawRows = minOf(rows, buf.rows)
                        val drawCols = minOf(cols, buf.cols)
                        val nativeCanvas = drawContext.canvas.nativeCanvas

                        for (y in 0 until drawRows) {
                            val py = y * cellH
                            val rowCells = grid[y]
                            for (x in 0 until drawCols) {
                                val cell = rowCells[x]
                                val isCursor = buf.cursorVisible && y == buf.cursorY && x == buf.cursorX
                                var fg = resolveTermColor(cell.fg, extra.ansiPalette, extra.terminalFg)
                                var bg = resolveTermColor(cell.bg, extra.ansiPalette, extra.terminalBg)
                                if (cell.inverse || isCursor) {
                                    val tmp = fg
                                    fg = bg
                                    bg = if (isCursor) cursorColor else tmp
                                }
                                if (bg != extra.terminalBg) {
                                    drawRect(
                                        color = bg,
                                        topLeft = Offset(x * cellW, py),
                                        size = Size(cellW + 0.5f, cellH + 0.5f),
                                    )
                                }
                                if (cell.ch != ' ') {
                                    textPaint.color = fg.copy(alpha = if (cell.dim) 0.65f else 1f).toArgb()
                                    textPaint.isFakeBoldText = cell.bold
                                    textPaint.isUnderlineText = cell.underline
                                    nativeCanvas.drawText(
                                        cell.ch.toString(),
                                        x * cellW,
                                        py + baselineOffset,
                                        textPaint,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (copiedToast) {
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(1500)
                    copiedToast = false
                }
                Text(
                    "Copied visible terminal buffer to clipboard",
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            // Touch Extra-Key Accessory Bar (sticky CTRL/ALT + arrows + shell symbols)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtraKey("ESC") { viewModel.sendRawBytes(byteArrayOf(0x1B)) }
                ExtraKey("TAB") { viewModel.sendRawBytes(byteArrayOf(0x09)) }
                ExtraKey("CTRL", active = ctrlSticky) { ctrlSticky = !ctrlSticky }
                ExtraKey("ALT", active = altSticky) { altSticky = !altSticky }
                ExtraKey("↑") { viewModel.sendRawBytes("\u001B[A".toByteArray()) }
                ExtraKey("↓") { viewModel.sendRawBytes("\u001B[B".toByteArray()) }
                ExtraKey("←") { viewModel.sendRawBytes("\u001B[D".toByteArray()) }
                ExtraKey("→") { viewModel.sendRawBytes("\u001B[C".toByteArray()) }
                ExtraKey("|") { sendBytesWithMods("|".toByteArray()) }
                ExtraKey("/") { sendBytesWithMods("/".toByteArray()) }
                ExtraKey("-") { sendBytesWithMods("-".toByteArray()) }
                ExtraKey("~") { sendBytesWithMods("~".toByteArray()) }
                ExtraKey("^C") { viewModel.sendRawBytes(byteArrayOf(0x03)) }
                ExtraKey("^D") { viewModel.sendRawBytes(byteArrayOf(0x04)) }
            }
        }
    }
}

@Composable
private fun ExtraKey(label: String, active: Boolean = false, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
        )
    }
}
