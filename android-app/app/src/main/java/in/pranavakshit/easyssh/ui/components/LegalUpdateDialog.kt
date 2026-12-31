package `in`.pranavakshit.easyssh.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors

data class LegalMetaInfo(
    val legalVersion: String,
    val updatedAt: String,
    val summaryBullets: List<String>,
    val privacyUrl: String = "https://easyssh.pranavakshit.in/privacy",
    val eulaUrl: String = "https://easyssh.pranavakshit.in/eula",
    val tncUrl: String = "https://easyssh.pranavakshit.in/tnc",
)

@Composable
fun LegalUpdateDialog(
    meta: LegalMetaInfo,
    busy: Boolean,
    onAcknowledge: () -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val extra = LocalEasySSHColors.current

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    AlertDialog(
        onDismissRequest = {},
        title = { Text("Legal & Privacy Updated") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Version ${meta.legalVersion}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, extra.border)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("In Simple Words (Non-Binding Summary)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        meta.summaryBullets.forEach { bullet ->
                            Text("• $bullet", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { openUrl(meta.privacyUrl) }) { Text("Privacy") }
                    TextButton(onClick = { openUrl(meta.eulaUrl) }) { Text("EULA") }
                    TextButton(onClick = { openUrl(meta.tncUrl) }) { Text("Terms") }
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onSignOut) { Text("Sign Out") }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = onAcknowledge) { Text("Acknowledge & Continue") }
        },
    )
}
