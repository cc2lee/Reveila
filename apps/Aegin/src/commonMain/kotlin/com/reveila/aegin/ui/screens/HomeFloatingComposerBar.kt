package com.reveila.aegin.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.aegin.ui.theme.LocalAeginTheme
import com.reveila.aegin.voice.AeginVoicePlatform
import com.reveila.voice.HandsFreeConversationController
import com.reveila.voice.HandsFreePhase

/**
 * Unified text + voice + attachments chat composer extracted from HomeScreen to keep HomeScreen
 * well below ART's JIT method-size limit.
 */
@Composable
internal fun HomeFloatingComposerBar(
    prompt: String,
    promptSelection: TextRange = TextRange(prompt.length),
    focusRequester: FocusRequester = remember { FocusRequester() },
    attachedFiles: List<Pair<String, String>> = emptyList(),
    onRemoveAttachedFile: (String) -> Unit = {},
    onPromptFieldChange: (String, TextRange) -> Unit,
    onFocusInput: () -> Unit,
    isAutoMode: Boolean,
    isLocalMode: Boolean,
    isClusterMode: Boolean,
    isCloudMode: Boolean,
    cloudProviderIsSelfHosted: Boolean = false,
    cloudProviderName: String,
    isThinking: Boolean,
    isVoiceSupported: Boolean = false,
    isVoiceListening: Boolean = false,
    isVoiceTranscribing: Boolean = false,
    isHandsFreeActive: Boolean = false,
    handsFreeController: HandsFreeConversationController? = null,
    /** True while the Aegin Voice Input IME is the OS default keyboard (Android; false elsewhere). */
    voiceImeIsDefault: Boolean = false,
    /** Typing language used to pick/validate the paired text keyboard. */
    typingKeyboardLanguage: TypingKeyboardLanguage = TypingKeyboardLanguage.ENGLISH,
    onToggleVoice: () -> Unit = {},
    onToggleHandsFree: () -> Unit = {},
    onToggleQuickMode: () -> Unit,
    onAttachDeviceFile: () -> Unit = {},
    onOpenAttachVaultRef: () -> Unit = {},
    onOpenCredentialVault: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit = {}
) {
    val theme = LocalAeginColors.current
    val resolvedTheme = LocalAeginTheme.current
    val strings = LocalAeginStrings.current
    var showAttachMenu by remember { mutableStateOf(false) }
    var showKeyboardChooser by remember { mutableStateOf(false) }
    // Show the pairing prompt at most once per typing language so dismissing it doesn't nag on every
    // focus, while switching language still re-offers the chooser if that language has no pairing.
    var voiceKeyboardPromptShown by remember(typingKeyboardLanguage) { mutableStateOf(false) }
    // Switching the voice/UI language can happen while the composer is already focused, so re-offer
    // the chooser for the new typing language without waiting for another focus change.
    LaunchedEffect(typingKeyboardLanguage, voiceImeIsDefault) {
        if (voiceImeIsDefault && !showKeyboardChooser && !voiceKeyboardPromptShown &&
            shouldPromptVoiceInputKeyboard(typingKeyboardLanguage)
        ) {
            showKeyboardChooser = true
            voiceKeyboardPromptShown = true
        }
    }

    val hfState = handsFreeController?.state?.collectAsState()?.value
    val isHandsFreeCapturing = isHandsFreeActive && hfState?.isUserSpeaking == true
    val isActive = prompt.isNotBlank() || attachedFiles.isNotEmpty() || isVoiceListening || isHandsFreeActive
    val composerShape = RoundedCornerShape(24.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(composerShape)
            .background(theme.card)
            .border(
                width = 1.dp,
                color = when {
                    isHandsFreeActive -> when (hfState?.phase) {
                        HandsFreePhase.PAUSED, HandsFreePhase.TRANSCRIBING -> theme.warning.copy(alpha = 0.65f)
                        HandsFreePhase.THINKING -> theme.primary.copy(alpha = 0.65f)
                        HandsFreePhase.SPEAKING -> theme.success.copy(alpha = 0.65f)
                        else -> if (isHandsFreeCapturing) theme.cyan.copy(alpha = 0.70f) else theme.success.copy(alpha = 0.65f)
                    }
                    isActive -> if (isLocalMode) theme.primary.copy(alpha = 0.6f) else theme.cyan.copy(alpha = 0.6f)
                    else -> theme.glassBorder
                },
                shape = composerShape
            )
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        // Integrated voice input status header (replaces separate pop-out HandsFreePanel)
        if (isHandsFreeActive && handsFreeController != null) {
            HandsFreeComposerHeader(
                controller = handsFreeController,
                platform = AeginVoicePlatform,
                theme = theme
            )
        }
        // Attached files chips row (shown when one or more device/vault files are attached)
        if (attachedFiles.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                attachedFiles.forEach { (label, path) ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(theme.cardAlt)
                            .border(1.dp, theme.cyan.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.FILE,
                            tint = theme.cyan,
                            size = 13.dp,
                            strokeWidth = 1.6.dp
                        )
                        Text(
                            text = label,
                            color = theme.text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp)
                        )
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .clickable { onRemoveAttachedFile(path) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "×",
                                color = theme.subText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        // Unified expanding multi-line input field (grows naturally from 1 to 6 lines)
        val clampedSelection = TextRange(
            promptSelection.start.coerceIn(0, prompt.length),
            promptSelection.end.coerceIn(0, prompt.length)
        )
        OutlinedTextField(
            value = TextFieldValue(text = prompt, selection = clampedSelection),
            onValueChange = { tfv -> onPromptFieldChange(tfv.text, tfv.selection) },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onFocusChanged {
                    if (it.isFocused) {
                        onFocusInput()
                        if (!showKeyboardChooser && !voiceKeyboardPromptShown &&
                            shouldPromptVoiceInputKeyboard(typingKeyboardLanguage)
                        ) {
                            showKeyboardChooser = true
                            voiceKeyboardPromptShown = true
                        }
                    }
                },
            placeholder = {
                Text(
                    text = when {
                        isHandsFreeActive -> strings.composerSpeakOrType
                        isAutoMode -> strings.composerAskAuto
                        isLocalMode -> strings.composerAskOnDevice
                        isClusterMode -> strings.composerAskCluster
                        isCloudMode -> "Ask Aegis ($cloudProviderName)..."
                        else -> strings.composerConfigureModel
                    },
                    color = theme.subText,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            singleLine = false,
            minLines = 1,
            maxLines = 6,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = theme.text,
                unfocusedTextColor = theme.text,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent
            )
        )

        if (showKeyboardChooser) {
            VoiceInputKeyboardChooserDialog(
                strings = strings,
                pairedKeyboardId = currentPairedKeyboardId(typingKeyboardLanguage),
                onDismiss = { showKeyboardChooser = false },
                onSelected = { option ->
                    saveVoiceInputKeyboardChoice(option, typingKeyboardLanguage)
                    showKeyboardChooser = false
                    runCatching { PlatformEngineBridge.showInputMethodPicker() }
                },
                onOpenSettings = {
                    showKeyboardChooser = false
                    runCatching { PlatformEngineBridge.openInputMethodSettings() }
                }
            )
        }

        // Bottom toolbar row: mode/attach/key on left, contextual voice controls + unified mic & send on right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val composerActionModifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(theme.cardAlt)
                .border(1.dp, theme.glassBorder, CircleShape)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Quick Mode Toggle Badge
                Box(
                    modifier = composerActionModifier.clickable(onClick = onToggleQuickMode),
                    contentAlignment = Alignment.Center
                ) {
                    val modeIcon = when {
                        isAutoMode -> AeginIconType.BOLT
                        isLocalMode -> AeginIconType.DEVICE
                        isCloudMode && cloudProviderIsSelfHosted -> AeginIconType.SELF_HOSTED
                        isCloudMode -> AeginIconType.CLOUD
                        else -> AeginIconType.SETTINGS
                    }
                    AeginVectorIcon(
                        type = modeIcon,
                        tint = theme.text,
                        size = 15.dp,
                        strokeWidth = 1.7.dp
                    )
                }

                // Universal "+" attach menu: Device File (any type) or Knowledge Vault reference
                Box {
                    Box(
                        modifier = composerActionModifier.clickable(enabled = !isThinking) {
                            showAttachMenu = true
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.PLUS,
                            tint = if (isThinking) theme.subText.copy(alpha = 0.45f) else theme.text,
                            size = 15.dp,
                            strokeWidth = 1.8.dp
                        )
                    }

                    DropdownMenu(
                        expanded = showAttachMenu,
                        onDismissRequest = { showAttachMenu = false },
                        modifier = Modifier.background(theme.surfaceElevated)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AeginVectorIcon(
                                        type = AeginIconType.FILE,
                                        tint = theme.cyan,
                                        size = 16.dp,
                                        strokeWidth = 1.7.dp
                                    )
                                    Column {
                                        Text(
                                            text = strings.attachDeviceFileTitle,
                                            color = theme.text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = strings.attachDeviceFileSubtitle,
                                            color = theme.subText,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            },
                            onClick = {
                                showAttachMenu = false
                                onAttachDeviceFile()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AeginVectorIcon(
                                        type = AeginIconType.VAULT,
                                        tint = theme.primary,
                                        size = 16.dp,
                                        strokeWidth = 1.7.dp
                                    )
                                    Column {
                                        Text(
                                            text = strings.attachVaultRefTitle,
                                            color = theme.text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = strings.attachVaultRefSubtitle,
                                            color = theme.subText,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            },
                            onClick = {
                                showAttachMenu = false
                                onOpenAttachVaultRef()
                            }
                        )
                    }
                }

                // Zero-Trust Password Vault Credential Input Button
                Box(
                    modifier = composerActionModifier.clickable(onClick = onOpenCredentialVault),
                    contentAlignment = Alignment.Center
                ) {
                    AeginVectorIcon(
                        type = AeginIconType.KEY,
                        tint = theme.text,
                        size = 15.dp,
                        strokeWidth = 1.7.dp
                    )
                }

                // While Aegin Voice Input owns the system keyboard it yields inside Aegin, so typing an
                // edit needs the OS keyboard switcher. Shown only in that state.
                if (voiceImeIsDefault) {
                    Box(
                        modifier = composerActionModifier
                            .semantics { contentDescription = strings.composerSwitchKeyboard }
                            .clickable {
                                runCatching { PlatformEngineBridge.showInputMethodPicker() }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.GLOBE,
                            tint = theme.cyan,
                            size = 15.dp,
                            strokeWidth = 1.7.dp
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isHandsFreeActive && handsFreeController != null) {
                    HandsFreeComposerControls(
                        controller = handsFreeController,
                        hasDraftText = prompt.isNotBlank(),
                        theme = theme
                    )
                }

                if (isVoiceSupported) {
                    // Unified Mic / End Voice Input button: inactive starts voice input, active (red-tinted) ends it.
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (isHandsFreeActive) theme.danger.copy(alpha = 0.20f) else theme.cardAlt
                            )
                            .border(
                                1.dp,
                                if (isHandsFreeActive) theme.danger else theme.glassBorder,
                                CircleShape
                            )
                            .clickable(onClick = onToggleHandsFree),
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.MIC,
                            tint = if (isHandsFreeActive) theme.danger else theme.text,
                            size = 15.dp,
                            strokeWidth = 1.7.dp
                        )
                    }
                }

                val hasDraft = prompt.isNotBlank() || attachedFiles.isNotEmpty() || isVoiceListening || isHandsFreeCapturing
                val canSend = hasDraft && !isVoiceTranscribing
                val showStopButton = isThinking && !hasDraft && !isHandsFreeActive
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                showStopButton -> Brush.linearGradient(listOf(theme.danger, theme.danger.copy(alpha = 0.85f)))
                                canSend -> if (isLocalMode) resolvedTheme.pillButton.primaryEnabledBrush else theme.cloudGradient
                                else -> Brush.linearGradient(
                                    listOf(
                                        theme.surfaceElevated,
                                        theme.surfaceElevated
                                    )
                                )
                            }
                        )
                        .clickable(
                            enabled = showStopButton || canSend,
                            onClick = { if (showStopButton) onStop() else onSend() }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (showStopButton) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(Color.White)
                        )
                    } else {
                        AeginVectorIcon(
                            type = AeginIconType.SEND,
                            tint = if (canSend) resolvedTheme.pillButton.primaryEnabledText else theme.subText,
                            size = 16.dp
                        )
                    }
                }
            }
        }
    }
}
