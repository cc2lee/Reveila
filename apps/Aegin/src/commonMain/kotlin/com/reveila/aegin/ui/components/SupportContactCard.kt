package com.reveila.aegin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.diagnostics.PlatformSupportDiagnostics
import com.reveila.aegin.diagnostics.SupportDiagnosticsCollector
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.theme.AeginPillButton
import com.reveila.aegin.ui.theme.AeginPillButtonVariant
import com.reveila.aegin.ui.theme.LocalAeginColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SupportContactCard(
    buildVersion: String
) {
    val theme = LocalAeginColors.current
    val strings = LocalAeginStrings.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var copiedEmail by remember { mutableStateOf(false) }
    var includeLogs by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var showPreviewDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = strings.helpSupportTitle,
                color = theme.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            if (buildVersion.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.cardAlt)
                        .border(1.dp, theme.border, CircleShape)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "Build v$buildVersion",
                        color = theme.subText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
        Text(
            text = strings.helpSupportSubtitle,
            color = theme.subText,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(theme.inputBg)
                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = SupportDiagnosticsCollector.SUPPORT_EMAIL,
                color = theme.primary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
            AeginPillButton(
                text = if (copiedEmail) strings.copied else strings.copy,
                onClick = {
                    clipboard.setText(AnnotatedString(SupportDiagnosticsCollector.SUPPORT_EMAIL))
                    copiedEmail = true
                },
                variant = AeginPillButtonVariant.SURFACE,
                fontSize = 11.sp
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(theme.inputBg)
                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = strings.helpAttachLogsLabel,
                    color = theme.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.helpAttachLogsHint,
                    color = theme.subText,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
            }
            Switch(
                checked = includeLogs,
                onCheckedChange = { includeLogs = it }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AeginPillButton(
                text = if (busy) strings.helpPreparingLogs else strings.helpEmailSupport,
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        statusMessage = ""
                        try {
                            val attachment = if (includeLogs) {
                                withContext(Dispatchers.Default) {
                                    SupportDiagnosticsCollector.buildReport(buildVersion = buildVersion)
                                }
                            } else {
                                null
                            }
                            val verSuffix = buildVersion.takeIf { it.isNotBlank() }?.let { " v$it" }.orEmpty()
                            val subject = "Aegin$verSuffix Support Request"
                            val body = buildString {
                                appendLine("Hi Reveila Support,")
                                appendLine()
                                appendLine("Issue / feedback:")
                                appendLine()
                                if (includeLogs) {
                                    appendLine("(Sanitized diagnostic logs attached — no Vault files, AI Memory, chat messages, or API keys included.)")
                                }
                            }
                            val (ok, msg) = PlatformSupportDiagnostics.composeSupportEmailWithLogs(
                                toEmail = SupportDiagnosticsCollector.SUPPORT_EMAIL,
                                subject = subject,
                                body = body,
                                attachmentText = attachment,
                                attachmentFileName = "aegin-diagnostics.txt"
                            )
                            statusIsError = !ok
                            statusMessage = msg
                        } finally {
                            busy = false
                        }
                    }
                },
                variant = AeginPillButtonVariant.PRIMARY,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            AeginPillButton(
                text = strings.helpPreviewLogs,
                enabled = !busy,
                onClick = { showPreviewDialog = true },
                variant = AeginPillButtonVariant.SURFACE,
                fontSize = 11.sp
            )
        }

        if (statusMessage.isNotBlank()) {
            Text(
                text = statusMessage,
                color = if (statusIsError) theme.danger else theme.cyan,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
    }

    if (showPreviewDialog) {
        DiagnosticLogsPreviewDialog(
            buildVersion = buildVersion,
            onDismiss = { showPreviewDialog = false }
        )
    }
}

@Composable
fun DiagnosticLogsPreviewDialog(
    buildVersion: String,
    onDismiss: () -> Unit
) {
    val theme = LocalAeginColors.current
    val strings = LocalAeginStrings.current
    val clipboard = LocalClipboardManager.current
    var reportText by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(buildVersion) {
        reportText = withContext(Dispatchers.Default) {
            SupportDiagnosticsCollector.buildReport(buildVersion = buildVersion)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = theme.card,
        title = {
            Text(
                text = strings.helpLogsDialogTitle,
                color = theme.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = strings.helpAttachLogsHint,
                    color = theme.subText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 340.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(theme.inputBg)
                        .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    Text(
                        text = reportText ?: strings.helpPreparingLogs,
                        color = theme.text,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.dismiss, color = theme.primary)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !reportText.isNullOrBlank(),
                onClick = {
                    reportText?.let {
                        clipboard.setText(AnnotatedString(it))
                        copied = true
                    }
                }
            ) {
                Text(if (copied) strings.copied else strings.helpCopyLogs, color = theme.cyan)
            }
        }
    )
}
