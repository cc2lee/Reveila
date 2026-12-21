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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.reveila.aegin.ui.theme.AeginColors
import com.reveila.voice.HandsFreeConversationController
import com.reveila.voice.HandsFreePhase
import com.reveila.voice.VoicePlatform

/**
 * Integrated voice status header displayed at the top inside [HomeFloatingComposerBar] while voice chat
 * is active. Uses a single alternating status string (no fake stepper buttons), reserves "Speaking…" for
 * user speech, uses "Aegis is reading…" for TTS output, and hides the Wake toggle (auto-detected by headset).
 */
@Composable
internal fun HandsFreeComposerHeader(
    controller: HandsFreeConversationController,
    platform: VoicePlatform,
    theme: AeginColors
) {
    val hf by controller.state.collectAsState()
    val rmsLevel = controller.rmsLevel.collectAsState()
    val isWakeGated = hf.isWakeGated
    val isSpeaking = hf.isUserSpeaking
    val accent = when (hf.phase) {
        HandsFreePhase.LISTENING -> when {
            isSpeaking -> theme.cyan
            isWakeGated -> theme.cyan.copy(alpha = 0.85f)
            else -> theme.success
        }
        HandsFreePhase.TRANSCRIBING -> theme.warning
        HandsFreePhase.THINKING -> theme.primary
        HandsFreePhase.SPEAKING -> theme.success
        HandsFreePhase.PAUSED -> theme.warning
        HandsFreePhase.INACTIVE -> theme.cyan
    }
    val statusText = hf.statusLabel(assistantName = "Aegis")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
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
                if (hf.phase == HandsFreePhase.LISTENING ||
                    (hf.phase == HandsFreePhase.SPEAKING && hf.wakeWordEnabled && platform.isWakeWordInterruptSupported)
                ) {
                    val barFactors = listOf(0.45f, 0.85f, 1.0f, 0.75f, 0.5f)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.height(14.dp)
                    ) {
                        VoiceLevelBars(
                            level = { rmsLevel.value },
                            factors = barFactors,
                            idleColor = accent,
                            activeColor = theme.cyan
                        )
                    }
                } else if (hf.phase == HandsFreePhase.TRANSCRIBING || hf.phase == HandsFreePhase.THINKING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 2.dp,
                        color = accent
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                }
                Text(
                    text = statusText,
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (hf.audioCuesEnabled) theme.success.copy(alpha = 0.14f) else theme.cardAlt)
                    .border(
                        1.dp,
                        if (hf.audioCuesEnabled) theme.success.copy(alpha = 0.45f) else theme.glassBorder,
                        CircleShape
                    )
                    .clickable { controller.setAudioCuesEnabled(!hf.audioCuesEnabled) }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (hf.audioCuesEnabled) "Chimes: On" else "Chimes: Off",
                    color = if (hf.audioCuesEnabled) theme.success else theme.subText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (isSpeaking) {
            HandsFreeSilenceProgressBar(
                controller = controller,
                accent = theme.cyan,
                trackColor = theme.cardAlt,
                labelColor = theme.subText
            )
        }

        if (hf.busySpeechWarning.isNotBlank()) {
            Text(
                text = hf.busySpeechWarning,
                color = theme.warning,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(accent.copy(alpha = 0.22f))
        )
    }
}

/**
 * Inline contextual voice controls rendered inside [HomeFloatingComposerBar]'s bottom toolbar:
 * - While Aegis is reading / thinking / transcribing: "Speak" (stops reading and starts listening).
 * - While user is speaking (or has spoken text in the composer): "Pause" (keeps text) & "Clear" (starts over).
 * - While paused (user tapped Pause or interrupted by incoming call / OS audio): "Resume" (& "Clear" if text present).
 */
@Composable
internal fun HandsFreeComposerControls(
    controller: HandsFreeConversationController,
    hasDraftText: Boolean,
    theme: AeginColors
) {
    val hf by controller.state.collectAsState()
    when (hf.phase) {
        HandsFreePhase.SPEAKING, HandsFreePhase.THINKING, HandsFreePhase.TRANSCRIBING -> {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(theme.primary.copy(alpha = 0.20f))
                    .border(1.dp, theme.primary.copy(alpha = 0.65f), CircleShape)
                    .clickable { controller.interruptAndListen() }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Speak",
                    color = theme.primary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        HandsFreePhase.LISTENING -> {
            if (hf.isCapturingSpeech || hasDraftText) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.warning.copy(alpha = 0.16f))
                        .border(1.dp, theme.warning.copy(alpha = 0.50f), CircleShape)
                        .clickable { controller.pauseForEditing() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Pause",
                        color = theme.warning,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.danger.copy(alpha = 0.14f))
                        .border(1.dp, theme.danger.copy(alpha = 0.45f), CircleShape)
                        .clickable { controller.clearCurrentSpeech() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Clear",
                        color = theme.danger,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        HandsFreePhase.PAUSED -> {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(theme.success.copy(alpha = 0.20f))
                    .border(1.dp, theme.success.copy(alpha = 0.60f), CircleShape)
                    .clickable { controller.resume() }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Resume",
                    color = theme.success,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (hasDraftText) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.danger.copy(alpha = 0.14f))
                        .border(1.dp, theme.danger.copy(alpha = 0.45f), CircleShape)
                        .clickable { controller.clearCurrentSpeech() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Clear",
                        color = theme.danger,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        HandsFreePhase.INACTIVE -> {}
    }
}

/**
 * Leaf composable that visualizes trailing-silence countdown while the user pauses at the end of a spoken turn.
 * Collects [HandsFreeConversationController.silenceProgress] in isolation so [HandsFreePanel] never recomposes.
 */
@Composable
private fun HandsFreeSilenceProgressBar(
    controller: HandsFreeConversationController,
    accent: Color,
    trackColor: Color,
    labelColor: Color
) {
    val progress by controller.silenceProgress.collectAsState()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
                .clip(CircleShape)
                .background(trackColor)
        ) {
            if (progress > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .clip(CircleShape)
                        .background(accent)
                )
            }
        }
        Text(
            text = if (progress >= 0.2f) "Locking in…" else "Listening…",
            color = if (progress >= 0.2f) accent else labelColor,
            fontSize = 9.sp,
            fontWeight = if (progress >= 0.2f) FontWeight.Bold else FontWeight.Normal
        )
    }
}

