package `in`.pranavakshit.easyssh

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.*
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto
import `in`.pranavakshit.easyssh.ui.AndroidSyncStage
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.ClipboardHistoryDialog
import `in`.pranavakshit.easyssh.ui.components.LegalDocDialog
import `in`.pranavakshit.easyssh.ui.components.LegalUpdateDialog
import `in`.pranavakshit.easyssh.ui.components.LocalOpenLegalDoc
import `in`.pranavakshit.easyssh.ui.components.SkeletonBox
import `in`.pranavakshit.easyssh.ui.components.SkeletonCard
import `in`.pranavakshit.easyssh.ui.components.isTvDevice
import `in`.pranavakshit.easyssh.ui.components.tvOverscanHorizontal
import `in`.pranavakshit.easyssh.ui.components.tvOverscanVertical
import `in`.pranavakshit.easyssh.ui.screens.AccountScreen
import `in`.pranavakshit.easyssh.ui.screens.AppLockScreen
import `in`.pranavakshit.easyssh.ui.screens.ContainersScreen
import `in`.pranavakshit.easyssh.ui.screens.ExplorerScreen
import `in`.pranavakshit.easyssh.ui.screens.KeysScreen
import `in`.pranavakshit.easyssh.ui.screens.MonitorScreen
import `in`.pranavakshit.easyssh.ui.screens.OpsExtrasScreen
import `in`.pranavakshit.easyssh.ui.screens.ProfileEditorScreen
import `in`.pranavakshit.easyssh.ui.screens.ProfilesScreen
import `in`.pranavakshit.easyssh.ui.screens.RemoteDesktopScreen
import `in`.pranavakshit.easyssh.ui.screens.SettingsScreen
import `in`.pranavakshit.easyssh.ui.screens.TerminalScreen
import `in`.pranavakshit.easyssh.ui.theme.EasySSHTheme
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream

