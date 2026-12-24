package `in`.pranavakshit.easyssh.ui.screens

import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.google.gson.Gson
import com.google.gson.JsonObject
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

    var isRegister by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var easyRecovery by remember { mutableStateOf(true) }
    var accessToken by remember { mutableStateOf<String?>(null) }
    var signedInEmail by remember { mutableStateOf<String?>(null) }
    var recoveryMode by remember { mutableStateOf("easy_recovery") }
    var challengeId by remember { mutableStateOf<String?>(null) }
    var otpCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    suspend fun apiCall(method: String, path: String, bodyJson: String? = null): Pair<Int, JsonObject> =
        withContext(Dispatchers.IO) {
            val conn = (URL("$apiBase$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-EasySSH-Client", "easyssh-android/1.0")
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

    // Touch AutofillType reference to ensure autofill-aware input options cleanly compile across Compose BOM 2024.04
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
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Signed in as $signedInEmail", style = MaterialTheme.typography.titleMedium)
                        Text("Recovery Mode: $recoveryMode", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                                onClick = {
                                    scope.launch {
                                        val (code, _) = apiCall("DELETE", "/v1/account")
                                        if (code in 200..299) {
                                            accessToken = null
                                            signedInEmail = null
                                            snackbar.showSnackbar("Account permanently deleted.")
                                        }
                                    }
                                },
                            ) { Text("Delete Account") }
                            OutlinedButton(onClick = {
                                accessToken = null
                                signedInEmail = null
                            }) { Text("Sign Out") }
                        }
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
                                        challengeId = null
                                        otpCode = ""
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !isRegister, onClick = { isRegister = false }, label = { Text("Sign In") })
                            FilterChip(selected = isRegister, onClick = { isRegister = true }, label = { Text("Create Account") })
                        }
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
                                            password = ""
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
}
