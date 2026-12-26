package com.reveila.aegin.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.bridge.AeginDisplayMapper
import com.reveila.aegin.bridge.ChatToolAttachment
import com.reveila.aegin.bridge.ChatTurnCoordinator
import com.reveila.aegin.bridge.ChatTurnRequest
import com.reveila.aegin.bridge.ChatTurnState
import com.reveila.aegin.bridge.ExecutionTier
import com.reveila.aegin.bridge.KnowledgeFileItem
import com.reveila.aegin.bridge.PairedClusterStatus
import com.reveila.aegin.bridge.SpaceThreadSummary
import com.reveila.aegin.bridge.TaskItem
import com.reveila.aegin.bridge.ToolHubSnapshot
import com.reveila.aegin.bridge.TurnExecutionResult
import com.reveila.aegin.bridge.TurnExecutor
import com.reveila.aegin.bridge.TurnProgressSink
import com.reveila.aegin.bridge.TurnStatus
import com.reveila.aegin.bridge.VaultStats
import com.reveila.aegin.ui.PlatformBackHandler
import com.reveila.aegin.ui.components.ActiveLargeToolWindow
import com.reveila.aegin.ui.components.ScrollableRowWithEdgeHint
import com.reveila.aegin.ui.components.FormattedChatText
import com.reveila.aegin.ui.components.LargeBrowserTakeoverDialog
import com.reveila.aegin.ui.components.LargeDownloadTakeoverDialog
import com.reveila.aegin.ui.components.LargeTerminalTakeoverDialog
import com.reveila.aegin.ui.components.LiveToolMiniCardsPanel
import com.reveila.aegin.ui.components.MiniBrowserCard
import com.reveila.aegin.ui.components.CredentialVaultInputDialog
import com.reveila.aegin.ui.components.VaultScopeSelectorDialog
import com.reveila.aegin.ui.components.ActiveWorkflowChecklistBanner
import com.reveila.aegin.ui.components.WaitingForUserBanner
import com.reveila.aegin.ui.mascot.AeginMascotMode
import com.reveila.aegin.ui.mascot.AeginRobotDogMascot
import com.reveila.aegin.ui.mascot.LocalAeginMascotController
import com.reveila.aegin.ui.theme.AeginIconLabel
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginOrbAvatar
import com.reveila.aegin.ui.theme.AeginPillButton
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.aegin.ui.theme.LocalAeginWindowSizeClass
import com.reveila.aegin.ui.theme.LocalAeginTheme
import com.reveila.voice.HandsFreePhase
import com.reveila.voice.HandsFreeConversationController
import com.reveila.aegin.voice.AeginVoicePlatform
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.derivedStateOf
import com.reveila.aegin.voice.PlatformVoiceController
import com.reveila.aegin.voice.VoiceCaptureMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.theme.AeginColors

// Composer dock sections extracted from HomeScreen to keep its DEX method size below ART's JIT limit.

