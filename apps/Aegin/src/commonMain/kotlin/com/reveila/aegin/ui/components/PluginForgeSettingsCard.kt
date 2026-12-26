package com.reveila.aegin.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.reveila.aegin.bridge.AeginBridge
import kotlinx.coroutines.launch
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFormat

@Composable
fun PluginForgeSettingsCard(
    onNotify: (title: String, message: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(AeginBridge.PluginForgeStatus()) }
    var pending by remember { mutableStateOf<List<AeginBridge.ForgedPluginItem>>(emptyList()) }
    var allForged by remember { mutableStateOf<List<AeginBridge.ForgedPluginItem>>(emptyList()) }
    var expandedCodeId by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            status = AeginBridge.getPluginForgeStatus()
            pending = AeginBridge.listPendingForgedPlugins()
            allForged = AeginBridge.listForgedPlugins()
        }
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiText("Self-Improving Plugin Forge"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = uiText("Allow Aegin to synthesize, audit, compile, and hot-load new Reveila plugins from natural language."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = status.enabled && !status.standaloneMobileBlocked,
                    enabled = !status.standaloneMobileBlocked,
                    onCheckedChange = { checked ->
                        scope.launch {
                            status = AeginBridge.updatePluginForgeSettings(
                                enabled = checked,
                                mode = status.mode,
                                autonomousNeedEnabled = status.autonomousNeedEnabled
                            )
                        }
                    }
                )
            }

            if (status.standaloneMobileBlocked) {
                Text(
                    text = status.blockedReason.ifBlank {
                        "Unavailable in Mobile Standalone mode. Pair with a Reveila Desktop or Server Lead Node in Settings -> Cluster & Node Connection to enable AI Plugin Forging."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (status.enabled && !status.standaloneMobileBlocked) {
                Text(
                    text = uiText("Approval Mode"),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("USER_APPROVAL" to "Ask Me", "PROMPT_ONLY" to "Prompt Only", "AUTONOMOUS" to "Autonomous").forEach { (modeKey, label) ->
                        FilterChip(
                            selected = status.mode.equals(modeKey, ignoreCase = true),
                            onClick = {
                                scope.launch {
                                    status = AeginBridge.updatePluginForgeSettings(
                                        enabled = status.enabled,
                                        mode = modeKey,
                                        autonomousNeedEnabled = status.autonomousNeedEnabled
                                    )
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiText("Autonomous Capability-Gap Detection"),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = uiText("Let Aegin propose new plugins when no existing tool can solve a task."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = status.autonomousNeedEnabled,
                        onCheckedChange = { auto ->
                            scope.launch {
                                status = AeginBridge.updatePluginForgeSettings(
                                    enabled = status.enabled,
                                    mode = status.mode,
                                    autonomousNeedEnabled = auto
                                )
                            }
                        }
                    )
                }
            }

            if (pending.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = uiTextFormat("Pending Approval ({0})", pending.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                pending.forEach { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(item.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            if (item.description.isNotBlank()) {
                                Text(item.description, style = MaterialTheme.typography.bodySmall)
                            }
                            if (item.smokeTestOutput.isNotBlank()) {
                                Text(
                                    text = uiTextFormat("Smoke test: {0}", item.smokeTestOutput),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (item.sourceCode.isNotBlank()) {
                                TextButton(onClick = {
                                    expandedCodeId = if (expandedCodeId == item.pluginId) null else item.pluginId
                                }) {
                                    Text(if (expandedCodeId == item.pluginId) uiText("Hide Source Code") else uiText("Inspect Source Code"))
                                }
                                if (expandedCodeId == item.pluginId) {
                                    Text(
                                        text = item.sourceCode,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    scope.launch {
                                        val (ok, msg) = AeginBridge.approveForgedPlugin(item.pluginId)
                                        onNotify(if (ok) "Plugin Activated" else "Activation Failed", msg)
                                        refresh()
                                    }
                                }) {
                                    Text(uiText("Approve & Hot-Load"))
                                }
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val (ok, msg) = AeginBridge.rejectForgedPlugin(item.pluginId)
                                        onNotify(if (ok) "Plugin Rejected" else "Error", msg)
                                        refresh()
                                    }
                                }) {
                                    Text(uiText("Reject"))
                                }
                            }
                        }
                    }
                }
            }

            val active = allForged.filter { it.status.equals("ACTIVE", ignoreCase = true) }
            if (active.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = uiTextFormat("Active AI-Forged Plugins ({0})", active.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                active.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(item.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = {
                            scope.launch {
                                val (ok, msg) = AeginBridge.uninstallForgedPlugin(item.pluginId)
                                onNotify(if (ok) "Plugin Removed" else "Error", msg)
                                refresh()
                            }
                        }) {
                            Text(uiText("Uninstall"))
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}
