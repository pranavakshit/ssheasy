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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.AutofillType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.google.gson.JsonObject
import `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun AccountScreen(viewModel: MainViewModel) {
    val prefs by viewModel.preferences.collectAsState()
    val apiBase = prefs.syncServerUrl.trimEnd('/')
    val context = LocalContext.current
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val gson = remember { Gson() }

    var authTab by remember { mutableStateOf("login") } // login | register | forgot | reset
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var resetToken by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var easyRecovery by remember { mutableStateOf(true) }

    var accessToken by remember { mutableStateOf<String?>(null) }
    var signedInEmail by remember { mutableStateOf<String?>(null) }
    var recoveryMode by remember { mutableStateOf("easy_recovery") }
    var totpEnabled by remember { mutableStateOf(false) }
    var vaultVersion by remember { mutableStateOf(0L) }
    var snapshotCount by remember { mutableStateOf(0) }
    var vaultPass by remember { mutableStateOf("") }
    var backupPass by remember { mutableStateOf("") }

    var challengeId by remember { mutableStateOf<String?>(null) }
    var otpCode by remember { mutableStateOf("") }
    var totpSecret by remember { mutableStateOf<String?>(null) }
    var totpConfirm by remember { mutableStateOf("") }
    var backupCodes by remember { mutableStateOf<List<String>?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun copyWithAutoClear(label: String, secret: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText(label, secret))
        val secs = prefs.clipboardClearSecs.coerceAtLeast(5)
        scope.launch { snackbar.showSnackbar("$label copied — clears in ${secs}s") }
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { cb.setPrimaryClip(ClipData.newPlainText("", "")) }
        }, secs * 1000L)
    }

    suspend fun apiCall(method: String, path: String, bodyJson: String? = null): Pair<Int, JsonObject> =
        withContext(Dispatchers.IO) {
            val conn = (URL("$apiBase$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 12_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-EasySSH-Client", "easyssh-android/1.1")
                accessToken?.let { setRequestProperty("Authorization", "Bearer $it") }
                if (bodyJson != null) {
                    doOutput = true
                    outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            val obj = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
            code to obj
        }

    fun refreshVaultMeta() {
        scope.launch {
            val (code, json) = apiCall("GET", "/v1/vault")
            if (code in 200..299) {
                val v = json.get("vault")?.takeUnless { it.isJsonNull }?.asJsonObject
                vaultVersion = v?.get("version")?.asLong ?: 0L
                snapshotCount = json.getAsJsonArray("snapshots")?.size() ?: 0
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (backupPass.length < 8) {
            scope.launch { snackbar.showSnackbar("Enter a backup passphrase (8+ chars) first.") }
            return@rememberLauncherForActivityResult
        }
        busy = true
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
            busy = false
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
        busy = true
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
            busy = false
        }
    }

    val _autofillHint = AutofillType.EmailAddress

    Scaffold(
        topBar = { TopAppBar(title = { Text("Account & Sync", fontWeight = FontWeight.Bold) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (signedInEmail != null && accessToken != null) {
                // Cloud Vault Sync Card
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Signed in as $signedInEmail", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Mode: $recoveryMode · Vault: v$vaultVersion · Snapshots: $snapshotCount/10",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = vaultPass,
                            onValueChange = { vaultPass = it },
                            label = { Text("Vault Encryption Password (RAM only)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !busy && vaultPass.isNotEmpty(),
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        runCatching {
                                            val body = withContext(Dispatchers.Default) {
                                                CrossPlatformVaultCrypto.buildCloudPushBodyJson(
                                                    viewModel.exportVaultPayloadJson(),
                                                    signedInEmail!!,
                                                    vaultPass,
                                                    vaultVersion,
                                                    recoveryMode,
                                                )
                                            }
                                            val (code, json) = apiCall("PUT", "/v1/vault", body)
                                            when {
                                                code == 409 -> snackbar.showSnackbar("Newer cloud version exists — tap Pull first.")
                                                code in 200..299 -> {
                                                    vaultVersion = json.get("version")?.asLong ?: (vaultVersion + 1)
                                                    snackbar.showSnackbar("Encrypted vault pushed (v$vaultVersion).")
                                                }
                                                else -> snackbar.showSnackbar(json.get("error")?.asString ?: "Push failed ($code)")
                                            }
                                        }.onFailure { snackbar.showSnackbar("Push failed: ${it.message}") }
                                        busy = false
                                    }
                                },
                            ) { Text("Push Vault") }
                            OutlinedButton(
                                enabled = !busy && vaultPass.isNotEmpty(),
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        runCatching {
                                            val (code, json) = apiCall("GET", "/v1/vault")
                                            if (code !in 200..299) error(json.get("error")?.asString ?: "Pull failed")
                                            val v = json.get("vault")?.takeUnless { it.isJsonNull }?.asJsonObject
                                                ?: run {
                                                    snackbar.showSnackbar("No cloud vault backup found yet.")
                                                    return@launch
                                                }
                                            val pt = withContext(Dispatchers.Default) {
                                                CrossPlatformVaultCrypto.decryptCloudPullJson(
                                                    v.get("ciphertextB64").asString,
                                                    v.get("nonceB64").asString,
                                                    v.get("kdfSaltB64").asString,
                                                    v.get("clientWrappedDekB64").asString,
                                                    signedInEmail!!,
                                                    vaultPass,
                                                )
                                            }
                                            val count = viewModel.mergeVaultPayloadJson(pt)
                                            vaultVersion = v.get("version").asLong
                                            snapshotCount = json.getAsJsonArray("snapshots")?.size() ?: 0
                                            snackbar.showSnackbar("Restored v$vaultVersion ($count item(s) merged).")
                                        }.onFailure { snackbar.showSnackbar("Pull failed: ${it.message}") }
                                        busy = false
                                    }
                                },
                            ) { Text("Pull & Restore") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val nextMode = if (recoveryMode == "zero_knowledge") "easy_recovery" else "zero_knowledge"
                            OutlinedButton(onClick = {
                                scope.launch {
                                    val body = """{"targetMode":"$nextMode","pruneSnapshots":false}"""
                                    val (code, json) = apiCall("PUT", "/v1/vault/recovery-mode", body)
                                    if (code in 200..299) {
                                        recoveryMode = nextMode
                                        snackbar.showSnackbar("Switched to $nextMode")
                                    } else {
                                        snackbar.showSnackbar(json.get("error")?.asString ?: "Switch failed")
                                    }
                                }
                            }) { Text("Switch to $nextMode") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (totpEnabled) {
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val (code, _) = apiCall("POST", "/v1/auth/2fa/disable")
                                        if (code in 200..299) {
                                            totpEnabled = false
                                            snackbar.showSnackbar("2FA disabled.")
                                        }
                                    }
                                }) { Text("Disable 2FA") }
                            } else {
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val (code, json) = apiCall("POST", "/v1/auth/2fa/setup")
                                        if (code in 200..299) {
                                            totpSecret = json.get("secret")?.asString
                                            totpConfirm = ""
                                        } else {
                                            snackbar.showSnackbar(json.get("error")?.asString ?: "2FA setup failed")
                                        }
                                    }
                                }) { Text("Enable 2FA") }
                            }
                            OutlinedButton(onClick = {
                                accessToken = null
                                signedInEmail = null
                                vaultPass = ""
                            }) { Text("Sign Out") }
                        }
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                            onClick = {
                                scope.launch {
                                    val (code, _) = apiCall("DELETE", "/v1/account")
                                    if (code in 200..299) {
                                        accessToken = null
                                        signedInEmail = null
                                        vaultPass = ""
                                        snackbar.showSnackbar("Account permanently deleted.")
                                    }
                                }
                            },
                        ) { Text("Delete Account Permanently") }
                    }
                }
            } else if (challengeId != null) {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Two-Factor Challenge", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = otpCode,
                            onValueChange = { otpCode = it },
                            label = { Text("6-digit code or backup code") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                busy = true
                                scope.launch {
                                    val body = gson.toJson(mapOf("challengeId" to challengeId, "code" to otpCode, "deviceLabel" to "Android"))
                                    val (code, json) = apiCall("POST", "/v1/auth/login/2fa", body)
                                    if (code in 200..299) {
                                        accessToken = json.get("accessToken")?.asString
                                        val u = json.getAsJsonObject("user")
                                        signedInEmail = u?.get("email")?.asString
                                        recoveryMode = u?.get("recoveryMode")?.asString ?: "easy_recovery"
                                        totpEnabled = u?.get("totpEnabled")?.asBoolean ?: false
                                        vaultPass = password
                                        password = ""
                                        challengeId = null
                                        otpCode = ""
                                        refreshVaultMeta()
                                    } else {
                                        snackbar.showSnackbar(json.get("error")?.asString ?: "2FA failed")
                                    }
                                    busy = false
                                }
                            },
                        ) { Text("Verify") }
                    }
                }
            } else {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        busy = true
                                        scope.launch {
                                            val (_, json) = apiCall("POST", "/v1/auth/forgot-password", gson.toJson(mapOf("email" to email)))
                                            snackbar.showSnackbar(json.get("message")?.asString ?: "Reset instructions sent if account exists.")
                                            busy = false
                                        }
                                    },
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
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        busy = true
                                        scope.launch {
                                            val (code, json) = apiCall("POST", "/v1/auth/reset-password", gson.toJson(mapOf("token" to resetToken.trim(), "newPassword" to newPassword)))
                                            if (code in 200..299) {
                                                newPassword = ""
                                                resetToken = ""
                                                authTab = "login"
                                                val kept = json.get("vaultPreserved")?.asBoolean == true
                                                snackbar.showSnackbar(if (kept) "Password reset! Easy Recovery vault preserved." else "Password reset! Use Recovery Key for prior Zero-Knowledge backups.")
                                            } else {
                                                snackbar.showSnackbar(json.get("error")?.asString ?: "Reset failed")
                                            }
                                            busy = false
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
                                    modifier = Modifier.fillMaxWidth().semantics { },
                                )
                                OutlinedTextField(
                                    value = password,
                                    onValueChange = { password = it },
                                    label = { Text(if (isRegister) "New Password (10+ chars)" else "Password") },
                                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { showPass = !showPass }) {
                                            Icon(if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle password")
                                        }
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (isRegister) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        busy = true
                                        scope.launch {
                                            val path = if (isRegister) "/v1/auth/register" else "/v1/auth/login"
                                            val payload = if (isRegister) {
                                                mapOf("email" to email, "password" to password, "recoveryMode" to if (easyRecovery) "easy_recovery" else "zero_knowledge", "deviceLabel" to "Android")
                                            } else {
                                                mapOf("email" to email, "password" to password, "deviceLabel" to "Android")
                                            }
                                            val (code, json) = apiCall("POST", path, gson.toJson(payload))
                                            if (code in 200..299) {
                                                if (json.get("requires2fa")?.asBoolean == true) {
                                                    challengeId = json.get("challengeId")?.asString
                                                } else {
                                                    accessToken = json.get("accessToken")?.asString
                                                    val u = json.getAsJsonObject("user")
                                                    signedInEmail = u?.get("email")?.asString
                                                    recoveryMode = u?.get("recoveryMode")?.asString ?: "easy_recovery"
                                                    totpEnabled = u?.get("totpEnabled")?.asBoolean ?: false
                                                    vaultPass = password
                                                    password = ""
                                                    refreshVaultMeta()
                                                }
                                            } else {
                                                snackbar.showSnackbar(json.get("error")?.asString ?: "Auth failed ($code)")
                                            }
                                            busy = false
                                        }
                                    },
                                ) { Text(if (isRegister) "Create Account" else "Sign In") }
                            }
                        }
                    }
                }
            }

            // Offline .easyssh Backup (available signed in OR signed out!)
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = { exportLauncher.launch("easyssh-backup.easyssh") }) {
                            Text("Export .easyssh")
                        }
                        OutlinedButton(enabled = !busy, onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*")) }) {
                            Text("Import .easyssh")
                        }
                    }
                }
            }

            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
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

    if (totpSecret != null) {
        AlertDialog(
            onDismissRequest = { totpSecret = null },
            title = { Text("Set Up Authenticator 2FA") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Secret key:", style = MaterialTheme.typography.bodySmall)
                    Text(totpSecret!!, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    OutlinedButton(onClick = { copyWithAutoClear("2FA Secret", totpSecret!!) }) { Text("Copy Secret") }
                    OutlinedTextField(
                        value = totpConfirm,
                        onValueChange = { totpConfirm = it },
                        label = { Text("6-digit verification code") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val (code, json) = apiCall("POST", "/v1/auth/2fa/enable", gson.toJson(mapOf("code" to totpConfirm)))
                        if (code in 200..299) {
                            totpEnabled = true
                            totpSecret = null
                            val arr = json.getAsJsonArray("backupCodes")
                            backupCodes = arr?.map { it.asString } ?: emptyList()
                        } else {
                            snackbar.showSnackbar(json.get("error")?.asString ?: "Invalid code")
                        }
                    }
                }) { Text("Enable") }
            },
            dismissButton = { TextButton(onClick = { totpSecret = null }) { Text("Cancel") } },
        )
    }

    if (backupCodes != null) {
        AlertDialog(
            onDismissRequest = { backupCodes = null },
            title = { Text("Save Single-Use Backup Codes") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Shown only once and stored hashed on the server.")
                    Text(backupCodes!!.joinToString("\n"), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = { Button(onClick = { backupCodes = null }) { Text("I Saved Them") } },
            dismissButton = { TextButton(onClick = { copyWithAutoClear("Backup Codes", backupCodes!!.joinToString("\n")) }) { Text("Copy All") } },
        )
    }
}
