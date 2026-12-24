package `in`.pranavakshit.easyssh.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import `in`.pranavakshit.easyssh.services.SessionHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun fmtAutoBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var n = bytes / 1024.0
    var i = 0
    while (n >= 1024.0 && i < units.lastIndex) {
        n /= 1024.0
        i++
    }
    return String.format("%.1f %s", n, units[i])
}

private fun fmtAgo(epochMs: Long): String {
    if (epochMs <= 0L) return "Waiting for first poll..."
    val secs = ((System.currentTimeMillis() - epochMs) / 1000L).coerceAtLeast(0L)
    return if (secs < 60) "Updated ${secs}s ago" else "Updated ${secs / 60}m ago"
}

/**
 * Page 1: Read-only hub dashboard showing live status summary and
 * navigable rows into Overview, Storage, Containers, and Services & Security.
 */
class AutoDashboardScreen(carContext: CarContext) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                startPolling()
            }

            override fun onStop(owner: LifecycleOwner) {
                pollJob?.cancel()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (true) {
                if (SessionHub.isConnected.value) {
                    SessionHub.refreshReadOnlyStats()
                }
                invalidate()
                delay(10_000L)
            }
        }
    }

    private fun triggerRefresh() {
        scope.launch {
            SessionHub.refreshReadOnlyStats()
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val connected = SessionHub.isConnected.value
        val profile = SessionHub.activeProfile.value
        if (!connected || profile == null) {
            return MessageTemplate.Builder("Open EasySSH on your phone to connect to a server. Read-only statistics will appear here automatically.")
                .setTitle("EasySSH Monitor")
                .setHeaderAction(Action.APP_ICON)
                .addAction(
                    Action.Builder()
                        .setTitle("Check Again")
                        .setOnClickListener { invalidate() }
                        .build(),
                )
                .build()
        }

        val stats = SessionHub.autoStats.value
        val memPct = if (stats.memTotalBytes > 0) (stats.memUsedBytes * 100f / stats.memTotalBytes) else 0f
        val rootDisk = stats.disks.firstOrNull { it.mount == "/" } ?: stats.disks.firstOrNull()
        val runningCount = stats.containers.count { it.state == "running" }
        val stoppedCount = stats.containers.size - runningCount

        val listBuilder = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle("Overview · CPU & Memory")
                    .addText(
                        if (stats.lastUpdatedMs == 0L) "Collecting metrics..."
                        else String.format("CPU %.1f%% · RAM %.0f%% · Load %s", stats.cpuPct, memPct, stats.loadAvg.ifEmpty { "—" }),
                    )
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(AutoOverviewScreen(carContext)) }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Storage Mounts (${stats.disks.size})")
                    .addText(
                        rootDisk?.let { "${it.mount}: ${it.pct.toInt()}% used (${fmtAutoBytes(it.used)} / ${fmtAutoBytes(it.total)})" }
                            ?: "No disk metrics yet",
                    )
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(AutoStorageScreen(carContext)) }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Containers (${stats.containerRuntime})")
                    .addText(
                        if (stats.containerRuntime == "none") "No docker/podman detected"
                        else "$runningCount running · $stoppedCount stopped/other",
                    )
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(AutoContainersScreen(carContext)) }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Services & Security Posture")
                    .addText("Failed units: ${stats.failedUnits.size} · UFW: ${stats.posture.ufw} · fail2ban: ${stats.posture.fail2ban}")
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(AutoSecurityScreen(carContext)) }
                    .build(),
            )

        return ListTemplate.Builder()
            .setTitle("${profile.name} (${profile.envTag.name}) · Read-Only")
            .setHeaderAction(Action.APP_ICON)
            .setSingleList(listBuilder.build())
            .setActionStrip(
                androidx.car.app.model.ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle("Refresh")
                            .setOnClickListener { triggerRefresh() }
                            .build(),
                    )
                    .build(),
            )
            .build()
    }
}

