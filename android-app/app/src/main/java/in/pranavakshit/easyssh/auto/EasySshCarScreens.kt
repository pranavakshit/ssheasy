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
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import `in`.pranavakshit.easyssh.data.EnvTags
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

private fun formatProfileTitle(name: String, envTag: String?): String {
    val badge = EnvTags.displayOrNull(envTag)
    return if (badge != null) "$name ($badge)" else name
}

/**
 * Android Auto strictly read-only Monitor & Containers screen.
 * - Disconnected: displays clean connect-from-phone message (zero connect/shell controls).
 * - App Lock ON & locked: prompts to unlock EasySSH on phone.
 * - Connected: shows ONLY Monitor and Containers tabs (TabTemplate on Car API 6+,
 *   falling back cleanly to a 2-row ListTemplate on Car API 1–5).
 */
class AutoDashboardScreen(carContext: CarContext) : Screen(carContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null
    private var activeTabId: String = "monitor"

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
                if (SessionHub.isConnected.value && !SessionHub.isAppLocked.value) {
                    SessionHub.refreshReadOnlyStats()
                }
                invalidate()
                delay(10_000L)
            }
        }
    }

    private fun buildMonitorListTemplate(title: String): ListTemplate {
        val stats = SessionHub.autoStats.value
        val rtt = SessionHub.rttMs.value
        val memPct = if (stats.memTotalBytes > 0) (stats.memUsedBytes * 100f / stats.memTotalBytes) else 0f
        val rootDisk = stats.disks.firstOrNull { it.mount == "/" } ?: stats.disks.firstOrNull()

        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(String.format("CPU %.1f%% · RAM %.0f%%", stats.cpuPct, memPct))
                    .addText("Load ${stats.loadAvg.ifEmpty { "—" }} · RTT ${rtt?.let { "${it} ms" } ?: "—"}")
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Memory")
                    .addText("${fmtAutoBytes(stats.memUsedBytes)} / ${fmtAutoBytes(stats.memTotalBytes)}")
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("System & Uptime")
                    .addText("${stats.osName.ifEmpty { "Linux" }} · ${stats.uptime.ifEmpty { "—" }}")
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Root Disk")
                    .addText(
                        rootDisk?.let { "${it.mount}: ${it.pct.toInt()}% (${fmtAutoBytes(it.used)} / ${fmtAutoBytes(it.total)})" }
                            ?: "No disk metrics yet",
                    )
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Services & Security")
                    .addText("Failed: ${stats.failedUnits.size} · UFW: ${stats.posture.ufw} · fail2ban: ${stats.posture.fail2ban}")
                    .build(),
            )
            .build()

        return ListTemplate.Builder()
            .setTitle(title)
            .setSingleList(list)
            .build()
    }

    private fun buildContainersListTemplate(title: String): ListTemplate {
        val stats = SessionHub.autoStats.value
        val items = stats.containers.take(6)
        val list = ItemList.Builder()
        if (items.isEmpty()) {
            list.addItem(
                Row.Builder()
                    .setTitle(if (stats.containerRuntime == "none") "No Docker / Podman detected" else "No containers found")
                    .addText("Read-only view")
                    .build(),
            )
        } else {
            items.forEach { c ->
                list.addItem(
                    Row.Builder()
                        .setTitle("${c.name} · ${c.state.uppercase()}")
                        .addText("${c.image} · ${c.status}")
                        .build(),
                )
            }
        }
        return ListTemplate.Builder()
            .setTitle(title)
            .setSingleList(list.build())
            .build()
    }

    override fun onGetTemplate(): Template {
        if (SessionHub.isAppLocked.value) {
            return MessageTemplate.Builder("Unlock EasySSH on your phone to view Monitor and Containers.")
                .setTitle("EasySSH Locked")
                .setHeaderAction(Action.APP_ICON)
                .addAction(
                    Action.Builder()
                        .setTitle("Check Again")
                        .setOnClickListener { invalidate() }
                        .build(),
                )
                .build()
        }

        val connected = SessionHub.isConnected.value
        val profile = SessionHub.activeProfile.value
        if (!connected || profile == null) {
            return MessageTemplate.Builder("Connect to a device from your mobile to view Monitor and Containers.")
                .setTitle("EasySSH")
                .setHeaderAction(Action.APP_ICON)
                .addAction(
                    Action.Builder()
                        .setTitle("Check Again")
                        .setOnClickListener { invalidate() }
                        .build(),
                )
                .build()
        }

        val title = formatProfileTitle(profile.name, profile.envTag)
        val stats = SessionHub.autoStats.value
        val runningCount = stats.containers.count { it.state == "running" }

        // Car API Level 6+: native TabTemplate with ONLY Monitor & Containers tabs
        if (carContext.carAppApiLevel >= 6) {
            val contentTemplate = if (activeTabId == "containers") {
                buildContainersListTemplate("$title · Containers")
            } else {
                buildMonitorListTemplate("$title · Monitor")
            }
            return TabTemplate.Builder(object : TabTemplate.TabCallback {
                override fun onTabSelected(tabContentId: String) {
                    activeTabId = tabContentId
                    invalidate()
                }
            })
                .setHeaderAction(Action.APP_ICON)
                .setActiveTabContentId(activeTabId)
                .addTab(
                    Tab.Builder()
                        .setContentId("monitor")
                        .setTitle("Monitor")
                        .setIcon(androidx.car.app.model.CarIcon.APP_ICON)
                        .build(),
                )
                .addTab(
                    Tab.Builder()
                        .setContentId("containers")
                        .setTitle("Containers")
                        .setIcon(androidx.car.app.model.CarIcon.APP_ICON)
                        .build(),
                )
                .setTabContents(TabContents.Builder(contentTemplate).build())
                .build()
        }

        // Car API 1–5 fallback: strictly 2 rows (Monitor & Containers only)
        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle("Monitor")
                    .addText(
                        if (stats.lastUpdatedMs == 0L) "Collecting metrics…"
                        else String.format("CPU %.1f%% · Load %s", stats.cpuPct, stats.loadAvg.ifEmpty { "—" }),
                    )
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(AutoMonitorDetailScreen(carContext)) }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Containers")
                    .addText(
                        if (stats.containerRuntime == "none") "No docker/podman detected"
                        else "$runningCount running · ${stats.containers.size - runningCount} other",
                    )
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(AutoContainersScreen(carContext)) }
                    .build(),
            )
            .build()

        return ListTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.APP_ICON)
            .setSingleList(list)
            .build()
    }
}

