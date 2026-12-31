package `in`.pranavakshit.easyssh.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors
import `in`.pranavakshit.easyssh.ui.theme.MonoFontFamily

data class ClipboardItem(
    val id: Long,
    val text: String,
    val source: String,
    val createdAtMs: Long,
)

@Composable
fun ClipboardHistoryDialog(
    items: List<ClipboardItem>,
    killSwitchOn: Boolean,
    clearSecs: Int,
    onToggleKillSwitch: (Boolean) -> Unit,
    onCopy: (ClipboardItem) -> Unit,
    onRemove: (Long) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val extra = LocalEasySSHColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clipboard History (${items.size}/10)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "In-memory only (cleared on exit).${if (clearSecs > 0) " Copied secrets auto-clear in ${clearSecs}s." else ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Pause remote clipboard sync", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    Switch(checked = killSwitchOn, onCheckedChange = onToggleKillSwitch)
                }
                if (items.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                        Text("No clipboard items yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(items, key = { it.id }) { item ->
                            Surface(shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, extra.border)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.text, fontFamily = MonoFontFamily, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                        Text(item.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    IconButton(enabled = !killSwitchOn, onClick = { onCopy(item) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = { onRemove(item.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (items.isNotEmpty()) {
                TextButton(onClick = onClearAll) { Text("Clear All") }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Done") }
        },
    )
}
