package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.EnvTags
import `in`.pranavakshit.easyssh.ops.ContainerRow
import `in`.pranavakshit.easyssh.ops.OpsParsers
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.SkeletonBox
import `in`.pranavakshit.easyssh.ui.components.SkeletonCard
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ContainersScreen(viewModel: MainViewModel, onOpenShell: () -> Unit) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var runtime by remember { mutableStateOf("docker") }
    var containers by remember { mutableStateOf(listOf<ContainerRow>()) }
    var loading by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }

    var selected by remember { mutableStateOf<ContainerRow?>(null) }
    var inlineLogs by remember { mutableStateOf("") }
    var inlineLogsLoading by remember { mutableStateOf(false) }

    var detailTarget by remember { mutableStateOf<ContainerRow?>(null) }
    var logsModal by remember { mutableStateOf<Pair<String, String>?>(null) }
    var logsLoading by remember { mutableStateOf(false) }
    var inspectModal by remember { mutableStateOf<Pair<String, String>?>(null) }
    var inspectLoading by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<ContainerRow?>(null) }
    var removeConfirm by remember { mutableStateOf("") }
    val sudo = if (activeProfile?.useSudoForOps == true) "sudo -n " else ""

    suspend fun loadPreviewLogs(rt: String, c: ContainerRow) {
        selected = c
        inlineLogsLoading = true
        runCatching {
            viewModel.sshService.execCommand("${sudo}$rt logs --tail 60 ${OpsParsers.shellQuote(c.id)}", 12)
        }.onSuccess { inlineLogs = it.ifBlank { "(no logs yet)" } }
            .onFailure { inlineLogs = "Error: ${it.message}" }
        inlineLogsLoading = false
    }

    suspend fun load() {
        loading = true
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
                var list = OpsParsers.parseDockerPs(raw)
                if (list.isNotEmpty()) {
                    runCatching {
                        viewModel.sshService.execCommand("${sudo}$rt stats --no-stream --format '{{json .}}'", 10)
                    }.onSuccess { statsRaw -> list = OpsParsers.mergeDockerStats(list, statsRaw) }
                }
                containers = list
                val first = selected?.let { s -> list.firstOrNull { it.id == s.id } }
                    ?: list.firstOrNull { it.state == "running" }
                    ?: list.firstOrNull()
                if (first != null && selected == null) {
                    loadPreviewLogs(rt, first)
                }
            }
        }.onFailure { errorMsg = it.message }
        loading = false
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

    val filtered = remember(containers, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) containers else containers.filter {
            it.name.lowercase().contains(q) || it.image.lowercase().contains(q) || it.state.contains(q)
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
                Text(it, color = extra.warning, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text("Filter name, image, state…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (loading && containers.isEmpty()) {
                    items(4) { SkeletonCard(lines = 3) }
                } else {
                    items(filtered, key = { it.id }) { c ->
                        val running = c.state == "running"
                        val stateColor = if (running) extra.success else if (c.state == "paused") extra.warning else extra.danger
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (selected?.id == c.id) MaterialTheme.colorScheme.primary else extra.border),
                            modifier = Modifier.fillMaxWidth().clickable {
                                scope.launch { loadPreviewLogs(runtime, c) }
                                detailTarget = c
                            },
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(c.name, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Surface(shape = RoundedCornerShape(999.dp), color = stateColor.copy(alpha = 0.14f)) {
                                                Text(c.state, color = stateColor, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                                            }
                                        }
                                        Text("${c.image}${if (c.ports.isNotBlank()) " · ${c.ports}" else ""}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("CPU ${c.cpuPct ?: "—"}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                        Text("MEM ${c.memUsage?.substringBefore('/')?.trim() ?: "—"}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                    }
                                }

                                // Explicit Start / Stop / Restart + Shell / Logs / Inspect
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
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(enabled = running, onClick = {
                                        viewModel.sendTerminalCommand("${sudo}$runtime exec -it ${c.id} /bin/sh || ${sudo}$runtime exec -it ${c.id} /bin/bash")
                                        onOpenShell()
                                    }) { Text("Shell") }
                                    TextButton(onClick = {
                                        logsLoading = true
                                        logsModal = c.name to ""
                                        scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}$runtime logs --tail 200 ${OpsParsers.shellQuote(c.id)}", 15) }
                                                .onSuccess { logsModal = c.name to it }
                                                .onFailure { logsModal = c.name to "Error: ${it.message}" }
                                            logsLoading = false
                                        }
                                    }) { Text("Logs") }
                                    TextButton(onClick = {
                                        inspectLoading = true
                                        inspectModal = c.name to ""
                                        scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}$runtime inspect ${OpsParsers.shellQuote(c.id)}", 15) }
                                                .onSuccess { inspectModal = c.name to it }
                                                .onFailure { inspectModal = c.name to "Error: ${it.message}" }
                                            inspectLoading = false
                                        }
                                    }) { Text("Inspect") }
                                    TextButton(onClick = { removeTarget = c; removeConfirm = "" }) { Text("Remove", color = extra.danger) }
                                }
                            }
                        }
                    }

                    // Inline Live Logs Preview (Win / 09 bottom card)
                    selected?.let { cur ->
                        item {
                            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                                Column(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Live Logs — ${cur.name}", fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                            Surface(shape = RoundedCornerShape(999.dp), color = extra.success.copy(alpha = 0.14f)) {
                                                Text("FOLLOW ON", color = extra.success, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                            }
                                        }
                                        TextButton(enabled = cur.state == "running", onClick = {
                                            viewModel.sendTerminalCommand("${sudo}$runtime exec -it ${cur.id} /bin/sh || ${sudo}$runtime exec -it ${cur.id} /bin/bash")
                                            onOpenShell()
                                        }) { Text("Shell →") }
                                    }
                                    if (inlineLogsLoading) {
                                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.92f), height = 11.dp)
                                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.76f), height = 11.dp)
                                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.84f), height = 11.dp)
                                    } else {
                                        Text(
                                            inlineLogs.ifBlank { "(no logs yet)" },
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState()),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Container Detail Overlay
    detailTarget?.let { c ->
        val running = c.state == "running"
        AlertDialog(
            onDismissRequest = { detailTarget = null },
            title = { Text("Container · ${c.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ID: ${c.id}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text("Image: ${c.image}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text("Status: ${c.status}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text("Ports: ${c.ports.ifBlank { "—" }}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    Text("CPU / MEM: ${c.cpuPct ?: "—"} / ${c.memUsage ?: "—"}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(enabled = !running, onClick = { act(c, "start"); detailTarget = null }) { Text("Start") }
                        OutlinedButton(enabled = running, onClick = { act(c, "stop"); detailTarget = null }) { Text("Stop") }
                        OutlinedButton(onClick = { act(c, "restart"); detailTarget = null }) { Text("Restart") }
                        OutlinedButton(enabled = running, onClick = {
                            viewModel.sendTerminalCommand("${sudo}$runtime exec -it ${c.id} /bin/sh || ${sudo}$runtime exec -it ${c.id} /bin/bash")
                            detailTarget = null
                            onOpenShell()
                        }) { Text("Exec Shell") }
                    }
                }
            },
            confirmButton = { Button(onClick = { detailTarget = null }) { Text("Close") } },
        )
    }

    logsModal?.let { (name, txt) ->
        AlertDialog(
            onDismissRequest = { logsModal = null },
            title = { Text("Logs · $name") },
            text = {
                if (logsLoading) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.9f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.7f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.84f), height = 12.dp)
                    }
                } else {
                    OutlinedTextField(value = txt, onValueChange = {}, readOnly = true, textStyle = LocalTextStyle.current.copy(fontFamily = MonoFontFamily), modifier = Modifier.fillMaxWidth().height(320.dp))
                }
            },
            confirmButton = { Button(onClick = { logsModal = null }) { Text("Close") } },
        )
    }

    inspectModal?.let { (name, txt) ->
        AlertDialog(
            onDismissRequest = { inspectModal = null },
            title = { Text("Inspect · $name") },
            text = {
                if (inspectLoading) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.85f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.65f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.92f), height = 12.dp)
                    }
                } else {
                    OutlinedTextField(value = txt, onValueChange = {}, readOnly = true, textStyle = LocalTextStyle.current.copy(fontFamily = MonoFontFamily), modifier = Modifier.fillMaxWidth().height(320.dp))
                }
            },
            confirmButton = { Button(onClick = { inspectModal = null }) { Text("Close") } },
        )
    }

    removeTarget?.let { c ->
        val isProd = EnvTags.isProd(activeProfile?.envTag)
        val allowed = !isProd || removeConfirm == activeProfile?.host
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove ${c.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Force remove container ${c.name}?")
                    if (isProd) {
                        Text("PROD host: type ${activeProfile?.host} to confirm.", color = extra.danger, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = removeConfirm, onValueChange = { removeConfirm = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text("Cancel") } },
            confirmButton = {
                Button(
                    enabled = allowed,
                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                    onClick = { act(c, "rm"); removeTarget = null },
                ) { Text("Remove") }
            },
        )
    }
}
