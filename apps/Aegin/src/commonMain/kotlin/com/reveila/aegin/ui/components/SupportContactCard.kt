package com.reveila.aegin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.OutlinedTextField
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
import com.reveila.aegin.diagnostics.SupportDeliveryChannel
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
    var contactEmail by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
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
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                    clipboard.setText(AnnotatedString(SupportDiagnosticsCollector.SUPPORT_EMAIL))
                    copiedEmail = true
                }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = SupportDiagnosticsCollector.SUPPORT_EMAIL,
                color = theme.primary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace
            )
            if (copiedEmail) {
                Text(
                    text = "${strings.copied} ✓",
                    color = theme.cyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        OutlinedTextField(
            value = contactEmail,
            onValueChange = { contactEmail = it },
            label = { Text(strings.helpYourEmailLabel, fontSize = 12.sp) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = subject,
            onValueChange = { subject = it },
            label = { Text(strings.helpSubjectLabel, fontSize = 12.sp) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            label = { Text(strings.helpMessageLabel, fontSize = 12.sp) },
            minLines = 3,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )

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
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AeginPillButton(
                text = strings.helpPreviewLogs,
                enabled = !busy,
                onClick = { showPreviewDialog = true },
                variant = AeginPillButtonVariant.SURFACE,
                fontSize = 11.sp
            )
            AeginPillButton(
                text = if (busy) strings.helpSendingSupport else strings.helpEmailSupport,
                enabled = !busy && (subject.isNotBlank() || message.isNotBlank()),
                onClick = {
                    scope.launch {
                        busy = true
                        statusMessage = ""
                        try {
                            val result = SupportDiagnosticsCollector.submitSupportMessage(
                                contactEmail = contactEmail,
                                subject = subject,
                                message = message,
                                includeLogs = includeLogs,
                                buildVersion = buildVersion
                            )
                            statusIsError = !result.ok
                            statusMessage = result.message
                            if (result.ok && result.channel != SupportDeliveryChannel.OS_EMAIL_CLIENT) {
                                subject = ""
                                message = ""
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
                variant = AeginPillButtonVariant.PRIMARY,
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
