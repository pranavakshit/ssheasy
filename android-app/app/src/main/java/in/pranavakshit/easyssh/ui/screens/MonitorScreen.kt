package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.EnvTag
import `in`.pranavakshit.easyssh.ops.MonitorData
import `in`.pranavakshit.easyssh.ops.OpsParsers
import `in`.pranavakshit.easyssh.ops.PostureInfo
import `in`.pranavakshit.easyssh.ops.ProcRow
import `in`.pranavakshit.easyssh.ops.UnitRow
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun fmtSz(b: Long): String {
    if (b < 1024) return "$b B"
    val u = listOf("KB", "MB", "GB", "TB")
    var n = b / 1024.0
    var i = 0
    while (n >= 1024 && i < u.lastIndex) { n /= 1024; i++ }
    return String.format("%.1f %s", n, u[i])
}

@Composable
private fun MiniSparkline(points: List<Float>, color: Color) {
    Canvas(modifier = Modifier.fillMaxWidth().height(42.dp)) {
        val data = if (points.size >= 2) points else listOf(0f, 0f)
        val path = Path()
        val dx = size.width / (data.size - 1).coerceAtLeast(1)
        data.forEachIndexed { idx, v ->
            val y = size.height - (v.coerceIn(0f, 100f) / 100f) * (size.height - 4f) - 2f
            if (idx == 0) path.moveTo(0f, y) else path.lineTo(idx * dx, y)
        }
        drawPath(path, color = color, style = Stroke(width = 3f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonitorScreen(viewModel: MainViewModel) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var tab by remember { mutableIntStateOf(0) } // 0 Overview, 1 Procs, 2 Systemd, 3 Security
    var pollSecs by remember { mutableIntStateOf(2) }
    var data by remember { mutableStateOf(MonitorData()) }
    var prevCpu by remember { mutableStateOf(0L to 0L) }
    var cpuHist by remember { mutableStateOf(listOf<Float>()) }
    var memHist by remember { mutableStateOf(listOf<Float>()) }
    var procs by remember { mutableStateOf(listOf<ProcRow>()) }
    var units by remember { mutableStateOf(listOf<UnitRow>()) }
    var posture by remember { mutableStateOf(PostureInfo()) }
    var journalText by remember { mutableStateOf<Pair<String, String>?>(null) }

    suspend fun pollOverview() {
        val sep = "===EASYSSH_SEP==="
        val cmd = "grep PRETTY_NAME /etc/os-release 2>/dev/null | head -n1 | cut -d= -f2- | tr -d '\"'; echo '$sep'; uname -r; echo '$sep'; uptime -p 2>/dev/null || uptime; echo '$sep'; cat /proc/stat; echo '$sep'; cat /proc/meminfo; echo '$sep'; df -B1 -P 2>/dev/null"
        runCatching { viewModel.sshService.execCommand(cmd, 10) }.onSuccess { raw ->
            val p = raw.split(sep).map { it.trim() }
            val curr = OpsParsers.parseProcStat(p.getOrElse(3) { "" })
            val dt = (curr.second - prevCpu.second).toFloat()
            val di = (curr.first - prevCpu.first).coerceAtLeast(0L).toFloat()
            val cpuPct = if (prevCpu.second > 0L && dt > 0f) ((dt - di) / dt * 100f).coerceIn(0f, 100f) else 0f
            prevCpu = curr
            val (mu, mt) = OpsParsers.parseMeminfo(p.getOrElse(4) { "" })
            val memPct = if (mt > 0) (mu.toFloat() / mt.toFloat() * 100f) else 0f
            data = MonitorData(p.getOrElse(0) { "" }, p.getOrElse(1) { "" }, p.getOrElse(2) { "" }, cpuPct, mu, mt, OpsParsers.parseDf(p.getOrElse(5) { "" }))
            cpuHist = (cpuHist + cpuPct).takeLast(60)
            memHist = (memHist + memPct).takeLast(60)
        }
    }

    LaunchedEffect(tab, pollSecs) {
        when (tab) {
            0 -> {
                while (true) {
                    pollOverview()
                    if (pollSecs <= 0) break
                    delay(pollSecs * 1000L)
                }
            }
            1 -> runCatching { viewModel.sshService.execCommand("ps aux --sort=-%cpu | head -n 80", 10) }
                .onSuccess { procs = OpsParsers.parsePs(it) }
            2 -> runCatching { viewModel.sshService.execCommand("systemctl list-units --type=service --all --no-pager --no-legend 2>/dev/null", 10) }
                .onSuccess { units = OpsParsers.parseUnits(it) }
            3 -> runCatching {
                viewModel.sshService.execCommand(
                    "echo \"PERMIT_ROOT=$(grep -iE '^\\s*PermitRootLogin\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print $2}')\"; " +
                        "echo \"PASS_AUTH=$(grep -iE '^\\s*PasswordAuthentication\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print $2}')\"; " +
                        "echo \"UFW=$( (ufw status 2>/dev/null | head -n1) || echo 'unavailable')\"; " +
                        "echo \"FAIL2BAN=$( (systemctl is-active fail2ban 2>/dev/null) || echo 'inactive')\"; " +
                        "echo \"UPDATES=$( (apt list --upgradable 2>/dev/null | tail -n +2 | grep -ci security) || echo 0)\"; " +
                        "echo \"FAILED_LOGINS=$( (grep -c 'Failed password' /var/log/auth.log 2>/dev/null) || echo 0)\"",
                    12,
                )
            }.onSuccess { posture = OpsParsers.parsePosture(it) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Monitor", fontWeight = FontWeight.Bold)
                        activeProfile?.let { EnvTagBadge(it.envTag) }
                    }
                },
                actions = {
                    TextButton(onClick = { pollSecs = when (pollSecs) { 2 -> 5; 5 -> 10; 10 -> 0; else -> 2 } }) {
                        Text(if (pollSecs == 0) "Paused" else "${pollSecs}s")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf("Stats", "Procs", "Systemd", "Security").forEachIndexed { idx, lbl ->
                    Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(lbl) })
                }
            }

            when (tab) {
                0 -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                            Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(data.osName.ifEmpty { "Collecting host info..." }, style = MaterialTheme.typography.titleMedium)
                                Text("Kernel ${data.kernel} · ${data.uptime}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    item {
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("CPU", style = MaterialTheme.typography.titleMedium)
                                    Text(String.format("%.1f%%", data.cpuPct), fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold)
                                }
                                MiniSparkline(cpuHist, MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    item {
                        val mp = if (data.memTotal > 0) data.memUsed.toFloat() / data.memTotal.toFloat() * 100f else 0f
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Memory", style = MaterialTheme.typography.titleMedium)
                                    Text("${fmtSz(data.memUsed)} / ${fmtSz(data.memTotal)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                }
                                MiniSparkline(memHist, extra.purple)
                                LinearProgressIndicator(progress = { (mp / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    items(data.disks) { d ->
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(d.mount, fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold)
                                    Text("${fmtSz(d.used)} / ${fmtSz(d.total)} (${d.pct.toInt()}%)", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                }
                                LinearProgressIndicator(
                                    progress = { (d.pct / 100f).coerceIn(0f, 1f) },
                                    color = if (d.pct >= 85f) extra.danger else if (d.pct >= 65f) extra.warning else extra.success,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
                1 -> LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(procs, key = { it.pid }) { p ->
                        val sudo = if (activeProfile?.useSudoForOps == true) "sudo -n " else ""
                        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                            Row(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("PID ${p.pid} · ${p.user} · CPU ${p.cpu}% MEM ${p.mem}%", style = MaterialTheme.typography.labelMedium, fontFamily = MonoFontFamily)
                                    Text(p.cmd, maxLines = 1, style = MaterialTheme.typography.bodySmall, fontFamily = MonoFontFamily)
                                }
                                IconButton(
                                    enabled = p.pid > 1 && activeProfile?.envTag != EnvTag.PROD,
                                    onClick = {
                                        scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}kill -TERM ${p.pid}", 8) }
                                                .onSuccess { snackbar.showSnackbar("Sent SIGTERM to ${p.pid}") }
                                                .onFailure { snackbar.showSnackbar(it.message ?: "Kill failed") }
                                        }
                                    },
                                ) { Icon(Icons.Default.StopCircle, contentDescription = "SIGTERM") }
                            }
                        }
                    }
                }
                2 -> LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(units, key = { it.unit }) { u ->
                        val sudo = if (activeProfile?.useSudoForOps == true) "sudo -n " else ""
                        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(u.unit, fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold)
                                    Text("${u.active}/${u.sub}", style = MaterialTheme.typography.labelSmall, color = if (u.active == "active") extra.success else extra.warning)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(onClick = {
                                        if (OpsParsers.validUnit(u.unit)) scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}systemctl start ${OpsParsers.shellQuote(u.unit)}", 15) }
                                            snackbar.showSnackbar("Started ${u.unit}")
                                        }
                                    }) { Text("Start") }
                                    OutlinedButton(onClick = {
                                        if (OpsParsers.validUnit(u.unit)) scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}systemctl stop ${OpsParsers.shellQuote(u.unit)}", 15) }
                                            snackbar.showSnackbar("Stopped ${u.unit}")
                                        }
                                    }) { Text("Stop") }
                                    OutlinedButton(onClick = {
                                        if (OpsParsers.validUnit(u.unit)) scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}systemctl restart ${OpsParsers.shellQuote(u.unit)}", 15) }
                                            snackbar.showSnackbar("Restarted ${u.unit}")
                                        }
                                    }) { Text("Restart") }
                                    TextButton(onClick = {
                                        if (OpsParsers.validUnit(u.unit)) scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}journalctl -u ${OpsParsers.shellQuote(u.unit)} -n 100 --no-pager", 12) }
                                                .onSuccess { journalText = u.unit to it }
                                        }
                                    }) { Text("Logs") }
                                }
                            }
                        }
                    }
                }
                else -> Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                        Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("SSH & Host Security Posture (Read-Only)", style = MaterialTheme.typography.titleMedium)
                            Text("PermitRootLogin: ${posture.permitRoot}", fontFamily = MonoFontFamily)
                            Text("PasswordAuthentication: ${posture.passAuth}", fontFamily = MonoFontFamily)
                            Text("UFW: ${posture.ufw}", fontFamily = MonoFontFamily)
                            Text("fail2ban: ${posture.fail2ban}", fontFamily = MonoFontFamily)
                            Text("Pending apt security updates: ${posture.updates}", fontFamily = MonoFontFamily)
                            Text("Recent failed SSH logins: ${posture.failedLogins}", fontFamily = MonoFontFamily)
                        }
                    }
                }
            }
        }
    }

    journalText?.let { (unit, txt) ->
        AlertDialog(
            onDismissRequest = { journalText = null },
            title = { Text("journalctl · $unit") },
            text = {
                OutlinedTextField(value = txt, onValueChange = {}, readOnly = true, textStyle = LocalTextStyle.current.copy(fontFamily = MonoFontFamily), modifier = Modifier.fillMaxWidth().height(320.dp))
            },
            confirmButton = { Button(onClick = { journalText = null }) { Text("Close") } },
        )
    }
}
