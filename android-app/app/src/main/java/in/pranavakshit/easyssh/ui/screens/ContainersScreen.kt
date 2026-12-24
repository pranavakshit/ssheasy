package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.ops.ContainerRow
import `in`.pranavakshit.easyssh.ops.OpsParsers
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContainersScreen(viewModel: MainViewModel, onOpenShell: () -> Unit) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var runtime by remember { mutableStateOf("docker") }
    var containers by remember { mutableStateOf(listOf<ContainerRow>()) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var logsModal by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sudo = if (activeProfile?.useSudoForOps == true) "sudo -n " else ""

    suspend fun load() {
        runCatching {
            val rt = viewModel.sshService.execCommand(
                "if command -v docker >/dev/null 2>&1; then echo docker; elif command -v podman >/dev/null 2>&1; then echo podman; else echo none; fi",
                6,
            ).trim()
            runtime = rt
            if (rt == "none") {
                errorMsg = "Neither docker nor podman is installed."
                containers = emptyList()
                return@runCatching
            }
            val raw = viewModel.sshService.execCommand("${sudo}$rt ps -a --format '{{json .}}'", 15)
            if (raw.lowercase().contains("permission denied")) {
                errorMsg = "Permission denied. Enable 'Use sudo -n' in this host profile."
                containers = emptyList()
            } else {
                errorMsg = null
                containers = OpsParsers.parseDockerPs(raw)
            }
        }.onFailure { errorMsg = it.message }
    }

    LaunchedEffect(Unit) { load() }

    fun act(c: ContainerRow, action: String) {
        if (!OpsParsers.validContainerId(c.id)) return
        busyKey = "${c.id}:$action"
        scope.launch {
            runCatching {
                val cmd = if (action == "rm") "${sudo}$runtime rm -f ${OpsParsers.shellQuote(c.id)}"
                else "${sudo}$runtime $action ${OpsParsers.shellQuote(c.id)}"
                viewModel.sshService.execCommand(cmd, 30)
            }.onSuccess {
                snackbar.showSnackbar("${action.uppercase()} sent to ${c.name}")
                load()
            }.onFailure {
                snackbar.showSnackbar(it.message ?: "Action failed")
            }
            busyKey = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Containers", fontWeight = FontWeight.Bold)
                        Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(runtime, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { load() } }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh containers")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            errorMsg?.let {
                Text(it, color = extra.warning, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(14.dp))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(containers, key = { it.id }) { c ->
                    val running = c.state == "running"
                    val stateColor = if (running) extra.success else if (c.state == "paused") extra.warning else extra.danger
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, extra.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(c.name, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold)
                                    Text(c.image, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(c.state.uppercase(), color = stateColor, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            }
                            // Explicit dedicated Start / Stop / Restart buttons on every container
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    enabled = !running && busyKey == null,
                                    colors = ButtonDefaults.buttonColors(containerColor = extra.success),
                                    onClick = { act(c, "start") },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (busyKey == "${c.id}:start") CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    else Text("Start")
                                }
                                Button(
                                    enabled = running && busyKey == null,
                                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                                    onClick = { act(c, "stop") },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (busyKey == "${c.id}:stop") CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    else Text("Stop")
                                }
                                OutlinedButton(
                                    enabled = busyKey == null,
                                    onClick = { act(c, "restart") },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (busyKey == "${c.id}:restart") CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    else Text("Restart")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = {
                                    scope.launch {
                                        runCatching { viewModel.sshService.execCommand("${sudo}$runtime logs --tail 200 ${OpsParsers.shellQuote(c.id)}", 15) }
                                            .onSuccess { logsModal = c.name to it }
                                    }
                                }) { Text("Logs") }
                                TextButton(enabled = running, onClick = {
                                    viewModel.sendTerminalCommand("${sudo}$runtime exec -it ${c.id} /bin/sh || ${sudo}$runtime exec -it ${c.id} /bin/bash")
                                    onOpenShell()
                                }) { Text("Shell") }
                                TextButton(onClick = { act(c, "rm") }) { Text("Remove", color = extra.danger) }
                            }
                        }
                    }
                }
            }
        }
    }

    logsModal?.let { (name, txt) ->
        AlertDialog(
            onDismissRequest = { logsModal = null },
            title = { Text("Logs · $name") },
            text = {
                OutlinedTextField(value = txt, onValueChange = {}, readOnly = true, textStyle = LocalTextStyle.current.copy(fontFamily = MonoFontFamily), modifier = Modifier.fillMaxWidth().height(320.dp))
            },
            confirmButton = { Button(onClick = { logsModal = null }) { Text("Close") } },
        )
    }
}
