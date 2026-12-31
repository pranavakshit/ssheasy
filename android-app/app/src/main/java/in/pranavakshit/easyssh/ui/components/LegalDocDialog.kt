package `in`.pranavakshit.easyssh.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily

val LocalOpenLegalDoc = staticCompositionLocalOf<(String) -> Unit> { {} }

private data class AndroidLegalTab(val path: String, val label: String, val title: String)

private val LEGAL_TABS = listOf(
    AndroidLegalTab("/privacy", "Privacy", "Privacy Policy"),
    AndroidLegalTab("/eula", "EULA", "End-User License Agreement"),
    AndroidLegalTab("/tnc", "Terms", "Terms & Conditions"),
    AndroidLegalTab("/account/delete", "Deletion", "Account & Data Deletion"),
)

private val ALLOWED_LEGAL_HOSTS = setOf("easyssh.pranavakshit.in", "api.pranavakshit.in")

private fun resolveDocPath(rawUrlOrPath: String): String {
    val s = rawUrlOrPath.lowercase()
    return when {
        s.contains("/account/delete") -> "/account/delete"
        s.contains("/eula") -> "/eula"
        s.contains("/tnc") || s.contains("/terms") -> "/tnc"
        else -> "/privacy"
    }
}

private fun buildSafeLegalUrl(apiBase: String, path: String): String {
    val clean = apiBase.trim().trimEnd('/')
    val uri = runCatching { Uri.parse(clean) }.getOrNull()
    return if (uri != null && uri.scheme.equals("https", true) && uri.host?.lowercase() in ALLOWED_LEGAL_HOSTS) {
        val normPath = (uri.path ?: "").trimEnd('/')
        "${uri.scheme}://${uri.host}$normPath$path"
    } else {
        "https://api.pranavakshit.in/easyssh$path"
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LegalDocDialog(
    initialUrlOrPath: String,
    apiBase: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val extra = LocalEasySSHColors.current
    var activePath by remember(initialUrlOrPath) { mutableStateOf(resolveDocPath(initialUrlOrPath)) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var fallbackTried by remember(activePath, reloadNonce) { mutableStateOf(false) }

    val primaryUrl = remember(apiBase, activePath) { buildSafeLegalUrl(apiBase, activePath) }
    val targetUrl = if (fallbackTried) "https://easyssh.pranavakshit.in$activePath" else primaryUrl
    val activeMeta = LEGAL_TABS.firstOrNull { it.path == activePath } ?: LEGAL_TABS.first()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(1.dp, extra.border),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    activeMeta.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    targetUrl,
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconButton(
                                    onClick = {
                                        errorMsg = null
                                        loading = true
                                        reloadNonce++
                                    },
                                    modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Refresh document")
                                }
                                IconButton(
                                    onClick = onDismiss,
                                    modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Close document")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            LEGAL_TABS.forEach { tab ->
                                FilterChip(
                                    selected = activePath == tab.path,
                                    onClick = {
                                        if (activePath != tab.path) {
                                            activePath = tab.path
                                            errorMsg = null
                                            loading = true
                                        }
                                    },
                                    label = { Text(tab.label) },
                                    modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                                )
                            }
                        }
                    }
                }

                if (loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = false
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.domStorageEnabled = false
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                settings.cacheMode = WebSettings.LOAD_DEFAULT
                                settings.useWideViewPort = false
                                settings.loadWithOverviewMode = true
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    settings.isAlgorithmicDarkeningAllowed = extra.isDark
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        loading = true
                                        errorMsg = null
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading = false
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            val desc = error?.description?.toString() ?: "Network error"
                                            if (!fallbackTried && primaryUrl != "https://easyssh.pranavakshit.in$activePath") {
                                                fallbackTried = true
                                            } else {
                                                loading = false
                                                errorMsg = desc
                                            }
                                        }
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val reqUri = request?.url ?: return true
                                        val scheme = reqUri.scheme?.lowercase().orEmpty()
                                        if (scheme == "mailto") {
                                            runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, reqUri)) }
                                            return true
                                        }
                                        val host = reqUri.host?.lowercase().orEmpty()
                                        if (scheme == "https" && host in ALLOWED_LEGAL_HOSTS) {
                                            val p = (reqUri.path ?: "").lowercase()
                                            if (p == "/" || p == "/easyssh" || p == "/easyssh/") {
                                                onDismiss()
                                            } else if (p.contains("/privacy") || p.contains("/eula") || p.contains("/tnc") || p.contains("/account/delete")) {
                                                activePath = resolveDocPath(p)
                                                errorMsg = null
                                                loading = true
                                            }
                                            return true
                                        }
                                        return true
                                    }
                                }
                            }
                        },
                        update = { webView ->
                            val key = "$targetUrl|$reloadNonce"
                            if (webView.tag != key) {
                                webView.tag = key
                                webView.loadUrl(targetUrl)
                            }
                        },
                    )

                    if (loading && errorMsg == null) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.55f), height = 24.dp)
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.95f), height = 14.dp)
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.9f), height = 14.dp)
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.8f), height = 14.dp)
                            Spacer(Modifier.height(6.dp))
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.45f), height = 18.dp)
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.92f), height = 14.dp)
                            SkeletonBox(modifier = Modifier.fillMaxWidth(0.86f), height = 14.dp)
                        }
                    }

                    errorMsg?.let { err ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                "Could not load ${activeMeta.title}",
                                style = MaterialTheme.typography.titleMedium,
                                color = extra.danger,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(err, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(14.dp))
                            Button(
                                onClick = {
                                    errorMsg = null
                                    fallbackTried = false
                                    loading = true
                                    reloadNonce++
                                },
                                modifier = Modifier.easySshFocusRing(RoundedCornerShape(8.dp)),
                            ) {
                                Text("Retry")
                            }
                        }
                    }
                }
            }
        }
    }
}
