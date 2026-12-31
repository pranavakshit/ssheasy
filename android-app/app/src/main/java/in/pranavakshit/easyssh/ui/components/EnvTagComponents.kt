package `in`.pranavakshit.easyssh.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pranavakshit.easyssh.data.CustomEnvTag
import `in`.pranavakshit.easyssh.data.CustomTagColor
import `in`.pranavakshit.easyssh.data.EnvTags
import `in`.pranavakshit.easyssh.ui.theme.LocalEasySSHColors

fun resolveEnvBadgeColor(tag: String, customTags: List<CustomEnvTag>, isDark: Boolean): Color {
    val norm = EnvTags.normalizeTag(tag)
    return when (norm) {
        "prod" -> if (isDark) Color(0xFFF85149) else Color(0xFFCF222E)
        "staging" -> if (isDark) Color(0xFFD29922) else Color(0xFF9A6700)
        "dev" -> if (isDark) Color(0xFF3FB950) else Color(0xFF1A7F37)
        "none" -> Color(0xFF8B949E)
        else -> {
            val found = customTags.firstOrNull { it.name.equals(norm, ignoreCase = true) }
            val sw = CustomTagColor.fromId(found?.color)
            Color(if (isDark) sw.darkHex else sw.lightHex)
        }
    }
}

@Composable
fun EnvBadgeChip(
    tag: String?,
    customTags: List<CustomEnvTag>,
    showNone: Boolean = false,
) {
    val norm = EnvTags.normalizeTag(tag)
    if (norm == "none" && !showNone) return
    val extra = LocalEasySSHColors.current
    val isDark = extra.isDark
    val color = resolveEnvBadgeColor(norm, customTags, isDark)
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.72f)),
    ) {
        Text(
            text = norm.uppercase(),
            color = color,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
fun EnvTagSelector(
    selectedTag: String,
    customTags: List<CustomEnvTag>,
    hostCounts: Map<String, Int>,
    onSelect: (String) -> Unit,
    onAddCustomTag: (String, String) -> String?,
    onDeleteCustomTag: (String) -> Int,
) {
    var open by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newColor by remember { mutableStateOf(CustomTagColor.AQUA.id) }
    var err by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<CustomEnvTag?>(null) }
    val norm = EnvTags.normalizeTag(selectedTag)
    val extra = LocalEasySSHColors.current
    val isDark = extra.isDark

    val taken = remember(customTags) {
        customTags.associateBy { CustomTagColor.fromId(it.color).id }
    }

    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .easySshFocusRing(RoundedCornerShape(8.dp))
            .clickable { open = true },
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EnvBadgeChip(norm, customTags, showNone = true)
                Text(
                    when (norm) {
                        "none" -> "Hidden on host cards (Default)"
                        "dev" -> "Low risk"
                        "staging" -> "Pre-production"
                        "prod" -> "Typed confirm on destructive actions"
                        else -> "Custom tag"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
    }

    if (open) {
        AlertDialog(
            onDismissRequest = { open = false; creating = false },
            title = { Text("Environment Tag") },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item {
                        Text("BUILT-IN (LOCKED)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(EnvTags.BUILTINS) { b ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .easySshFocusRing(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSelect(b)
                                    open = false
                                    creating = false
                                },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (norm == b) FocusRingColor else extra.border),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                EnvBadgeChip(b, customTags, showNone = true)
                                Icon(Icons.Default.Lock, contentDescription = "Locked", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "CUSTOM TAGS (${customTags.size}/${EnvTags.MAX_CUSTOM})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(customTags, key = { it.name }) { t ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .easySshFocusRing(RoundedCornerShape(8.dp))
                                .clickable {
                                    onSelect(t.name)
                                    open = false
                                },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (norm == t.name.lowercase()) FocusRingColor else extra.border),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    EnvBadgeChip(t.name, customTags)
                                    Text("${hostCounts[t.name.lowercase()] ?: 0} host(s)", style = MaterialTheme.typography.labelSmall)
                                }
                                IconButton(onClick = { deleteTarget = t }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete ${t.name}", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                    if (customTags.size < EnvTags.MAX_CUSTOM) {
                        item {
                            if (!creating) {
                                OutlinedButton(
                                    modifier = Modifier.fillMaxWidth().easySshFocusRing(RoundedCornerShape(8.dp)),
                                    onClick = {
                                        err = null
                                        val firstFree = CustomTagColor.entries.firstOrNull { !taken.containsKey(it.id) }
                                        if (firstFree != null) newColor = firstFree.id
                                        creating = true
                                    },
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add Custom Tag (${EnvTags.MAX_CUSTOM - customTags.size} slots left)")
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                                    OutlinedTextField(
                                        value = newName,
                                        onValueChange = { newName = it },
                                        label = { Text("Tag Name (1–24 chars)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text("Pick a unique preset swatch (no hex/RGB):", style = MaterialTheme.typography.labelSmall)
                                    CustomTagColor.entries.chunked(2).forEach { pair ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                            pair.forEach { sw ->
                                                val owner = taken[sw.id]?.name
                                                val selected = owner == null && newColor == sw.id
                                                Surface(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .easySshFocusRing(RoundedCornerShape(8.dp))
                                                        .clickable(enabled = owner == null) { newColor = sw.id },
                                                    shape = RoundedCornerShape(8.dp),
                                                    border = BorderStroke(
                                                        if (selected) 2.dp else 1.dp,
                                                        if (selected) FocusRingColor else extra.border,
                                                    ),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(12.dp)
                                                                .clip(CircleShape)
                                                                .background(Color(if (isDark) sw.darkHex else sw.lightHex).copy(alpha = if (owner != null) 0.35f else 1f)),
                                                        )
                                                        Text(
                                                            if (owner != null) "${sw.label} (${owner.uppercase()})" else sw.label,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    err?.let { Text(it, color = extra.danger, style = MaterialTheme.typography.labelSmall) }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        TextButton(onClick = { creating = false }) { Text("Cancel") }
                                        Button(
                                            onClick = {
                                                val resErr = onAddCustomTag(newName, newColor)
                                                if (resErr != null) {
                                                    err = resErr
                                                } else {
                                                    onSelect(EnvTags.normalizeCustomName(newName))
                                                    newName = ""
                                                    creating = false
                                                    open = false
                                                }
                                            },
                                        ) { Text("Save Tag") }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false; creating = false }) { Text("Close") }
            },
        )
    }

    deleteTarget?.let { target ->
        val count = hostCounts[target.name.lowercase()] ?: 0
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Tag \"${target.name.uppercase()}\"?") },
            text = {
                Text("Deleting this tag frees its unique color slot. $count host(s) will move to NONE — no hosts are deleted.")
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = extra.danger, contentColor = Color.White),
                    onClick = {
                        onDeleteCustomTag(target.name)
                        if (norm == target.name.lowercase()) onSelect("none")
                        deleteTarget = null
                    },
                ) { Text("Delete & Move to NONE") }
            },
        )
    }
}
