package `in`.pranavakshit.easyssh.ops

import com.google.gson.JsonParser

data class DiskRow(val fs: String, val mount: String, val total: Long, val used: Long, val avail: Long = 0L, val pct: Float)
data class NetStatRow(val name: String, val rxBytes: Long, val txBytes: Long, val rxRateBps: Double = 0.0, val txRateBps: Double = 0.0)
data class PortRow(val proto: String, val localAddr: String, val port: Int, val process: String)
data class GpuRow(val name: String, val utilPct: Float, val vramUsedMb: Long, val vramTotalMb: Long, val tempC: Int, val powerW: Float)
data class MemDetail(
    val total: Long = 0L,
    val used: Long = 0L,
    val cached: Long = 0L,
    val buffers: Long = 0L,
    val available: Long = 0L,
    val swapTotal: Long = 0L,
    val swapUsed: Long = 0L,
)
data class ProcRow(val pid: Int, val user: String, val cpu: Float, val mem: Float, val cmd: String)
data class UnitRow(val unit: String, val active: String, val sub: String, val desc: String)
data class ContainerRow(
    val id: String,
    val name: String,
    val image: String,
    val state: String,
    val status: String,
    val ports: String,
    val project: String?,
    val cpuPct: String? = null,
    val memUsage: String? = null,
)

data class PostureInfo(
    val permitRoot: String = "unknown",
    val passAuth: String = "unknown",
    val ufw: String = "unknown",
    val fail2ban: String = "unknown",
    val updates: Int = 0,
    val failedLogins: Int = 0,
)

data class MonitorData(
    val osName: String = "",
    val kernel: String = "",
    val arch: String = "",
    val uptime: String = "",
    val usersCount: Int = 0,
    val usersDetail: String = "",
    val loadAvg: Triple<Float, Float, Float> = Triple(0f, 0f, 0f),
    val cpuPct: Float = 0f,
    val perCorePct: List<Float> = emptyList(),
    val memUsed: Long = 0L,
    val memTotal: Long = 0L,
    val memDetail: MemDetail = MemDetail(),
    val disks: List<DiskRow> = emptyList(),
    val net: List<NetStatRow> = emptyList(),
    val ports: List<PortRow> = emptyList(),
    val gpus: List<GpuRow> = emptyList(),
)

object OpsParsers {
    val XRDP_INSTALL_PTY_SCRIPT = listOf(
        "if command -v apt-get >/dev/null 2>&1; then",
        "  sudo apt-get update && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y xrdp xfce4 xfce4-goodies dbus-x11",
        "elif command -v dnf >/dev/null 2>&1; then",
        "  sudo dnf install -y epel-release || true; sudo dnf install -y xrdp xfce4-session xfce4-panel xfdesktop xfwm4 xfce4-terminal dbus-x11",
        "elif command -v yum >/dev/null 2>&1; then",
        "  sudo yum install -y epel-release || true; sudo yum install -y xrdp xfce4-session xfce4-panel xfdesktop xfwm4 xfce4-terminal dbus-x11",
        "elif command -v pacman >/dev/null 2>&1; then",
        "  sudo pacman -Sy --noconfirm xrdp xfce4 xfce4-goodies xorg-server dbus",
        "else",
        "  echo \"Unsupported package manager — install xrdp and xfce4 manually.\"",
        "fi",
        "if getent group ssl-cert >/dev/null 2>&1; then sudo adduser xrdp ssl-cert || true; fi",
        "echo \"xfce4-session\" > ~/.xsession",
        "if [ -f /etc/xrdp/startwm.sh ]; then sudo sed -i \"s/^test -x \\/etc\\/X11\\/Xsession/# test -x \\/etc\\/X11\\/Xsession/\" /etc/xrdp/startwm.sh || true; fi",
        "sudo systemctl enable --now xrdp && systemctl status xrdp --no-pager | head -n 10",
    ).joinToString("\n")

    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    fun validContainerId(s: String): Boolean = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$").matches(s)
    fun validUnit(s: String): Boolean = Regex("^[A-Za-z0-9:_@.-]{1,128}$").matches(s) && !s.startsWith("-")

    fun parseProcStat(raw: String): Pair<Long, Long> {
        val line = raw.lines().firstOrNull { it.startsWith("cpu ") } ?: return 0L to 0L
        val nums = line.split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return 0L to 0L
        val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
        return idle to nums.sum()
    }

