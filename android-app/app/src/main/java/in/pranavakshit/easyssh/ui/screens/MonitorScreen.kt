package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.EnvTags
import `in`.pranavakshit.easyssh.ops.*
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.SkeletonBox
import `in`.pranavakshit.easyssh.ui.components.SkeletonCard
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

private fun fmtRate(bps: Double): String {
    if (bps < 1024.0) return String.format("%.0f B/s", bps)
    val u = listOf("KB/s", "MB/s", "GB/s")
    var n = bps / 1024.0
    var i = 0
    while (n >= 1024.0 && i < u.lastIndex) { n /= 1024.0; i++ }
    return String.format("%.1f %s", n, u[i])
}

private sealed interface MonitorDetail {
    data object System : MonitorDetail
    data object Uptime : MonitorDetail
    data object Users : MonitorDetail
    data object Gpu : MonitorDetail
    data object Cpu : MonitorDetail
    data object Memory : MonitorDetail
    data class Disks(val focus: DiskRow? = null) : MonitorDetail
    data class Network(val focusIface: String? = null, val focusPort: PortRow? = null) : MonitorDetail
    data class Process(val proc: ProcRow) : MonitorDetail
    data class Service(val unit: UnitRow) : MonitorDetail
    data object Security : MonitorDetail
}

