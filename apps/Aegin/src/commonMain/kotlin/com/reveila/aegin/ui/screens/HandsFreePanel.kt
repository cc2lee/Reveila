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
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.theme.AeginColors
import com.reveila.voice.HandsFreeConversationController
import com.reveila.voice.HandsFreePhase
import com.reveila.voice.MessageReadAloudController
import com.reveila.voice.VoicePlatform

/**
 * Integrated voice status header displayed at the top inside [HomeFloatingComposerBar] while voice chat
 * is active. Uses a single alternating status string (no fake stepper buttons), reserves "Speaking…" for
 * user speech, uses "Aegis is reading…" for TTS output, hides the Wake toggle (auto-detected by headset),
 * and hosts the "Auto Send: On/Off" (auto-send vs. manual review/edit) and "Chimes: On/Off" toggles.
 */
@Composable
internal fun HandsFreeComposerHeader(
    controller: HandsFreeConversationController,
    platform: VoicePlatform,
    theme: AeginColors
) {
    val hf by controller.state.collectAsState()
    val strings = LocalAeginStrings.current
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VoiceHeaderTogglePill(
                    label = if (hf.autoSendEnabled) strings.autoSendOn else strings.autoSendOff,
                    enabled = hf.autoSendEnabled,
                    theme = theme,
                    onClick = { controller.setAutoSendEnabled(!hf.autoSendEnabled) }
                )
                VoiceHeaderTogglePill(
                    label = if (hf.audioCuesEnabled) strings.chimesOn else strings.chimesOff,
                    enabled = hf.audioCuesEnabled,
                    theme = theme,
                    onClick = { controller.setAudioCuesEnabled(!hf.audioCuesEnabled) }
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
 * Compact On/Off toggle pill used in the voice-chat header ("Auto Send: On/Off", "Chimes: On/Off").
 * Green tint when enabled, muted when disabled.
 */
@Composable
private fun VoiceHeaderTogglePill(
    label: String,
    enabled: Boolean,
    theme: AeginColors,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (enabled) theme.success.copy(alpha = 0.14f) else theme.cardAlt)
            .border(
                1.dp,
                if (enabled) theme.success.copy(alpha = 0.45f) else theme.glassBorder,
                CircleShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = if (enabled) theme.success else theme.subText,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/**
 * Inline contextual voice controls rendered inside [HomeFloatingComposerBar]'s bottom toolbar:
 * - Single alternating Pause / Resume toggle button in a fixed slot:
 *   - While Aegis is reading aloud: "Pause" (pauses reading right where it is; flips to "Resume" to continue).
 *   - While listening (waiting for wake word, open mic, or dictating): "Pause" (flips to "Resume").
 *   - While paused (reading or listening, or interrupted by OS audio): "Resume".
 * - "Speak": shown while waiting for wake word (so Bluetooth headset / car audio users always have both
 *   wake-word detection and one-tap Speak in noisy environments), while Aegis is reading, reading-paused,
 *   thinking, or transcribing, and when wake-word mode is paused with no draft text.
 * - "Clear": shown while dictating or paused with draft text (when not paused mid-reading) to start over.
 */
@Composable
internal fun HandsFreeComposerControls(
    controller: HandsFreeConversationController,
    hasDraftText: Boolean,
    theme: AeginColors
) {
    val hf by controller.state.collectAsState()
    val strings = LocalAeginStrings.current
    if (hf.phase == HandsFreePhase.INACTIVE) return

    val isPaused = hf.phase == HandsFreePhase.PAUSED
    val showPauseResume = isPaused ||
        hf.phase == HandsFreePhase.SPEAKING ||
        hf.phase == HandsFreePhase.LISTENING

    if (showPauseResume) {
        val toggleColor = if (isPaused) theme.success else theme.warning
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(toggleColor.copy(alpha = if (isPaused) 0.20f else 0.16f))
                .border(1.dp, toggleColor.copy(alpha = if (isPaused) 0.60f else 0.50f), CircleShape)
                .clickable { controller.togglePause() }
                .padding(horizontal = if (isPaused) 11.dp else 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (isPaused) strings.resume else strings.pause,
                color = toggleColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }

    val showSpeak = hf.canTapSpeak || (isPaused && !hf.isReadingPaused && !hasDraftText && hf.wakeWordEnabled)
    if (showSpeak) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(theme.primary.copy(alpha = 0.20f))
                .border(1.dp, theme.primary.copy(alpha = 0.65f), CircleShape)
                .clickable { controller.interruptAndListen() }
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) {
            Text(
                text = strings.speak,
                color = theme.primary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    } else if (
        (hf.phase == HandsFreePhase.LISTENING && (hf.isCapturingSpeech || hasDraftText)) ||
        (isPaused && hasDraftText && !hf.isReadingPaused)
    ) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(theme.danger.copy(alpha = 0.14f))
                .border(1.dp, theme.danger.copy(alpha = 0.45f), CircleShape)
                .clickable { controller.clearCurrentSpeech() }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = strings.clear,
                color = theme.danger,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Leaf composable for the per-message read-aloud controls on assistant chat bubbles:
 * - Idle: "Listen"
 * - Active: single alternating "Pause" / "Resume" toggle button + "Stop"
 */
@Composable
internal fun MessageReadAloudControls(
    messageId: String,
    messageText: String,
    reader: MessageReadAloudController,
    onBeforeStartPlayback: () -> Unit,
    theme: AeginColors
) {
    val readState by reader.state.collectAsState()
    val strings = LocalAeginStrings.current
    val isThisActive = readState.messageId == messageId
    val isThisPaused = isThisActive && readState.isPaused
    val isThisSpeaking = isThisActive && !readState.isPaused

    val primaryTint = when {
        isThisSpeaking -> theme.warning
        isThisPaused -> theme.success
        else -> theme.subText
    }
    val primaryBorder = when {
        isThisSpeaking -> theme.warning.copy(alpha = 0.65f)
        isThisPaused -> theme.success.copy(alpha = 0.65f)
        else -> theme.glassBorder
    }
    val primaryIcon = when {
        isThisSpeaking -> AeginIconType.PAUSE
        isThisPaused -> AeginIconType.PLAY
        else -> AeginIconType.SPEAKER
    }
    val primaryLabel = when {
        isThisSpeaking -> strings.pause
        isThisPaused -> strings.resume
        else -> strings.listen
    }

    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(theme.inputBg)
            .border(width = 1.dp, color = primaryBorder, shape = CircleShape)
            .clickable {
                if (!isThisSpeaking) {
                    onBeforeStartPlayback()
                }
                reader.togglePlayPause(messageId, messageText)
            }
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            AeginVectorIcon(
                type = primaryIcon,
                tint = primaryTint,
                size = 12.dp,
                strokeWidth = 1.5.dp
            )
            Text(
                text = primaryLabel,
                color = primaryTint,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }

    if (isThisActive) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(theme.inputBg)
                .border(width = 1.dp, color = theme.glassBorder, shape = CircleShape)
                .clickable { reader.stop() }
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                AeginVectorIcon(
                    type = AeginIconType.STOP,
                    tint = theme.subText,
                    size = 12.dp,
                    strokeWidth = 1.5.dp
                )
                Text(
                    text = strings.stop,
                    color = theme.subText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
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
    val strings = LocalAeginStrings.current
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
            text = if (progress >= 0.2f) strings.voiceLockingIn else strings.voiceListening,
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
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