class MainActivity : FragmentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private var pendingKeySelection: ((String) -> Unit)? = null

    private val pickKeyFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            val keyPath = copyFileToInternalStorage(it, this)
            pendingKeySelection?.invoke(keyPath)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val prefs by viewModel.preferences.collectAsState()
            LaunchedEffect(prefs.flagSecureEnabled) {
                if (prefs.flagSecureEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            EasySSHTheme(themeMode = prefs.themeMode) {
                var openLegalUrl by remember { mutableStateOf<String?>(null) }
                CompositionLocalProvider(LocalOpenLegalDoc provides { url -> openLegalUrl = url }) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        AppNavigation(viewModel, onPickKey = { callback ->
                            pendingKeySelection = callback
                            pickKeyFile.launch("*/*")
                        })
                    }
                    openLegalUrl?.let { url ->
                        LegalDocDialog(
                            initialUrlOrPath = url,
                            apiBase = prefs.syncServerUrl,
                            onDismiss = { openLegalUrl = null },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onAppResumed()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
        // Always flush local changes synchronously when backgrounded via Home or Recents
        // without hijacking Home/Recents navigation so KeepAliveService stays active.
        viewModel.flushLocalSync()
    }

    private fun copyFileToInternalStorage(uri: Uri, context: Context): String {
        val keysDir = File(context.filesDir, "keys")
        if (!keysDir.exists()) keysDir.mkdirs()
        val destFile = File(keysDir, "key_${System.currentTimeMillis()}")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        }
        return destFile.absolutePath
    }
}

@Composable
fun AppNavigation(viewModel: MainViewModel, onPickKey: ((String) -> Unit) -> Unit) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val extra = LocalEasySSHColors.current

    val isConnected by viewModel.isConnected.collectAsState()
    val authChecking by viewModel.authChecking.collectAsState()
    val signedInEmail by viewModel.signedInEmail.collectAsState()
    val deletionScheduledAt by viewModel.deletionScheduledAt.collectAsState()
    val offlineMode by viewModel.offlineMode.collectAsState()
    val syncConflict by viewModel.syncConflict.collectAsState()
    val syncError by viewModel.syncError.collectAsState()
    val recycleProfiles by viewModel.recycleProfiles.collectAsState()
    val recycleKeys by viewModel.recycleKeys.collectAsState()
    val appLocked by viewModel.appLocked.collectAsState()
    val pendingLegalMeta by viewModel.pendingLegalMeta.collectAsState()
    val legalAckBusy by viewModel.legalAckBusy.collectAsState()
    val activeRemoteDesktop by viewModel.activeRemoteDesktop.collectAsState()
    val activeProfile by viewModel.activeProfile.collectAsState()
    val clipboardHistory by viewModel.clipboardHistory.collectAsState()
    val clipboardKillSwitch by viewModel.clipboardKillSwitch.collectAsState()
    val remoteIdleWarnSecs by viewModel.remoteIdleWarnSecs.collectAsState()
    val prefs by viewModel.preferences.collectAsState()

    var editingProfile by remember { mutableStateOf<ConnectionProfile?>(null) }
    var showRecycleBin by remember { mutableStateOf(false) }
    var showClipboardHistory by remember { mutableStateOf(false) }

    var showExitDialog by remember { mutableStateOf(false) }
    var exitSyncing by remember { mutableStateOf(false) }
    var exitSyncError by remember { mutableStateOf<String?>(null) }

    if (authChecking && !isConnected) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("EasySSH", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            SkeletonCard(lines = 3, modifier = Modifier.widthIn(max = 380.dp))
            Spacer(Modifier.height(10.dp))
            SkeletonBox(width = 160.dp, height = 12.dp)
            Spacer(Modifier.height(8.dp))
            Text("Restoring session…", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }

    if (signedInEmail != null && deletionScheduledAt != null) {
        AccountDeletionCountdownScreen(
            email = signedInEmail!!,
            scheduledAtIso = deletionScheduledAt!!,
            viewModel = viewModel,
        )
        return
    }

    if (signedInEmail == null && !offlineMode && !isConnected) {
        AccountScreen(
            viewModel = viewModel,
            fullScreenGate = true,
            onContinueOffline = { viewModel.continueOffline() },
        )
        return
    }

    fun startSyncAndExit() {
        exitSyncing = true
        exitSyncError = null
        scope.launch {
            viewModel.flushLocalSync()
            val stage = withTimeoutOrNull(12_000L) {
                viewModel.syncForExit()
            }
            when (stage) {
                null -> {
                    exitSyncing = false
                    exitSyncError = "Cloud sync timed out (local changes saved)."
                }
                AndroidSyncStage.CONFLICT -> {
                    exitSyncing = false
                    showExitDialog = false
                }
                AndroidSyncStage.ERROR -> {
                    exitSyncing = false
                    exitSyncError = syncError ?: "Could not reach cloud (local changes saved)."
                }
                else -> {
                    exitSyncing = false
                    showExitDialog = false
                    viewModel.disconnect(syncAfter = false)
                    activity?.finish()
                }
            }
        }
    }

    NavHost(navController = navController, startDestination = if (isConnected) "connected" else "home") {
        composable("home") {
            HomeScaffold(
                viewModel = viewModel,
                onAddProfile = {
                    editingProfile = null
                    navController.navigate("profile_editor")
                },
                onEditProfile = { p ->
                    editingProfile = p
                    navController.navigate("profile_editor")
                },
                onConnect = { profile ->
                    viewModel.connect(profile, navController.context) {
                        navController.navigate("connected") {
                            launchSingleTop = true
                        }
                    }
                },
                onReturnToTerminal = {
                    navController.navigate("connected") {
                        launchSingleTop = true
                    }
                },
                onOpenRecycleBin = { showRecycleBin = true },
                onRequestExit = {
                    exitSyncing = false
                    exitSyncError = null
                    showExitDialog = true
                },
            )
        }
        composable("profile_editor") {
            ProfileEditorScreen(
                viewModel = viewModel,
                editing = editingProfile,
                onPickKey = onPickKey,
                onBack = { navController.popBackStack() },
            )
        }
        composable("connected") {
            ConnectedScreen(
                viewModel = viewModel,
                onBackToHosts = {
                    if (!navController.popBackStack("home", inclusive = false)) {
                        navController.navigate("home") {
                            launchSingleTop = true
                        }
                    }
                },
                onDisconnect = {
                    viewModel.disconnect()
                    if (!navController.popBackStack("home", inclusive = false)) {
                        navController.navigate("home") {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                },
            )
        }
    }

    if (appLocked && prefs.biometricLockEnabled) {
        AppLockScreen(
            email = signedInEmail.orEmpty(),
            passkeyChallengeJsonProvider = { viewModel.fetchPasskeyUnlockOptions() },
            onVerifyPasskey = { chId, respJson -> viewModel.verifyPasskeyUnlockResponse(chId, respJson) },
            onVerifyPassword = { pw -> viewModel.verifyAppLockPassword(pw) },
            onUnlocked = { viewModel.unlockApp() },
            onSignOut = {
                viewModel.unlockApp()
                viewModel.logout()
            },
        )
        return
    }

    if (activeRemoteDesktop != null && activeProfile != null) {
        val (rdProto, rdLocalPort, rdRemotePort) = activeRemoteDesktop!!
        RemoteDesktopScreen(
            profile = activeProfile!!,
            protocol = rdProto,
            localPort = rdLocalPort,
            remotePort = rdRemotePort,
            clipboardPaused = clipboardKillSwitch,
            onToggleClipboardPaused = { viewModel.setClipboardKillSwitch(it) },
            onCaptureClipboard = { txt, src -> viewModel.captureClipboard(txt, src) },
            onOpenClipboardHistory = { showClipboardHistory = true },
            onSharedFolderPicked = { uri ->
                viewModel.updateProfile(
                    activeProfile!!.copy(
                        remoteDesktop = activeProfile!!.remoteDesktop.copy(
                            driveShare = true,
                            driveShareUri = uri.toString(),
                        ),
                    ),
                )
            },
            onRerunSetup = { viewModel.clearActiveRemoteDesktop() },
            onUserActivity = { viewModel.bumpRemoteActivity() },
            onDisconnect = { viewModel.clearActiveRemoteDesktop() },
        )
        if (showClipboardHistory) {
            ClipboardHistoryDialog(
                items = clipboardHistory,
                killSwitchOn = clipboardKillSwitch,
                clearSecs = prefs.clipboardClearSecs,
                onToggleKillSwitch = { viewModel.setClipboardKillSwitch(it) },
                onCopy = { item ->
                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cb.setPrimaryClip(ClipData.newPlainText("EasySSH", item.text))
                },
                onRemove = { viewModel.removeClipboardItem(it) },
                onClearAll = { viewModel.clearClipboardHistory() },
                onDismiss = { showClipboardHistory = false },
            )
        }
        return
    }

    if (showRecycleBin) {
        AlertDialog(
            onDismissRequest = { showRecycleBin = false },
            title = { Text("Recycle Bin & Archive (${recycleProfiles.size + recycleKeys.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Days 0–30: Recycle Bin. Days 31–180: Extended Archive. Day 181: automatic permanent purge.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (recycleProfiles.isEmpty() && recycleKeys.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Recycle Bin is empty", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(recycleProfiles, key = { "p:${it.id}" }) { p ->
                                val delMs = if (p.deletedAt > 0L) p.deletedAt else p.updatedAt
                                val elapsed = ((System.currentTimeMillis() - delMs) / 86_400_000L).coerceAtLeast(0L)
                                val isArchive = elapsed > 30L
                                val daysLeft = ((if (isArchive) 180L else 30L) - elapsed).coerceAtLeast(0L)
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, extra.border),
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            "Host: ${p.name} (${if (isArchive) "Archive · ${daysLeft}d till wipe" else "${daysLeft}d in bin"})",
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text("${p.username}@${p.host}:${p.port}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { viewModel.restoreProfile(p.id) }) { Text("Restore") }
                                            TextButton(
                                                colors = ButtonDefaults.textButtonColors(contentColor = extra.danger),
                                                onClick = { viewModel.purgeProfile(p.id) },
                                            ) { Text("Delete Permanently") }
                                        }
                                    }
                                }
                            }
                            items(recycleKeys, key = { "k:${it.id}" }) { k ->
                                val delMs = if (k.deletedAt > 0L) k.deletedAt else k.updatedAt
                                val elapsed = ((System.currentTimeMillis() - delMs) / 86_400_000L).coerceAtLeast(0L)
                                val isArchive = elapsed > 30L
                                val daysLeft = ((if (isArchive) 180L else 30L) - elapsed).coerceAtLeast(0L)
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, extra.border),
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            "SSH Key: ${k.name} (${if (isArchive) "Archive · ${daysLeft}d till wipe" else "${daysLeft}d in bin"})",
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(k.keyType, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { viewModel.restoreKey(k.id) }) { Text("Restore") }
                                            TextButton(
                                                colors = ButtonDefaults.textButtonColors(contentColor = extra.danger),
                                                onClick = { viewModel.purgeKey(k.id) },
                                            ) { Text("Delete Permanently") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showRecycleBin = false }) { Text("Done") }
            },
        )
    }

    syncConflict?.let { c ->
        val localTimes = CrossPlatformVaultCrypto.formatConflictTimestampLines(c.localSummary)
        val cloudTimes = CrossPlatformVaultCrypto.formatConflictTimestampLines(c.cloudSummary)
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Sync Conflict — Choose Version") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Local and cloud vault contents differ. Choose which version to keep:",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, extra.border)) {
                        Column(modifier = Modifier.padding(10.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Local Version", fontWeight = FontWeight.Bold)
                            Text(
                                "${c.localSummary.activeHosts} hosts · ${c.localSummary.activeKeys} keys · ${c.localSummary.recycleBinCount} in Recycle Bin",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text("Saved (local): ${localTimes.currentLocal}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                            localTimes.originalSaved?.let {
                                Text("Saved (origin tz): $it", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, extra.border)) {
                        Column(modifier = Modifier.padding(10.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Cloud Version (v${c.cloudVersion})", fontWeight = FontWeight.Bold)
                            Text(
                                "${c.cloudSummary.activeHosts} hosts · ${c.cloudSummary.activeKeys} keys · ${c.cloudSummary.recycleBinCount} in Recycle Bin",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text("Uploaded (local): ${cloudTimes.currentLocal}", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
                            cloudTimes.originalSaved?.let {
                                Text("Uploaded (origin tz): $it", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { viewModel.resolveSyncConflict(keepLocal = false) }) {
                    Text("Keep Cloud (v${c.cloudVersion})")
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.resolveSyncConflict(keepLocal = true) }) {
                    Text("Keep Local")
                }
            },
        )
    }

    pendingLegalMeta?.let { meta ->
        LegalUpdateDialog(
            meta = meta,
            busy = legalAckBusy,
            onAcknowledge = { viewModel.acknowledgePendingLegal() },
            onSignOut = { viewModel.logout() },
        )
    }

    remoteIdleWarnSecs?.let { secs ->
        AlertDialog(
            onDismissRequest = { viewModel.bumpRemoteActivity() },
            title = { Text("Idle Session Warning") },
            text = { Text("Auto-disconnecting remote session in ${secs}s due to inactivity.") },
            confirmButton = {
                Button(onClick = { viewModel.bumpRemoteActivity() }) { Text("Stay Connected") }
            },
        )
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!exitSyncing) showExitDialog = false
            },
            title = {
                Text(if (exitSyncing) "Exiting EasySSH" else "Exit EasySSH?")
            },
            text = {
                if (exitSyncing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Text("Syncing with cloud…")
                    }
                } else if (exitSyncError != null) {
                    Text(exitSyncError!!, color = extra.danger)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (isConnected) {
                                "An SSH connection is still active. Choose how you want to continue:"
                            } else {
                                "Choose how you want to exit EasySSH:"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                showExitDialog = false
                                viewModel.flushLocalSync()
                                activity?.moveTaskToBack(true)
                            },
                        ) { Text("Keep Running in Background") }
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { startSyncAndExit() },
                        ) { Text("Sync & Exit") }
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = extra.danger, contentColor = Color.White),
                            onClick = {
                                showExitDialog = false
                                viewModel.flushLocalSync()
                                viewModel.disconnect(syncAfter = false)
                                activity?.finish()
                            },
                        ) { Text("Exit") }
                    }
                }
            },
            confirmButton = {
                if (exitSyncError != null && !exitSyncing) {
                    Button(onClick = { startSyncAndExit() }) { Text("Retry") }
                }
            },
            dismissButton = {
                if (!exitSyncing) {
                    if (exitSyncError != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { showExitDialog = false; exitSyncError = null }) { Text("Cancel") }
                            TextButton(onClick = {
                                showExitDialog = false
                                viewModel.disconnect(syncAfter = false)
                                activity?.finish()
                            }) { Text("Exit Anyway") }
                        }
                    } else {
                        TextButton(onClick = { showExitDialog = false }) { Text("Cancel") }
                    }
                }
            },
        )
    }
}