/** Page 2: Read-only OS, uptime, CPU, load, memory, and latency pane. */
class AutoOverviewScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val profile = SessionHub.activeProfile.value
        val stats = SessionHub.autoStats.value
        val rtt = SessionHub.rttMs.value
        val memPct = if (stats.memTotalBytes > 0) (stats.memUsedBytes * 100f / stats.memTotalBytes) else 0f

        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(stats.osName.ifEmpty { profile?.host ?: "Server" })
                    .addText("Kernel ${stats.kernel.ifEmpty { "—" }} · ${stats.uptime.ifEmpty { "—" }}")
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(String.format("CPU %.1f%% · Load %s", stats.cpuPct, stats.loadAvg.ifEmpty { "—" }))
                    .addText("RTT: ${rtt?.let { "${it} ms" } ?: "—"} · ${fmtAgo(stats.lastUpdatedMs)}")
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(String.format("Memory %.0f%% used", memPct))
                    .addText("${fmtAutoBytes(stats.memUsedBytes)} / ${fmtAutoBytes(stats.memTotalBytes)}")
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle("Back")
                    .setOnClickListener { screenManager.pop() }
                    .build(),
            )
            .build()

        return PaneTemplate.Builder(pane)
            .setTitle("Overview · Read-Only")
            .setHeaderAction(Action.BACK)
            .build()
    }
}

/** Page 3: Read-only mounted disk partitions (capped to 6 rows for car template compliance). */
class AutoStorageScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val disks = SessionHub.autoStats.value.disks.take(6)
        if (disks.isEmpty()) {
            return MessageTemplate.Builder("No disk mount data collected yet.")
                .setTitle("Storage Mounts")
                .setHeaderAction(Action.BACK)
                .build()
        }
        val list = ItemList.Builder()
        disks.forEach { d ->
            list.addItem(
                Row.Builder()
                    .setTitle("${d.mount} (${d.pct.toInt()}% used)")
                    .addText("${fmtAutoBytes(d.used)} / ${fmtAutoBytes(d.total)} · ${d.fs}")
                    .build(),
            )
        }
        return ListTemplate.Builder()
            .setTitle("Storage · Read-Only")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Page 4: Read-only Docker/Podman container status list (zero mutating buttons while driving). */
class AutoContainersScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val stats = SessionHub.autoStats.value
        val items = stats.containers.take(6)
        if (items.isEmpty()) {
            return MessageTemplate.Builder(
                if (stats.containerRuntime == "none") "Neither docker nor podman was detected on this server."
                else "No containers found.",
            )
                .setTitle("Containers")
                .setHeaderAction(Action.BACK)
                .build()
        }
        val list = ItemList.Builder()
        items.forEach { c ->
            list.addItem(
                Row.Builder()
                    .setTitle("${c.name} · ${c.state.uppercase()}")
                    .addText("${c.image} · ${c.status}")
                    .build(),
            )
        }
        return ListTemplate.Builder()
            .setTitle("Containers (${stats.containerRuntime}) · Read-Only")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}

/** Page 5: Read-only systemd failed units + host security posture summary. */
class AutoSecurityScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val stats = SessionHub.autoStats.value
        val p = stats.posture
        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle("SSH Daemon Policy")
                    .addText("Root login: ${p.permitRoot} · Password auth: ${p.passAuth}")
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Firewall & Intrusion Guard")
                    .addText("UFW: ${p.ufw} · fail2ban: ${p.fail2ban}")
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Updates & Failed Logins")
                    .addText("Security updates: ${p.updates} · Failed SSH logins: ${p.failedLogins}")
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Failed Systemd Units (${stats.failedUnits.size})")
                    .addText(
                        if (stats.failedUnits.isEmpty()) "All systemd services healthy"
                        else stats.failedUnits.take(3).joinToString(", ") { it.unit },
                    )
                    .build(),
            )
        return ListTemplate.Builder()
            .setTitle("Services & Security · Read-Only")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
