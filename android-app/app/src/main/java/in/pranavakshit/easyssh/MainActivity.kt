package `in`.pranavakshit.easyssh

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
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
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Person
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
import `in`.pranavakshit.easyssh.ui.screens.AccountScreen
import `in`.pranavakshit.easyssh.ui.screens.ContainersScreen
import `in`.pranavakshit.easyssh.ui.screens.ExplorerScreen
import `in`.pranavakshit.easyssh.ui.screens.KeysScreen
import `in`.pranavakshit.easyssh.ui.screens.MonitorScreen
import `in`.pranavakshit.easyssh.ui.screens.OpsExtrasScreen
import `in`.pranavakshit.easyssh.ui.screens.ProfileEditorScreen
import `in`.pranavakshit.easyssh.ui.screens.ProfilesScreen
import `in`.pranavakshit.easyssh.ui.screens.SettingsScreen
import `in`.pranavakshit.easyssh.ui.screens.TerminalScreen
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
            LaunchedEffect(prefs.flagSecureEnabled) {
                if (prefs.flagSecureEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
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
    val authChecking by viewModel.authChecking.collectAsState()
    val signedInEmail by viewModel.signedInEmail.collectAsState()
    val offlineMode by viewModel.offlineMode.collectAsState()
    var editingProfile by remember { mutableStateOf<ConnectionProfile?>(null) }

    if (authChecking && !isConnected) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text("Restoring session…", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }

    if (signedInEmail == null && !offlineMode && !isConnected) {
        AccountScreen(
            viewModel = viewModel,
            fullScreenGate = true,
            onContinueOffline = { viewModel.continueOffline() },
        )
        return
    }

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
    val content: @Composable (Modifier) -> Unit = { mod ->
        Box(modifier = mod.fillMaxSize()) {
            when (tab) {
                0 -> ProfilesScreen(viewModel, onAddProfile, onEditProfile, onConnect)
                1 -> KeysScreen(viewModel)
                2 -> AccountScreen(viewModel)
                else -> SettingsScreen(viewModel)
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail {
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Dns, contentDescription = "Hosts") },
                        label = { Text("Hosts") },
                        selected = tab == 0,
                        onClick = { tab = 0 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Key, contentDescription = "Keys") },
                        label = { Text("Keys") },
                        selected = tab == 1,
                        onClick = { tab = 1 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Person, contentDescription = "Account") },
                        label = { Text("Account") },
                        selected = tab == 2,
                        onClick = { tab = 2 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") },
                        selected = tab == 3,
                        onClick = { tab = 3 },
                    )
                }
                content(Modifier.weight(1f))
            }
        } else {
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
                            icon = { Icon(Icons.Default.Person, contentDescription = "Account") },
                            label = { Text("Account") },
                            selected = tab == 2,
                            onClick = { tab = 2 },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                            label = { Text("Settings") },
                            selected = tab == 3,
                            onClick = { tab = 3 },
                        )
                    }
                },
            ) { padding ->
                content(Modifier.padding(padding))
            }
        }
    }
}

@Composable
fun ConnectedScreen(viewModel: MainViewModel, onDisconnect: () -> Unit) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val content: @Composable (Modifier) -> Unit = { mod ->
        Box(modifier = mod.fillMaxSize()) {
            when (selectedTab) {
                0 -> TerminalScreen(viewModel = viewModel, onDisconnect = onDisconnect)
                1 -> ExplorerScreen(viewModel = viewModel, onDisconnect = onDisconnect)
                2 -> MonitorScreen(viewModel = viewModel)
                3 -> ContainersScreen(viewModel = viewModel, onOpenShell = { selectedTab = 0 })
                else -> OpsExtrasScreen(viewModel = viewModel, onOpenTerminal = { selectedTab = 0 })
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail {
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Terminal, contentDescription = "Terminal") },
                        label = { Text("Terminal") },
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Folder, contentDescription = "SFTP") },
                        label = { Text("SFTP") },
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.BarChart, contentDescription = "Monitor") },
                        label = { Text("Monitor") },
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.Inventory2, contentDescription = "Containers") },
                        label = { Text("Docker") },
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
                    )
                    NavigationRailItem(
                        icon = { Icon(Icons.Default.MoreHoriz, contentDescription = "Ops") },
                        label = { Text("Ops") },
                        selected = selectedTab == 4,
                        onClick = { selectedTab = 4 },
                    )
                }
                content(Modifier.weight(1f))
            }
        } else {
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
                            icon = { Icon(Icons.Default.Folder, contentDescription = "SFTP") },
                            label = { Text("SFTP") },
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.BarChart, contentDescription = "Monitor") },
                            label = { Text("Monitor") },
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.Inventory2, contentDescription = "Containers") },
                            label = { Text("Docker") },
                            selected = selectedTab == 3,
                            onClick = { selectedTab = 3 },
                        )
                        NavigationBarItem(
                            icon = { Icon(Icons.Default.MoreHoriz, contentDescription = "Ops") },
                            label = { Text("Ops") },
                            selected = selectedTab == 4,
                            onClick = { selectedTab = 4 },
                        )
                    }
                },
            ) { padding ->
                content(Modifier.padding(padding))
            }
        }
    }
}