/**
 * Interactive on-device wake-word accent trainer (100% offline). Lets any speaker — especially non-native
 * English speakers — record 2.4s samples so Sherpa Zipformer extracts their exact BPE token sequence
 * and adds it to the active keyword spotter + STT wake-word aliases.
 */
@Composable
internal fun AdaptiveWakeWordTrainerSection(theme: AeginColors) {
    val learnedVariants by com.reveila.voice.PersonalWakeWordAdapter.variantsFlow.collectAsState()
    var selectedTarget by remember { mutableStateOf("Hey_Aegis") }
    var isTraining by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var statusSuccess by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        com.reveila.aegin.voice.PlatformVoiceController.warmUpPersonalWakeWords()
    }

    val targets = listOf("Hey_Aegis" to "Hey Aegis", "Reveila" to "Reveila", "Aegin" to "Aegin")
    val kwsSupported = com.reveila.aegin.voice.PlatformVoiceController.isWakeWordKwsAvailable

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(theme.cardAlt.copy(alpha = 0.65f))
            .border(1.dp, theme.cyan.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Adaptive Accent Learning",
                color = theme.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (learnedVariants.isEmpty()) "Auto-Learning On" else "${learnedVariants.size} learned",
                color = theme.cyan,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Text(
            text = "Aegis adapts automatically to your voice on-device. To teach your accent or tone right away, pick a wake word and tap Train (speak naturally for 2 seconds):",
            color = theme.subText,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )
        if (kwsSupported) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                targets.forEach { (id, label) ->
                    val active = selectedTarget == id
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) theme.cyan.copy(alpha = 0.22f) else theme.card)
                            .border(1.dp, if (active) theme.cyan else theme.glassBorder, CircleShape)
                            .clickable(enabled = !isTraining) { selectedTarget = id }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (active) theme.cyan else theme.subText,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (isTraining) theme.success.copy(alpha = 0.25f) else theme.primary.copy(alpha = 0.22f))
                        .border(1.dp, if (isTraining) theme.success else theme.primary.copy(alpha = 0.65f), CircleShape)
                        .clickable(enabled = !isTraining) {
                            isTraining = true
                            statusSuccess = true
                            statusMessage = "Get ready… say \"${selectedTarget.replace('_', ' ')}\""
                            com.reveila.aegin.voice.PlatformVoiceController.trainWakeWordPronunciation(
                                targetLabel = selectedTarget,
                                onProgress = { msg -> statusMessage = msg },
                                onDone = { outcome ->
                                    isTraining = false
                                    statusSuccess = outcome.accepted
                                    statusMessage = outcome.message
                                }
                            )
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (isTraining) "Listening…" else "Train My Voice (2.5s)",
                        color = if (isTraining) theme.success else theme.primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (learnedVariants.isNotEmpty() && !isTraining) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.danger.copy(alpha = 0.14f))
                            .border(1.dp, theme.danger.copy(alpha = 0.45f), CircleShape)
                            .clickable {
                                com.reveila.aegin.voice.PlatformVoiceController.resetPersonalWakeWords()
                                statusSuccess = true
                                statusMessage = "Cleared personal wake-word patterns."
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Reset",
                            color = theme.danger,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            if (statusMessage.isNotBlank()) {
                Text(
                    text = statusMessage,
                    color = if (isTraining) theme.cyan else if (statusSuccess) theme.success else theme.warning,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 15.sp
                )
            }
            if (learnedVariants.isNotEmpty()) {
                val preview = learnedVariants.take(6).joinToString(" • ") { v ->
                    "\"${v.heardText.lowercase()}\" → ${v.label.replace('_', ' ')}"
                }
                val more = if (learnedVariants.size > 6) " (+${learnedVariants.size - 6} more)" else ""
                Text(
                    text = "Learned on-device: $preview$more",
                    color = theme.subText,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
            }
        } else {
            Text(
                text = "On-device wake-word training is available on Android and Windows Desktop.",
                color = theme.subText,
                fontSize = 11.sp
            )
        }
    }
}