    fun parseAllProcStat(raw: String): Map<String, Pair<Long, Long>> {
        val map = LinkedHashMap<String, Pair<Long, Long>>()
        raw.lines().forEach { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("cpu")) return@forEach
            val p = trimmed.split(Regex("\\s+"))
            if (p.size < 5) return@forEach
            val nums = p.drop(1).mapNotNull { it.toLongOrNull() }
            if (nums.size < 4) return@forEach
            val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
            map[p[0]] = idle to nums.sum()
        }
        return map
    }

    fun computeCpuWithCores(prev: Map<String, Pair<Long, Long>>, curr: Map<String, Pair<Long, Long>>): Pair<Float, List<Float>> {
        fun pct(k: String): Float {
            val p = prev[k] ?: return 0f
            val c = curr[k] ?: return 0f
            val dt = (c.second - p.second).toFloat()
            val di = (c.first - p.first).coerceAtLeast(0L).toFloat()
            return if (dt > 0f) ((dt - di) / dt * 100f).coerceIn(0f, 100f) else 0f
        }
        val total = pct("cpu")
        val cores = curr.keys.filter { it.length > 3 && it.startsWith("cpu") }
            .sortedBy { it.removePrefix("cpu").toIntOrNull() ?: 0 }
            .map { pct(it) }
        return total to cores
    }

    fun parseLoadAvg(raw: String): Triple<Float, Float, Float> {
        val p = raw.trim().split(Regex("\\s+"))
        return Triple(
            p.getOrNull(0)?.toFloatOrNull() ?: 0f,
            p.getOrNull(1)?.toFloatOrNull() ?: 0f,
            p.getOrNull(2)?.toFloatOrNull() ?: 0f,
        )
    }

    fun parseMeminfo(raw: String): Pair<Long, Long> {
        val m = parseMemDetail(raw)
        return m.used to m.total
    }

    fun parseMemDetail(raw: String): MemDetail {
        val kv = mutableMapOf<String, Long>()
        raw.lines().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim()
                val kb = line.substring(idx + 1).trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
                kv[key] = kb * 1024L
            }
        }
        val total = kv["MemTotal"] ?: 0L
        val avail = kv["MemAvailable"] ?: kv["MemFree"] ?: 0L
        val swapTotal = kv["SwapTotal"] ?: 0L
        val swapFree = kv["SwapFree"] ?: 0L
        return MemDetail(
            total = total,
            used = (total - avail).coerceAtLeast(0L),
            cached = kv["Cached"] ?: 0L,
            buffers = kv["Buffers"] ?: 0L,
            available = avail,
            swapTotal = swapTotal,
            swapUsed = (swapTotal - swapFree).coerceAtLeast(0L),
        )
    }

    fun parseDf(raw: String): List<DiskRow> = raw.lines().drop(1).mapNotNull { line ->
        val p = line.trim().split(Regex("\\s+"))
        if (p.size < 6) return@mapNotNull null
        if (p[0] in listOf("tmpfs", "devtmpfs", "overlay", "squashfs")) return@mapNotNull null
        val total = p[1].toLongOrNull() ?: return@mapNotNull null
        val used = p[2].toLongOrNull() ?: return@mapNotNull null
        val avail = p[3].toLongOrNull() ?: 0L
        val pct = p[4].trimEnd('%').toFloatOrNull() ?: 0f
        DiskRow(p[0], p[5], total, used, avail, pct)
    }

    fun parseProcNetDev(
        raw: String,
        prev: Map<String, Pair<Long, Long>>,
        elapsedSecs: Double,
    ): Pair<List<NetStatRow>, Map<String, Pair<Long, Long>>> {
        val dt = elapsedSecs.coerceAtLeast(0.05)
        val curr = LinkedHashMap<String, Pair<Long, Long>>()
        val out = ArrayList<NetStatRow>()
        raw.lines().drop(2).forEach { line ->
            val colon = line.indexOf(':')
            if (colon < 0) return@forEach
            val name = line.substring(0, colon).trim()
            if (name.isEmpty() || name == "lo") return@forEach
            val cols = line.substring(colon + 1).trim().split(Regex("\\s+")).map { it.toLongOrNull() ?: 0L }
            if (cols.size < 9) return@forEach
            val rx = cols[0]
            val tx = cols[8]
            curr[name] = rx to tx
            val p = prev[name]
            val rxRate = if (p != null) (rx - p.first).coerceAtLeast(0L) / dt else 0.0
            val txRate = if (p != null) (tx - p.second).coerceAtLeast(0L) / dt else 0.0
            out.add(NetStatRow(name, rx, tx, rxRate, txRate))
        }
        return out.sortedWith(
            compareByDescending<NetStatRow> { it.rxRateBps + it.txRateBps }
                .thenByDescending { it.rxBytes + it.txBytes }
        ) to curr
    }

    fun parseSsTulpn(raw: String): List<PortRow> {
        val out = ArrayList<PortRow>()
        val seen = HashSet<String>()
        raw.lines().drop(1).forEach { line ->
            val cols = line.trim().split(Regex("\\s+"))
            if (cols.size < 5) return@forEach
            val proto = cols[0].uppercase()
            val lastColon = cols[4].lastIndexOf(':')
            if (lastColon < 0) return@forEach
            val addr = cols[4].substring(0, lastColon)
            val port = cols[4].substring(lastColon + 1).toIntOrNull() ?: return@forEach
            val key = "$proto|$addr|$port"
            if (!seen.add(key)) return@forEach
            val procRaw = cols.getOrNull(6).orEmpty()
            val proc = procRaw.split('"').getOrNull(1).orEmpty()
            out.add(PortRow(proto, addr, port, proc))
        }
        return out.sortedWith(compareBy<PortRow> { it.port }.thenBy { it.proto })
    }

    fun parseNvidiaSmi(raw: String): List<GpuRow> = raw.lines().mapNotNull { line ->
        val cols = line.split(',').map { it.trim() }
        if (cols.size < 6) return@mapNotNull null
        GpuRow(
            name = cols[0],
            utilPct = cols[1].toFloatOrNull() ?: 0f,
            vramUsedMb = cols[2].toLongOrNull() ?: 0L,
            vramTotalMb = cols[3].toLongOrNull() ?: 0L,
            tempC = cols[4].toIntOrNull() ?: 0,
            powerW = cols[5].toFloatOrNull() ?: 0f,
        )
    }

    fun parsePs(raw: String): List<ProcRow> = raw.lines().drop(1).mapNotNull { line ->
        val c = line.trim().split(Regex("\\s+"))
        if (c.size < 11) return@mapNotNull null
        val pid = c[1].toIntOrNull() ?: return@mapNotNull null
        ProcRow(pid, c[0], c[2].toFloatOrNull() ?: 0f, c[3].toFloatOrNull() ?: 0f, c.drop(10).joinToString(" "))
    }

    fun parseUnits(raw: String): List<UnitRow> = raw.lines().mapNotNull { line ->
        val c = line.trim().trimStart('●').trim().split(Regex("\\s+"))
        if (c.size < 4 || !c[0].endsWith(".service")) return@mapNotNull null
        UnitRow(c[0], c[2], c[3], c.drop(4).joinToString(" "))
    }

    fun parsePosture(raw: String): PostureInfo {
        val m = mutableMapOf<String, String>()
        raw.lines().forEach { l ->
            val i = l.indexOf('=')
            if (i > 0) m[l.substring(0, i).trim()] = l.substring(i + 1).trim()
        }
        return PostureInfo(
            permitRoot = m["PERMIT_ROOT"].orEmpty().ifEmpty { "unknown" },
            passAuth = m["PASS_AUTH"].orEmpty().ifEmpty { "unknown" },
            ufw = m["UFW"].orEmpty().ifEmpty { "unknown" },
            fail2ban = m["FAIL2BAN"].orEmpty().ifEmpty { "unknown" },
            updates = m["UPDATES"]?.toIntOrNull() ?: 0,
            failedLogins = m["FAILED_LOGINS"]?.toIntOrNull() ?: 0,
        )
    }

    fun parseDockerPs(raw: String): List<ContainerRow> = raw.lines().mapNotNull { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@mapNotNull null
        runCatching {
            val obj = JsonParser.parseString(trimmed).asJsonObject
            val id = obj.get("ID")?.asString ?: return@mapNotNull null
            val labels = obj.get("Labels")?.asString ?: ""
            val proj = labels.split(',').firstOrNull { it.startsWith("com.docker.compose.project=") }
                ?.substringAfter('=')
            ContainerRow(
                id = id,
                name = (obj.get("Names")?.asString ?: "").trimStart('/'),
                image = obj.get("Image")?.asString ?: "",
                state = (obj.get("State")?.asString ?: "").lowercase(),
                status = obj.get("Status")?.asString ?: "",
                ports = obj.get("Ports")?.asString ?: "",
                project = proj,
            )
        }.getOrNull()
    }

    fun mergeDockerStats(containers: List<ContainerRow>, statsRaw: String): List<ContainerRow> {
        if (statsRaw.isBlank()) return containers
        val statsMap = HashMap<String, Pair<String?, String?>>()
        statsRaw.lines().forEach { line ->
            val t = line.trim()
            if (t.isEmpty()) return@forEach
            runCatching {
                val obj = JsonParser.parseString(t).asJsonObject
                val idOrName = obj.get("ID")?.asString ?: obj.get("Name")?.asString ?: return@runCatching
                statsMap[idOrName] = obj.get("CPUPerc")?.asString to obj.get("MemUsage")?.asString
            }
        }
        return containers.map { c ->
            val match = statsMap.entries.firstOrNull { (k, _) ->
                c.id.startsWith(k) || k.startsWith(c.id) || c.name == k
            }?.value
            if (match != null) c.copy(cpuPct = match.first, memUsage = match.second) else c
        }
    }

    data class RemoteDesktopProbe(
        val osFamily: String = "linux", // linux | freebsd | windows | macos | android
        val distro: String = "",
        val protocol: String = "rdp", // rdp | vnc | unsupported
        val remotePort: Int = 3389,
        val ready: Boolean = false,
        val needsSudoPassword: Boolean = false,
        val message: String = "",
    )

    val REMOTE_DESKTOP_PROBE_SCRIPT = """
UNAME="$(uname -s 2>/dev/null || echo Unknown)"
DISTRO=""
OS_FAM="linux"
PROTO="rdp"
RPORT=3389
READY="no"
NEEDS_SUDO="no"
MSG=""
if [ -n "${'$'}PREFIX" ] && echo "${'$'}PREFIX" | grep -q "com.termux"; then
  OS_FAM="android"
  DISTRO="Termux Android"
  PROTO="vnc"
  RPORT=5900
  if command -v vncserver >/dev/null 2>&1 || pgrep -f Xvnc >/dev/null 2>&1; then READY="yes"; fi
  MSG="Android Termux uses VNC (:5900) or scrcpy/ADB for full screen mirroring."
elif [ "${'$'}UNAME" = "Darwin" ]; then
  OS_FAM="macos"
  DISTRO="macOS $(sw_vers -productVersion 2>/dev/null || echo '')"
  PROTO="vnc"
  RPORT=5900
  if nc -z 127.0.0.1 5900 >/dev/null 2>&1 || lsof -iTCP:5900 -sTCP:LISTEN >/dev/null 2>&1; then READY="yes"; fi
  MSG="macOS uses built-in Screen Sharing (VNC :5900)."
elif [ "${'$'}UNAME" = "FreeBSD" ]; then
  OS_FAM="freebsd"
  DISTRO="FreeBSD"
  if service xrdp status >/dev/null 2>&1; then READY="yes"; fi
elif echo "${'$'}UNAME" | grep -qiE "MINGW|MSYS|CYGWIN|Windows"; then
  OS_FAM="windows"
  DISTRO="Windows"
  if netstat -an 2>/dev/null | grep -q ":3389"; then READY="yes"; fi
else
  if [ -r /etc/os-release ]; then DISTRO="$(grep '^PRETTY_NAME=' /etc/os-release | cut -d= -f2- | tr -d '"')"; fi
  if [ "$(id -u)" != "0" ] && ! sudo -n true >/dev/null 2>&1; then NEEDS_SUDO="yes"; fi
  if command -v xrdp >/dev/null 2>&1 && (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ":3389"; then
    READY="yes"
    MSG="XRDP is installed and listening on :3389."
  else
    MSG="Ready to install/repair XRDP + Xfce + D-Bus/TLS anti-crash fix."
  fi
fi
echo "OS_FAM=${'$'}OS_FAM"
echo "DISTRO=${'$'}DISTRO"
echo "PROTO=${'$'}PROTO"
echo "RPORT=${'$'}RPORT"
echo "READY=${'$'}READY"
echo "NEEDS_SUDO=${'$'}NEEDS_SUDO"
echo "MSG=${'$'}MSG"
""".trimIndent()

    fun parseRemoteDesktopProbe(raw: String): RemoteDesktopProbe {
        val m = HashMap<String, String>()
        raw.lines().forEach { line ->
            val i = line.indexOf('=')
            if (i > 0) m[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }
        return RemoteDesktopProbe(
            osFamily = m["OS_FAM"].orEmpty().ifEmpty { "linux" },
            distro = m["DISTRO"].orEmpty(),
            protocol = m["PROTO"].orEmpty().ifEmpty { "rdp" },
            remotePort = m["RPORT"]?.toIntOrNull() ?: 3389,
            ready = m["READY"].equals("yes", ignoreCase = true),
            needsSudoPassword = m["NEEDS_SUDO"].equals("yes", ignoreCase = true),
            message = m["MSG"].orEmpty(),
        )
    }

    fun buildRemoteDesktopSetupScript(osFamily: String): String = when (osFamily.lowercase()) {
        "macos" -> "sudo /System/Library/CoreServices/RemoteManagement/ARDAgent.app/Contents/Resources/kickstart -activate -configure -access -on -restart -agent -privs -all || true"
        "android" -> "pkg install -y tigervnc xfce4 || true; vncserver :1 -geometry 1280x720 || true"
        else -> listOf(
            "set -e",
            "SUDO=''; if [ \"$(id -u)\" != '0' ]; then SUDO='sudo -n'; fi",
            "if ! command -v xrdp >/dev/null 2>&1 || ! command -v startxfce4 >/dev/null 2>&1; then",
            "  if command -v apt-get >/dev/null 2>&1; then ${'$'}SUDO apt-get update && ${'$'}SUDO DEBIAN_FRONTEND=noninteractive apt-get install -y xrdp xorgxrdp xfce4 xfce4-goodies dbus-x11;",
            "  elif command -v dnf >/dev/null 2>&1; then ${'$'}SUDO dnf install -y epel-release || true; ${'$'}SUDO dnf install -y xrdp xorgxrdp xfce4-session xfwm4 xfce4-panel xfdesktop xfce4-terminal dbus-x11;",
            "  elif command -v yum >/dev/null 2>&1; then ${'$'}SUDO yum install -y epel-release || true; ${'$'}SUDO yum install -y xrdp xorgxrdp xfce4-session xfwm4 xfce4-panel xfdesktop xfce4-terminal dbus-x11;",
            "  elif command -v pacman >/dev/null 2>&1; then ${'$'}SUDO pacman -Sy --noconfirm xrdp xfce4 xfce4-goodies xorg-server dbus;",
            "  elif command -v zypper >/dev/null 2>&1; then ${'$'}SUDO zypper -n install xrdp xorgxrdp xfce4-session xfwm4 xfce4-panel dbus-1-x11;",
            "  elif command -v apk >/dev/null 2>&1; then ${'$'}SUDO apk add xrdp xorgxrdp xfce4 dbus-x11 xorg-server font-noto;",
            "  elif command -v pkg >/dev/null 2>&1; then ${'$'}SUDO pkg install -y xrdp xorgxrdp xfce; fi",
            "fi",
            "if getent group ssl-cert >/dev/null 2>&1; then ${'$'}SUDO usermod -aG ssl-cert xrdp 2>/dev/null || ${'$'}SUDO adduser xrdp ssl-cert 2>/dev/null || true; fi",
            "cat > \"${'$'}HOME/.xsession\" <<'EOF_XS'",
            "#!/bin/sh",
            "unset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER XDG_SESSION_ID",
            "export XDG_CURRENT_DESKTOP=XFCE",
            "exec dbus-run-session -- startxfce4",
            "EOF_XS",
            "chmod +x \"${'$'}HOME/.xsession\"",
            "if [ -f /etc/xrdp/startwm.sh ]; then",
            "  ${'$'}SUDO sh -c 'grep -q EASYSSH_DBUS_FIX /etc/xrdp/startwm.sh || (printf \"#!/bin/sh\\n# EASYSSH_DBUS_FIX\\nunset DBUS_SESSION_BUS_ADDRESS SESSION_MANAGER XDG_SESSION_ID\\nif [ -x \\\"\\${'$'}HOME/.xsession\\\" ]; then exec \\\"\\${'$'}HOME/.xsession\\\"; fi\\nexec dbus-run-session -- startxfce4\\n\" > /etc/xrdp/startwm.sh && chmod 755 /etc/xrdp/startwm.sh)'",
            "fi",
            "if command -v systemctl >/dev/null 2>&1; then ${'$'}SUDO systemctl enable xrdp xrdp-sesman 2>/dev/null || true; ${'$'}SUDO systemctl restart xrdp-sesman xrdp 2>/dev/null || ${'$'}SUDO systemctl restart xrdp; fi",
            "if command -v rc-service >/dev/null 2>&1; then ${'$'}SUDO rc-update add xrdp default 2>/dev/null || true; ${'$'}SUDO rc-service xrdp restart; fi",
            "for i in 1 2 3 4 5 6 7 8 9 10; do (ss -tln 2>/dev/null || netstat -tln 2>/dev/null) | grep -q ':3389' && echo 'READY:3389' && exit 0; sleep 1; done",
            "echo 'SETUP_DONE'",
        ).joinToString("\n")
    }
}
