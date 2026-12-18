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
 * Hands-Free conversation card (status, level meter, transcript/caption, pause/resume/interrupt,
 * wake word & barge-in toggles). Extracted from HomeScreen so it stays under ART's JIT method-size limit.
 * All conversation logic lives in [HandsFreeConversationController] (reveila/ext, package com.reveila.voice).
 */
@Composable
internal fun HandsFreePanel(
    controller: HandsFreeConversationController,
    platform: VoicePlatform,
    theme: AeginColors,
    onPersistWakeWord: (Boolean) -> Unit,
    onPersistBargeIn: (Boolean) -> Unit
) {
    val hf by controller.state.collectAsState()
    // Read only in VoiceLevelBars' draw phase so mic level updates never recompose this panel.
    val rmsLevel = controller.rmsLevel.collectAsState()
        val hfAccent = when (hf.phase) {
            HandsFreePhase.LISTENING -> theme.danger
            HandsFreePhase.TRANSCRIBING -> theme.cyan
            HandsFreePhase.THINKING -> theme.primary
            HandsFreePhase.SPEAKING -> theme.success
            HandsFreePhase.PAUSED -> theme.warning
            HandsFreePhase.INACTIVE -> theme.cyan
        }
        val hfTitle = when (hf.phase) {
            HandsFreePhase.LISTENING -> "Hands-Free • Listening"
            HandsFreePhase.TRANSCRIBING -> "Hands-Free • Transcribing"
            HandsFreePhase.THINKING -> "Hands-Free • Thinking"
            HandsFreePhase.SPEAKING -> "Hands-Free • Speaking"
            HandsFreePhase.PAUSED -> "Hands-Free • Paused"
            HandsFreePhase.INACTIVE -> "Hands-Free"
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(hfAccent.copy(alpha = if (theme.isDark) 0.14f else 0.10f))
                .border(1.dp, hfAccent.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hf.phase == HandsFreePhase.LISTENING ||
                        (hf.phase == HandsFreePhase.SPEAKING &&
                            ((hf.wakeWordEnabled && platform.isWakeWordInterruptSupported) ||
                                (!hf.wakeWordEnabled && hf.bargeInEnabled && platform.isVoiceBargeInSupported)))
                    ) {
                        val barFactors = listOf(0.45f, 0.85f, 1.0f, 0.75f, 0.5f)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.height(16.dp)
                        ) {
                            VoiceLevelBars(level = { rmsLevel.value }, factors = barFactors, idleColor = hfAccent, activeColor = theme.cyan)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(hfAccent)
                        )
                    }
                    Text(
                        text = hfTitle,
                        color = hfAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Text(
                    text = when {
                        hf.phase == HandsFreePhase.SPEAKING &&
                            hf.wakeWordEnabled &&
                            platform.isWakeWordInterruptSupported ->
                            "Say \"Aegin\" or \"Aegi\" to interrupt"
                        hf.wakeWordEnabled && hf.awaitingFollowUp ->
                            "Listening for your request…"
                        hf.wakeWordEnabled ->
                            "Say \"Aegin\" or \"Aegi\" to talk"
                        hf.phase == HandsFreePhase.SPEAKING &&
                            hf.bargeInEnabled &&
                            platform.isVoiceBargeInSupported ->
                            "Speak anytime to interrupt"
                        else ->
                            "Say \"stop hands-free\" to exit"
                    },
                    color = theme.subText,
                    fontSize = 10.sp
                )
            }

            if (hf.userTranscript.isNotBlank()) {
                Text(
                    text = "You: ${hf.userTranscript}",
                    color = theme.text,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (hf.spokenCaption.isNotBlank()) {
                Text(
                    text = hf.spokenCaption,
                    color = theme.subText,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (hf.phase) {
                    HandsFreePhase.SPEAKING -> {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.primary.copy(alpha = 0.2f))
                                .border(1.dp, theme.primary.copy(alpha = 0.55f), CircleShape)
                                .clickable { controller.interruptAndListen() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Interrupt & Speak",
                                color = theme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    HandsFreePhase.LISTENING -> {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.cardAlt)
                                .border(1.dp, theme.glassBorder, CircleShape)
                                .clickable { controller.pause("Paused — tap Resume to continue") }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Pause",
                                color = theme.text,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    HandsFreePhase.PAUSED -> {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.success.copy(alpha = 0.2f))
                                .border(1.dp, theme.success.copy(alpha = 0.55f), CircleShape)
                                .clickable {
                                    controller.resume()
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Resume",
                                color = theme.success,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    HandsFreePhase.THINKING, HandsFreePhase.TRANSCRIBING -> {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.cardAlt)
                                .border(1.dp, theme.glassBorder, CircleShape)
                                .clickable { controller.pause("Paused — tap Resume to continue") }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Pause",
                                color = theme.text,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    HandsFreePhase.INACTIVE -> {}
                }
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (hf.wakeWordEnabled) theme.cyan.copy(alpha = 0.18f) else theme.cardAlt
                        )
                        .border(
                            1.dp,
                            if (hf.wakeWordEnabled) theme.cyan.copy(alpha = 0.55f) else theme.glassBorder,
                            CircleShape
                        )
                        .clickable {
                            val next = !hf.wakeWordEnabled
                            controller.setWakeWordEnabled(next)
                            onPersistWakeWord(next)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (hf.wakeWordEnabled) "Wake: Aegin" else "Wake: Off",
                        color = if (hf.wakeWordEnabled) theme.cyan else theme.subText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (platform.isVoiceBargeInSupported && !hf.wakeWordEnabled) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (hf.bargeInEnabled) theme.success.copy(alpha = 0.16f) else theme.cardAlt
                            )
                            .border(
                                1.dp,
                                if (hf.bargeInEnabled) theme.success.copy(alpha = 0.5f) else theme.glassBorder,
                                CircleShape
                            )
                            .clickable {
                                val next = !hf.bargeInEnabled
                                controller.setBargeInEnabled(next)
                                onPersistBargeIn(next)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (hf.bargeInEnabled) "Barge-In: Headset" else "Barge-In: Off",
                            color = if (hf.bargeInEnabled) theme.success else theme.subText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (controller.isNeuralVadSupported) {
                    // Neural (Silero) voice detection: ignores loud non-speech noise and catches quiet speech.
                    // The ~0.6 MB model downloads on first use.
                    val vadOn = hf.neuralVadEnabled
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (vadOn) theme.primary.copy(alpha = 0.16f) else theme.cardAlt)
                            .border(1.dp, if (vadOn) theme.primary.copy(alpha = 0.5f) else theme.glassBorder, CircleShape)
                            .clickable(enabled = !hf.neuralVadPreparing) { controller.setNeuralVadEnabled(!vadOn) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = when {
                                hf.neuralVadPreparing -> "VAD: …"
                                vadOn -> "VAD: Neural"
                                else -> "VAD: Basic"
                            },
                            color = if (vadOn) theme.primary else theme.subText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.danger.copy(alpha = 0.16f))
                        .border(1.dp, theme.danger.copy(alpha = 0.5f), CircleShape)
                        .clickable { controller.stop() }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "End",
                        color = theme.danger,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
}