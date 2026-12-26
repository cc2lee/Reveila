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

/**
 * Unified Diagnostics card grouping Error-Watching & Self-Healing together with Self-Forging Plugins
 * under one cohesive "Self-Healing & Self-Improvement" section.
 */
@Composable
fun SelfHealingAndImprovementCard(
    onNotify: (title: String, message: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var healStatus by remember { mutableStateOf(AeginBridge.SelfHealStatus()) }
    var pendingHeals by remember { mutableStateOf<List<AeginBridge.HealIncidentItem>>(emptyList()) }
    var expandedHealId by remember { mutableStateOf<String?>(null) }

    var forgeStatus by remember { mutableStateOf(AeginBridge.PluginForgeStatus()) }
    var pendingForged by remember { mutableStateOf<List<AeginBridge.ForgedPluginItem>>(emptyList()) }
    var allForged by remember { mutableStateOf<List<AeginBridge.ForgedPluginItem>>(emptyList()) }
    var expandedForgeId by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            healStatus = AeginBridge.getSelfHealStatus()
            pendingHeals = AeginBridge.listPendingHeals()
            forgeStatus = AeginBridge.getPluginForgeStatus()
            pendingForged = AeginBridge.listPendingForgedPlugins()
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
            Text(
                text = uiText("Self-Healing & Self-Improvement"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            // ── Sub-item 1: Error-Watching & Self-Healing ──────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiText("Error-Watching & Self-Healing"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (forgeStatus.standaloneMobileBlocked) {
                            "Watch task and runtime error logs, diagnose failures automatically, and stage verified declarative task fixes for 1-tap approval."
                        } else {
                            "Watch plugin and task error logs, diagnose failures automatically, and stage verified hot-patches for 1-tap approval."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = healStatus.enabled,
                    onCheckedChange = { checked ->
                        scope.launch {
                            healStatus = AeginBridge.updateSelfHealSettings(checked, healStatus.mode)
                        }
                    }
                )
            }

            if (forgeStatus.standaloneMobileBlocked) {
                Text(
                    text = uiText("Mobile Standalone: diagnoses errors and repairs declarative tasks. Compiled plugin hot-patches require a paired Desktop or Server Lead Node."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (healStatus.enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("USER_APPROVAL" to "Ask Me", "AUTONOMOUS" to "Autonomous").forEach { (modeKey, label) ->
                        FilterChip(
                            selected = healStatus.mode.equals(modeKey, ignoreCase = true),
                            onClick = {
                                scope.launch {
                                    healStatus = AeginBridge.updateSelfHealSettings(healStatus.enabled, modeKey)
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Text(
                    text = uiTextFormat("Detected: {0} · Fix Ready: {1} · Healed: {2}", healStatus.detectedCount, healStatus.patchReadyCount, healStatus.healedCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (pendingHeals.isNotEmpty()) {
                Text(
                    text = uiTextFormat("Verified Fixes Ready for Approval ({0})", pendingHeals.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                pendingHeals.forEach { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "${item.targetId} (${item.targetType})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = uiTextFormat("Error: {0}", item.errorMessage),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            if (item.rootCauseDiagnosis.isNotBlank()) {
                                Text(uiTextFormat("Diagnosis: {0}", item.rootCauseDiagnosis), style = MaterialTheme.typography.bodySmall)
                            }
                            if (item.verificationOutput.isNotBlank()) {
                                Text(
                                    text = uiTextFormat("Verified: {0}", item.verificationOutput),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            if (item.proposedJavaSource.isNotBlank()) {
                                TextButton(onClick = {
                                    expandedHealId = if (expandedHealId == item.incidentId) null else item.incidentId
                                }) {
                                    Text(if (expandedHealId == item.incidentId) uiText("Hide Patch Code") else uiText("Inspect Patch Code"))
                                }
                                if (expandedHealId == item.incidentId) {
                                    Text(
                                        text = item.proposedJavaSource,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    scope.launch {
                                        val (ok, msg) = AeginBridge.approveHeal(item.incidentId)
                                        onNotify(if (ok) "Hot-Patch Applied" else "Patch Failed", msg)
                                        refresh()
                                    }
                                }) {
                                    Text(uiText("Approve & Hot-Patch"))
                                }
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        val (ok, msg) = AeginBridge.rejectHeal(item.incidentId)
                                        onNotify(if (ok) "Fix Dismissed" else "Error", msg)
                                        refresh()
                                    }
                                }) {
                                    Text(uiText("Dismiss"))
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            // ── Sub-item 2: Self-Forging Plugins ───────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiText("Self-Forging Plugins"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = uiText("Synthesize, audit, compile, and hot-load new Reveila plugins from natural language."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = forgeStatus.enabled && !forgeStatus.standaloneMobileBlocked,
                    enabled = !forgeStatus.standaloneMobileBlocked,
                    onCheckedChange = { checked ->
                        scope.launch {
                            forgeStatus = AeginBridge.updatePluginForgeSettings(
                                enabled = checked,
                                mode = forgeStatus.mode,
                                autonomousNeedEnabled = forgeStatus.autonomousNeedEnabled
                            )
                        }
                    }
                )
            }

            if (forgeStatus.standaloneMobileBlocked) {
                Text(
                    text = forgeStatus.blockedReason.ifBlank {
                        "Unavailable in Mobile Standalone mode (no local JDK compiler). Pair with a Reveila Desktop or Server Lead Node to enable AI Plugin Forging."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (forgeStatus.enabled && !forgeStatus.standaloneMobileBlocked) {
                Text(
                    text = uiText("Approval Mode"),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("USER_APPROVAL" to "Ask Me", "PROMPT_ONLY" to "Prompt Only", "AUTONOMOUS" to "Autonomous").forEach { (modeKey, label) ->
                        FilterChip(
                            selected = forgeStatus.mode.equals(modeKey, ignoreCase = true),
                            onClick = {
                                scope.launch {
                                    forgeStatus = AeginBridge.updatePluginForgeSettings(
                                        enabled = forgeStatus.enabled,
                                        mode = modeKey,
                                        autonomousNeedEnabled = forgeStatus.autonomousNeedEnabled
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
                        checked = forgeStatus.autonomousNeedEnabled,
                        onCheckedChange = { auto ->
                            scope.launch {
                                forgeStatus = AeginBridge.updatePluginForgeSettings(
                                    enabled = forgeStatus.enabled,
                                    mode = forgeStatus.mode,
                                    autonomousNeedEnabled = auto
                                )
                            }
                        }
                    )
                }
            }

            if (pendingForged.isNotEmpty()) {
                Text(
                    text = uiTextFormat("Forged Plugins Pending Approval ({0})", pendingForged.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                pendingForged.forEach { item ->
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
                                    expandedForgeId = if (expandedForgeId == item.pluginId) null else item.pluginId
                                }) {
                                    Text(if (expandedForgeId == item.pluginId) uiText("Hide Source Code") else uiText("Inspect Source Code"))
                                }
                                if (expandedForgeId == item.pluginId) {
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

            val activeForged = allForged.filter { it.status.equals("ACTIVE", ignoreCase = true) }
            if (activeForged.isNotEmpty()) {
                Text(
                    text = uiTextFormat("Active AI-Forged Plugins ({0})", activeForged.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                activeForged.forEach { item ->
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
