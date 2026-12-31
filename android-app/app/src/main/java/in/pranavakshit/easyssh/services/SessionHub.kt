package `in`.pranavakshit.easyssh.services

import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.ops.ContainerRow
import `in`.pranavakshit.easyssh.ops.DiskRow
import `in`.pranavakshit.easyssh.ops.OpsParsers
import `in`.pranavakshit.easyssh.ops.PostureInfo
import `in`.pranavakshit.easyssh.ops.UnitRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AutoStatsSnapshot(
    val osName: String = "",
    val kernel: String = "",
    val uptime: String = "",
    val loadAvg: String = "",
    val cpuPct: Float = 0f,
    val memUsedBytes: Long = 0L,
    val memTotalBytes: Long = 0L,
    val disks: List<DiskRow> = emptyList(),
    val containers: List<ContainerRow> = emptyList(),
    val containerRuntime: String = "none",
    val failedUnits: List<UnitRow> = emptyList(),
    val posture: PostureInfo = PostureInfo(),
    val lastUpdatedMs: Long = 0L,
    val lastError: String? = null,
)

/**
 * Shared process-wide session holder so both [MainActivity]/[MainViewModel]
 * and Android Auto's [EasySshCarAppService] read live SSH stats cleanly —
 * even when the phone screen is locked or the Activity is destroyed.
 */
object SessionHub {
    val sshService = SshService()

    private val _isConnected = MutableStateFlow(false)
    val isConnected = _isConnected.asStateFlow()

    private val _isAppLocked = MutableStateFlow(false)
    val isAppLocked = _isAppLocked.asStateFlow()

    private val _activeProfile = MutableStateFlow<ConnectionProfile?>(null)
    val activeProfile = _activeProfile.asStateFlow()

    private val _rttMs = MutableStateFlow<Long?>(null)
    val rttMs = _rttMs.asStateFlow()

    private val _autoStats = MutableStateFlow(AutoStatsSnapshot())
    val autoStats = _autoStats.asStateFlow()

    private var prevCpu: Pair<Long, Long> = 0L to 0L
    @Volatile
    private var polling = false

    fun setAppLocked(locked: Boolean) {
        _isAppLocked.value = locked
    }

    fun setConnected(profile: ConnectionProfile, rttMs: Long?) {
        _activeProfile.value = profile
        _rttMs.value = rttMs
        _isConnected.value = true
        prevCpu = 0L to 0L
        _autoStats.value = AutoStatsSnapshot()
    }

    fun updateRtt(rtt: Long) {
        _rttMs.value = rtt
    }

    fun clear() {
        _isConnected.value = false
        _activeProfile.value = null
        _rttMs.value = null
        prevCpu = 0L to 0L
        _autoStats.value = AutoStatsSnapshot()
    }

    /** Strictly read-only remote stats snapshot for Android Auto pages. */
    suspend fun refreshReadOnlyStats() {
        if (!_isConnected.value || !sshService.isConnected || polling) return
        val profile = _activeProfile.value ?: return
        polling = true
        try {
            val sep = "===EASYSSH_AUTO_SEP==="
            val sudo = if (profile.useSudoForOps) "sudo -n " else ""
            val script = buildString {
                append("grep PRETTY_NAME /etc/os-release 2>/dev/null | head -n1 | cut -d= -f2- | tr -d '\"';")
                append("echo '$sep'; uname -r;")
                append("echo '$sep'; uptime -p 2>/dev/null || uptime;")
                append("echo '$sep'; awk '{print \$1\" / \"\$2\" / \"\$3}' /proc/loadavg 2>/dev/null;")
                append("echo '$sep'; cat /proc/stat;")
                append("echo '$sep'; cat /proc/meminfo;")
                append("echo '$sep'; df -B1 -P 2>/dev/null;")
                append("echo '$sep'; RT=$(command -v docker >/dev/null 2>&1 && echo docker || (command -v podman >/dev/null 2>&1 && echo podman || echo none)); echo \$RT;")
                append("if [ \"\$RT\" != \"none\" ]; then ${sudo}\$RT ps -a --format '{{json .}}' 2>/dev/null; fi;")
                append("echo '$sep'; systemctl list-units --type=service --state=failed --no-pager --no-legend 2>/dev/null;")
                append("echo '$sep'; ")
                append("echo \"PERMIT_ROOT=$(grep -iE '^\\s*PermitRootLogin\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print \$2}')\"; ")
                append("echo \"PASS_AUTH=$(grep -iE '^\\s*PasswordAuthentication\\s+' /etc/ssh/sshd_config /etc/ssh/sshd_config.d/* 2>/dev/null | tail -n1 | awk '{print \$2}')\"; ")
                append("echo \"UFW=$( (ufw status 2>/dev/null | head -n1) || echo 'unavailable')\"; ")
                append("echo \"FAIL2BAN=$( (systemctl is-active fail2ban 2>/dev/null) || echo 'inactive')\"; ")
                append("echo \"UPDATES=$( (apt list --upgradable 2>/dev/null | tail -n +2 | grep -ci security) || echo 0)\"; ")
                append("echo \"FAILED_LOGINS=$( (grep -c 'Failed password' /var/log/auth.log 2>/dev/null) || echo 0)\"")
            }
            val raw = sshService.execCommand(script, timeoutSecs = 12)
            val p = raw.split(sep).map { it.trim() }
            val curr = OpsParsers.parseProcStat(p.getOrElse(4) { "" })
            val dt = (curr.second - prevCpu.second).toFloat()
            val di = (curr.first - prevCpu.first).coerceAtLeast(0L).toFloat()
            val cpuPct = if (prevCpu.second > 0L && dt > 0f) ((dt - di) / dt * 100f).coerceIn(0f, 100f) else 0f
            prevCpu = curr
            val (memUsed, memTotal) = OpsParsers.parseMeminfo(p.getOrElse(5) { "" })
            val disks = OpsParsers.parseDf(p.getOrElse(6) { "" })

            val dockerBlock = p.getOrElse(7) { "" }.lines()
            val rt = dockerBlock.firstOrNull()?.trim().orEmpty().ifEmpty { "none" }
            val containers = if (rt == "docker" || rt == "podman") {
                OpsParsers.parseDockerPs(dockerBlock.drop(1).joinToString("\n"))
            } else emptyList()

            val failedUnits = OpsParsers.parseUnits(p.getOrElse(8) { "" })
            val posture = OpsParsers.parsePosture(p.getOrElse(9) { "" })

            _autoStats.value = AutoStatsSnapshot(
                osName = p.getOrElse(0) { "" },
                kernel = p.getOrElse(1) { "" },
                uptime = p.getOrElse(2) { "" },
                loadAvg = p.getOrElse(3) { "" },
                cpuPct = cpuPct,
                memUsedBytes = memUsed,
                memTotalBytes = memTotal,
                disks = disks,
                containers = containers,
                containerRuntime = rt,
                failedUnits = failedUnits,
                posture = posture,
                lastUpdatedMs = System.currentTimeMillis(),
                lastError = null,
            )
        } catch (e: Exception) {
            _autoStats.value = _autoStats.value.copy(lastError = e.message ?: "Stats refresh failed")
        } finally {
            polling = false
        }
    }
}
