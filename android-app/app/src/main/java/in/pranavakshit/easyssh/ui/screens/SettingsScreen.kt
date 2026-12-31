package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.ThemeMode
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.LocalOpenLegalDoc
import `in`.pranavakshit.easyssh.ui.components.easySshFocusRing
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    val prefs by viewModel.preferences.collectAsState()
    val knownHosts = viewModel.knownHosts.allEntries()
    val sysDark = isSystemInDarkTheme()
    val extra = LocalEasySSHColors.current

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings", fontWeight = FontWeight.Bold) }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Appearance", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "System is currently ${if (sysDark) "Dark" else "Light"}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.themeMode == mode,
                                onClick = { viewModel.updatePreferences(prefs.copy(themeMode = mode)) },
                                label = { Text(mode.name.lowercase().replaceFirstChar(Char::uppercase)) },
                            )
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("App Lock & Session Timeouts", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Require Biometrics / Passkey / Password", style = MaterialTheme.typography.bodyMedium)
                            Text("Off by default. Keeps SSH & Remote Desktop alive behind lock.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = prefs.biometricLockEnabled,
                            onCheckedChange = { viewModel.updatePreferences(prefs.copy(biometricLockEnabled = it)) },
                        )
                    }
                    if (prefs.biometricLockEnabled) {
                        Text("Re-lock Timeout", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0 to "0s", 60 to "1m", 300 to "5m", 900 to "15m").forEach { (secs, lbl) ->
                                FilterChip(
                                    selected = prefs.appLockTimeoutSecs == secs,
                                    onClick = { viewModel.updatePreferences(prefs.copy(appLockTimeoutSecs = secs)) },
                                    label = { Text(lbl) },
                                )
                            }
                        }
                    }
                    Text("Auto-Disconnect Idle Remote Sessions", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(0 to "Never", 5 to "5m", 15 to "15m", 30 to "30m", 60 to "1h").forEach { (mins, lbl) ->
                            FilterChip(
                                selected = prefs.autoDisconnectMins == mins,
                                onClick = { viewModel.updatePreferences(prefs.copy(autoDisconnectMins = mins)) },
                                label = { Text(lbl) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(10 to "10m", 120 to "2h", 240 to "4h", 480 to "8h").forEach { (mins, lbl) ->
                            FilterChip(
                                selected = prefs.autoDisconnectMins == mins,
                                onClick = { viewModel.updatePreferences(prefs.copy(autoDisconnectMins = mins)) },
                                label = { Text(lbl) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep Screen Awake in Terminal", style = MaterialTheme.typography.bodyMedium)
                            Text("Prevents display sleep while monitoring logs or typing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = prefs.keepScreenAwakeTerminal,
                            onCheckedChange = { viewModel.updatePreferences(prefs.copy(keepScreenAwakeTerminal = it)) },
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Privacy & Security", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = prefs.syncServerUrl,
                        onValueChange = { viewModel.updatePreferences(prefs.copy(syncServerUrl = it)) },
                        label = { Text("Sync Server URL (HTTPS only)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Block Screenshots (FLAG_SECURE)", style = MaterialTheme.typography.bodyMedium)
                            Text("Prevents screenshots & recents previews on sensitive screens.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = prefs.flagSecureEnabled,
                            onCheckedChange = { viewModel.updatePreferences(prefs.copy(flagSecureEnabled = it)) },
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Trusted Host Keys (TOFU)", style = MaterialTheme.typography.titleMedium)
                    if (knownHosts.isEmpty()) {
                        Text("No pinned host keys yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        knownHosts.forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(entry.hostKeyId, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall)
                                    Text(entry.fingerprintSha256, fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = {
                                    val parts = entry.hostKeyId.split(":")
                                    if (parts.size == 2) {
                                        viewModel.knownHosts.remove(parts[0], parts[1].toIntOrNull() ?: 22)
                                    }
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Remove host key")
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extra.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val openLegalDoc = LocalOpenLegalDoc.current
                val apiBase = prefs.syncServerUrl.trimEnd('/')
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Legal & Support", style = MaterialTheme.typography.titleMedium)
                    listOf(
                        "Privacy Policy" to "$apiBase/privacy",
                        "EULA" to "$apiBase/eula",
                        "Terms & Conditions" to "$apiBase/tnc",
                        "Account & Data Deletion" to "$apiBase/account/delete",
                    ).forEach { (label, url) ->
                        TextButton(
                            onClick = { openLegalDoc(url) },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                            modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                        ) {
                            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Text("support@pranavakshit.in", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                }
            }
        }
    }
}