@Composable
private fun AccountDeletionCountdownScreen(
    email: String,
    scheduledAtIso: String,
    viewModel: MainViewModel,
) {
    val busy by viewModel.authBusy.collectAsState()
    val selfCancelAllowed by viewModel.selfCancelAllowed.collectAsState()
    val isOwner by viewModel.isOwner.collectAsState()
    val extra = LocalEasySSHColors.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var note by remember { mutableStateOf("") }

    LaunchedEffect(scheduledAtIso) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val targetMs = remember(scheduledAtIso) {
        CrossPlatformVaultCrypto.parseUtcIsoMillis(scheduledAtIso) ?: (System.currentTimeMillis() + 180L * 86_400_000L)
    }
    val canSelfCancel = isOwner || selfCancelAllowed
    val diffSec = ((targetMs - nowMs) / 1000L).coerceAtLeast(0L)
    val dd = diffSec / 86400L
    val hh = (diffSec % 86400L) / 3600L
    val mm = (diffSec % 3600L) / 60L
    val ss = diffSec % 60L
    val countdown = String.format("%02d:%02d:%02d:%02d left", dd, hh, mm, ss)

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Default.Warning, contentDescription = null, tint = extra.danger, modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(10.dp))
        Text("Account Deletion Requested", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(email, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        Text(
            "Deletion was requested for your account. Your cloud vault, snapshots, devices, and 2FA settings will be permanently deleted in:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, extra.border),
        ) {
            Text(
                text = if (targetMs <= nowMs) "00:00:00:00 left" else countdown,
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = extra.danger,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        if (targetMs > nowMs && canSelfCancel) {
            Button(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
                onClick = { viewModel.cancelAccountDeletion() },
            ) { Text("Cancel Deletion & Restore Account") }
            Spacer(Modifier.height(8.dp))
        } else if (targetMs > nowMs) {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Optional note for review") },
                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
                onClick = { viewModel.submitRetentionRequest("restore", null, note); note = "" },
            ) { Text("Request Account Restoration") }
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = extra.danger, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
                onClick = { viewModel.submitRetentionRequest("permanent_wipe", null, note); note = "" },
            ) { Text("Request Permanent Wipe Now") }
            Spacer(Modifier.height(8.dp))
        }
        OutlinedButton(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().widthIn(max = 360.dp),
            onClick = { viewModel.logout() },
        ) { Text("Sign Out") }
    }
}

