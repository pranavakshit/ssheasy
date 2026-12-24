package `in`.pranavakshit.easyssh.ops

import com.google.gson.JsonParser

data class DiskRow(val fs: String, val mount: String, val total: Long, val used: Long, val pct: Float)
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
    val uptime: String = "",
    val cpuPct: Float = 0f,
    val memUsed: Long = 0L,
    val memTotal: Long = 0L,
    val disks: List<DiskRow> = emptyList(),
)

object OpsParsers {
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

    fun parseMeminfo(raw: String): Pair<Long, Long> {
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
        return (total - avail).coerceAtLeast(0L) to total
    }

    fun parseDf(raw: String): List<DiskRow> = raw.lines().drop(1).mapNotNull { line ->
        val p = line.trim().split(Regex("\\s+"))
        if (p.size < 6) return@mapNotNull null
        if (p[0] in listOf("tmpfs", "devtmpfs", "overlay", "squashfs")) return@mapNotNull null
        val total = p[1].toLongOrNull() ?: return@mapNotNull null
        val used = p[2].toLongOrNull() ?: return@mapNotNull null
        val pct = p[4].trimEnd('%').toFloatOrNull() ?: 0f
        DiskRow(p[0], p[5], total, used, pct)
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
}