@Composable
internal fun VoiceStatusBannerRow(
    banner: String,
    isListening: Boolean,
    isTranscribing: Boolean,
    level: () -> Float,
    theme: AeginColors,
    onDismiss: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isListening) {
            val barFactors = listOf(0.45f, 0.8f, 1.0f, 0.75f, 0.5f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.height(16.dp)
            ) {
                VoiceLevelBars(level = level, factors = barFactors, idleColor = theme.danger.copy(alpha = 0.75f), activeColor = theme.cyan)
            }
        }
        Text(
            text = banner,
            color = if (isListening) theme.danger else theme.cyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        if (!isListening && !isTranscribing) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(theme.cardAlt)
                    .border(1.dp, theme.glassBorder, CircleShape)
                    .clickable { onDismiss() }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = LocalAeginStrings.current.dismiss,
                    color = theme.text,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
internal fun ComposerSuggestionsOverlay(
    prompt: String,
    knowledgeFilesList: List<KnowledgeFileItem>,
    theme: AeginColors,
    onRunCommand: (String) -> Unit,
    onReplacePrompt: (String) -> Unit,
    onNeedKnowledgeFiles: () -> Unit,
    onBrowseVault: () -> Unit
) {
    val slashSuggestions = remember(prompt) {
        val trimmedStart = prompt.trimStart()
        if (!trimmedStart.startsWith("/") || trimmedStart.contains("\n") || trimmedStart.contains(" ")) {
            emptyList()
        } else {
            val query = trimmedStart.removePrefix("/").lowercase()
            listOf(
                Triple("/help", "Show all commands & @reference tips", true),
                Triple("/status", "Active model, Vault stats, and tasks", true),
                Triple("/files", "List indexed Knowledge Vault files", true),
                Triple("/tasks", "List background & scheduled tasks", true),
                Triple("/model", "Show or switch active AI model", false),
                Triple("/reset", "Clear AI context in this space", true),
                Triple("/stop", "Abort active inference", true),
                Triple("/kill", "Terminate a task or /kill all", false)
            ).filter { (cmd, _, _) ->
                query.isEmpty() || cmd.removePrefix("/").startsWith(query)
            }
        }
    }

    val activeAtMatch = remember(prompt) {
        if (prompt.trimStart().startsWith("/")) {
            null
        } else {
            Regex("(?:^|[\\s(\\[{,:;])(@(?:file\\s+)?[^\\s@]*)$", setOf(RegexOption.IGNORE_CASE))
                .find(prompt)
                ?.groups
                ?.get(1)
        }
    }
    val activeAtQuery = remember(activeAtMatch) {
        activeAtMatch?.value
            ?.removePrefix("@")
            ?.replace(Regex("^file\\s+", RegexOption.IGNORE_CASE), "")
            ?.trim()
            .orEmpty()
    }

    LaunchedEffect(activeAtMatch != null) {
        if (activeAtMatch != null && knowledgeFilesList.isEmpty()) {
            onNeedKnowledgeFiles()
        }
    }

    val atFileSuggestions = remember(activeAtMatch, activeAtQuery, knowledgeFilesList) {
        if (activeAtMatch == null) {
            emptyList()
        } else {
            knowledgeFilesList
                .filter { doc ->
                    activeAtQuery.isBlank() ||
                        doc.relativePath.contains(activeAtQuery, ignoreCase = true) ||
                        doc.title.contains(activeAtQuery, ignoreCase = true)
                }
                .take(6)
        }
    }

    if (slashSuggestions.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(theme.surfaceElevated)
                .border(1.dp, theme.glassBorder, RoundedCornerShape(14.dp))
                .padding(vertical = 4.dp)
        ) {
            slashSuggestions.forEach { (cmdText, desc, autoRun) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (autoRun) {
                                onRunCommand(cmdText)
                            } else {
                                val filled = "$cmdText "
                                onReplacePrompt(filled)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = cmdText,
                        color = theme.cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = desc,
                        color = theme.subText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    } else if (activeAtMatch != null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(theme.surfaceElevated)
                .border(1.dp, theme.glassBorder, RoundedCornerShape(14.dp))
                .padding(vertical = 6.dp)
        ) {
            Text(
                text = if (atFileSuggestions.isNotEmpty()) uiText("Knowledge Vault Docs") else uiText("No matching Vault docs"),
                color = theme.subText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
            if (atFileSuggestions.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onBrowseVault()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = uiText("Browse Knowledge Vault or tap + to attach a device file"),
                        color = theme.cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                atFileSuggestions.forEach { doc ->
                    val refPath = doc.relativePath.ifBlank { doc.title }
                    val displayName = doc.title.ifBlank { refPath.replace('\\', '/').substringAfterLast('/') }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val tokenStart = prompt.lastIndexOf(activeAtMatch.value).coerceAtLeast(0)
                                val formattedRef = if (refPath.contains(" ")) "@\"$refPath\" " else "@$refPath "
                                val updatedText = prompt.substring(0, tokenStart) + formattedRef
                                onReplacePrompt(updatedText)
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.FILE,
                            tint = theme.cyan,
                            size = 14.dp,
                            strokeWidth = 1.6.dp
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayName,
                                color = theme.text,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (refPath != displayName) {
                                Text(
                                    text = refPath,
                                    color = theme.subText,
                                    fontSize = 10.sp,
                                    maxLines = 1,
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

@Composable
internal fun RecentSpacesStrip(
    allPersistedSpaces: List<SpaceThreadSummary>,
    normalizedSpaceId: String,
    activeSpaceName: String,
    isThinking: Boolean,
    theme: AeginColors,
    onCollapseMenus: () -> Unit,
    onSelectSpace: (String, String) -> Unit,
    onAllSpaces: () -> Unit,
    onNewChatSpace: () -> Unit
) {
    val recentSpaces = remember(allPersistedSpaces, normalizedSpaceId, activeSpaceName) {
        AeginBridge.selectRecentSpacesForStrip(
            persistedSpaces = allPersistedSpaces,
            activeSpaceId = normalizedSpaceId,
            activeSpaceName = activeSpaceName,
            maxCount = 3
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
    ) {
        val spaceCount = recentSpaces.size.coerceAtLeast(1)
        val reservedForOverflowAndGaps = 46.dp + 44.dp + (8.dp * spaceCount)
        val perPillMaxWidth = ((maxWidth - reservedForOverflowAndGaps) / spaceCount)
            .coerceIn(72.dp, if (maxWidth >= 500.dp) 148.dp else 124.dp)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // "+" New Chat Space — pinned at the start of the strip so it is never hidden/scrolled off.
            // Icon-only accent circle from the shared theme pill button: identical geometry/tokens to
            // the folder-scope circle above the composer ("selected" = accent tint per theme).
            AeginPillButton(
                leadingIcon = AeginIconType.PLUS,
                selected = true,
                onClick = {
                    onCollapseMenus()
                    onNewChatSpace()
                }
            )
            ScrollableRowWithEdgeHint(
                modifier = Modifier.weight(1f, fill = false),
                edgeBackground = theme.navBarBg,
                chevronColor = theme.cyan,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                recentSpaces.forEach { spaceItem ->
                    val isActiveSpace = spaceItem.spaceId == normalizedSpaceId
                    Row(
                        modifier = Modifier
                            .widthIn(min = 60.dp, max = perPillMaxWidth)
                            .clip(CircleShape)
                            .background(
                                if (isActiveSpace) theme.cyan.copy(alpha = 0.16f)
                                else theme.card
                            )
                            .border(
                                width = 1.dp,
                                color = if (isActiveSpace) theme.cyan.copy(alpha = 0.65f) else theme.glassBorder,
                                shape = CircleShape
                            )
                            .clickable(enabled = !isThinking) {
                                onCollapseMenus()
                                onSelectSpace(spaceItem.spaceId, spaceItem.spaceName)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        if (isActiveSpace) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(theme.cyan)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                        }
                        Text(
                            text = if (spaceItem.spaceId == "main-space") uiText("Assistant") else spaceItem.spaceName,
                            color = if (isActiveSpace) theme.text else theme.subText,
                            style = TextStyle(
                                fontSize = 11.sp,
                                lineHeight = 11.sp,
                                fontWeight = if (isActiveSpace) FontWeight.Bold else FontWeight.Medium,
                                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                                    alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                                    trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
                                )
                            ),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }
            }

            // "•••" All Spaces Pill
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(theme.card)
                    .border(1.dp, theme.glassBorder, CircleShape)
                    .clickable {
                        onCollapseMenus()
                        onAllSpaces()
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "•••",
                    color = theme.cyan,
                    style = TextStyle(
                        fontSize = 11.sp,
                        lineHeight = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                            alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                            trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
                        )
                    ),
                    maxLines = 1
                )
            }
        }
    }
}
