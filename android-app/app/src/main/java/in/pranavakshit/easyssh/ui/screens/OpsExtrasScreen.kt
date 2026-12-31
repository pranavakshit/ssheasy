package `in`.pranavakshit.easyssh.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.EnvTag
import `in`.pranavakshit.easyssh.ops.OpsParsers
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.SkeletonBox
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.launch

private data class QuickSnippet(val title: String, val cmd: String)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OpsExtrasScreen(viewModel: MainViewModel, onOpenTerminal: () -> Unit) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val rdpTunnel by viewModel.rdpTunnel.collectAsState()
    val extra = LocalEasySSHColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val sudo = if (activeProfile?.useSudoForOps == true) "sudo -n " else ""

    var xrdpStatus by remember { mutableStateOf("Tap Check to inspect xrdp") }
    var xrdpLoading by remember { mutableStateOf(false) }
    var rdpConnecting by remember { mutableStateOf(false) }
    var powerAction by remember { mutableStateOf<String?>(null) }
    var powerConfirm by remember { mutableStateOf("") }
    var showInstallPreview by remember { mutableStateOf(false) }

    val snippets = remember {
        listOf(
            QuickSnippet("Disk Usage Top 10", "du -sh * 2>/dev/null | sort -hr | head -n 10"),
            QuickSnippet("Docker Summary", "docker ps --format 'table {{.Names}}\\t{{.Status}}'"),
            QuickSnippet("Failed SSH Logins", "grep 'Failed password' /var/log/auth.log | tail -n 20"),
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("XRDP, Snippets & Power", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("XRDP Remote Desktop", style = MaterialTheme.typography.titleMedium)
                        if (xrdpLoading) {
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.75f), height = 14.dp)
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.45f), height = 12.dp)
                        } else {
                            Text(xrdpStatus, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        rdpTunnel?.let { (_, port) ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = extra.success.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, extra.success.copy(alpha = 0.6f)),
                            ) {
                                Text(
                                    "TUNNEL 127.0.0.1:$port -> 127.0.0.1:3389",
                                    color = extra.success,
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                enabled = !xrdpLoading,
                                onClick = {
                                    xrdpLoading = true
                                    scope.launch {
                                        runCatching {
                                            viewModel.sshService.execCommand(
                                                "echo \"INSTALLED=$(command -v xrdp >/dev/null 2>&1 && echo yes || echo no) | ACTIVE=$(systemctl is-active xrdp 2>/dev/null || echo inactive)\"",
                                                8,
                                            )
                                        }.onSuccess { xrdpStatus = it.trim() }
                                            .onFailure { snackbar.showSnackbar(it.message ?: "Check failed") }
                                        xrdpLoading = false
                                    }
                                },
                            ) { Text("Check") }
                            Button(onClick = {
                                scope.launch {
                                    runCatching { viewModel.sshService.execCommand("${sudo}systemctl start xrdp.service", 15) }
                                    snackbar.showSnackbar("Started xrdp.service")
                                }
                            }) { Text("Start") }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { viewModel.sshService.execCommand("${sudo}systemctl stop xrdp.service", 15) }
                                    snackbar.showSnackbar("Stopped xrdp.service")
                                }
                            }) { Text("Stop") }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching { viewModel.sshService.execCommand("${sudo}systemctl restart xrdp.service", 15) }
                                    snackbar.showSnackbar("Restarted xrdp.service")
                                }
                            }) { Text("Restart") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { showInstallPreview = true }) { Text("Preview Install") }
                            Button(
                                enabled = !rdpConnecting,
                                onClick = {
                                    rdpConnecting = true
                                    scope.launch {
                                        runCatching { viewModel.openRdpTunnel() }
                                            .onSuccess { localPort ->
                                                val user = Uri.encode(activeProfile?.username ?: "ubuntu")
                                                val uri = Uri.parse("rdp://full%20address=s:127.0.0.1:$localPort&username=s:$user")
                                                val intent = Intent(Intent.ACTION_VIEW, uri)
                                                runCatching { context.startActivity(intent) }
                                                    .onSuccess {
                                                        snackbar.showSnackbar("SSH tunnel active on 127.0.0.1:$localPort — opening RDP app.")
                                                    }
                                                    .onFailure {
                                                        snackbar.showSnackbar("Tunnel ready on 127.0.0.1:$localPort — install Microsoft Windows App / aFreeRDP to handle rdp:// links.")
                                                    }
                                            }
                                            .onFailure { err ->
                                                snackbar.showSnackbar("Tunnel failed: ${err.message ?: err}")
                                            }
                                        rdpConnecting = false
                                    }
                                },
                            ) { Text(if (rdpConnecting) "Tunneling…" else "Open RDP App (Tunneled)") }
                            if (rdpTunnel != null) {
                                OutlinedButton(onClick = { viewModel.closeRdpTunnel() }) {
                                    Text("Stop Tunnel")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text("Command Snippets", style = MaterialTheme.typography.titleMedium)
            }
            items(snippets) { s ->
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(s.title, fontWeight = FontWeight.SemiBold)
                        Text(s.cmd, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                viewModel.sendRawBytes(s.cmd.toByteArray(Charsets.UTF_8))
                                onOpenTerminal()
                            }) { Text("Insert") }
                            Button(onClick = {
                                viewModel.sendTerminalCommand(s.cmd)
                                onOpenTerminal()
                            }) { Text("Run") }
                        }
                    }
                }
            }

            item {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Power Actions", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { powerAction = "reboot"; powerConfirm = "" }) {
                                Text("Reboot", color = extra.warning)
                            }
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                                onClick = { powerAction = "shutdown"; powerConfirm = "" },
                            ) { Text("Shutdown") }
                        }
                    }
                }
            }
        }
    }

    if (showInstallPreview) {
        AlertDialog(
            onDismissRequest = { showInstallPreview = false },
            title = { Text("Confirm Cross-Distro XRDP Install") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "Runs inside your interactive Terminal PTY so sudo prompts work safely across apt-get / dnf / yum / pacman:",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        OpsParsers.XRDP_INSTALL_PTY_SCRIPT,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            dismissButton = { TextButton(onClick = { showInstallPreview = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    viewModel.sendTerminalCommand(OpsParsers.XRDP_INSTALL_PTY_SCRIPT)
                    showInstallPreview = false
                    onOpenTerminal()
                }) { Text("Run in Terminal") }
            },
        )
    }

    powerAction?.let { act ->
        val needTyped = activeProfile?.envTag == EnvTag.PROD
        val allowed = !needTyped || powerConfirm == activeProfile?.host
        AlertDialog(
            onDismissRequest = { powerAction = null },
            title = { Text("Confirm ${act.uppercase()}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Send $act command to ${activeProfile?.host}?")
                    if (needTyped) {
                        Text("PROD host: type ${activeProfile?.host} to confirm.", color = extra.danger, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = powerConfirm, onValueChange = { powerConfirm = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            dismissButton = { TextButton(onClick = { powerAction = null }) { Text("Cancel") } },
            confirmButton = {
                Button(
                    enabled = allowed,
                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                    onClick = {
                        val flag = if (act == "reboot") "-r" else "-h"
                        scope.launch {
                            runCatching { viewModel.sshService.execCommand("${sudo}shutdown $flag now", 8) }
                            snackbar.showSnackbar("Sent $act command.")
                        }
                        powerAction = null
                    },
                ) { Text("Confirm") }
            },
        )
    }
}
