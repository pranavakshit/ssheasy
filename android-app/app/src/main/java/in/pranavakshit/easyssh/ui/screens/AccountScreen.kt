package `in`.pranavakshit.easyssh.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto
import `in`.pranavakshit.easyssh.security.QrCodeHelper
import `in`.pranavakshit.easyssh.ui.AndroidSyncStage
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.SkeletonBox
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AccountScreen(
    viewModel: MainViewModel,
    fullScreenGate: Boolean = false,
    onContinueOffline: (() -> Unit)? = null,
    onOpenRecycleBin: () -> Unit = {},
) {
    val prefs by viewModel.preferences.collectAsState()
    val apiBase = prefs.syncServerUrl.trimEnd('/')
    val context = LocalContext.current
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val accessToken by viewModel.accessToken.collectAsState()
    val signedInEmail by viewModel.signedInEmail.collectAsState()
    val recoveryMode by viewModel.recoveryMode.collectAsState()
    val totpEnabled by viewModel.totpEnabled.collectAsState()
    val vaultVersion by viewModel.vaultVersion.collectAsState()
    val snapshotCount by viewModel.snapshotCount.collectAsState()
    val vaultPass by viewModel.vaultPass.collectAsState()
    val challengeId by viewModel.challengeId.collectAsState()
    val totpSecret by viewModel.totpSecret.collectAsState()
    val totpOtpauthUrl by viewModel.totpOtpauthUrl.collectAsState()
    val backupCodes by viewModel.backupCodes.collectAsState()
    val busy by viewModel.authBusy.collectAsState()
    val authMessage by viewModel.authMessage.collectAsState()
    val syncStage by viewModel.syncStage.collectAsState()
    val lastSyncedAtUtc by viewModel.lastSyncedAtUtc.collectAsState()
    val syncError by viewModel.syncError.collectAsState()
    val recycleProfiles by viewModel.recycleProfiles.collectAsState()
    val recycleKeys by viewModel.recycleKeys.collectAsState()
    val isOwner by viewModel.isOwner.collectAsState()
    val neverDeleteApproved by viewModel.neverDeleteApproved.collectAsState()
    val inactivityDeleteDays by viewModel.inactivityDeleteDays.collectAsState()
    val retentionRemaining by viewModel.retentionRequestsRemaining.collectAsState()
    val recycleCount = recycleProfiles.size + recycleKeys.size
    var retentionNote by remember { mutableStateOf("") }

    var authTab by remember { mutableStateOf("login") } // login | register | forgot | reset
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var resetToken by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var easyRecovery by remember { mutableStateOf(true) }
    var backupPass by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var trustDevice30Days by remember { mutableStateOf(true) }
    var totpConfirm by remember { mutableStateOf("") }
    var showManualTotpKey by remember { mutableStateOf(false) }
    var localBusy by remember { mutableStateOf(false) }

    LaunchedEffect(authMessage) {
        val msg = authMessage ?: return@LaunchedEffect
        snackbar.showSnackbar(msg)
        viewModel.consumeAuthMessage()
    }

    LaunchedEffect(totpSecret) {
        if (totpSecret != null) {
            totpConfirm = ""
            showManualTotpKey = false
        }
    }

    fun copyWithAutoClear(label: String, secret: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText(label, secret))
        val secs = prefs.clipboardClearSecs.coerceAtLeast(5)
        scope.launch { snackbar.showSnackbar("$label copied — clears in ${secs}s") }
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { cb.setPrimaryClip(ClipData.newPlainText("", "")) }
        }, secs * 1000L)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (backupPass.length < 8) {
            scope.launch { snackbar.showSnackbar("Enter a backup passphrase (8+ chars) first.") }
            return@rememberLauncherForActivityResult
        }
        localBusy = true
        scope.launch {
            runCatching {
                val envJson = withContext(Dispatchers.Default) {
                    CrossPlatformVaultCrypto.exportEncryptedBackupJson(viewModel.exportVaultPayloadJson(), backupPass)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(envJson.toByteArray(Charsets.UTF_8)) }
                }
                backupPass = ""
                snackbar.showSnackbar("Encrypted .easyssh backup saved.")
            }.onFailure {
                snackbar.showSnackbar("Export failed: ${it.message}")
            }
            localBusy = false
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (backupPass.length < 8) {
            scope.launch { snackbar.showSnackbar("Enter the backup passphrase (8+ chars) first.") }
            return@rememberLauncherForActivityResult
        }
        localBusy = true
        scope.launch {
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                        ?: error("Could not open backup file")
                }
                val pt = withContext(Dispatchers.Default) {
                    CrossPlatformVaultCrypto.importEncryptedBackupJson(raw, backupPass)
                }
                val count = viewModel.mergeVaultPayloadJson(pt)
                backupPass = ""
                snackbar.showSnackbar("Imported encrypted backup ($count item(s) merged).")
            }.onFailure {
                snackbar.showSnackbar("Import failed: ${it.message}")
            }
            localBusy = false
        }
    }

    val isBusy = busy || localBusy

    val authCard: @Composable () -> Unit = {
        if (challengeId != null) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
            ) {
                Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Two-Factor Verification", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = otpCode,
                        onValueChange = { otpCode = it },
                        label = { Text("6-digit code or backup code") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { trustDevice30Days = !trustDevice30Days },
                    ) {
                        Checkbox(
                            checked = trustDevice30Days,
                            onCheckedChange = { trustDevice30Days = it },
                        )
                        Text(
                            "Skip 2FA on this device for 30 days",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Button(
                        enabled = !isBusy && otpCode.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val c = otpCode
                            otpCode = ""
                            viewModel.verify2fa(c, trustDevice30Days)
                        },
                    ) { Text("Verify & Sign In") }
                    TextButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            otpCode = ""
                            viewModel.cancel2faChallenge()
                        },
                    ) { Text("Back") }
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
            ) {
                Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = authTab == "login", onClick = { authTab = "login" }, label = { Text("Sign In") })
                        FilterChip(selected = authTab == "register", onClick = { authTab = "register" }, label = { Text("Register") })
                        FilterChip(selected = authTab == "forgot", onClick = { authTab = "forgot" }, label = { Text("Forgot") })
                        FilterChip(selected = authTab == "reset", onClick = { authTab = "reset" }, label = { Text("Reset") })
                    }
                    when (authTab) {
                        "forgot" -> {
                            OutlinedTextField(
                                value = email,
                                onValueChange = { email = it },
                                label = { Text("Registered Email") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                enabled = !isBusy && email.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { viewModel.forgotPassword(email) },
                            ) { Text("Send Reset Link") }
                        }
                        "reset" -> {
                            OutlinedTextField(
                                value = resetToken,
                                onValueChange = { resetToken = it },
                                label = { Text("Reset Token") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = newPassword,
                                onValueChange = { newPassword = it },
                                label = { Text("New Password (10+ chars)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                enabled = !isBusy && resetToken.isNotBlank() && newPassword.length >= 10,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    viewModel.resetPassword(resetToken, newPassword) {
                                        newPassword = ""
                                        resetToken = ""
                                        authTab = "login"
                                    }
                                },
                            ) { Text("Reset Password") }
                        }
                        else -> {
                            val isRegister = authTab == "register"
                            OutlinedTextField(
                                value = email,
                                onValueChange = { email = it },
                                label = { Text("Email") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text(if (isRegister) "New Password (10+ chars)" else "Password") },
                                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showPass = !showPass }) {
                                        Icon(
                                            if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = "Toggle password",
                                        )
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (isRegister) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = easyRecovery, onClick = { easyRecovery = true }, label = { Text("Easy Recovery") })
                                    FilterChip(selected = !easyRecovery, onClick = { easyRecovery = false }, label = { Text("Zero-Knowledge") })
                                }
                                Text(
                                    if (easyRecovery) {
                                        "Upfront Notice: Easy Recovery wraps your vault DEK with an isolated server recovery key so password resets keep all backups. Switch anytime."
                                    } else {
                                        "Zero-Knowledge stores zero recovery keys on the server. Save your Recovery Key safely!"
                                    },
                                    color = if (easyRecovery) extra.warning else extra.success,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Button(
                                enabled = !isBusy && email.isNotBlank() && password.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val pw = password
                                    password = ""
                                    if (isRegister) {
                                        viewModel.register(email, pw, easyRecovery)
                                    } else {
                                        viewModel.login(email, pw)
                                    }
                                },
                            ) { Text(if (isRegister) "Create Account" else "Sign In") }
                        }
                    }
                    if (onContinueOffline != null) {
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onContinueOffline,
                        ) { Text("Continue Offline (Local Only)") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            "Privacy" to "$apiBase/privacy",
                            "EULA" to "$apiBase/eula",
                            "Terms" to "$apiBase/tnc",
                            "Deletion" to "$apiBase/account/delete",
                        ).forEach { (label, url) ->
                            TextButton(onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            }) { Text(label, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            if (!fullScreenGate) {
                TopAppBar(title = { Text("Account & Sync", fontWeight = FontWeight.Bold) })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (fullScreenGate && (signedInEmail == null || accessToken == null)) {
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Default.Terminal,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        "EasySSH",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Sign in to stay connected across app restarts, sync encrypted backups, and manage 2FA.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Box(modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth()) {
                    authCard()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (signedInEmail != null && accessToken != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, extra.border),
                    ) {
                        Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Signed in as $signedInEmail", style = MaterialTheme.typography.titleMedium)
                            if (syncStage == AndroidSyncStage.SYNCING && vaultVersion == 0L) {
                                SkeletonBox(modifier = Modifier.fillMaxWidth(0.72f), height = 13.dp)
                            } else {
                                Text(
                                    "Mode: $recoveryMode · Vault: v$vaultVersion · Snapshots: $snapshotCount/10 · Status: ${syncStage.name.lowercase()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            lastSyncedAtUtc?.let { ts ->
                                Text(
                                    "Last synced: ${CrossPlatformVaultCrypto.formatAtOffset(ts, CrossPlatformVaultCrypto.currentTzOffsetMinutes(), CrossPlatformVaultCrypto.currentTzName())}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            syncError?.let { err ->
                                Text(err, style = MaterialTheme.typography.bodySmall, color = extra.danger)
                            }
                            if (syncStage == AndroidSyncStage.NEEDS_UNLOCK) {
                                Text(
                                    "Enter your account password once below to unlock automatic encrypted cloud sync.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extra.warning,
                                )
                            }
                            OutlinedTextField(
                                value = vaultPass,
                                onValueChange = { viewModel.setVaultPass(it) },
                                label = { Text("Vault Encryption Password (only needed to unlock/override)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !isBusy && syncStage != AndroidSyncStage.SYNCING,
                                    onClick = {
                                        if (vaultPass.isNotEmpty()) viewModel.unlockAndSync(vaultPass)
                                        else viewModel.syncNow("manual")
                                    },
                                ) { Text(if (syncStage == AndroidSyncStage.SYNCING) "Syncing…" else "Sync Now") }
                                OutlinedButton(
                                    enabled = !isBusy && vaultPass.isNotEmpty(),
                                    onClick = { viewModel.pushCloudVault() },
                                ) { Text("Force Push") }
                                OutlinedButton(
                                    enabled = !isBusy && vaultPass.isNotEmpty(),
                                    onClick = { viewModel.pullCloudVault() },
                                ) { Text("Force Pull") }
                                OutlinedButton(onClick = onOpenRecycleBin) {
                                    Text("Recycle Bin${if (recycleCount > 0) " ($recycleCount)" else ""}")
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val nextMode = if (recoveryMode == "zero_knowledge") "easy_recovery" else "zero_knowledge"
                                OutlinedButton(onClick = { viewModel.switchRecoveryMode(nextMode) }) {
                                    Text("Switch to $nextMode")
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (totpEnabled) {
                                    OutlinedButton(onClick = { viewModel.revokeTrustedDevices() }) {
                                        Text("Revoke Trusted Devices")
                                    }
                                    OutlinedButton(onClick = { viewModel.disable2fa() }) {
                                        Text("Disable 2FA")
                                    }
                                } else {
                                    OutlinedButton(onClick = { viewModel.start2faSetup() }) {
                                        Text("Enable 2FA")
                                    }
                                }
                                OutlinedButton(onClick = { viewModel.logout() }) {
                                    Text("Sign Out")
                                }
                            }
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                                onClick = { viewModel.deleteAccountPermanently() },
                            ) { Text("Schedule Account Deletion (180d)") }
                        }
                    }

                    // Privacy & Retention Lifecycle Card
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, extra.border),
                    ) {
                        Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Privacy & Retention${if (isOwner) " (Owner — Unrestricted)" else ""}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "Deleted items: Recycle Bin (Days 0–30) → Extended Archive (Days 31–180) → Permanent wipe (Day 181). " +
                                    "Inactivity auto-delete: ${if (neverDeleteApproved) "Never (Approved)" else "${inactivityDeleteDays ?: 365} days"}.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (isOwner || !neverDeleteApproved) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(30, 60, 90, 180, 365).forEach { d ->
                                        FilterChip(
                                            selected = !neverDeleteApproved && (inactivityDeleteDays ?: 365) == d,
                                            onClick = { viewModel.updateInactivityDays(d) },
                                            label = { Text("${d}d") },
                                        )
                                    }
                                    if (isOwner) {
                                        FilterChip(
                                            selected = neverDeleteApproved,
                                            onClick = { viewModel.updateInactivityDays(null) },
                                            label = { Text("Never") },
                                        )
                                    }
                                }
                            }
                            if (!isOwner) {
                                Text(
                                    "Requests remaining: $retentionRemaining / 5 per 30 min",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = retentionNote,
                                    onValueChange = { retentionNote = it },
                                    label = { Text("Optional note for request") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (neverDeleteApproved) {
                                    OutlinedButton(
                                        enabled = retentionRemaining > 0,
                                        onClick = {
                                            viewModel.submitRetentionRequest("enable_auto_delete", 365, retentionNote)
                                            retentionNote = ""
                                        },
                                    ) { Text("Request Switch Back to Auto-Delete (365d)") }
                                } else {
                                    OutlinedButton(
                                        enabled = retentionRemaining > 0,
                                        onClick = {
                                            viewModel.submitRetentionRequest("never_delete", null, retentionNote)
                                            retentionNote = ""
                                        },
                                    ) { Text("Request Never-Delete Exemption") }
                                }
                            }
                        }
                    }
                } else {
                    authCard()
                }

                // Offline .easyssh Backup (available signed in OR offline!)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, extra.border),
                ) {
                    Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Offline Encrypted Backup (.easyssh)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Cross-compatible with Windows & Web (Argon2id + HKDF-SHA256 + AES-256-GCM).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = backupPass,
                            onValueChange = { backupPass = it },
                            label = { Text("Backup Passphrase (8+ chars)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !isBusy, onClick = { exportLauncher.launch("easyssh-backup.easyssh") }) {
                                Text("Export .easyssh")
                            }
                            OutlinedButton(enabled = !isBusy, onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*")) }) {
                                Text("Import .easyssh")
                            }
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, extra.border),
                ) {
                    Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Legal & Deletion", style = MaterialTheme.typography.titleMedium)
                        listOf(
                            "Privacy Policy" to "$apiBase/privacy",
                            "EULA" to "$apiBase/eula",
                            "Terms & Conditions" to "$apiBase/tnc",
                            "Account Deletion Page" to "$apiBase/account/delete",
                        ).forEach { (label, url) ->
                            TextButton(onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            }) { Text(label) }
                        }
                    }
                }
            }
        }
    }

    if (totpSecret != null) {
        val qrBitmap = remember(totpOtpauthUrl) {
            totpOtpauthUrl?.let { QrCodeHelper.generateImageBitmap(it, 640) }
        }
        AlertDialog(
            onDismissRequest = { viewModel.dismissTotpSetup() },
            title = { Text("Scan QR Code to Enable 2FA") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Scan this QR code in Google Authenticator, Bitwarden, Authy, 1Password, or any TOTP app:",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .background(Color.White, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap,
                                contentDescription = "2FA setup QR code",
                                modifier = Modifier.size(196.dp),
                            )
                        }
                    }
                    TextButton(onClick = { showManualTotpKey = !showManualTotpKey }) {
                        Text(if (showManualTotpKey) "Hide setup key" else "Can't scan? Enter setup key manually")
                    }
                    if (showManualTotpKey) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(totpSecret!!, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = { copyWithAutoClear("2FA Setup Key", totpSecret!!) }) {
                                Text("Copy Setup Key")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = totpConfirm,
                        onValueChange = { totpConfirm = it },
                        label = { Text("6-digit verification code") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = totpConfirm.isNotBlank(),
                    onClick = { viewModel.enable2fa(totpConfirm) },
                ) { Text("Verify & Enable") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissTotpSetup() }) { Text("Cancel") }
            },
        )
    }

    if (backupCodes != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissBackupCodes() },
            title = { Text("Save Single-Use Backup Codes") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Shown only once and stored hashed on the server.")
                    Text(backupCodes!!.joinToString("\n"), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.dismissBackupCodes() }) { Text("I Saved Them") }
            },
            dismissButton = {
                TextButton(onClick = { copyWithAutoClear("Backup Codes", backupCodes!!.joinToString("\n")) }) {
                    Text("Copy All")
                }
            },
        )
    }
}
