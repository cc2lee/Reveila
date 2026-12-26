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
fun SelfHealingSettingsCard(
    onNotify: (title: String, message: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(AeginBridge.SelfHealStatus()) }
    var forgeBlockedOnMobile by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<AeginBridge.HealIncidentItem>>(emptyList()) }
    var expandedId by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        scope.launch {
            status = AeginBridge.getSelfHealStatus()
            forgeBlockedOnMobile = try {
                AeginBridge.getPluginForgeStatus().standaloneMobileBlocked
            } catch (_: Exception) {
                false
            }
            pending = AeginBridge.listPendingHeals()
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
                        text = uiText("Self-Healing Runtime"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (forgeBlockedOnMobile) {
                            "Watch task and runtime error logs, diagnose failures automatically, and stage verified declarative task fixes for 1-tap approval."
                        } else {
                            "Watch plugin and task error logs, diagnose failures automatically, and stage verified hot-patches for 1-tap approval."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = status.enabled,
                    onCheckedChange = { checked ->
                        scope.launch {
                            status = AeginBridge.updateSelfHealSettings(checked, status.mode)
                        }
                    }
                )
            }

            if (forgeBlockedOnMobile) {
                Text(
                    text = uiText("Mobile Standalone: diagnoses errors and repairs declarative tasks. Compiled plugin hot-patches require a paired Desktop or Server Lead Node."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (status.enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("USER_APPROVAL" to "Ask Me", "AUTONOMOUS" to "Autonomous").forEach { (modeKey, label) ->
                        FilterChip(
                            selected = status.mode.equals(modeKey, ignoreCase = true),
                            onClick = {
                                scope.launch {
                                    status = AeginBridge.updateSelfHealSettings(status.enabled, modeKey)
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Text(
                    text = uiTextFormat("Detected: {0} · Fix Ready: {1} · Healed: {2}", status.detectedCount, status.patchReadyCount, status.healedCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (pending.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = uiTextFormat("Verified Fixes Ready for Approval ({0})", pending.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                pending.forEach { item ->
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
                                    expandedId = if (expandedId == item.incidentId) null else item.incidentId
                                }) {
                                    Text(if (expandedId == item.incidentId) uiText("Hide Patch Code") else uiText("Inspect Patch Code"))
                                }
                                if (expandedId == item.incidentId) {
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
                                        onNotify(if (ok) "Patch Rejected" else "Error", msg)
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
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}