@Composable
private fun HomeScaffold(
    viewModel: MainViewModel,
    onAddProfile: () -> Unit,
    onEditProfile: (ConnectionProfile) -> Unit,
    onConnect: (ConnectionProfile) -> Unit,
    onReturnToTerminal: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onRequestExit: () -> Unit,
) {
    val tabHistory = remember { mutableStateListOf(0) }
    val tab = tabHistory.lastOrNull() ?: 0

    fun selectTab(next: Int) {
        if (next == 0) {
            tabHistory.clear()
            tabHistory.add(0)
        } else if (next != tab) {
            tabHistory.add(next)
        }
    }

    // Back always walks one page back along history until reaching Hosts (0),
    // which then triggers the 4-choice Exit dialog.
    BackHandler {
        if (tabHistory.size > 1) {
            tabHistory.removeAt(tabHistory.lastIndex)
        } else {
            onRequestExit()
        }
    }

    val content: @Composable (Modifier) -> Unit = { mod ->
        Box(modifier = mod.fillMaxSize()) {
            when (tab) {
                0 -> ProfilesScreen(
                    viewModel = viewModel,
                    onAddProfile = onAddProfile,
                    onEditProfile = onEditProfile,
                    onConnect = onConnect,
                    onOpenRecycleBin = onOpenRecycleBin,
                    onReturnToTerminal = onReturnToTerminal,
                    onRequestExit = onRequestExit,
                )
                1 -> KeysScreen(viewModel = viewModel, onOpenRecycleBin = onOpenRecycleBin)
                2 -> AccountScreen(viewModel = viewModel, onOpenRecycleBin = onOpenRecycleBin)
                else -> SettingsScreen(viewModel)
            }
        }
    }

    val ctx = LocalContext.current
    val isTv = remember(ctx) { isTvDevice(ctx) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val padH = if (isTv) tvOverscanHorizontal(maxWidth) else 0.dp
        val padV = if (isTv) tvOverscanVertical(maxHeight) else 0.dp
        val useRail = maxWidth >= 600.dp || isTv
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
                NavigationRail {
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Dns, contentDescription = "Hosts") },
                        label = { Text("Hosts") },
                        selected = tab == 0,
                        onClick = { selectTab(0) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Key, contentDescription = "Keys") },
                        label = { Text("Keys") },
                        selected = tab == 1,
                        onClick = { selectTab(1) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Person, contentDescription = "Account") },
                        label = { Text("Account") },
                        selected = tab == 2,
                        onClick = { selectTab(2) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") },
                        selected = tab == 3,
                        onClick = { selectTab(3) },
                    )
                }
                content(Modifier.weight(1f))
            }
        } else {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Dns, contentDescription = "Hosts") },
                            label = { Text("Hosts") },
                            selected = tab == 0,
                            onClick = { selectTab(0) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Key, contentDescription = "Keys") },
                            label = { Text("Keys") },
                            selected = tab == 1,
                            onClick = { selectTab(1) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Person, contentDescription = "Account") },
                            label = { Text("Account") },
                            selected = tab == 2,
                            onClick = { selectTab(2) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") },
                            selected = tab == 3,
                            onClick = { selectTab(3) },
                        )
                    }
                },
            ) { padding ->
                content(Modifier.padding(padding))
            }
        }
    }
}

