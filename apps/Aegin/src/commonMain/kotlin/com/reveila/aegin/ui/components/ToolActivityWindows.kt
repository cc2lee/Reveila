package com.reveila.aegin.ui.components

import androidx.compose.animation.animateColor
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reveila.aegin.bridge.BrowserLiveState
import com.reveila.aegin.bridge.DownloadLiveState
import com.reveila.aegin.bridge.PendingToolAuthState
import com.reveila.aegin.bridge.TerminalLiveState
import com.reveila.aegin.bridge.ToolHubSnapshot
import com.reveila.aegin.bridge.WorkflowLiveState
import com.reveila.aegin.ui.theme.AeginIconLabel
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginOrbAvatar
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFormat

private val AeginToolBubbleShape = RoundedCornerShape(
    topStart = 6.dp,
    topEnd = 20.dp,
    bottomStart = 20.dp,
    bottomEnd = 20.dp
)

enum class ActiveLargeToolWindow {
    NONE,
    BROWSER,
    TERMINAL,
    DOWNLOADS
}

private fun formatBytesCompact(bytes: Long): String {
    if (bytes < 0L) return "Unknown"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> "${((gb * 100.0).toInt() / 100.0)} GB"
        mb >= 1.0 -> "${((mb * 10.0).toInt() / 10.0)} MB"
        kb >= 1.0 -> "${kb.toInt()} KB"
        else -> "$bytes B"
    }
}

private fun toolBadgeSpec(toolName: String): Pair<AeginIconType, String> = when (toolName.lowercase()) {
    "virtual_browser" -> AeginIconType.GLOBE to "Web Browser"
    "terminal" -> AeginIconType.BOLT to "Terminal"
    "resumable_download" -> AeginIconType.DOWNLOAD to "Downloader"
    "secret_manager", "password_manager" -> AeginIconType.LOCK to "Secret Vault"
    "workflow_plan" -> AeginIconType.CLIPBOARD to "Multi-Step Plan"
    "user_profile" -> AeginIconType.USER to "Profile Input"
    "vault_save_document" -> AeginIconType.CLIPBOARD to "AI Docs"
    else -> AeginIconType.SETTINGS to "Tool"
}

/**
 * Compact live progress banner displaying Aegin's active multi-step workflow checklist
 * (e.g., applying for a job, completing multi-page forms) across pauses and resumes.
 */
