package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.AuthMethod
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.data.EnvTag
import `in`.pranavakshit.easyssh.data.HostKeyVerificationResult
import `in`.pranavakshit.easyssh.services.HandshakeStep
import `in`.pranavakshit.easyssh.services.StepState
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily

@Composable
fun EnvTagBadge(tag: EnvTag) {
    val extra = LocalEasySSHColors.current
    val (label, tint) = when (tag) {
        EnvTag.PROD -> "PROD" to extra.danger
        EnvTag.STAGING -> "STAGING" to extra.warning
        EnvTag.DEV -> "DEV" to extra.success
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.65f)),
    ) {
        Text(
            text = label,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilesScreen(
    viewModel: MainViewModel,
    onAddProfile: () -> Unit,
    onEditProfile: (ConnectionProfile) -> Unit,
    onConnect: (ConnectionProfile) -> Unit,
    onOpenRecycleBin: () -> Unit = {},
    onReturnToTerminal: () -> Unit = {},
    onRequestExit: () -> Unit = {},
) {
    val profiles by viewModel.profiles.collectAsState(initial = emptyList())
    val recycleProfiles by viewModel.recycleProfiles.collectAsState()
    val recycleKeys by viewModel.recycleKeys.collectAsState()
    val isConnected by viewModel.isConnected.collectAsState()
    val isReconnecting by viewModel.isReconnecting.collectAsState()
    val reconnectNextInSecs by viewModel.reconnectNextInSecs.collectAsState()
    val activeProfile by viewModel.activeProfile.collectAsState()
    val connectionError by viewModel.connectionError.collectAsState()
    val isConnecting by viewModel.isConnecting.collectAsState()
    val handshakeSteps by viewModel.handshakeSteps.collectAsState()
    val hostKeyPrompt by viewModel.hostKeyPrompt.collectAsState()
    val extra = LocalEasySSHColors.current
    val recycleCount = recycleProfiles.size + recycleKeys.size

    var search by remember { mutableStateOf("") }
    var selectedGroup by remember { mutableStateOf("ALL") }
    var deleteTarget by remember { mutableStateOf<ConnectionProfile?>(null) }
    var deleteConfirmHost by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(connectionError) {
        connectionError?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    val groups = remember(profiles) {
        profiles.mapNotNull { it.group.trim().takeIf(String::isNotEmpty) }.distinct().sorted()
    }
    val filtered = remember(profiles, search, selectedGroup) {
        val q = search.trim().lowercase()
        profiles
            .filter { selectedGroup == "ALL" || it.group == selectedGroup }
            .filter {
                q.isEmpty() ||
                    it.name.lowercase().contains(q) ||
                    it.host.lowercase().contains(q) ||
                    it.username.lowercase().contains(q) ||
                    it.group.lowercase().contains(q)
            }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("EasySSH", fontWeight = FontWeight.Bold)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                "Direct TCP",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                },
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
                    IconButton(onClick = onRequestExit) {
                        Icon(Icons.Default.PowerSettingsNew, contentDescription = "Exit EasySSH")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAddProfile,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("New Host") },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search name, host, user, group...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (groups.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedGroup == "ALL",
                        onClick = { selectedGroup = "ALL" },
                        label = { Text("All (${profiles.size})") },
                    )
                    groups.forEach { g ->
                        FilterChip(
                            selected = selectedGroup == g,
                            onClick = { selectedGroup = g },
                            label = { Text(g) },
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Default.Dns,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (profiles.isEmpty()) "No SSH hosts saved yet" else "No hosts match your search",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "Credentials stay encrypted in Android Keystore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 84.dp),
                ) {
                    items(filtered, key = { it.id }) { profile ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, extra.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (isConnected && activeProfile?.id == profile.id) onReturnToTerminal()
                                    else onConnect(profile)
                                },
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            profile.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        EnvTagBadge(profile.envTag)
                                        if (activeProfile?.id == profile.id && !isConnected) {
                                            val pillColor = if (isReconnecting) extra.warning else extra.danger
                                            val pillText = if (isReconnecting) {
                                                if ((reconnectNextInSecs ?: 0) > 0) "Reconnecting (${reconnectNextInSecs}s)" else "Reconnecting…"
                                            } else "Disconnected"
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = pillColor.copy(alpha = 0.16f),
                                                border = BorderStroke(1.dp, pillColor.copy(alpha = 0.6f)),
                                            ) {
                                                Text(
                                                    pillText,
                                                    color = pillColor,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Row {
                                        IconButton(onClick = { onEditProfile(profile) }) {
                                            Icon(Icons.Default.Edit, contentDescription = "Edit ${profile.name}")
                                        }
                                        IconButton(onClick = {
                                            deleteTarget = profile
                                            deleteConfirmHost = ""
                                        }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete ${profile.name}")
                                        }
                                    }
                                }
                                Text(
                                    "${profile.username}@${profile.host}:${profile.port}",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (profile.group.isNotBlank()) {
                                        AssistChip(onClick = { selectedGroup = profile.group }, label = { Text(profile.group) })
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            if (profile.authMethod == AuthMethod.PASSWORD) "Password" else "Private Key",
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                    if (profile.useSudoForOps) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = extra.bgElevated,
                                        ) {
                                            Text(
                                                "sudo -n",
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                                if (activeProfile?.id == profile.id && (isConnected || isReconnecting || viewModel.exitReason.collectAsState().value != null)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedButton(onClick = onReturnToTerminal) {
                                            Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Open Terminal")
                                        }
                                        Button(
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = extra.danger,
                                                contentColor = androidx.compose.ui.graphics.Color.White,
                                            ),
                                            onClick = { viewModel.disconnect() },
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Disconnect")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 4-step Handshake Progress Dialog
    if (isConnecting && hostKeyPrompt == null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Connecting via SSH") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (handshakeSteps.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Opening socket...")
                        }
                    } else {
                        handshakeSteps.forEach { step ->
                            HandshakeStepRow(step)
                        }
                    }
                }
            },
            confirmButton = {},
        )
    }

    // TOFU Host Key Verification Dialog
    hostKeyPrompt?.let { prompt ->
        val isChanged = prompt is HostKeyVerificationResult.Changed
        val hostId = when (prompt) {
            is HostKeyVerificationResult.Unknown -> prompt.hostKeyId
            is HostKeyVerificationResult.Changed -> prompt.hostKeyId
            else -> ""
        }
        val fp = when (prompt) {
            is HostKeyVerificationResult.Unknown -> prompt.fingerprintSha256
            is HostKeyVerificationResult.Changed -> prompt.presentedFingerprint
            else -> ""
        }
        val expected = (prompt as? HostKeyVerificationResult.Changed)?.expectedFingerprint

        AlertDialog(
            onDismissRequest = { viewModel.resolveHostKeyPrompt(false) },
            icon = {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (isChanged) extra.danger else extra.warning,
                )
            },
            title = { Text(if (isChanged) "HOST KEY CHANGED!" else "Trust Unknown Host Key?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (isChanged) {
                            "Warning: The server fingerprint changed! This could indicate a MITM attack or a server reinstall."
                        } else {
                            "First connection to $hostId. Verify the SHA-256 fingerprint before trusting."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (expected != null) {
                        Text("Expected: $expected", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelMedium, color = extra.danger)
                    }
                    Text("Presented: $fp", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelMedium)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.resolveHostKeyPrompt(false) }) { Text("Reject") }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.resolveHostKeyPrompt(true) },
                    colors = if (isChanged) ButtonDefaults.buttonColors(containerColor = extra.danger) else ButtonDefaults.buttonColors(),
                ) {
                    Text(if (isChanged) "Replace & Trust" else "Trust & Connect")
                }
            },
        )
    }

    // Delete Profile Dialog (PROD typed hostname gate)
    deleteTarget?.let { target ->
        val needsConfirm = target.envTag == EnvTag.PROD
        val allowed = !needsConfirm || deleteConfirmHost == target.host
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${target.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Moves this host to the Recycle Bin for 30 days (recoverable before permanent deletion).")
                    if (needsConfirm) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(extra.danger.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                                .padding(10.dp),
                        ) {
                            Text(
                                "PROD host: type ${target.host} to confirm deletion.",
                                color = extra.danger,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        OutlinedTextField(
                            value = deleteConfirmHost,
                            onValueChange = { deleteConfirmHost = it },
                            placeholder = { Text(target.host) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    enabled = allowed,
                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                    onClick = {
                        viewModel.deleteProfile(target.id)
                        deleteTarget = null
                    },
                ) {
                    Text("Delete")
                }
            },
        )
    }
}

@Composable
private fun HandshakeStepRow(step: HandshakeStep) {
    val extra = LocalEasySSHColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (step.state) {
                StepState.DONE -> Icon(Icons.Default.CheckCircle, contentDescription = null, tint = extra.success, modifier = Modifier.size(16.dp))
                StepState.ERROR -> Icon(Icons.Default.Error, contentDescription = null, tint = extra.danger, modifier = Modifier.size(16.dp))
                StepState.ACTIVE -> CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                StepState.PENDING -> Icon(Icons.Default.RadioButtonUnchecked, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
            Text("${step.step}/4 · ${step.label}", style = MaterialTheme.typography.bodySmall)
        }
        step.elapsedMs?.let {
            Text("${it}ms", fontFamily = MonoFontFamily, style = MaterialTheme.typography.labelSmall)
        }
    }
}
