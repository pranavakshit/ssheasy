package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.AuthMethod
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.data.EnvTags
import `in`.pranavakshit.easyssh.data.RemoteDesktopPrefs
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.EnvTagSelector

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorScreen(
    viewModel: MainViewModel,
    editing: ConnectionProfile?,
    onPickKey: ((String) -> Unit) -> Unit,
    onBack: () -> Unit,
) {
    val keys by viewModel.keys.collectAsState()
    val allProfiles by viewModel.profiles.collectAsState()
    val prefs by viewModel.preferences.collectAsState()

    var name by remember { mutableStateOf(editing?.name ?: "") }
    var host by remember { mutableStateOf(editing?.host ?: "") }
    var portText by remember { mutableStateOf((editing?.port ?: 22).toString()) }
    var username by remember { mutableStateOf(editing?.username ?: "ubuntu") }
    var authMethod by remember { mutableStateOf(editing?.authMethod ?: AuthMethod.PRIVATE_KEY) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var selectedKeyId by remember { mutableStateOf(editing?.keyId) }
    var keyPath by remember { mutableStateOf(editing?.keyFilePath ?: "") }
    var passphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf(editing?.group ?: "") }
    var envTag by remember { mutableStateOf(EnvTags.normalizeTag(editing?.envTag)) }
    var rdPrefs by remember { mutableStateOf(editing?.remoteDesktop ?: RemoteDesktopPrefs()) }
    var notes by remember { mutableStateOf(editing?.notes ?: "") }
    var jumpHostId by remember { mutableStateOf(editing?.jumpHostId) }
    var useSudo by remember { mutableStateOf(editing?.useSudoForOps ?: false) }
    var macAddress by remember { mutableStateOf(editing?.macAddress ?: "") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (editing == null) "New Host" else "Edit Host") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            errorMsg?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Profile Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("Host / IP") }, singleLine = true, modifier = Modifier.weight(2f))
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = group, onValueChange = { group = it }, label = { Text("Group") }, singleLine = true, modifier = Modifier.weight(1f))
            }

            Text("Environment Tag", style = MaterialTheme.typography.labelMedium)
            EnvTagSelector(
                selectedTag = envTag,
                customTags = prefs.customEnvTags,
                hostCounts = viewModel.hostCountsByTag(),
                onSelect = { envTag = it },
                onAddCustomTag = { n, c -> viewModel.addCustomEnvTag(n, c) },
                onDeleteCustomTag = { n -> viewModel.deleteCustomEnvTag(n) },
            )

            Text("Authentication", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = authMethod == AuthMethod.PRIVATE_KEY,
                    onClick = { authMethod = AuthMethod.PRIVATE_KEY },
                    label = { Text("Private Key") },
                )
                FilterChip(
                    selected = authMethod == AuthMethod.PASSWORD,
                    onClick = { authMethod = AuthMethod.PASSWORD },
                    label = { Text("Password") },
                )
            }

            if (authMethod == AuthMethod.PASSWORD) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(if (editing == null) "SSH Password" else "SSH Password (blank keeps saved)") },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle password")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                if (keys.isNotEmpty()) {
                    Text("Saved Key", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedKeyId == null,
                            onClick = { selectedKeyId = null },
                            label = { Text("File Picker") },
                        )
                        keys.forEach { k ->
                            FilterChip(
                                selected = selectedKeyId == k.id,
                                onClick = { selectedKeyId = k.id },
                                label = { Text(k.name) },
                            )
                        }
                    }
                }
                if (selectedKeyId == null) {
                    OutlinedButton(onClick = { onPickKey { path -> keyPath = path } }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (keyPath.isEmpty()) "Select Private Key File" else "Key Selected (${keyPath.substringAfterLast('/')})")
                    }
                }
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Key Passphrase (optional)") },
                    singleLine = true,
                    visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassphrase = !showPassphrase }) {
                            Icon(if (showPassphrase) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle passphrase")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            val jumpCandidates = allProfiles.filter { it.id != editing?.id }
            if (jumpCandidates.isNotEmpty()) {
                var expanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                    OutlinedTextField(
                        value = jumpCandidates.find { it.id == jumpHostId }?.name ?: "None (Direct TCP)",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Jump Host (Bastion)") },
                        modifier = Modifier.menuAnchor().fillMaxWidth(),
                    )
                    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text("None (Direct TCP)") }, onClick = { jumpHostId = null; expanded = false })
                        jumpCandidates.forEach { cand ->
                            DropdownMenuItem(text = { Text("${cand.name} (${cand.host})") }, onClick = { jumpHostId = cand.id; expanded = false })
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Use sudo -n for Docker / Systemd", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = useSudo, onCheckedChange = { useSudo = it })
            }

            OutlinedTextField(
                value = macAddress,
                onValueChange = { macAddress = it },
                label = { Text("Wake-on-LAN MAC (optional)") },
                placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = {
                    val port = portText.toIntOrNull() ?: 22
                    if (name.isBlank() || host.isBlank() || username.isBlank()) {
                        errorMsg = "Name, host, and username are required."
                        return@Button
                    }
                    if (port !in 1..65535) {
                        errorMsg = "Port must be between 1 and 65535."
                        return@Button
                    }
                    if (authMethod == AuthMethod.PRIVATE_KEY && selectedKeyId == null && keyPath.isBlank()) {
                        errorMsg = "Select a saved key or pick a private key file."
                        return@Button
                    }
                    if (editing == null) {
                        viewModel.addProfile(
                            name = name.trim(),
                            host = host.trim(),
                            port = port,
                            username = username.trim(),
                            authMethod = authMethod,
                            password = password.takeIf { it.isNotEmpty() },
                            keyId = selectedKeyId,
                            keyPath = keyPath,
                            passphrase = passphrase.takeIf { it.isNotEmpty() },
                            group = group.trim(),
                            envTag = envTag,
                            notes = notes.trim(),
                            jumpHostId = jumpHostId,
                            useSudoForOps = useSudo,
                            macAddress = macAddress.trim().takeIf { it.isNotEmpty() },
                            remoteDesktop = rdPrefs,
                        )
                    } else {
                        viewModel.updateProfile(
                            profile = editing.copy(
                                name = name.trim(),
                                host = host.trim(),
                                port = port,
                                username = username.trim(),
                                authMethod = authMethod,
                                keyId = selectedKeyId,
                                keyFilePath = keyPath,
                                group = group.trim(),
                                envTag = envTag,
                                notes = notes.trim(),
                                jumpHostId = jumpHostId,
                                useSudoForOps = useSudo,
                                macAddress = macAddress.trim().takeIf { it.isNotEmpty() },
                                remoteDesktop = rdPrefs,
                            ),
                            newPassword = password.takeIf { it.isNotEmpty() },
                            newPassphrase = passphrase.takeIf { it.isNotEmpty() },
                        )
                    }
                    onBack()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (editing == null) "Save Host" else "Save Changes")
            }
        }
    }
}