@Composable
fun ActiveWorkflowChecklistBanner(
    workflow: WorkflowLiveState,
    onCancelWorkflow: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (!workflow.isVisible || workflow.steps.isEmpty()) return
    val theme = LocalAeginColors.current
    var expanded by remember(workflow.runId) { mutableStateOf(false) }
    val totalCount = workflow.steps.size
    val activeStepNum = (workflow.currentStepIndex + 1).coerceIn(1, totalCount.coerceAtLeast(1))
    val currentStep = workflow.steps.getOrNull(workflow.currentStepIndex)
        ?: workflow.steps.firstOrNull { it.status == "IN_PROGRESS" || it.status == "WAITING_FOR_USER" }
    val collapsedTitle = when {
        workflow.status == "COMPLETED" || workflow.status == "FAILED" ->
            workflow.goal.ifBlank { currentStep?.title ?: "Multi-Step Workflow" }
        currentStep != null && currentStep.title.isNotBlank() -> currentStep.title
        else -> workflow.goal.ifBlank { "Multi-Step Workflow" }
    }
    val statusColor = when (workflow.status) {
        "COMPLETED" -> theme.success
        "FAILED" -> theme.danger
        "WAITING_FOR_USER" -> theme.warning
        else -> theme.cyan
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(theme.cardAlt.copy(alpha = 0.85f))
            .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = 0.18f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    val (badgeIcon, badgeText) = when (workflow.status) {
                        "COMPLETED" -> AeginIconType.CHECK to "DONE"
                        "FAILED" -> AeginIconType.CLOSE to "FAILED"
                        "WAITING_FOR_USER" -> AeginIconType.HOURGLASS to "WAITING"
                        else -> AeginIconType.BOLT to "STEP $activeStepNum/$totalCount"
                    }
                    AeginIconLabel(
                        icon = badgeIcon,
                        text = badgeText,
                        tint = statusColor,
                        iconSize = 10.dp,
                        strokeWidth = 1.6.dp,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        spacing = 4.dp
                    )
                }
                Text(
                    text = if (expanded) workflow.goal.ifBlank { collapsedTitle } else collapsedTitle,
                    color = theme.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onCancelWorkflow != null) {
                    Text(
                        text = "✕",
                        color = theme.subText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onCancelWorkflow() }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = if (expanded) "▾" else "▸",
                    color = theme.subText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                workflow.steps.forEachIndexed { idx, step ->
                    val (stepIcon, stepTint) = when (step.status) {
                        "COMPLETED" -> AeginIconType.CHECK to theme.success
                        "IN_PROGRESS" -> AeginIconType.REFRESH to theme.cyan
                        "WAITING_FOR_USER" -> AeginIconType.HOURGLASS to theme.warning
                        "FAILED" -> AeginIconType.CLOSE to theme.danger
                        "SKIPPED" -> AeginIconType.SKIP_NEXT to theme.subText
                        else -> null to theme.subText
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (stepIcon != null) {
                            AeginVectorIcon(
                                type = stepIcon,
                                tint = stepTint,
                                size = 12.dp,
                                strokeWidth = 1.6.dp
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .padding(top = 3.dp)
                                    .size(8.dp)
                                    .border(1.2.dp, theme.subText.copy(alpha = 0.6f), RoundedCornerShape(2.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${idx + 1}. ${step.title}",
                                color = if (step.status == "IN_PROGRESS" || step.status == "WAITING_FOR_USER") theme.text else theme.subText,
                                fontSize = 11.sp,
                                fontWeight = if (step.status == "IN_PROGRESS" || step.status == "WAITING_FOR_USER") FontWeight.Bold else FontWeight.Normal,
                                lineHeight = 14.sp
                            )
                            if (step.notes.isNotBlank()) {
                                Text(
                                    text = step.notes,
                                    color = theme.subText.copy(alpha = 0.85f),
                                    fontSize = 10.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * High-visibility pulsing banner alerting the user whenever the AI agent is waiting
 * for authorization, credentials, or manual browser verification.
 */
@Composable
fun WaitingForUserBanner(
    snapshot: ToolHubSnapshot,
    isBusy: Boolean,
    onAuthorizeDecision: (
        requestId: String,
        decision: String,
        username: String,
        password: String,
        secretKey: String,
        secretValue: String,
        editedScript: String
    ) -> Unit,
    onOpenBrowserWindow: () -> Unit,
    onOpenTerminalWindow: () -> Unit
) {
    val pending = snapshot.pendingAuthorization
    val browserWaiting = snapshot.browser.waitingForUser
    if (pending == null && !browserWaiting) return

    val theme = LocalAeginColors.current
    val infiniteTransition = rememberInfiniteTransition(label = "waiting_pulse")
    val borderGlow by infiniteTransition.animateColor(
        initialValue = theme.warning,
        targetValue = theme.primary,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "waiting_border_color"
    )
    val dotGlow by infiniteTransition.animateColor(
        initialValue = theme.warning,
        targetValue = theme.warning.copy(alpha = 0.25f),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "waiting_dot_color"
    )

    if (pending != null) {
        var usernameDraft by remember(pending.requestId) { mutableStateOf("") }
        var passwordDraft by remember(pending.requestId) { mutableStateOf("") }
        var secretValDraft by remember(pending.requestId) { mutableStateOf("") }
        var editedScriptDraft by remember(pending.requestId) { mutableStateOf(pending.commandPreview) }
        var showScriptEditor by remember(pending.requestId) { mutableStateOf(false) }
        var dontPromptAgainForType by remember(pending.requestId) { mutableStateOf(false) }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(theme.warning.copy(alpha = 0.13f))
                .border(2.dp, borderGlow, RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(dotGlow))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.warning)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        AeginIconLabel(
                            icon = AeginIconType.HOURGLASS,
                            text = uiText("Input Required • Waiting For You"),
                            tint = Color.Black,
                            iconSize = 11.dp,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            spacing = 4.dp
                        )
                    }
                }
                val (toolIcon, toolLabel) = toolBadgeSpec(pending.toolName)
                AeginIconLabel(
                    icon = toolIcon,
                    text = toolLabel,
                    tint = theme.warning,
                    iconSize = 12.dp,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    spacing = 4.dp
                )
            }

            Text(
                text = pending.title.ifBlank { uiText("Authorization Required") },
                color = theme.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = pending.reason,
                color = theme.subText,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )

            if (pending.commandPreview.isNotBlank() && pending.toolName == "terminal") {
                if (showScriptEditor) {
                    OutlinedTextField(
                        value = editedScriptDraft,
                        onValueChange = { editedScriptDraft = it },
                        label = { Text(uiText("Edit Script Before Running"), fontSize = 11.sp) },
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedBorderColor = theme.warning,
                            unfocusedBorderColor = theme.glassBorder
                        )
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.bg.copy(alpha = 0.7f))
                            .border(1.dp, theme.glassBorder, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = pending.commandPreview,
                            color = theme.text,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (pending.requiresCredentials) {
                if (pending.credentialType == "WEBSITE_LOGIN") {
                    OutlinedTextField(
                        value = usernameDraft,
                        onValueChange = { usernameDraft = it },
                        label = { Text(uiTextFormat("Username / Email ({0})", pending.credentialDomain), fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedBorderColor = theme.cyan,
                            unfocusedBorderColor = theme.glassBorder
                        )
                    )
                    OutlinedTextField(
                        value = passwordDraft,
                        onValueChange = { passwordDraft = it },
                        label = { Text(uiText("Password (saved encrypted in Vault)"), fontSize = 11.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedBorderColor = theme.cyan,
                            unfocusedBorderColor = theme.glassBorder
                        )
                    )
                } else if (pending.credentialType == "USER_INPUT") {
                    OutlinedTextField(
                        value = secretValDraft,
                        onValueChange = { secretValDraft = it },
                        label = {
                            Text(
                                "Your Answer (${pending.credentialKey.replace('_', ' ')})",
                                fontSize = 11.sp
                            )
                        },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedBorderColor = theme.cyan,
                            unfocusedBorderColor = theme.glassBorder
                        )
                    )
                } else {
                    OutlinedTextField(
                        value = secretValDraft,
                        onValueChange = { secretValDraft = it },
                        label = { Text(uiTextFormat("Secret Value for {0}", pending.credentialKey), fontSize = 11.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedBorderColor = theme.cyan,
                            unfocusedBorderColor = theme.glassBorder
                        )
                    )
                }
            }

            if (pending.credentialType != "USER_INPUT") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isBusy) { dontPromptAgainForType = !dontPromptAgainForType }
                        .padding(vertical = 2.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (dontPromptAgainForType) theme.cyan else Color.Transparent)
                            .border(
                                1.5.dp,
                                if (dontPromptAgainForType) theme.cyan else theme.subText,
                                RoundedCornerShape(4.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (dontPromptAgainForType) {
                            Text(
                                text = "✓",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                    Text(
                        text = uiTextFormat("Don't prompt me again for this type of action ({0}.{1})", pending.toolName, pending.action),
                        color = theme.text,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val canSubmitCreds = !pending.requiresCredentials ||
                    (pending.credentialType == "WEBSITE_LOGIN" && usernameDraft.isNotBlank() && passwordDraft.isNotBlank()) ||
                    ((pending.credentialType == "SECRET_KEY" || pending.credentialType == "USER_INPUT") && secretValDraft.isNotBlank())

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (!isBusy && canSubmitCreds) theme.success else theme.surfaceElevated)
                        .clickable(enabled = !isBusy && canSubmitCreds) {
                            val approveDecision = if (dontPromptAgainForType && pending.credentialType != "USER_INPUT") {
                                "APPROVE_ALWAYS_TYPE"
                            } else {
                                "APPROVE_ONCE"
                            }
                            onAuthorizeDecision(
                                pending.requestId,
                                approveDecision,
                                usernameDraft,
                                passwordDraft,
                                pending.credentialKey,
                                secretValDraft,
                                if (showScriptEditor) editedScriptDraft else ""
                            )
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = when {
                            pending.credentialType == "USER_INPUT" -> "✓ Save & Continue"
                            pending.requiresCredentials -> "✓ Save & Run"
                            dontPromptAgainForType -> "✓ Approve & Remember"
                            else -> "✓ Approve Once"
                        },
                        color = if (!isBusy && canSubmitCreds) Color.White else theme.subText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                if (pending.credentialType == "USER_INPUT") {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.cyan.copy(alpha = 0.14f))
                            .border(1.dp, theme.cyan.copy(alpha = 0.5f), CircleShape)
                            .clickable(enabled = !isBusy && canSubmitCreds) {
                                onAuthorizeDecision(
                                    pending.requestId,
                                    "APPROVE_ONCE_NO_SAVE",
                                    usernameDraft,
                                    passwordDraft,
                                    pending.credentialKey,
                                    secretValDraft,
                                    ""
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = uiText("Use Once (Don't Save)"),
                            color = theme.cyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.cyan.copy(alpha = 0.18f))
                        .border(1.dp, theme.cyan.copy(alpha = 0.6f), CircleShape)
                        .clickable(enabled = !isBusy && canSubmitCreds) {
                            onAuthorizeDecision(
                                pending.requestId,
                                "APPROVE_ALWAYS",
                                usernameDraft,
                                passwordDraft,
                                pending.credentialKey,
                                secretValDraft,
                                if (showScriptEditor) editedScriptDraft else ""
                            )
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = uiText("★ Always Allow"),
                        color = theme.cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                }

                if (pending.toolName == "terminal") {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable(enabled = !isBusy) {
                                if (!showScriptEditor) {
                                    showScriptEditor = true
                                } else {
                                    onOpenTerminalWindow()
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        if (!showScriptEditor) {
                            AeginIconLabel(
                                icon = AeginIconType.EDIT,
                                text = uiText("Edit Script"),
                                tint = theme.text,
                                iconSize = 12.dp,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                spacing = 4.dp
                            )
                        } else {
                            Text(
                                text = uiText("Open Terminal"),
                                color = theme.text,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.danger.copy(alpha = 0.16f))
                        .border(1.dp, theme.danger.copy(alpha = 0.55f), CircleShape)
                        .clickable(enabled = !isBusy) {
                            onAuthorizeDecision(pending.requestId, "DENY", "", "", "", "", "")
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = uiText("✕ Deny"),
                        color = theme.danger,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
        }
    } else if (browserWaiting) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(theme.warning.copy(alpha = 0.14f))
                .border(2.dp, borderGlow, RoundedCornerShape(16.dp))
                .clickable { onOpenBrowserWindow() }
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(dotGlow))
                Column {
                    AeginIconLabel(
                        icon = AeginIconType.HOURGLASS,
                        text = uiText("Browser Needs Your Help"),
                        tint = theme.warning,
                        iconSize = 12.dp,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        spacing = 4.dp
                    )
                    Text(
                        text = snapshot.browser.takeoverMessage.ifBlank {
                            "Verification required on ${snapshot.browser.url}"
                        },
                        color = theme.text,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(theme.warning)
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = uiText("Open & Take Over"),
                    color = Color.Black,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
    }
}

/**
 * Compact live mini-cards embedded in the chat window for active WebView, Terminal,
 * and Download tools. Clicking any mini card opens its Closeable Large Interactive Window.
 */
@Composable
fun LiveToolMiniCardsPanel(
    snapshot: ToolHubSnapshot,
    isLocalMode: Boolean = false,
    suppressBrowserCard: Boolean = false,
    onOpenWindow: (ActiveLargeToolWindow) -> Unit
) {
    val showBrowser = (!suppressBrowserCard || snapshot.browser.waitingForUser) &&
        (snapshot.browser.isVisible || snapshot.browser.url.isNotBlank())
    val isSilentEmptyTerminalExit = snapshot.terminal.status == "COMPLETED" &&
        snapshot.terminal.exitCode == 0 &&
        !snapshot.terminal.waitingForUser &&
        snapshot.terminal.controlOwner != "USER" &&
        (snapshot.terminal.outputText.isBlank() ||
            snapshot.terminal.outputText.trim().equals("(Exited with code 0, no output)", ignoreCase = true))
    val showTerminal = !isSilentEmptyTerminalExit &&
        (snapshot.terminal.isVisible || snapshot.terminal.outputText.isNotBlank() || snapshot.terminal.currentScript.isNotBlank())
    val showDownloads = snapshot.downloads.isVisible || snapshot.downloads.items.isNotEmpty()
    if (!showBrowser && !showTerminal && !showDownloads) return

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (showBrowser) {
            AeginToolBubbleRow(isLocalMode = isLocalMode) {
                MiniBrowserCard(
                    state = snapshot.browser,
                    onClick = { onOpenWindow(ActiveLargeToolWindow.BROWSER) }
                )
            }
        }
        if (showTerminal) {
            AeginToolBubbleRow(isLocalMode = isLocalMode) {
                MiniTerminalCard(
                    state = snapshot.terminal,
                    onClick = { onOpenWindow(ActiveLargeToolWindow.TERMINAL) }
                )
            }
        }
        if (showDownloads) {
            AeginToolBubbleRow(isLocalMode = isLocalMode) {
                MiniDownloadCard(
                    state = snapshot.downloads,
                    onClick = { onOpenWindow(ActiveLargeToolWindow.DOWNLOADS) }
                )
            }
        }
    }
}

@Composable
private fun AeginToolBubbleRow(
    isLocalMode: Boolean,
    content: @Composable () -> Unit
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        content()
    }
}

@Composable
fun MiniBrowserCard(
    state: BrowserLiveState,
    onClick: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isUser = state.controlOwner == "USER"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AeginToolBubbleShape)
            .background(theme.card)
            .border(
                width = 1.dp,
                color = if (state.waitingForUser) theme.warning else if (isUser) theme.cyan else theme.glassBorder,
                shape = AeginToolBubbleShape
            )
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(theme.cardAlt)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (state.waitingForUser) theme.warning else if (isUser) theme.cyan else theme.success)
                )
                AeginIconLabel(
                    icon = AeginIconType.GLOBE,
                    text = uiText("Web Browser"),
                    tint = theme.cyan,
                    textColor = theme.text,
                    iconSize = 12.dp,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    spacing = 5.dp
                )
                val targetLabel = state.url.ifBlank { state.title }
                if (targetLabel.isNotBlank()) {
                    Text(
                        text = "• $targetLabel",
                        color = theme.subText,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isUser) {
                    AeginIconLabel(
                        icon = AeginIconType.USER,
                        text = uiText("Your Control"),
                        tint = theme.cyan,
                        iconSize = 11.dp,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        spacing = 4.dp
                    )
                } else if (state.waitingForUser) {
                    AeginIconLabel(
                        icon = AeginIconType.HOURGLASS,
                        text = uiText("Input Needed"),
                        tint = theme.warning,
                        iconSize = 11.dp,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        spacing = 4.dp
                    )
                }
                Text(
                    text = uiText("↗ Expand"),
                    color = theme.primary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
        ) {
            PlatformLiveWebView(
                state = state,
                isInteractive = false,
                isMiniPreview = true,
                captureTrigger = 0,
                onCapturedForReturn = { _, _, _ -> },
                onNavigateUrl = {},
                onClickElement = {},
                onTypeElement = { _, _ -> },
                onSubmitForm = {},
                modifier = Modifier.fillMaxSize()
            )
            // Intercept taps reliably across WebView/Desktop so clicking expands the large view
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onClick() }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(theme.cardAlt.copy(alpha = 0.65f))
                .padding(horizontal = 12.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = uiText("Web Browser"),
                color = theme.text,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            val footerDetail = state.title.ifBlank { state.url }.ifBlank { "Ready" }
            Text(
                text = footerDetail,
                color = theme.subText,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun MiniTerminalCard(
    state: TerminalLiveState,
    onClick: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isUser = state.controlOwner == "USER"
    val isRunning = state.status == "RUNNING"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AeginToolBubbleShape)
            .background(Color(0xFF0E141B))
            .border(
                width = 1.dp,
                color = if (isRunning) theme.cyan else if (isUser) theme.warning else theme.glassBorder,
                shape = AeginToolBubbleShape
            )
            .clickable { onClick() }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = theme.cyan)
                }
                Text(
                    text = uiText(">_ Command Terminal"),
                    color = Color(0xFFE2E8F0),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                if (state.shellName.isNotBlank()) {
                    Text(
                        text = "(${state.shellName})",
                        color = Color(0xFF94A3B8),
                        fontSize = 10.sp
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isUser) {
                    AeginIconLabel(
                        icon = AeginIconType.USER,
                        text = uiText("Your Control"),
                        tint = theme.cyan,
                        iconSize = 11.dp,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        spacing = 4.dp
                    )
                } else {
                    Text(
                        text = state.status.lowercase().replaceFirstChar { it.uppercase() },
                        color = Color(0xFF38BDF8),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = uiText("↗ Expand"),
                    color = theme.primary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        val tail = state.outputText.ifBlank { state.currentScript }.lines().takeLast(4).joinToString("\n")
        Text(
            text = tail.ifBlank { "Ready." },
            color = Color(0xFF94A3B8),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = uiText("Command Terminal"),
                color = Color(0xFFCBD5E1),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            val exitInfo = state.exitCode?.let { "Exit $it" } ?: state.workingDir.ifBlank { "Ready" }
            Text(
                text = exitInfo,
                color = Color(0xFF64748B),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MiniDownloadCard(
    state: DownloadLiveState,
    onClick: () -> Unit
) {
    val theme = LocalAeginColors.current
    val lead = state.items.firstOrNull()
    val isUser = state.controlOwner == "USER"
    val pct = (lead?.percentage ?: 0).coerceIn(0, 100)
    val friendlyStatus = when (lead?.status?.uppercase()) {
        "DOWNLOADING" -> "Downloading"
        "QUEUED" -> "Queued"
        "CHECKING_STORAGE" -> "Checking Storage"
        "VERIFYING" -> "Verifying"
        "PAUSED" -> "Paused"
        "COMPLETED" -> "Completed"
        "FAILED" -> "Failed"
        "CANCELLED" -> "Cancelled"
        else -> "Idle"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AeginToolBubbleShape)
            .background(theme.card)
            .border(1.dp, if (isUser) theme.cyan else theme.glassBorder, AeginToolBubbleShape)
            .clickable { onClick() }
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            AeginIconLabel(
                icon = AeginIconType.DOWNLOAD,
                text = if (lead != null) uiTextFormat("{0} ({1})", lead.fileName, state.items.size) else uiText("File Downloader"),
                tint = theme.cyan,
                textColor = theme.text,
                iconSize = 12.dp,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                spacing = 5.dp,
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isUser) {
                    AeginIconLabel(
                        icon = AeginIconType.USER,
                        text = uiText("Your Control"),
                        tint = theme.cyan,
                        iconSize = 11.dp,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        spacing = 4.dp
                    )
                } else {
                    Text(
                        text = "$friendlyStatus • $pct%",
                        color = theme.cyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(uiText("↗ Expand"), color = theme.primary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LinearProgressIndicator(
                progress = { pct / 100f },
                modifier = Modifier.weight(1f).height(6.dp).clip(CircleShape),
                color = theme.cyan
            )
            Text(
                text = "$pct%",
                color = theme.text,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = uiText("File Downloader"),
                color = theme.text,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            val detail = if (lead != null) {
                "${formatBytesCompact(lead.downloadedBytes)} / ${formatBytesCompact(lead.totalBytes)} • $friendlyStatus"
            } else {
                "No active downloads"
            }
            Text(
                text = detail,
                color = theme.subText,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

// =============================================================================
// Closeable Large Interactive Windows (Browser, Terminal, Downloads)
// =============================================================================

@Composable
private fun LargeToolWindowFrame(
    title: String,
    titleIcon: AeginIconType? = null,
    controlOwner: String,
    onTakeOver: () -> Unit,
    onReturnControl: () -> Unit,
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val theme = LocalAeginColors.current
    val isUser = controlOwner == "USER"
    var isMaximized by remember { mutableStateOf(false) }

    val centeredPillTextStyle = TextStyle(
        fontSize = 11.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.ExtraBold,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both
        )
    )
    val centeredGlyphStyle = TextStyle(
        fontSize = 13.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.Bold,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both
        )
    )
    val frameShape = if (isMaximized) RoundedCornerShape(0.dp) else RoundedCornerShape(20.dp)

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .then(
                    if (isMaximized) {
                        Modifier.fillMaxSize()
                    } else {
                        Modifier
                            .fillMaxWidth(0.92f)
                            .fillMaxHeight(0.86f)
                    }
                )
                .clip(frameShape)
                .background(theme.bg)
                .border(
                    width = if (isMaximized) 0.dp else 1.5.dp,
                    color = if (isMaximized) Color.Transparent else if (isUser) theme.cyan else theme.glassBorder,
                    shape = frameShape
                )
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (titleIcon != null) {
                        AeginIconLabel(
                            icon = titleIcon,
                            text = title,
                            tint = theme.cyan,
                            textColor = theme.text,
                            iconSize = 15.dp,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            spacing = 6.dp
                        )
                    } else {
                        Text(
                            text = title,
                            color = theme.text,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    AeginIconLabel(
                        icon = if (isUser) AeginIconType.USER else AeginIconType.ROBOT,
                        text = if (isUser) uiText("You Are In Live Control") else uiText("AI Agent Controlled"),
                        tint = if (isUser) theme.cyan else theme.success,
                        iconSize = 12.dp,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        spacing = 5.dp
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(CircleShape)
                            .background(
                                if (isUser) Brush.linearGradient(listOf(theme.success, theme.success))
                                else theme.primaryGradient
                            )
                            .clickable {
                                if (isUser) onReturnControl() else onTakeOver()
                            }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            AeginVectorIcon(
                                type = if (isUser) AeginIconType.ROBOT else AeginIconType.HAND,
                                tint = Color.White,
                                size = 12.dp,
                                strokeWidth = 1.6.dp
                            )
                            Text(
                                text = if (isUser) uiText("Return Control to AI") else uiText("Take Over Control"),
                                color = Color.White,
                                style = centeredPillTextStyle
                            )
                        }
                    }
                    // Minimize back to inline mini-card in chat stream
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable { onClose() },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(11.dp)
                                .height(2.dp)
                                .clip(CircleShape)
                                .background(theme.text)
                        )
                    }
                    // Maximize to fill viewport / Restore centered card
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(if (isMaximized) theme.cyan.copy(alpha = 0.16f) else theme.card)
                            .border(
                                1.dp,
                                if (isMaximized) theme.cyan.copy(alpha = 0.55f) else theme.glassBorder,
                                CircleShape
                            )
                            .clickable { isMaximized = !isMaximized },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (isMaximized) 9.dp else 11.dp)
                                .border(
                                    width = 1.6.dp,
                                    color = if (isMaximized) theme.cyan else theme.text,
                                    shape = RoundedCornerShape(2.dp)
                                )
                        )
                    }
                    // Close (vector X icon, pixel-centered)
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable { onClose() },
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.CLOSE,
                            tint = theme.text,
                            size = 13.dp
                        )
                    }
                }
            }

            content()
        }
    }
}

@Composable
fun LargeBrowserTakeoverDialog(
    state: BrowserLiveState,
    onTakeOver: () -> Unit,
    onReturnControlWithCapture: (url: String, cookieHeader: String, rawHtml: String) -> Unit,
    onNavigateUrl: (String) -> Unit,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onClickElement: (String) -> Unit,
    onTypeElement: (String, String) -> Unit,
    onSubmitForm: (String?) -> Unit,
    onClose: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isUser = state.controlOwner == "USER"
    var urlInput by remember(state.url) { mutableStateOf(state.url) }
    var captureTrigger by remember { mutableStateOf(0) }

    LargeToolWindowFrame(
        title = uiText("Web Browser"),
        titleIcon = AeginIconType.GLOBE,
        controlOwner = state.controlOwner,
        onTakeOver = onTakeOver,
        onReturnControl = { captureTrigger += 1 },
        onClose = onClose
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("←" to onBack, "↻" to onReload).forEach { (sym, action) ->
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(10.dp))
                        .clickable(enabled = isUser) { action() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(sym, color = if (isUser) theme.text else theme.subText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
            val submitUrl: () -> Unit = {
                val clean = urlInput.trim()
                if (isUser && clean.isNotBlank()) {
                    onNavigateUrl(clean)
                }
            }
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                enabled = isUser,
                singleLine = true,
                placeholder = { Text("https://...", fontSize = 12.sp) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(
                    onGo = { submitUrl() },
                    onDone = { submitUrl() }
                ),
                modifier = Modifier
                    .weight(1f)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyUp &&
                            (event.key == Key.Enter || event.key == Key.NumPadEnter)
                        ) {
                            submitUrl()
                            true
                        } else {
                            false
                        }
                    },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = theme.text,
                    unfocusedTextColor = theme.text,
                    focusedBorderColor = theme.cyan,
                    unfocusedBorderColor = theme.glassBorder
                )
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isUser && urlInput.isNotBlank()) theme.cyan else theme.surfaceElevated)
                    .clickable(enabled = isUser && urlInput.isNotBlank()) { submitUrl() }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(uiText("Go"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, theme.glassBorder, RoundedCornerShape(14.dp))
        ) {
            PlatformLiveWebView(
                state = state,
                // Lock page interaction while the AI agent controls the browser to prevent
                // conflicting clicks/DOM desync; unlock immediately when the user takes over.
                isInteractive = isUser,
                isMiniPreview = false,
                captureTrigger = captureTrigger,
                onCapturedForReturn = onReturnControlWithCapture,
                onNavigateUrl = onNavigateUrl,
                onClickElement = onClickElement,
                onTypeElement = onTypeElement,
                onSubmitForm = onSubmitForm,
                modifier = Modifier.fillMaxSize()
            )
            if (!isUser) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(10.dp)
                        .clip(CircleShape)
                        .background(theme.bg.copy(alpha = 0.86f))
                        .border(1.dp, theme.cyan.copy(alpha = 0.5f), CircleShape)
                        .clickable { onTakeOver() }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.ROBOT,
                        text = uiText("View-only while AI controls browser • Tap to Take Over"),
                        tint = theme.cyan,
                        iconSize = 12.dp,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        spacing = 5.dp
                    )
                }
            }
        }
    }
}

@Composable
fun LargeTerminalTakeoverDialog(
    state: TerminalLiveState,
    onTakeOver: () -> Unit,
    onReturnControl: () -> Unit,
    onExecuteScript: (script: String, workingDir: String) -> Unit,
    onStop: () -> Unit,
    onClearOutput: () -> Unit,
    onClose: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isUser = state.controlOwner == "USER"
    val isRunning = state.status == "RUNNING"
    var scriptDraft by remember(state.currentScript) { mutableStateOf(state.currentScript) }
    var workingDirDraft by remember(state.workingDir) { mutableStateOf(state.workingDir) }

    LargeToolWindowFrame(
        title = uiTextFormat(">_ Command Terminal ({0})", state.shellName.ifBlank { "shell" }),
        controlOwner = state.controlOwner,
        onTakeOver = onTakeOver,
        onReturnControl = onReturnControl,
        onClose = onClose
    ) {
        // Output console
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF0B1117))
                .border(1.dp, theme.glassBorder, RoundedCornerShape(14.dp))
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = uiTextFormat("Status: {0}", state.status) + (state.exitCode?.let { uiTextFormat(" • Exit Code: {0}", it) } ?: ""),
                        color = if (state.exitCode == 0) Color(0xFF34D399) else Color(0xFFFBBF24),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Clear",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        modifier = Modifier.clickable { onClearOutput() }
                    )
                }
                Text(
                    text = state.outputText.ifBlank { uiText("(No terminal output yet)") },
                    color = Color(0xFFE2E8F0),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        // Script Editor & Execution Controls
        OutlinedTextField(
            value = workingDirDraft,
            onValueChange = { workingDirDraft = it },
            enabled = isUser,
            label = { Text(uiText("Working Directory (Optional)"), fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = theme.text,
                unfocusedTextColor = theme.text,
                focusedBorderColor = theme.cyan,
                unfocusedBorderColor = theme.glassBorder
            )
        )

        OutlinedTextField(
            value = scriptDraft,
            onValueChange = { scriptDraft = it },
            enabled = isUser,
            label = {
                Text(
                    text = if (isUser) uiText("Modify Script / Command & Execute") else uiText("Take over control above to edit script"),
                    fontSize = 11.sp
                )
            },
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = theme.text,
                unfocusedTextColor = theme.text,
                focusedBorderColor = theme.cyan,
                unfocusedBorderColor = theme.glassBorder
            )
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isUser && scriptDraft.isNotBlank() && !isRunning) theme.primaryGradient
                        else Brush.linearGradient(listOf(theme.surfaceElevated, theme.surfaceElevated))
                    )
                    .clickable(enabled = isUser && scriptDraft.isNotBlank() && !isRunning) {
                        onExecuteScript(scriptDraft, workingDirDraft)
                    }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = uiText("▶ Execute Script"),
                    color = if (isUser && scriptDraft.isNotBlank() && !isRunning) Color.White else theme.subText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            if (isRunning) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(theme.danger)
                        .clickable { onStop() }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.STOP,
                        text = "Stop",
                        tint = Color.White,
                        iconSize = 12.dp,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        spacing = 5.dp
                    )
                }
            }
        }
    }
}

@Composable
fun LargeDownloadTakeoverDialog(
    state: DownloadLiveState,
    onTakeOver: () -> Unit,
    onReturnControl: () -> Unit,
    onPauseDownload: (String) -> Unit,
    onResumeDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onCleanupTemp: () -> Unit,
    onClose: () -> Unit
) {
    val theme = LocalAeginColors.current
    LargeToolWindowFrame(
        title = uiText("File Downloader"),
        titleIcon = AeginIconType.DOWNLOAD,
        controlOwner = state.controlOwner,
        onTakeOver = onTakeOver,
        onReturnControl = onReturnControl,
        onClose = onClose
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = uiTextFormat("Available Storage: {0}", formatBytesCompact(state.availableStorageBytes)),
                color = theme.subText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(theme.card)
                    .border(1.dp, theme.glassBorder, CircleShape)
                    .clickable { onCleanupTemp() }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(uiText("Clean Temp"), color = theme.subText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (state.items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(theme.card)
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(uiText("No active or recent downloads."), color = theme.subText, fontSize = 12.sp)
                }
            } else {
                state.items.forEach { item ->
                    val isActive = item.status in setOf("DOWNLOADING", "QUEUED", "CHECKING_STORAGE", "VERIFYING")
                    val isPaused = item.status == "PAUSED" || item.status == "FAILED"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = item.fileName,
                                color = theme.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${item.status} (${item.percentage.coerceAtLeast(0)}%)",
                                color = theme.cyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (item.url.isNotBlank()) {
                            Text(item.url, color = theme.subText, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        LinearProgressIndicator(
                            progress = { (item.percentage.coerceIn(0, 100)) / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                            color = theme.cyan
                        )
                        Text(
                            text = "${formatBytesCompact(item.downloadedBytes)} / ${formatBytesCompact(item.totalBytes)} • ${item.message}",
                            color = theme.subText,
                            fontSize = 10.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isActive) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(theme.warning.copy(alpha = 0.2f))
                                        .border(1.dp, theme.warning, CircleShape)
                                        .clickable { onPauseDownload(item.downloadId) }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    AeginIconLabel(
                                        icon = AeginIconType.PAUSE,
                                        text = "Pause",
                                        tint = theme.warning,
                                        iconSize = 11.dp,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        spacing = 4.dp
                                    )
                                }
                            }
                            if (isPaused) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(theme.success.copy(alpha = 0.2f))
                                        .border(1.dp, theme.success, CircleShape)
                                        .clickable { onResumeDownload(item.downloadId) }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    AeginIconLabel(
                                        icon = AeginIconType.PLAY,
                                        text = "Resume",
                                        tint = theme.success,
                                        iconSize = 11.dp,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        spacing = 4.dp
                                    )
                                }
                            }
                            if (item.status != "COMPLETED" && item.status != "CANCELLED") {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(theme.danger.copy(alpha = 0.2f))
                                        .border(1.dp, theme.danger, CircleShape)
                                        .clickable { onCancelDownload(item.downloadId) }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text(uiText("✕ Cancel"), color = theme.danger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