class AutoMonitorDetailScreen(carContext: CarContext) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val profile = SessionHub.activeProfile.value
        val stats = SessionHub.autoStats.value
        val rtt = SessionHub.rttMs.value
        val memPct = if (stats.memTotalBytes > 0) (stats.memUsedBytes * 100f / stats.memTotalBytes) else 0f
        val rootDisk = stats.disks.firstOrNull { it.mount == "/" } ?: stats.disks.firstOrNull()

        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(String.format("CPU %.1f%% · RAM %.0f%%", stats.cpuPct, memPct))
                    .addText("Load ${stats.loadAvg.ifEmpty { "—" }} · RTT ${rtt?.let { "${it} ms" } ?: "—"}")
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(stats.osName.ifEmpty { profile?.host ?: "Server" })
                    .addText("${stats.uptime.ifEmpty { "—" }} · ${fmtAutoBytes(stats.memUsedBytes)} / ${fmtAutoBytes(stats.memTotalBytes)}")
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Root Disk & Security")
                    .addText(
                        "${rootDisk?.let { "${it.pct.toInt()}%" } ?: "—"} used · Failed units: ${stats.failedUnits.size} · UFW: ${stats.posture.ufw}",
                    )
                    .build(),
            )
            .build()

        return PaneTemplate.Builder(pane)
            .setTitle("Monitor · Read-Only")
            .setHeaderAction(Action.BACK)
            .build()
    }
}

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
            .setTitle("Containers · Read-Only")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
