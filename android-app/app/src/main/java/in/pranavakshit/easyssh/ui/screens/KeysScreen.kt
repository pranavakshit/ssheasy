package `in`.pranavakshit.easyssh.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.StoredKeyRecord
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeysScreen(viewModel: MainViewModel, onOpenRecycleBin: () -> Unit = {}) {
    val keys by viewModel.keys.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val recycleProfiles by viewModel.recycleProfiles.collectAsState()
    val recycleKeys by viewModel.recycleKeys.collectAsState()
    val recycleCount = recycleProfiles.size + recycleKeys.size
    val context = LocalContext.current
    val extra = LocalEasySSHColors.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showGen by remember { mutableStateOf(false) }
    var genName by remember { mutableStateOf("easyssh-android-ed25519") }
    var deployKey by remember { mutableStateOf<StoredKeyRecord?>(null) }
    var deployProfileId by remember { mutableStateOf<String?>(null) }
    var toastMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            toastMsg = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SSH Keys", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onOpenRecycleBin) {
                        BadgedBox(
                            badge = {
                                if (recycleCount > 0) {
                                    Badge { Text("$recycleCount") }
                                }
                            },
                        ) {
                            Icon(Icons.Default.RestoreFromTrash, contentDescription = "Recycle Bin")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showGen = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Generate Ed25519") },
            )
        },
    ) { padding ->
        if (keys.isEmpty()) {
            Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("No SSH keys stored yet", style = MaterialTheme.typography.titleMedium)
                    Text("Generate Ed25519 keys offline and deploy in 1 click.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(keys, key = { it.id }) { key ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, extra.border),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(key.name, style = MaterialTheme.typography.titleMedium)
                                IconButton(onClick = {
                                    viewModel.deleteKey(key.id)
                                    toastMsg = "Moved \"${key.name}\" to Recycle Bin (30d)"
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete key")
                                }
                            }
                            Text(key.fingerprint, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            key.warning?.let {
                                Text(it, color = extra.warning, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("SSH Public Key", key.publicKey))
                                    toastMsg = "Public key copied"
                                }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Copy Pubkey")
                                }
                                Button(
                                    enabled = profiles.isNotEmpty(),
                                    onClick = {
                                        deployKey = key
                                        deployProfileId = profiles.firstOrNull()?.id
                                    },
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Deploy")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showGen) {
        AlertDialog(
            onDismissRequest = { showGen = false },
            title = { Text("Generate Ed25519 Key") },
            text = {
                OutlinedTextField(
                    value = genName,
                    onValueChange = { genName = it },
                    label = { Text("Key Name / Comment") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            dismissButton = { TextButton(onClick = { showGen = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    if (genName.isNotBlank()) {
                        viewModel.generateEd25519Key(genName.trim())
                        showGen = false
                        toastMsg = "Generated Ed25519 key pair"
                    }
                }) { Text("Generate") }
            },
        )
    }

    deployKey?.let { key ->
        AlertDialog(
            onDismissRequest = { deployKey = null },
            title = { Text("Deploy ${key.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Select a host to install this public key into ~/.ssh/authorized_keys.", style = MaterialTheme.typography.bodySmall)
                    profiles.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            RadioButton(selected = deployProfileId == p.id, onClick = { deployProfileId = p.id })
                            Text("${p.name} (${p.username}@${p.host})")
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { deployKey = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    val target = profiles.find { it.id == deployProfileId }
                    if (target != null) {
                        viewModel.deployPublicKey(key, target, context) { msg -> toastMsg = msg }
                        deployKey = null
                    }
                }) { Text("Install Key") }
            },
        )
    }
}
