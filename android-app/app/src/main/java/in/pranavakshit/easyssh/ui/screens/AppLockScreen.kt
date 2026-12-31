package `in`.pranavakshit.easyssh.ui.screens

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.fragment.app.FragmentActivity
import `in`.pranavakshit.easyssh.ui.components.easySshFocusRing
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import kotlinx.coroutines.launch

@Composable
fun AppLockScreen(
    email: String,
    passkeyChallengeJsonProvider: suspend () -> Pair<String, String>?, // challengeId to requestJson
    onVerifyPasskey: suspend (challengeId: String, responseJson: String) -> String?,
    onVerifyPassword: suspend (String) -> String?,
    onUnlocked: () -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val extra = LocalEasySSHColors.current
    var showPw by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun launchBiometric() {
        val act = context as? FragmentActivity
        if (act == null) {
            error = "Biometric prompt unavailable — use Passkey or Account Password."
            return
        }
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val executor = ContextCompat.getMainExecutor(act)
        val prompt = BiometricPrompt(
            act,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    error = null
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED && errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                        error = errString.toString()
                    }
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock EasySSH")
            .setSubtitle(if (email.isNotBlank()) "Verify to resume session for $email" else "Verify to continue")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    LaunchedEffect(Unit) {
        if (context is FragmentActivity) {
            launchBiometric()
        }
    }

    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                Text("EasySSH Locked", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Active SSH & Remote Desktop sessions remain alive behind lock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                error?.let {
                    Text(it, color = extra.danger, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }

                Button(
                    modifier = Modifier.fillMaxWidth().easySshFocusRing(RoundedCornerShape(10.dp)),
                    enabled = !busy,
                    onClick = { launchBiometric() },
                ) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Unlock with Biometrics / PIN")
                }

                OutlinedButton(
                    modifier = Modifier.fillMaxWidth().easySshFocusRing(RoundedCornerShape(10.dp)),
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                val pair = passkeyChallengeJsonProvider()
                                    ?: throw IllegalStateException("Could not request passkey challenge.")
                                val cm = CredentialManager.create(context)
                                val req = GetCredentialRequest(listOf(GetPublicKeyCredentialOption(pair.second)))
                                val res = cm.getCredential(context, req)
                                val pk = res.credential as? PublicKeyCredential
                                    ?: throw IllegalStateException("Unsupported credential returned.")
                                val errMsg = onVerifyPasskey(pair.first, pk.authenticationResponseJson)
                                if (errMsg == null) onUnlocked() else error = errMsg
                            } catch (e: Exception) {
                                error = e.message ?: "Passkey unlock cancelled."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Icon(Icons.Default.Key, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Unlock with Passkey")
                }

                if (!showPw) {
                    TextButton(onClick = { showPw = true }) { Text("Use Account Password") }
                } else {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Account Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth().easySshFocusRing(RoundedCornerShape(10.dp)),
                        enabled = !busy && password.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                busy = true
                                error = null
                                val errMsg = onVerifyPassword(password)
                                busy = false
                                if (errMsg == null) {
                                    password = ""
                                    onUnlocked()
                                } else {
                                    error = errMsg
                                }
                            }
                        },
                    ) { Text("Verify & Unlock") }
                }

                TextButton(enabled = !busy, onClick = onSignOut) { Text("Sign Out") }
            }
        }
    }
}
