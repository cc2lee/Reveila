package com.reveila.aegin.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.marketplace.AeginMarketplaceClient
import com.reveila.aegin.marketplace.EntitlementSnapshot
import com.reveila.aegin.marketplace.MarketplaceCatalogResult
import com.reveila.aegin.marketplace.MarketplaceSkillItem
import com.reveila.aegin.marketplace.PlatformMarketplaceBridge
import com.reveila.aegin.ui.PlatformBackHandler
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginPillButton
import com.reveila.aegin.ui.theme.AeginPillButtonVariant
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.LocalAeginColors
import kotlinx.coroutines.launch
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFormat

/**
 * Full-screen Skills & Plugins Store modal supporting:
 * - Type A Declarative `.rskill` bundles (signed, CDN-delivered, hot-loaded)
 * - Type B Remote MCP connector packs
 * - Type C Play Dynamic Feature Modules (on-demand Play Feature Delivery)
 * - One-time Google Play / Stripe skill purchases + Restore/Sync + Community Skill submissions
 */
@Composable
fun SkillsStoreModal(
    onDismiss: () -> Unit
) {
    val theme = LocalAeginColors.current
    val scope = rememberCoroutineScope()

    var catalog by remember { mutableStateOf(MarketplaceCatalogResult(ok = false)) }
    var entitlements by remember { mutableStateOf(EntitlementSnapshot()) }
    var isLoading by remember { mutableStateOf(true) }
    var busySkillId by remember { mutableStateOf<String?>(null) }
    var selectedFilter by remember { mutableStateOf("All") }
    var statusBanner by remember { mutableStateOf("") }
    var showSubmitSection by remember { mutableStateOf(false) }
    var submitEmail by remember { mutableStateOf("") }
    var submitBundleJson by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }

    fun reloadAll() {
        scope.launch {
            isLoading = true
            entitlements = AeginMarketplaceClient.getLocalEntitlementSnapshot()
            catalog = AeginMarketplaceClient.fetchCatalog()
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        reloadAll()
    }

    PlatformBackHandler { onDismiss() }

    val installedById = remember(entitlements) {
        entitlements.installedSkills.associateBy { it.skillId }
    }
    val ownedSet = remember(entitlements) {
        entitlements.ownedSkills.map { it.lowercase() }.toSet()
    }

    val filteredSkills = remember(catalog, selectedFilter, installedById) {
        when (selectedFilter) {
            "Installed" -> catalog.skills.filter { installedById.containsKey(it.skillId) }
            "Free" -> catalog.skills.filter { it.isFree }
            "Pro Skills" -> catalog.skills.filter { !it.isFree }
            else -> catalog.skills
        }
    }

    Scaffold(
        containerColor = theme.bg,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Pinned header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(theme.bg)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(type = AeginIconType.BACK, tint = theme.text, size = 18.dp)
                    }
                    Column {
                        Text(
                            text = uiText("Skills & Plugins Store"),
                            color = theme.text,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = uiTextFormat("Signed on-demand skills • {0} installed", entitlements.installedSkills.size),
                            color = theme.subText,
                            fontSize = 11.sp
                        )
                    }
                }
                AeginPillButton(
                    text = "Restore",
                    onClick = {
                        scope.launch {
                            statusBanner = "Syncing purchases..."
                            val res = AeginMarketplaceClient.restoreAndSyncPurchases()
                            statusBanner = res.message
                            reloadAll()
                        }
                    },
                    variant = AeginPillButtonVariant.SURFACE,
                    fontSize = 11.sp
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (statusBanner.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(theme.cyan.copy(alpha = 0.12f))
                            .border(1.dp, theme.cyan.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = statusBanner,
                            color = theme.text,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }

                if (catalog.error.isNotBlank()) {
                    Text(
                        text = catalog.error,
                        color = theme.subText,
                        fontSize = 11.sp
                    )
                }

                // Filter chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("All", "Installed", "Free", "Pro Skills").forEach { tab ->
                        AeginPillButton(
                            text = tab,
                            onClick = { selectedFilter = tab },
                            selected = selectedFilter == tab,
                            variant = if (selectedFilter == tab) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                            fontSize = 11.sp
                        )
                    }
                }

                if (isLoading) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = theme.cyan)
                        Spacer(modifier = Modifier.size(10.dp))
                        Text(uiText("Loading Skills catalog..."), color = theme.subText, fontSize = 12.sp)
                    }
                } else if (filteredSkills.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (selectedFilter == "Installed") uiText("No skills installed yet. Browse 'All' to add your first skill.")
                            else "No skills match this filter.",
                            color = theme.subText,
                            fontSize = 12.sp
                        )
                    }
                } else {
                    filteredSkills.forEach { skill ->
                        val installedRec = installedById[skill.skillId]
                        val isOwned = skill.isFree ||
                            ownedSet.contains(skill.skillId.lowercase()) ||
                            installedRec != null
                        val isBusy = busySkillId == skill.skillId

                        SkillStoreCard(
                            skill = skill,
                            installedVersion = installedRec?.version,
                            isOwned = isOwned,
                            isBusy = isBusy,
                            onInstallOrBuy = {
                                scope.launch {
                                    busySkillId = skill.skillId
                                    try {
                                        if (!isOwned && !skill.isFree) {
                                            val buyRes = AeginMarketplaceClient.purchaseProduct(
                                                productId = skill.playProductId.ifBlank { skill.skillId },
                                                isSubscription = false
                                            )
                                            if (!buyRes.ok) {
                                                statusBanner = buyRes.message
                                                return@launch
                                            }
                                            if (!PlatformMarketplaceBridge.isGooglePlayBillingSupported()) {
                                                statusBanner = buyRes.message
                                                return@launch
                                            }
                                        }
                                        val instRes = AeginMarketplaceClient.installSkill(skill)
                                        statusBanner = instRes.message
                                        entitlements = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                                    } finally {
                                        busySkillId = null
                                    }
                                }
                            },
                            onUninstall = {
                                scope.launch {
                                    busySkillId = skill.skillId
                                    try {
                                        val res = AeginMarketplaceClient.uninstallSkill(skill.skillId)
                                        statusBanner = res.message
                                        entitlements = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                                    } finally {
                                        busySkillId = null
                                    }
                                }
                            }
                        )
                    }
                }

                // Phase 3: Community Skill Submission Drawer
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSubmitSection = !showSubmitSection },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = uiText("Publish a Community Skill (.rskill)"),
                                color = theme.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = uiText("Submit declarative JSON skills for automated security audit & Reveila countersigning."),
                                color = theme.subText,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = if (showSubmitSection) "Hide" else "Submit",
                            color = theme.cyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (showSubmitSection) {
                        OutlinedTextField(
                            value = submitEmail,
                            onValueChange = { submitEmail = it },
                            label = { Text(uiText("Publisher email")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = submitBundleJson,
                            onValueChange = { submitBundleJson = it },
                            label = { Text(uiText("Declarative .rskill JSON bundle")) },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )
                        AeginPillButton(
                            text = if (submitting) uiText("Auditing & Submitting...") else uiText("Submit for Security Review"),
                            enabled = !submitting && submitBundleJson.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    submitting = true
                                    try {
                                        val res = AeginMarketplaceClient.submitCommunitySkill(submitBundleJson, submitEmail)
                                        statusBanner = res.message
                                        if (res.ok) {
                                            submitBundleJson = ""
                                            showSubmitSection = false
                                        }
                                    } finally {
                                        submitting = false
                                    }
                                }
                            },
                            variant = AeginPillButtonVariant.PRIMARY,
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun SkillStoreCard(
    skill: MarketplaceSkillItem,
    installedVersion: String?,
    isOwned: Boolean,
    isBusy: Boolean,
    onInstallOrBuy: () -> Unit,
    onUninstall: () -> Unit
) {
    val theme = LocalAeginColors.current
    val deliveryLabel = when (skill.deliveryType) {
        "REMOTE_MCP" -> "Cloud MCP"
        "PLAY_DYNAMIC_FEATURE" -> "Play Module"
        else -> "Declarative Skill"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = skill.name,
                    color = theme.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${skill.publisher} • ${skill.category} • $deliveryLabel",
                    color = theme.subText,
                    fontSize = 11.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (installedVersion != null) theme.success.copy(alpha = 0.16f)
                        else if (skill.isFree) theme.cyan.copy(alpha = 0.14f)
                        else theme.primary.copy(alpha = 0.16f)
                    )
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = when {
                        installedVersion != null -> "Installed v$installedVersion"
                        isOwned && !skill.isFree -> "Owned"
                        else -> skill.priceDisplay
                    },
                    color = if (installedVersion != null) theme.success else theme.text,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        if (skill.description.isNotBlank()) {
            Text(
                text = skill.description,
                color = theme.subText,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }

        if (skill.permissions.isNotEmpty()) {
            Text(
                text = uiTextFormat("Permissions: {0}", skill.permissions.joinToString(" • ")),
                color = theme.subText,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (installedVersion == null) {
                val cta = when {
                    isBusy -> "Working..."
                    skill.isFree -> "Install Free"
                    isOwned -> "Install"
                    else -> "Buy ${skill.priceDisplay}"
                }
                AeginPillButton(
                    text = cta,
                    enabled = !isBusy,
                    onClick = onInstallOrBuy,
                    variant = AeginPillButtonVariant.PRIMARY,
                    fontSize = 11.sp
                )
            } else {
                if (installedVersion != skill.version) {
                    AeginPillButton(
                        text = if (isBusy) uiText("Updating...") else uiTextFormat("Update to v{0}", skill.version),
                        enabled = !isBusy,
                        onClick = onInstallOrBuy,
                        variant = AeginPillButtonVariant.PRIMARY,
                        fontSize = 11.sp
                    )
                }
                AeginPillButton(
                    text = if (isBusy) "Removing..." else "Remove",
                    enabled = !isBusy,
                    onClick = onUninstall,
                    variant = AeginPillButtonVariant.SURFACE,
                    fontSize = 11.sp
                )
            }
        }
    }
}
