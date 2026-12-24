package `in`.pranavakshit.easyssh

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.*
import `in`.pranavakshit.easyssh.data.ConnectionProfile
import `in`.pranavakshit.easyssh.ui.MainViewModel
import `in`.pranavakshit.easyssh.ui.screens.KeysScreen
import `in`.pranavakshit.easyssh.ui.screens.ProfileEditorScreen
import `in`.pranavakshit.easyssh.ui.screens.ProfilesScreen
import `in`.pranavakshit.easyssh.ui.screens.SettingsScreen
import `in`.pranavakshit.easyssh.ui.theme.EasySSHTheme
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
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
            EasySSHTheme(themeMode = prefs.themeMode) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppNavigation(viewModel, onPickKey = { callback ->
                        pendingKeySelection = callback
                        pickKeyFile.launch("*/*")
                    })
                }
            }
        }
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
    val isConnected by viewModel.isConnected.collectAsState()
    var editingProfile by remember { mutableStateOf<ConnectionProfile?>(null) }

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
                            popUpTo("home") { inclusive = true }
                        }
                    }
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
                onDisconnect = {
                    viewModel.disconnect()
                    navController.navigate("home") {
                        popUpTo("connected") { inclusive = true }
                    }
                },
            )
        }
    }
}

@Composable
private fun HomeScaffold(
    viewModel: MainViewModel,
    onAddProfile: () -> Unit,
    onEditProfile: (ConnectionProfile) -> Unit,
    onConnect: (ConnectionProfile) -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    icon = { Icon(Icons.Default.Dns, contentDescription = "Hosts") },
                    label = { Text("Hosts") },
                    selected = tab == 0,
                    onClick = { tab = 0 },
                )
                NavigationBarItem(
                    icon = { Icon(Icons.Default.Key, contentDescription = "Keys") },
                    label = { Text("Keys") },
                    selected = tab == 1,
                    onClick = { tab = 1 },
                )
                NavigationBarItem(
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") },
                    selected = tab == 2,
                    onClick = { tab = 2 },
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                0 -> ProfilesScreen(viewModel, onAddProfile, onEditProfile, onConnect)
                1 -> KeysScreen(viewModel)
                else -> SettingsScreen(viewModel)
            }
        }
    }
}

@Composable
fun ConnectedScreen(viewModel: MainViewModel, onDisconnect: () -> Unit) {
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    icon = { Icon(Icons.Default.Terminal, contentDescription = "Terminal") },
                    label = { Text("Terminal") },
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                )
                NavigationBarItem(
                    icon = { Icon(Icons.Default.Folder, contentDescription = "Explorer") },
                    label = { Text("Explorer") },
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            if (selectedTab == 0) {
                TerminalScreen(viewModel = viewModel, onDisconnect = onDisconnect)
            } else {
                ExplorerScreen(viewModel = viewModel, onDisconnect = onDisconnect)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(viewModel: MainViewModel, onDisconnect: () -> Unit) {
    val terminalOutput by viewModel.terminalOutput.collectAsState()
    var command by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    LaunchedEffect(terminalOutput) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Terminal") },
                actions = {
                    Button(onClick = onDisconnect) { Text("Disconnect") }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            Text(
                text = terminalOutput,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(8.dp),
                style = TextStyle(fontFamily = FontFamily.Monospace),
            )
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Enter command") },
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(onClick = {
                    viewModel.sendTerminalCommand(command)
                    command = ""
                }) { Text("Send") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(viewModel: MainViewModel, onDisconnect: () -> Unit) {
    val files by viewModel.files.collectAsState()
    val currentPath by viewModel.currentPath.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(currentPath) },
                actions = {
                    Button(onClick = onDisconnect) { Text("Disconnect") }
                },
            )
        },
    ) { padding ->
        LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            items(files) { file ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (file.isDirectory) viewModel.loadFiles(file.path)
                        }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = if (file.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                        Text(text = file.name)
                    }
                    IconButton(onClick = { viewModel.deleteFile(file.path) }) {
                        Icon(Icons.Default.Clear, contentDescription = "Delete")
                    }
                }
            }
        }
    }
}