@Composable
private fun MiniSparkline(points: List<Float>, color: Color, modifier: Modifier = Modifier.fillMaxWidth().height(48.dp)) {
    Canvas(modifier = modifier) {
        val data = if (points.size >= 2) points else listOf(0f, 0f)
        val path = Path()
        val dx = size.width / (data.size - 1).coerceAtLeast(1)
        data.forEachIndexed { idx, v ->
            val y = size.height - (v.coerceIn(0f, 100f) / 100f) * (size.height - 6f) - 3f
            if (idx == 0) path.moveTo(0f, y) else path.lineTo(idx * dx, y)
        }
        drawPath(path, color = color, style = Stroke(width = 3.5f))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MonitorScreen(viewModel: MainViewModel) {
    val activeProfile by viewModel.activeProfile.collectAsState()
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val sudo = if (activeProfile?.useSudoForOps == true) "sudo -n " else ""

    var tab by remember { mutableIntStateOf(0) } // 0 Overview, 1 Procs & Systemd, 2 Security
    var pollSecs by remember { mutableIntStateOf(2) }
    var overviewLoaded by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf(MonitorData()) }
    var prevCpuMap by remember { mutableStateOf<Map<String, Pair<Long, Long>>>(emptyMap()) }
    var prevNetMap by remember { mutableStateOf<Map<String, Pair<Long, Long>>>(emptyMap()) }
    var lastNetMs by remember { mutableLongStateOf(0L) }
    var cpuHist by remember { mutableStateOf(listOf<Float>()) }
    var memHist by remember { mutableStateOf(listOf<Float>()) }

    var procsLoading by remember { mutableStateOf(false) }
    var unitsLoading by remember { mutableStateOf(false) }
    var securityLoading by remember { mutableStateOf(false) }
    var procs by remember { mutableStateOf(listOf<ProcRow>()) }
    var procFilter by remember { mutableStateOf("") }
    var units by remember { mutableStateOf(listOf<UnitRow>()) }
    var unitFilter by remember { mutableStateOf("all") } // all | active | failed
    var selectedUnit by remember { mutableStateOf<String?>(null) }
    var journalLoading by remember { mutableStateOf(false) }
    var inlineJournal by remember { mutableStateOf("") }
    var posture by remember { mutableStateOf(PostureInfo()) }

    var detail by remember { mutableStateOf<MonitorDetail?>(null) }
    var killTarget by remember { mutableStateOf<Pair<ProcRow, String>?>(null) }
    var killConfirm by remember { mutableStateOf("") }
    var netSearch by remember { mutableStateOf("") }
    var portSearch by remember { mutableStateOf("") }

    suspend fun loadJournal(unitName: String) {
        selectedUnit = unitName
        journalLoading = true
        runCatching {
            viewModel.sshService.execCommand("${sudo}journalctl -u ${OpsParsers.shellQuote(unitName)} -n 100 --no-pager", 12)
        }.onSuccess {
            inlineJournal = it.ifBlank { "(no journal entries)" }
        }.onFailure {
            inlineJournal = "Failed loading journal: ${it.message}"
        }
        journalLoading = false
    }

    suspend fun pollOverview() {
        val sep = "===EASYSSH_SEP==="
        val cmd = listOf(
            "grep PRETTY_NAME /etc/os-release 2>/dev/null | head -n1 | cut -d= -f2- | tr -d '\"'",
            "uname -r",
            "uptime -p 2>/dev/null || uptime",
            "who 2>/dev/null | wc -l",
            "cat /proc/stat",
            "cat /proc/loadavg",
            "cat /proc/meminfo",
            "df -B1 -P 2>/dev/null",
            "cat /proc/net/dev",
            "(ss -tulpn 2>/dev/null || netstat -tulpn 2>/dev/null)",
            "(command -v nvidia-smi >/dev/null 2>&1 && nvidia-smi --query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu,power.draw --format=csv,noheader,nounits 2>/dev/null || true)",
            "uname -m 2>/dev/null || true",
            "who 2>/dev/null | awk '{print $1 \" (\" $2 \")\"}' | paste -sd ', ' - || true",
        ).joinToString("; echo '$sep'; ")

        runCatching { viewModel.sshService.execCommand(cmd, 12) }.onSuccess { raw ->
            val p = raw.split(sep).map { it.trim() }
            val currCpu = OpsParsers.parseAllProcStat(p.getOrElse(4) { "" })
            val (cpuPct, cores) = if (prevCpuMap.isNotEmpty()) OpsParsers.computeCpuWithCores(prevCpuMap, currCpu) else (0f to emptyList())
            prevCpuMap = currCpu
            val loadAvg = OpsParsers.parseLoadAvg(p.getOrElse(5) { "" })
            val memDetail = OpsParsers.parseMemDetail(p.getOrElse(6) { "" })
            val disks = OpsParsers.parseDf(p.getOrElse(7) { "" })
            val nowMs = System.currentTimeMillis()
            val elapsed = if (lastNetMs > 0L) ((nowMs - lastNetMs) / 1000.0).coerceAtLeast(0.05) else 1.0
            val (netList, currNet) = OpsParsers.parseProcNetDev(p.getOrElse(8) { "" }, prevNetMap, elapsed)
            prevNetMap = currNet
            lastNetMs = nowMs
            val ports = OpsParsers.parseSsTulpn(p.getOrElse(9) { "" })
            val gpus = OpsParsers.parseNvidiaSmi(p.getOrElse(10) { "" })
            val memPct = if (memDetail.total > 0) memDetail.used.toFloat() / memDetail.total.toFloat() * 100f else 0f

            data = MonitorData(
                osName = p.getOrElse(0) { "" },
                kernel = p.getOrElse(1) { "" },
                uptime = p.getOrElse(2) { "" },
                usersCount = p.getOrElse(3) { "0" }.toIntOrNull() ?: 0,
                loadAvg = loadAvg,
                cpuPct = cpuPct,
                perCorePct = cores,
                memUsed = memDetail.used,
                memTotal = memDetail.total,
                memDetail = memDetail,
                disks = disks,
                net = netList,
                ports = ports,
                gpus = gpus,
                arch = p.getOrElse(11) { "" },
                usersDetail = p.getOrElse(12) { "" },
            )
            overviewLoaded = true
            cpuHist = (cpuHist + cpuPct).takeLast(60)
            memHist = (memHist + memPct).takeLast(60)
        }
    }

    suspend fun loadProcsAndUnits() {
        procsLoading = true
        unitsLoading = true
        runCatching { viewModel.sshService.execCommand("ps aux --sort=-%cpu | head -n 100", 10) }
            .onSuccess { procs = OpsParsers.parsePs(it) }
        procsLoading = false

        runCatching { viewModel.sshService.execCommand("systemctl list-units --type=service --all --no-pager --no-legend 2>/dev/null", 12) }
            .onSuccess { list ->
                units = OpsParsers.parseUnits(list)
                val target = selectedUnit?.takeIf { s -> units.any { it.unit == s } }
                    ?: units.firstOrNull { it.active == "failed" }?.unit
                    ?: units.firstOrNull()?.unit
                if (target != null) loadJournal(target)
            }
        unitsLoading = false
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
            1 -> loadProcsAndUnits()
            else -> {
                securityLoading = true
                runCatching {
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
                securityLoading = false
            }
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
                        Text(if (pollSecs == 0) "Paused" else "${pollSecs}s Live")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            when (tab) {
                                0 -> pollOverview()
                                1 -> loadProcsAndUnits()
                                else -> {}
                            }
                        }
                    }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf("Overview", "Procs & Systemd", "Security").forEachIndexed { idx, lbl ->
                    Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(lbl) })
                }
            }

            when (tab) {
                0 -> if (!overviewLoaded) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SkeletonCard(lines = 2, modifier = Modifier.weight(1f))
                            SkeletonCard(lines = 2, modifier = Modifier.weight(1f))
                        } }
                        item { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            SkeletonCard(lines = 2, modifier = Modifier.weight(1f))
                            SkeletonCard(lines = 2, modifier = Modifier.weight(1f))
                        } }
                        item { SkeletonCard(lines = 3) }
                        item { SkeletonCard(lines = 3) }
                        item { SkeletonCard(lines = 4) }
                    }
                } else {
                    val totalRx = data.net.sumOf { it.rxRateBps }
                    val totalTx = data.net.sumOf { it.txRateBps }
                    val activeGpu = data.gpus.firstOrNull()
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Top 2x2 KPI Strip (SYSTEM, UPTIME, LOGGED USERS, GPU) matching Win / 07
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, extra.border),
                                    modifier = Modifier.weight(1f).clickable { detail = MonitorDetail.System },
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("SYSTEM", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(data.osName.ifEmpty { "Linux" }, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${data.kernel} ${data.arch.uppercase()}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, extra.border),
                                    modifier = Modifier.weight(1f).clickable { detail = MonitorDetail.Uptime },
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("UPTIME", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(data.uptime.removePrefix("up ").ifEmpty { "—" }, fontWeight = FontWeight.Bold, color = extra.success, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(String.format("Load %.2f/%.2f/%.2f", data.loadAvg.first, data.loadAvg.second, data.loadAvg.third), fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                            }
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, extra.border),
                                    modifier = Modifier.weight(1f).clickable { detail = MonitorDetail.Users },
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("LOGGED USERS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("${data.usersCount} session(s)", fontWeight = FontWeight.Bold, maxLines = 1)
                                        Text(data.usersDetail.ifEmpty { "Active TTY sessions" }, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, extra.border),
                                    modifier = Modifier.weight(1f).clickable { detail = MonitorDetail.Gpu },
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("GPU (AUTO)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            if (activeGpu != null) "${activeGpu.utilPct.toInt()}% · ${activeGpu.tempC}°C" else "Not Detected",
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                        )
                                        Text(
                                            activeGpu?.name ?: "Checks nvidia-smi",
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }

                        // CPU Utilization Card (Tap to expand)
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, extra.border),
                                modifier = Modifier.fillMaxWidth().clickable { detail = MonitorDetail.Cpu },
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("CPU Utilization (${data.perCorePct.size.coerceAtLeast(1)} vCPU)", style = MaterialTheme.typography.titleMedium)
                                        Text(String.format("%.1f%%", data.cpuPct), fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                    MiniSparkline(cpuHist, MaterialTheme.colorScheme.primary)
                                    if (data.perCorePct.isNotEmpty()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            data.perCorePct.take(4).forEachIndexed { i, pct ->
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                        Text("C$i", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                                        Text("${pct.toInt()}%", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                                    }
                                                    LinearProgressIndicator(progress = { (pct / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Memory & Swap Card (Tap to expand)
                        item {
                            val mp = if (data.memTotal > 0) data.memUsed.toFloat() / data.memTotal.toFloat() * 100f else 0f
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, extra.border),
                                modifier = Modifier.fillMaxWidth().clickable { detail = MonitorDetail.Memory },
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("Memory & Swap (${fmtSz(data.memTotal)})", style = MaterialTheme.typography.titleMedium)
                                        Text("${fmtSz(data.memUsed)} / ${mp.toInt()}%", fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, color = extra.success)
                                    }
                                    MiniSparkline(memHist, extra.success)
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Used ${fmtSz(data.memDetail.used)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = extra.success)
                                        Text("Cached ${fmtSz(data.memDetail.cached)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        Text("Free ${fmtSz(data.memDetail.available)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                        Text("Swap ${fmtSz(data.memDetail.swapUsed)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }

                        // Bounded Scrollable Disk Mounts Card (Tap header/row to expand)
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, extra.border),
                                modifier = Modifier.fillMaxWidth().clickable { detail = MonitorDetail.Disks() },
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Disk & Storage Mounts (${data.disks.size})", style = MaterialTheme.typography.titleMedium)
                                        Text("Tap to expand", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Column(
                                        modifier = Modifier.heightIn(max = 175.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        data.disks.forEach { d ->
                                            Column(
                                                modifier = Modifier.fillMaxWidth().clickable { detail = MonitorDetail.Disks(d) },
                                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Text(d.mount, fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                                    Text("${fmtSz(d.used)} / ${fmtSz(d.total)} (${d.pct.toInt()}%)", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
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
                            }
                        }

                        // Bounded Scrollable Network RX/TX & Listening Ports Card (Android 1:1 parity!)
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, extra.border),
                                modifier = Modifier.fillMaxWidth().clickable { detail = MonitorDetail.Network() },
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("Network & Ports (${data.ports.size})", style = MaterialTheme.typography.titleMedium)
                                        Text("↓ ${fmtRate(totalRx)} · ↑ ${fmtRate(totalTx)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (data.net.isNotEmpty()) {
                                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            data.net.take(5).forEach { iface ->
                                                AssistChip(
                                                    onClick = { detail = MonitorDetail.Network(focusIface = iface.name) },
                                                    label = {
                                                        Text("${iface.name} ↓${fmtRate(iface.rxRateBps)} ↑${fmtRate(iface.txRateBps)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                    Column(
                                        modifier = Modifier.heightIn(max = 190.dp).verticalScroll(rememberScrollState()),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        data.ports.forEach { pt ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { detail = MonitorDetail.Network(focusPort = pt) }
                                                    .padding(vertical = 4.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                                                    Text(pt.proto, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                                    Text(":${pt.port}", fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                                    Text(pt.process.ifEmpty { "—" }, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                Text(pt.localAddr, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Tab 1: Processes & Systemd + Inline journalctl (Win / 08)
                1 -> {
                    val filteredProcs = remember(procs, procFilter) {
                        val q = procFilter.trim().lowercase()
                        if (q.isEmpty()) procs else procs.filter {
                            it.cmd.lowercase().contains(q) || it.user.lowercase().contains(q) || it.pid.toString().contains(q)
                        }
                    }
                    val filteredUnits = remember(units, unitFilter) {
                        when (unitFilter) {
                            "active" -> units.filter { it.active == "active" }
                            "failed" -> units.filter { it.active == "failed" }
                            else -> units
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            OutlinedTextField(
                                value = procFilter,
                                onValueChange = { procFilter = it },
                                placeholder = { Text("Filter processes (pid/user/cmd)…") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        item {
                            Text("Processes (${filteredProcs.size})", style = MaterialTheme.typography.titleMedium)
                        }
                        if (procsLoading && procs.isEmpty()) {
                            items(4) { SkeletonCard(lines = 2) }
                        } else {
                            item {
                                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()).padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        filteredProcs.forEach { p ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { detail = MonitorDetail.Process(p) }
                                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text("PID ${p.pid} · ${p.user} · CPU ${p.cpu}% MEM ${p.mem}%", style = MaterialTheme.typography.labelMedium, fontFamily = MonoFontFamily)
                                                    Text(p.cmd, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontFamily = MonoFontFamily)
                                                }
                                                TextButton(
                                                    enabled = p.pid > 1,
                                                    onClick = { killTarget = p to "SIGTERM"; killConfirm = "" },
                                                ) { Text("TERM", color = extra.warning) }
                                                TextButton(
                                                    enabled = p.pid > 1,
                                                    onClick = { killTarget = p to "SIGKILL"; killConfirm = "" },
                                                ) { Text("KILL", color = extra.danger) }
                                            }
                                            HorizontalDivider(color = extra.border.copy(alpha = 0.3f))
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Systemd Services (${filteredUnits.size})", style = MaterialTheme.typography.titleMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("all", "active", "failed").forEach { st ->
                                        FilterChip(selected = unitFilter == st, onClick = { unitFilter = st }, label = { Text(st) })
                                    }
                                }
                            }
                        }
                        if (unitsLoading && units.isEmpty()) {
                            items(3) { SkeletonCard(lines = 2) }
                        } else {
                            item {
                                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        filteredUnits.forEach { u ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        scope.launch { loadJournal(u.unit) }
                                                        detail = MonitorDetail.Service(u)
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(u.unit, fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    u.active,
                                                    color = if (u.active == "active") extra.success else if (u.active == "failed") extra.danger else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(end = 6.dp),
                                                )
                                                IconButton(onClick = {
                                                    if (OpsParsers.validUnit(u.unit)) scope.launch {
                                                        runCatching { viewModel.sshService.execCommand("${sudo}systemctl restart ${OpsParsers.shellQuote(u.unit)}", 15) }
                                                        snackbar.showSnackbar("Restarted ${u.unit}")
                                                        loadProcsAndUnits()
                                                    }
                                                }) { Icon(Icons.Default.Refresh, contentDescription = "Restart ${u.unit}", modifier = Modifier.size(18.dp)) }
                                            }
                                            HorizontalDivider(color = extra.border.copy(alpha = 0.3f))
                                        }
                                    }
                                }
                            }
                        }

                        // Inline journalctl pane (Win / 08 bottom right)
                        item {
                            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                                Column(modifier = Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "journalctl -u ${selectedUnit ?: "select-unit"} -n 100",
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    if (journalLoading) {
                                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.9f), height = 11.dp)
                                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.75f), height = 11.dp)
                                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.84f), height = 11.dp)
                                    } else {
                                        Text(
                                            inlineJournal.ifBlank { "Tap any unit above to load its journal entries." },
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Tab 2: Security Posture
                else -> Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (securityLoading) {
                        SkeletonCard(lines = 5)
                    } else {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, extra.border),
                            modifier = Modifier.fillMaxWidth().clickable { detail = MonitorDetail.Security },
                        ) {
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
    }

    // Centered Tap-to-Expand Detail Overlay
    detail?.let { d ->
        AlertDialog(
            onDismissRequest = { detail = null },
            title = {
                Text(
                    when (d) {
                        MonitorDetail.System -> "System Details"
                        MonitorDetail.Uptime -> "Uptime & Load"
                        MonitorDetail.Users -> "Logged Sessions"
                        MonitorDetail.Gpu -> "GPU Telemetry"
                        MonitorDetail.Cpu -> "CPU Utilization"
                        MonitorDetail.Memory -> "Memory & Swap"
                        is MonitorDetail.Disks -> "Disk & Storage Mounts"
                        is MonitorDetail.Network -> "Network & Listening Ports"
                        is MonitorDetail.Process -> "Process PID ${d.proc.pid}"
                        is MonitorDetail.Service -> d.unit.unit
                        MonitorDetail.Security -> "Security Posture"
                    },
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (d) {
                        MonitorDetail.System -> {
                            Text("OS: ${data.osName}", fontFamily = MonoFontFamily)
                            Text("Kernel: ${data.kernel}", fontFamily = MonoFontFamily)
                            Text("Arch: ${data.arch.ifEmpty { "unknown" }}", fontFamily = MonoFontFamily)
                        }
                        MonitorDetail.Uptime -> {
                            Text("Uptime: ${data.uptime}", fontFamily = MonoFontFamily)
                            Text(String.format("Load Avg: %.2f / %.2f / %.2f", data.loadAvg.first, data.loadAvg.second, data.loadAvg.third), fontFamily = MonoFontFamily)
                        }
                        MonitorDetail.Users -> {
                            Text("Active Sessions: ${data.usersCount}")
                            Text(data.usersDetail.ifEmpty { "No TTY details" }, fontFamily = MonoFontFamily)
                        }
                        MonitorDetail.Gpu -> {
                            if (data.gpus.isEmpty()) Text("No NVIDIA GPU detected via nvidia-smi.")
                            else data.gpus.forEach { g ->
                                Text("${g.name}: ${g.utilPct.toInt()}% · VRAM ${g.vramUsedMb}/${g.vramTotalMb} MB · ${g.tempC}°C · ${g.powerW}W", fontFamily = MonoFontFamily)
                            }
                        }
                        MonitorDetail.Cpu -> {
                            MiniSparkline(cpuHist, MaterialTheme.colorScheme.primary)
                            Text(String.format("Total: %.1f%%", data.cpuPct), fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold)
                            data.perCorePct.forEachIndexed { idx, pct ->
                                Text("Core $idx: ${String.format("%.1f%%", pct)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                LinearProgressIndicator(progress = { (pct / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        MonitorDetail.Memory -> {
                            MiniSparkline(memHist, extra.success)
                            Text("Total: ${fmtSz(data.memDetail.total)}", fontFamily = MonoFontFamily)
                            Text("Used: ${fmtSz(data.memDetail.used)}", fontFamily = MonoFontFamily)
                            Text("Cached: ${fmtSz(data.memDetail.cached)}", fontFamily = MonoFontFamily)
                            Text("Buffers: ${fmtSz(data.memDetail.buffers)}", fontFamily = MonoFontFamily)
                            Text("Available: ${fmtSz(data.memDetail.available)}", fontFamily = MonoFontFamily)
                            Text("Swap: ${fmtSz(data.memDetail.swapUsed)} / ${fmtSz(data.memDetail.swapTotal)}", fontFamily = MonoFontFamily)
                        }
                        is MonitorDetail.Disks -> {
                            data.disks.forEach { row ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${row.mount} (${row.fs}) — ${row.pct.toInt()}%", fontFamily = MonoFontFamily, fontWeight = if (d.focus?.mount == row.mount) FontWeight.Bold else FontWeight.Normal)
                                    Text("Used ${fmtSz(row.used)} · Free ${fmtSz(row.avail)} · Total ${fmtSz(row.total)}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                                    LinearProgressIndicator(progress = { (row.pct / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        is MonitorDetail.Network -> {
                            OutlinedTextField(value = netSearch, onValueChange = { netSearch = it }, placeholder = { Text("Filter interfaces…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            data.net.filter { netSearch.isBlank() || it.name.contains(netSearch, ignoreCase = true) }.forEach { iface ->
                                Text(
                                    "${iface.name}: ↓ ${fmtRate(iface.rxRateBps)} ↑ ${fmtRate(iface.txRateBps)} (Total ↓${fmtSz(iface.rxBytes)} ↑${fmtSz(iface.txBytes)})",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (d.focusIface == iface.name) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                            HorizontalDivider()
                            OutlinedTextField(value = portSearch, onValueChange = { portSearch = it }, placeholder = { Text("Filter ports/process…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            data.ports.filter {
                                val q = portSearch.trim()
                                q.isEmpty() || it.port.toString().contains(q) || it.process.contains(q, ignoreCase = true) || it.localAddr.contains(q, ignoreCase = true)
                            }.forEach { pt ->
                                Text(
                                    "${pt.proto} :${pt.port} (${pt.localAddr}) · ${pt.process.ifEmpty { "—" }}",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (d.focusPort == pt) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                        is MonitorDetail.Process -> {
                            Text("PID: ${d.proc.pid} · User: ${d.proc.user}", fontFamily = MonoFontFamily)
                            Text("CPU: ${d.proc.cpu}% · MEM: ${d.proc.mem}%", fontFamily = MonoFontFamily)
                            Text(d.proc.cmd, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = d.proc.pid > 1, onClick = { killTarget = d.proc to "SIGTERM"; killConfirm = ""; detail = null }) {
                                    Text("SIGTERM", color = extra.warning)
                                }
                                Button(enabled = d.proc.pid > 1, colors = ButtonDefaults.buttonColors(containerColor = extra.danger), onClick = { killTarget = d.proc to "SIGKILL"; killConfirm = ""; detail = null }) {
                                    Text("SIGKILL")
                                }
                            }
                        }
                        is MonitorDetail.Service -> {
                            Text("${d.unit.active}/${d.unit.sub} — ${d.unit.desc}", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("start", "stop", "restart").forEach { act ->
                                    OutlinedButton(onClick = {
                                        if (OpsParsers.validUnit(d.unit.unit)) scope.launch {
                                            runCatching { viewModel.sshService.execCommand("${sudo}systemctl $act ${OpsParsers.shellQuote(d.unit.unit)}", 15) }
                                            snackbar.showSnackbar("Sent $act to ${d.unit.unit}")
                                            loadProcsAndUnits()
                                        }
                                    }) { Text(act.replaceFirstChar { it.uppercase() }) }
                                }
                            }
                            Text(inlineJournal, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                        }
                        MonitorDetail.Security -> {
                            Text("PermitRootLogin: ${posture.permitRoot}", fontFamily = MonoFontFamily)
                            Text("PasswordAuthentication: ${posture.passAuth}", fontFamily = MonoFontFamily)
                            Text("UFW: ${posture.ufw}", fontFamily = MonoFontFamily)
                            Text("fail2ban: ${posture.fail2ban}", fontFamily = MonoFontFamily)
                            Text("Pending apt security updates: ${posture.updates}", fontFamily = MonoFontFamily)
                            Text("Recent failed SSH logins: ${posture.failedLogins}", fontFamily = MonoFontFamily)
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { detail = null }) { Text("Close") } },
        )
    }

    // Signal confirmation dialog with PROD hostname gate (matching Desktop/Web parity!)
    killTarget?.let { (proc, sig) ->
        val isProd = EnvTags.isProd(activeProfile?.envTag)
        val allowed = !isProd || killConfirm == activeProfile?.host
        AlertDialog(
            onDismissRequest = { killTarget = null },
            title = { Text("Send $sig to PID ${proc.pid}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(proc.cmd, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                    if (isProd) {
                        Text("PROD host: type ${activeProfile?.host} to confirm.", color = extra.danger, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = killConfirm, onValueChange = { killConfirm = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            dismissButton = { TextButton(onClick = { killTarget = null }) { Text("Cancel") } },
            confirmButton = {
                Button(
                    enabled = allowed,
                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                    onClick = {
                        val flag = if (sig == "SIGKILL") "-KILL" else "-TERM"
                        scope.launch {
                            runCatching { viewModel.sshService.execCommand("${sudo}kill $flag ${proc.pid}", 8) }
                                .onSuccess { snackbar.showSnackbar("Sent $sig to PID ${proc.pid}"); loadProcsAndUnits() }
                                .onFailure { snackbar.showSnackbar(it.message ?: "Kill failed") }
                        }
                        killTarget = null
                    },
                ) { Text("Send Signal") }
            },
        )
    }
}
