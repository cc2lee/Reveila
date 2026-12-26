package com.reveila.aegin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.marketplace.AeginMarketplaceClient
import com.reveila.aegin.marketplace.EntitlementSnapshot
import com.reveila.aegin.marketplace.PlatformMarketplaceBridge
import com.reveila.aegin.marketplace.SupportPlanOffer
import com.reveila.aegin.ui.theme.AeginPillButton
import com.reveila.aegin.ui.theme.AeginPillButtonVariant
import com.reveila.aegin.ui.theme.LocalAeginColors
import kotlinx.coroutines.launch
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFormat

/**
 * Support Plan subscription card, Priority Support Ticket composer (with opt-in sanitized diagnostics),
 * Cross-Device Account Sync, RVL1 License Key entry, and Skills Store launcher shown in Settings → Help.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SupportPlanAndSkillsSection(
    buildVersion: String,
    onOpenSkillsStore: () -> Unit
) {
    val theme = LocalAeginColors.current
    val scope = rememberCoroutineScope()

    val monthlyPlanName = uiText("Monthly")
    val annualPlanName = uiText("Annual (Save 25%)")
    var snapshot by remember { mutableStateOf(EntitlementSnapshot()) }
    var plans by remember {
        mutableStateOf(
            listOf(
                SupportPlanOffer(
                    id = AeginMarketplaceClient.SKU_SUPPORT_MONTHLY,
                    name = monthlyPlanName,
                    priceDisplay = "$4.99 / mo",
                    playProductId = AeginMarketplaceClient.SKU_SUPPORT_MONTHLY
                ),
                SupportPlanOffer(
                    id = AeginMarketplaceClient.SKU_SUPPORT_ANNUAL,
                    name = annualPlanName,
                    priceDisplay = "$44.99 / yr",
                    playProductId = AeginMarketplaceClient.SKU_SUPPORT_ANNUAL
                )
            )
        )
    }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }

    var showTicketForm by remember { mutableStateOf(false) }
    var ticketSubject by remember { mutableStateOf("") }
    var ticketMessage by remember { mutableStateOf("") }
    var ticketEmail by remember { mutableStateOf("") }
    var includeDiagnostics by remember { mutableStateOf(true) }
    var showTicketLogsPreview by remember { mutableStateOf(false) }

    var showSyncTools by remember { mutableStateOf(false) }
    var linkEmail by remember { mutableStateOf("") }
    var manualLicenseKey by remember { mutableStateOf("") }

    fun refreshState() {
        scope.launch {
            snapshot = AeginMarketplaceClient.getLocalEntitlementSnapshot()
            val catalog = AeginMarketplaceClient.fetchCatalog()
            if (catalog.supportPlans.isNotEmpty()) {
                plans = catalog.supportPlans
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshState()
    }

    // 1. Skills & Plugins Store Card
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = uiText("Skills & Plugins Store"),
                    color = theme.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = uiTextFormat("Add free or on-demand skills ({0} installed, {1} owned). Base Aegin remains free.", snapshot.installedSkills.size, snapshot.ownedSkills.size),
                    color = theme.subText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AeginPillButton(
                text = uiText("Browse Skills & Plugins"),
                onClick = onOpenSkillsStore,
                variant = AeginPillButtonVariant.PRIMARY,
                fontSize = 11.sp
            )
        }
    }

    // 2. Aegin Support Plan Card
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = uiText("Aegin Support Plan"),
                color = theme.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (snapshot.hasSupportPriority) theme.success.copy(alpha = 0.16f)
                        else theme.cardAlt
                    )
                    .border(
                        1.dp,
                        if (snapshot.hasSupportPriority) theme.success.copy(alpha = 0.45f) else theme.border,
                        CircleShape
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (snapshot.hasSupportPriority) {
                        if (snapshot.inGracePeriod) "Priority (Grace Period)" else "Priority Support Active"
                    } else {
                        "Free Community"
                    },
                    color = if (snapshot.hasSupportPriority) theme.success else theme.subText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text(
            text = if (snapshot.hasSupportPriority) {
                "You have 24-hour priority engineering support, sanitized one-tap diagnostic submissions, and Phone ↔ Desktop entitlement sync."
            } else {
                "Core Aegin Mobile is free forever. Upgrade to Priority Support for 24-hour engineering responses, diagnostic log triage, and cross-device skill sync."
            },
            color = theme.subText,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )

        if (feedback.isNotBlank()) {
            Text(
                text = feedback,
                color = theme.cyan,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }

        if (!snapshot.hasSupportPriority) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                plans.take(2).forEachIndexed { idx, plan ->
                    val shortLabel = if (plan.id.contains("annual", ignoreCase = true)) {
                        "Annual • ${plan.priceDisplay}"
                    } else {
                        "Monthly • ${plan.priceDisplay}"
                    }
                    AeginPillButton(
                        text = if (busy) "Opening..." else shortLabel,
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val res = AeginMarketplaceClient.purchaseProduct(
                                        productId = plan.playProductId,
                                        isSubscription = true,
                                        accountId = linkEmail
                                    )
                                    feedback = res.message
                                    snapshot = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        variant = if (idx == 1) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                        fontSize = 11.sp
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AeginPillButton(
                text = uiText("Restore / Sync"),
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            val res = AeginMarketplaceClient.restoreAndSyncPurchases(accountId = linkEmail)
                            feedback = res.message
                            snapshot = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                        } finally {
                            busy = false
                        }
                    }
                },
                variant = AeginPillButtonVariant.SURFACE,
                fontSize = 11.sp
            )
            if (snapshot.hasSupportPriority) {
                AeginPillButton(
                    text = uiText("Manage Subscription"),
                    onClick = { PlatformMarketplaceBridge.openSubscriptionManagement() },
                    variant = AeginPillButtonVariant.SURFACE,
                    fontSize = 11.sp
                )
            }
            AeginPillButton(
                text = if (showSyncTools) uiText("Hide Sync") else uiText("Sync / Key"),
                onClick = { showSyncTools = !showSyncTools },
                variant = AeginPillButtonVariant.SURFACE,
                fontSize = 11.sp
            )
        }

        // Priority Support Ticket Composer
        if (snapshot.hasSupportPriority) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(theme.inputBg)
                    .border(1.dp, theme.border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showTicketForm = !showTicketForm },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = uiText("Submit Priority Support Ticket"),
                        color = theme.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (showTicketForm) "Close" else "Open",
                        color = theme.cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (showTicketForm) {
                    OutlinedTextField(
                        value = ticketEmail,
                        onValueChange = { ticketEmail = it },
                        label = { Text(uiText("Reply-to email")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ticketSubject,
                        onValueChange = { ticketSubject = it },
                        label = { Text(uiText("Subject")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ticketMessage,
                        onValueChange = { ticketMessage = it },
                        label = { Text(uiText("Describe the issue")) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiText("Attach sanitized diagnostic logs (no Vault/Memory/keys)"),
                            color = theme.subText,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Switch(
                            checked = includeDiagnostics,
                            onCheckedChange = { includeDiagnostics = it }
                        )
                    }
                    if (showTicketLogsPreview) {
                        DiagnosticLogsPreviewDialog(
                            buildVersion = buildVersion,
                            onDismiss = { showTicketLogsPreview = false }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AeginPillButton(
                            text = uiText("Preview Logs"),
                            enabled = !busy,
                            onClick = { showTicketLogsPreview = true },
                            variant = AeginPillButtonVariant.SURFACE,
                            fontSize = 11.sp
                        )
                        AeginPillButton(
                            text = if (busy) "Submitting..." else uiText("Send Priority Ticket"),
                            enabled = !busy && ticketSubject.isNotBlank() && ticketMessage.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    busy = true
                                    try {
                                        val res = AeginMarketplaceClient.submitPrioritySupportTicket(
                                            subject = ticketSubject,
                                            message = ticketMessage,
                                            category = "priority_support",
                                            contactEmail = ticketEmail,
                                            includeSanitizedDiagnostics = includeDiagnostics,
                                            buildVersion = buildVersion
                                        )
                                        feedback = res.message
                                        if (res.ok) {
                                            ticketSubject = ""
                                            ticketMessage = ""
                                            showTicketForm = false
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
                }
            }
        }

        // Cross-device account link + offline RVL1 license key activation
        if (showSyncTools) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(theme.inputBg)
                    .border(1.dp, theme.border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = uiText("Cross-Device Sync (Phone ↔ Desktop)"),
                    color = theme.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = linkEmail,
                    onValueChange = { linkEmail = it },
                    label = { Text(uiText("Optional sync email")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AeginPillButton(
                        text = uiText("Link Device to Email"),
                        enabled = !busy && linkEmail.contains("@"),
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val res = AeginMarketplaceClient.linkAccount(linkEmail)
                                    feedback = res.message
                                    snapshot = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        variant = AeginPillButtonVariant.SURFACE,
                        fontSize = 11.sp
                    )
                }

                Text(
                    text = uiText("Activate Offline License Key (RVL1)"),
                    color = theme.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
                OutlinedTextField(
                    value = manualLicenseKey,
                    onValueChange = { manualLicenseKey = it },
                    label = { Text(uiText("Paste RVL1.<payload>.<signature>")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AeginPillButton(
                        text = uiText("Activate Key"),
                        enabled = !busy && manualLicenseKey.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    val res = AeginMarketplaceClient.installLicenseKeyManually(manualLicenseKey)
                                    feedback = res.message
                                    if (res.ok) manualLicenseKey = ""
                                    snapshot = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        variant = AeginPillButtonVariant.PRIMARY,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}
