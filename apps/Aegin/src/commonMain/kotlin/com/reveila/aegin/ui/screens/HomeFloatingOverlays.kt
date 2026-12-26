package com.reveila.aegin.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFormat
import com.reveila.aegin.ui.theme.AeginColors
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginVectorIcon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Floating Mode/Cluster Selection Card and Top-Right Sandwich Menu Drawer extracted from
 * [HomeScreen] to keep `HomeScreen`'s DEX register count comfortably below ART's 255-register verifier limit.
 */
@Composable
internal fun BoxScope.HomeFloatingOverlays(
    ui: HomeScreenStateHolder,
    theme: AeginColors,
    hasPersistentNavChrome: Boolean,
    isAutoMode: Boolean,
    isLocalMode: Boolean,
    isCloudMode: Boolean,
    scope: CoroutineScope,
    onSelectActiveMode: (String) -> Unit,
    onLoadActiveMode: suspend () -> Unit,
    onResetActiveSpaceContext: () -> Unit,
    onToggleAppLanguage: () -> Unit,
    onNavigateToSpaces: () -> Unit,
    onNavigateToTasks: (String?) -> Unit,
    onNavigateToSettings: () -> Unit,
    onOpenSecurityPortal: () -> Unit
) {
    val strings = LocalAeginStrings.current
    val isStatusExpanded = ui.isStatusExpanded.value
    val isMenuExpanded = ui.isMenuExpanded.value
    val isAutoReady = ui.isAutoReady.value
    val isLocalReady = ui.isLocalReady.value
    val cloudProviderName = ui.cloudProviderName.value
    val pairedClusterStatus = ui.pairedClusterStatus.value
    val clusterToggleRequested = ui.clusterToggleRequested.value

    if (isStatusExpanded || isMenuExpanded) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    ui.isStatusExpanded.value = false
                    ui.isMenuExpanded.value = false
                }
        )
    }

    // Floating Mode Selection Card (closes when tapping outside or selecting a mode)
    AnimatedVisibility(
        visible = isStatusExpanded,
        modifier = Modifier.align(
            if (hasPersistentNavChrome) Alignment.TopStart else Alignment.TopCenter
        ),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        val isLeadNode = pairedClusterStatus.mode == "DESKTOP_LEAD" || pairedClusterStatus.isServerRunning
        val isClusterMember = !isLeadNode && pairedClusterStatus.mode == "MOBILE_PAIRED"
        val isStandalone = !isLeadNode && !isClusterMember
        val clusterStatusColor = when {
            isLeadNode && pairedClusterStatus.isServerRunning -> theme.success
            isClusterMember && pairedClusterStatus.leaderReachable -> theme.success
            isLeadNode || isClusterMember -> theme.warning
            else -> theme.mutedText
        }

        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 10.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(theme.card)
                .border(1.dp, theme.glassBorder, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AeginVectorIcon(type = AeginIconType.SPARKLES, tint = theme.primary, size = 14.dp)
                Text(
                    text = uiText("Select AI Model"),
                    color = theme.subText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 0.8.sp
                )
            }

            // Dynamic model dropdown list: Auto + configured/ready models from llm.json + Configure Models...
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 1. Auto (Smart Routing)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isAutoMode && isAutoReady) theme.success.copy(alpha = 0.14f)
                            else theme.inputBg
                        )
                        .border(
                            width = 1.dp,
                            color = if (isAutoMode && isAutoReady) theme.success else theme.glassBorder,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable {
                            if (isAutoReady) {
                                if (!isAutoMode) onSelectActiveMode("Auto") else ui.isStatusExpanded.value = false
                            } else {
                                ui.isStatusExpanded.value = false
                                onNavigateToSettings()
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginVectorIcon(type = AeginIconType.BOLT, tint = theme.success, size = 16.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = strings.modeAuto,
                                color = theme.text,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (isAutoReady) {
                                Text(
                                    text = strings.modeRecommended,
                                    color = theme.success,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                        Text(
                            text = if (isAutoReady) strings.modeAutoSubtitleReady else strings.modeNoModelsYet,
                            color = theme.subText,
                            fontSize = 10.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isAutoMode && isAutoReady) {
                        Text("✓", color = theme.success, fontSize = 13.sp, fontWeight = FontWeight.Black)
                    }
                }

                // 2. Configured & ready models from llm.json with location icon
                ui.configuredModelsList.forEach { cfg ->
                    val isLocalCfg = cfg.name.equals("On-Device Model", ignoreCase = true) ||
                        cfg.type.equals("Local", ignoreCase = true)
                    val isSelfHostedCfg = cfg.type.equals("Self-Hosted", ignoreCase = true)
                    val isSelectedCfg = when {
                        isLocalCfg -> isLocalMode && isLocalReady
                        else -> isCloudMode && cloudProviderName.equals(cfg.name, ignoreCase = true)
                    }
                    val locIcon = when {
                        isLocalCfg -> AeginIconType.DEVICE
                        isSelfHostedCfg -> AeginIconType.SELF_HOSTED
                        else -> AeginIconType.CLOUD
                    }
                    val locColor = when {
                        isLocalCfg -> theme.primary
                        isSelfHostedCfg -> theme.success
                        else -> theme.cyan
                    }
                    val locLabel = when {
                        isLocalCfg -> strings.modeOnDevice
                        isSelfHostedCfg -> strings.modeSelfHosted
                        else -> strings.modeCloud
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isSelectedCfg) locColor.copy(alpha = 0.14f) else theme.inputBg
                            )
                            .border(
                                width = 1.dp,
                                color = if (isSelectedCfg) locColor else theme.glassBorder,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                if (!isSelectedCfg) onSelectActiveMode(cfg.name) else ui.isStatusExpanded.value = false
                            }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AeginVectorIcon(type = locIcon, tint = locColor, size = 16.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = cfg.name,
                                    color = theme.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = locLabel,
                                    color = locColor,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            val capabilityHint = when {
                                isLocalCfg -> "Private & offline • Quick chat & your Vault docs"
                                isSelfHostedCfg -> "Private server • Chat, Vault docs & deep analysis"
                                else -> "Deep analysis, coding, web search & multi-step tasks"
                            }
                            Text(
                                text = capabilityHint,
                                color = theme.subText,
                                fontSize = 10.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelectedCfg) {
                            Text("✓", color = locColor, fontSize = 13.sp, fontWeight = FontWeight.Black)
                        }
                    }
                }

                // 3. Bottom action: Configure Models...
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            ui.isStatusExpanded.value = false
                            onNavigateToSettings()
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AeginVectorIcon(type = AeginIconType.SETTINGS, tint = theme.primary, size = 14.dp)
                    Text(
                        text = uiText("Configure Models..."),
                        color = theme.primary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(theme.border)
            )

            val isClusterEnabled = !isStandalone || clusterToggleRequested
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AeginVectorIcon(
                        type = if (isLeadNode) AeginIconType.CLUSTER_LEAD else AeginIconType.CLUSTER,
                        tint = if (isStandalone) theme.subText else clusterStatusColor,
                        size = 14.dp
                    )
                    Text(
                        text = uiText("Cluster Option"),
                        color = theme.subText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.8.sp
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = uiText("Enable Cluster"),
                        color = if (isClusterEnabled) theme.text else theme.subText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Switch(
                        checked = isClusterEnabled,
                        onCheckedChange = { enable ->
                            if (enable) {
                                ui.clusterToggleRequested.value = true
                            } else {
                                ui.clusterToggleRequested.value = false
                                if (!isStandalone) {
                                    scope.launch {
                                        try {
                                            ui.pairedClusterStatus.value = AeginBridge.disablePairedClusterMode()
                                            onLoadActiveMode()
                                        } catch (_: Exception) {
                                        }
                                    }
                                }
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = if (!isStandalone) clusterStatusColor else theme.primary,
                            uncheckedThumbColor = theme.subText,
                            uncheckedTrackColor = theme.inputBg,
                            uncheckedBorderColor = theme.border
                        )
                    )
                }
            }

            AnimatedVisibility(
                visible = isClusterEnabled,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IntelligenceLayerTile(
                            icon = AeginIconType.CLUSTER_LEAD,
                            title = uiText("Lead"),
                            subtitle = when {
                                isLeadNode && pairedClusterStatus.isServerRunning -> when {
                                    pairedClusterStatus.connectedNodesCount > 1 ->
                                        uiTextFormat("Active • {0} nodes incl. self", pairedClusterStatus.connectedNodesCount)
                                    pairedClusterStatus.connectedNodesCount == 1 ->
                                        uiText("Active • 1 node (self)")
                                    else -> uiText("Active")
                                }
                                isLeadNode -> uiText("Paused")
                                !pairedClusterStatus.isDesktopHost -> uiText("Desktop only")
                                else -> ""
                            },
                            accentColor = if (isLeadNode && !pairedClusterStatus.isServerRunning) theme.warning else theme.success,
                            selected = isLeadNode,
                            enabled = pairedClusterStatus.isDesktopHost || isLeadNode,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            onClick = {
                                ui.isStatusExpanded.value = false
                                ui.clusterToggleRequested.value = false
                                onNavigateToSettings()
                            }
                        )

                        IntelligenceLayerTile(
                            icon = AeginIconType.CLUSTER,
                            title = uiText("Member"),
                            subtitle = when {
                                isClusterMember && pairedClusterStatus.leaderReachable -> uiText("Active • Connected")
                                isClusterMember -> uiText("Offline")
                                else -> ""
                            },
                            accentColor = if (isClusterMember && !pairedClusterStatus.leaderReachable) theme.warning else theme.success,
                            selected = isClusterMember,
                            enabled = true,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            onClick = {
                                ui.isStatusExpanded.value = false
                                ui.clusterToggleRequested.value = false
                                onNavigateToSettings()
                            }
                        )
                    }

                    val endpoint = pairedClusterStatus.leaderUrl
                        .ifBlank { pairedClusterStatus.remoteUrl }
                        .removePrefix("http://")
                        .removePrefix("https://")
                    val summaryParts = buildList {
                        when {
                            isLeadNode -> {
                                add(if (pairedClusterStatus.isServerRunning) "Lead active" else "Lead paused")
                                if (endpoint.isNotBlank()) add(endpoint)
                                if (pairedClusterStatus.connectedNodesCount > 0) {
                                    val n = pairedClusterStatus.connectedNodesCount
                                    add("$n node${if (n == 1) "" else "s"}")
                                }
                                if (pairedClusterStatus.remoteUrl.isNotBlank()) add("Relay")
                            }
                            isClusterMember -> {
                                add(if (pairedClusterStatus.leaderReachable) "Connected" else "Lead offline")
                                if (endpoint.isNotBlank()) add(endpoint)
                                if (pairedClusterStatus.computePower.isNotBlank()) {
                                    add("${pairedClusterStatus.computePower.lowercase().replaceFirstChar { it.titlecase() }} compute")
                                }
                            }
                            else -> {
                                add("Choose Lead or Member to configure")
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.inputBg)
                            .clickable {
                                ui.isStatusExpanded.value = false
                                ui.clusterToggleRequested.value = false
                                onNavigateToSettings()
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isStandalone) theme.mutedText else clusterStatusColor)
                            )
                            Text(
                                text = summaryParts.joinToString(" • "),
                                color = theme.subText,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = uiText("Configure →"),
                            color = theme.primary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    // Floating Top-Right Sandwich Menu Drawer
    AnimatedVisibility(
        visible = isMenuExpanded,
        modifier = Modifier.align(Alignment.TopEnd),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .widthIn(min = 225.dp, max = 265.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(theme.card)
                .border(1.dp, theme.glassBorder, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SandwichMenuItem(
                iconType = AeginIconType.SPARKLES,
                accentColor = theme.cyan,
                title = strings.menuResetContextTitle,
                subtitle = strings.menuResetContextSubtitle,
                onClick = { onResetActiveSpaceContext() }
            )
            SandwichMenuItem(
                iconType = AeginIconType.GLOBE,
                accentColor = theme.primary,
                title = strings.menuLanguageTitle,
                subtitle = strings.menuLanguageSubtitle,
                onClick = {
                    ui.isMenuExpanded.value = false
                    onToggleAppLanguage()
                }
            )
            SandwichMenuItem(
                iconType = AeginIconType.SPACES,
                accentColor = theme.cyan,
                title = strings.navSpaces,
                subtitle = strings.menuSpacesSubtitle,
                onClick = {
                    ui.isMenuExpanded.value = false
                    onNavigateToSpaces()
                }
            )
            SandwichMenuItem(
                iconType = AeginIconType.BOLT,
                accentColor = theme.primary,
                title = strings.navTasks,
                subtitle = strings.menuTasksSubtitle,
                onClick = {
                    ui.isMenuExpanded.value = false
                    onNavigateToTasks(null)
                }
            )
            SandwichMenuItem(
                iconType = AeginIconType.SETTINGS,
                accentColor = theme.violet,
                title = strings.navSettings,
                subtitle = strings.menuSettingsSubtitle,
                onClick = {
                    ui.isMenuExpanded.value = false
                    onNavigateToSettings()
                }
            )
            SandwichMenuItem(
                iconType = AeginIconType.SHIELD,
                accentColor = theme.success,
                title = strings.navPrivacyAndSafety,
                subtitle = strings.menuPrivacySubtitle,
                onClick = {
                    ui.isMenuExpanded.value = false
                    onOpenSecurityPortal()
                }
            )
        }
    }
}