@Composable
fun ConnectedScreen(
    viewModel: MainViewModel,
    onBackToHosts: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val tabHistory = remember { mutableStateListOf(0) }
    val selectedTab = tabHistory.lastOrNull() ?: 0

    fun selectTab(next: Int) {
        if (next != selectedTab) {
            tabHistory.add(next)
        }
    }

    // Back walks one connected tab back at a time, then back to Hosts (keeping SSH alive)
    BackHandler {
        if (tabHistory.size > 1) {
            tabHistory.removeAt(tabHistory.lastIndex)
        } else {
            onBackToHosts()
        }
    }

    val content: @Composable (Modifier) -> Unit = { mod ->
        Box(modifier = mod.fillMaxSize()) {
            when (selectedTab) {
                0 -> TerminalScreen(viewModel = viewModel, onDisconnect = onDisconnect)
                1 -> ExplorerScreen(viewModel = viewModel, onDisconnect = onDisconnect)
                2 -> MonitorScreen(viewModel = viewModel)
                3 -> ContainersScreen(viewModel = viewModel, onOpenShell = { selectTab(0) })
                else -> OpsExtrasScreen(viewModel = viewModel, onOpenTerminal = { selectTab(0) })
            }
        }
    }

    val ctx = LocalContext.current
    val isTv = remember(ctx) { isTvDevice(ctx) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val padH = if (isTv) tvOverscanHorizontal(maxWidth) else 0.dp
        val padV = if (isTv) tvOverscanVertical(maxHeight) else 0.dp
        val useRail = maxWidth >= 600.dp || isTv
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize().padding(horizontal = padH, vertical = padV)) {
                NavigationRail {
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Terminal, contentDescription = "Terminal") },
                        label = { Text("Terminal") },
                        selected = selectedTab == 0,
                        onClick = { selectTab(0) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Folder, contentDescription = "SFTP") },
                        label = { Text("SFTP") },
                        selected = selectedTab == 1,
                        onClick = { selectTab(1) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.BarChart, contentDescription = "Monitor") },
                        label = { Text("Monitor") },
                        selected = selectedTab == 2,
                        onClick = { selectTab(2) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Inventory2, contentDescription = "Containers") },
                        label = { Text("Docker") },
                        selected = selectedTab == 3,
                        onClick = { selectTab(3) },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.MoreHoriz, contentDescription = "Ops") },
                        label = { Text("Ops") },
                        selected = selectedTab == 4,
                        onClick = { selectTab(4) },
                    )
                }
                content(Modifier.weight(1f))
            }
        } else {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Terminal, contentDescription = "Terminal") },
                            label = { Text("Terminal") },
                            selected = selectedTab == 0,
                            onClick = { selectTab(0) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Folder, contentDescription = "SFTP") },
                            label = { Text("SFTP") },
                            selected = selectedTab == 1,
                            onClick = { selectTab(1) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.BarChart, contentDescription = "Monitor") },
                            label = { Text("Monitor") },
                            selected = selectedTab == 2,
                            onClick = { selectTab(2) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Inventory2, contentDescription = "Containers") },
                            label = { Text("Docker") },
                            selected = selectedTab == 3,
                            onClick = { selectTab(3) },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.MoreHoriz, contentDescription = "Ops") },
                            label = { Text("Ops") },
                            selected = selectedTab == 4,
                            onClick = { selectTab(4) },
                        )
                    }
                },
            ) { padding ->
                content(Modifier.padding(padding))
            }
        }
    }
}
