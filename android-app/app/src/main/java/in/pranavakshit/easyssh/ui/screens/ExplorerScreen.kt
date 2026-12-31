package `in`.pranavakshit.easyssh.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.components.SkeletonBox
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.schmizz.sshj.sftp.RemoteResourceInfo

private fun fmtBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    var n = bytes / 1024.0
    val units = listOf("KB", "MB", "GB", "TB")
    var idx = 0
    while (n >= 1024 && idx < units.lastIndex) {
        n /= 1024
        idx++
    }
    return String.format("%.1f %s", n, units[idx])
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(viewModel: MainViewModel, onDisconnect: () -> Unit) {
    val files by viewModel.files.collectAsState()
    val filesLoading by viewModel.filesLoading.collectAsState()
    val currentPath by viewModel.currentPath.collectAsState()
    val extra = LocalEasySSHColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var search by remember { mutableStateOf("") }
    var autoRefresh by remember { mutableStateOf(true) }
    var mkdirOpen by remember { mutableStateOf(false) }
    var newFileOpen by remember { mutableStateOf(false) }
    var nameInput by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<RemoteResourceInfo?>(null) }
    var chmodTarget by remember { mutableStateOf<RemoteResourceInfo?>(null) }
    var chmodOctal by remember { mutableStateOf("644") }
    var editorTarget by remember { mutableStateOf<RemoteResourceInfo?>(null) }
    var editorText by remember { mutableStateOf("") }
    var editorLoading by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<RemoteResourceInfo?>(null) }

    // Real-time 3s directory watcher
    LaunchedEffect(currentPath, autoRefresh) {
        while (autoRefresh) {
            delay(3000)
            viewModel.loadFiles(currentPath, silent = true)
        }
    }

    val filtered = remember(files, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) files else files.filter { it.name.lowercase().contains(q) }
    }

    val breadcrumbs = remember(currentPath) {
        if (currentPath == "/" || currentPath == ".") listOf("/" to "/")
        else {
            val out = mutableListOf("/" to "/")
            var acc = ""
            currentPath.split("/").filter(String::isNotEmpty).forEach { part ->
                acc += "/$part"
                out.add(part to acc)
            }
            out
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (autoRefresh) extra.success else extra.danger),
                        )
                        Text("SFTP", fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    IconButton(onClick = { autoRefresh = !autoRefresh }) {
                        Icon(if (autoRefresh) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Toggle auto-refresh")
                    }
                    IconButton(onClick = { viewModel.loadFiles(currentPath) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = { nameInput = ""; mkdirOpen = true }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "New Folder")
                    }
                    IconButton(onClick = { nameInput = ""; newFileOpen = true }) {
                        Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = "New File")
                    }
                    IconButton(onClick = onDisconnect) {
                        Icon(Icons.Default.Close, contentDescription = "Disconnect")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                breadcrumbs.forEach { (lbl, target) ->
                    AssistChip(onClick = { viewModel.loadFiles(target) }, label = { Text(lbl, fontFamily = MonoFontFamily) })
                }
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Filter files...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                if (filesLoading && files.isEmpty()) {
                    items(7) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SkeletonBox(width = 24.dp, height = 24.dp)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SkeletonBox(modifier = Modifier.fillMaxWidth(0.55f), height = 14.dp)
                                SkeletonBox(modifier = Modifier.fillMaxWidth(0.32f), height = 11.dp)
                            }
                        }
                        HorizontalDivider(color = extra.border.copy(alpha = 0.4f))
                    }
                } else {
                items(filtered, key = { it.path }) { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (file.isDirectory) {
                                    viewModel.loadFiles(file.path)
                                } else {
                                    editorTarget = file
                                    editorText = ""
                                    editorLoading = true
                                    scope.launch {
                                        runCatching { viewModel.sshService.readTextFile(file.path) }
                                            .onSuccess { txt -> editorText = txt }
                                            .onFailure { e ->
                                                editorTarget = null
                                                snackbar.showSnackbar(e.message ?: "Cannot open file")
                                            }
                                        editorLoading = false
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (file.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = if (file.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.name, fontFamily = MonoFontFamily, style = MaterialTheme.typography.bodyMedium)
                            val meta = buildString {
                                if (!file.isDirectory) append(fmtBytes(file.attributes.size)).append(" · ")
                                append(Integer.toOctalString(net.schmizz.sshj.xfer.FilePermission.toMask(file.attributes.permissions) and 0x1FF))
                            }
                            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { renameTarget = file; nameInput = file.name }) {
                            Icon(Icons.Default.Edit, contentDescription = "Rename", modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = {
                            chmodTarget = file
                            chmodOctal = Integer.toOctalString(net.schmizz.sshj.xfer.FilePermission.toMask(file.attributes.permissions) and 0x1FF)
                        }) {
                            Icon(Icons.Default.Security, contentDescription = "Chmod", modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { deleteTarget = file }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", modifier = Modifier.size(18.dp))
                        }
                    }
                    HorizontalDivider(color = extra.border.copy(alpha = 0.4f))
                }
                }
            }
        }
    }

    if (mkdirOpen) {
        AlertDialog(
            onDismissRequest = { mkdirOpen = false },
            title = { Text("New Folder") },
            text = { OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            dismissButton = { TextButton(onClick = { mkdirOpen = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    val dest = "${currentPath.trimEnd('/')}/${nameInput.trim()}"
                    scope.launch {
                        runCatching { viewModel.sshService.mkdir(dest) }
                            .onSuccess { viewModel.loadFiles(currentPath) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "mkdir failed") }
                    }
                    mkdirOpen = false
                }) { Text("Create") }
            },
        )
    }

    if (newFileOpen) {
        AlertDialog(
            onDismissRequest = { newFileOpen = false },
            title = { Text("New File") },
            text = { OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            dismissButton = { TextButton(onClick = { newFileOpen = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    val dest = "${currentPath.trimEnd('/')}/${nameInput.trim()}"
                    scope.launch {
                        runCatching { viewModel.sshService.writeTextFile(dest, "") }
                            .onSuccess { viewModel.loadFiles(currentPath) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "Create failed") }
                    }
                    newFileOpen = false
                }) { Text("Create") }
            },
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${target.name}") },
            text = { OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    val parent = target.path.substringBeforeLast('/', "")
                    val dest = if (parent.isEmpty()) "/${nameInput.trim()}" else "$parent/${nameInput.trim()}"
                    scope.launch {
                        runCatching { viewModel.sshService.rename(target.path, dest) }
                            .onSuccess { viewModel.loadFiles(currentPath) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "Rename failed") }
                    }
                    renameTarget = null
                }) { Text("Rename") }
            },
        )
    }

    chmodTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { chmodTarget = null },
            title = { Text("Chmod ${target.name}") },
            text = {
                OutlinedTextField(
                    value = chmodOctal,
                    onValueChange = { chmodOctal = it.filter { c -> c in '0'..'7' }.take(4) },
                    label = { Text("Octal mode (e.g. 644, 755)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            dismissButton = { TextButton(onClick = { chmodTarget = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        runCatching { viewModel.sshService.chmod(target.path, chmodOctal) }
                            .onSuccess { viewModel.loadFiles(currentPath) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "chmod failed") }
                    }
                    chmodTarget = null
                }) { Text("Apply") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${target.name}?") },
            text = { Text("Delete ${target.path}${if (target.isDirectory) " recursively?" else "?"}") },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger),
                    onClick = {
                        viewModel.deleteFile(target.path)
                        deleteTarget = null
                    },
                ) { Text("Delete") }
            },
        )
    }

    editorTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { editorTarget = null },
            title = { Text(target.name, fontFamily = MonoFontFamily) },
            text = {
                if (editorLoading) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.88f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.72f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.94f), height = 12.dp)
                        SkeletonBox(modifier = Modifier.fillMaxWidth(0.60f), height = 12.dp)
                    }
                } else {
                    OutlinedTextField(
                        value = editorText,
                        onValueChange = { editorText = it },
                        textStyle = LocalTextStyle.current.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth().height(300.dp),
                    )
                }
            },
            dismissButton = { TextButton(onClick = { editorTarget = null }) { Text("Close") } },
            confirmButton = {
                Button(
                    enabled = !editorLoading,
                    onClick = {
                        scope.launch {
                            runCatching { viewModel.sshService.writeTextFile(target.path, editorText) }
                                .onSuccess {
                                    snackbar.showSnackbar("Saved ${target.name}")
                                    viewModel.loadFiles(currentPath)
                                }
                                .onFailure { snackbar.showSnackbar(it.message ?: "Save failed") }
                        }
                        editorTarget = null
                    },
                ) { Text("Save") }
            },
        )
    }
}
