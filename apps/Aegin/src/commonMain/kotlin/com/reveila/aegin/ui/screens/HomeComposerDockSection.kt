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
import com.reveila.aegin.ui.i18n.LocalAppLanguage
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.ui.theme.AeginColors
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import com.reveila.voice.VoiceLanguage

// Section 5 of HomeScreen (quick actions, hands-free card, suggestions, composer, recent spaces) extracted to keep HomeScreen below ART's JIT limit.

@Composable
internal fun HomeComposerDockSection(
    ui: HomeScreenStateHolder,
    theme: AeginColors,
    isThinking: Boolean,
    hasNoActiveModel: Boolean,
    isAutoMode: Boolean,
    isLocalMode: Boolean,
    isClusterMode: Boolean,
    isCloudMode: Boolean,
    isHandsFreeActive: Boolean,
    handsFree: HandsFreeConversationController,
    mascotController: com.reveila.aegin.ui.mascot.AeginMascotController,
    normalizedSpaceId: String,
    activeSpaceName: String,
    voiceLanguage: VoiceLanguage = VoiceLanguage.ENGLISH,
    scope: CoroutineScope,
    onSelectSpace: (String, String) -> Unit,
    onNavigateToSpaces: () -> Unit,
    actions: HomeDockActions
) {
    val openVaultScopeSelector = actions.openVaultScopeSelector
    val dispatchKnowledgeShortcut = actions.dispatchKnowledgeShortcut
    val persistHandsFreeSetting = actions.persistHandsFreeSetting
    val dispatchPrompt = actions.dispatchPrompt
    val refreshKnowledgeScopeList = actions.refreshKnowledgeScopeList
    val toggleVoiceInput = actions.toggleVoiceInput
    val startHandsFreeSession = actions.startHandsFreeSession
    val toggleQuickMode = actions.toggleQuickMode
    val cancelActivePrompt = actions.cancelActivePrompt
    var prompt by ui.prompt
    var promptSelection by ui.promptSelection
    val composerFocusRequester = ui.composerFocusRequester
    val attachedDraftFiles = ui.attachedDraftFiles
    val allPersistedSpaces = ui.allPersistedSpaces
    var voiceStatusBanner by ui.voiceStatusBanner
    var isVoiceListening by ui.isVoiceListening
    var isVoiceTranscribing by ui.isVoiceTranscribing
    var pendingAutoSendAfterVoice by ui.pendingAutoSendAfterVoice
    var isStatusExpanded by ui.isStatusExpanded
    var isMenuExpanded by ui.isMenuExpanded
    var showNewChatSpaceDialog by ui.showNewChatSpaceDialog
    var newChatSpaceNameInput by ui.newChatSpaceNameInput
    var showCredentialVaultDialog by ui.showCredentialVaultDialog
    val voiceRmsLevel by ui.voiceRmsLevel
    val pinnedVaultScopePaths by ui.pinnedVaultScopePaths
    val knowledgeFilesList by ui.knowledgeFilesList
    val cloudProviderName by ui.cloudProviderName
    val cloudProviderIsSelfHosted by ui.cloudProviderIsSelfHosted
    val voiceImeIsDefault by ui.voiceImeIsDefault
    val strings = LocalAeginStrings.current
    val appLanguage = LocalAppLanguage.current
    // Typing language the paired text keyboard is expected to type in: it follows Aegin's own voice
    // language (AUTO falls back to the app language) and selects the per-language keyboard pairing.
    val typingLanguage = resolveTypingKeyboardLanguage(voiceLanguage, appLanguage)
    val typingLanguageLabel = when (typingLanguage) {
        TypingKeyboardLanguage.MANDARIN -> strings.keyboardLanguageChinese
        TypingKeyboardLanguage.ENGLISH -> strings.keyboardLanguageEnglish
    }
    // Language-aware check: is the keyboard paired for the current typing language still installed
    // and able to type that language? Re-evaluated when the language or the IME state changes.
    var pairedKeyboardOk by remember { mutableStateOf(true) }
    LaunchedEffect(voiceImeIsDefault, typingLanguage) {
        pairedKeyboardOk = if (!voiceImeIsDefault) {
            true
        } else {
            runCatching { pairedKeyboardMatchesLanguage(typingLanguage) }.getOrDefault(true)
        }
    }
    // Aegin Voice Input can only be the OS default keyboard on Android; poll cheaply (the call is a
    // single settings read) so the composer's "switch keyboard" affordance tracks the user switching.
    LaunchedEffect(Unit) {
        while (true) {
            val isDefault = runCatching { PlatformEngineBridge.isVoiceInputImeDefault() }.getOrDefault(false)
            if (voiceImeIsDefault != isDefault) ui.voiceImeIsDefault.value = isDefault
            delay(2000L)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(theme.navBarBg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(theme.border)
    )
    Column(
        modifier = Modifier
            .widthIn(max = 820.dp)
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 14.dp)
            .padding(top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HomeQuickActionPillsBar(
            pillsEnabled = !isThinking && !hasNoActiveModel && !isHandsFreeActive && !isVoiceListening && !isVoiceTranscribing,
            pinnedFolderCount = pinnedVaultScopePaths.size,
            onOpenFolderPin = { openVaultScopeSelector("PIN") },
            onDispatchShortcut = { key, shortcutPrompt -> dispatchKnowledgeShortcut(key, shortcutPrompt) }
        )

        // Bind editable chat composer draft to voice chat so spoken transcripts appear directly in the input field.
        handsFree.draftTextProvider = { prompt }
        handsFree.onDraftTextChanged = { spokenText ->
            prompt = spokenText
            promptSelection = TextRange(spokenText.length)
        }

        if (!voiceStatusBanner.isNullOrBlank()) {
            VoiceStatusBannerRow(
                banner = voiceStatusBanner.orEmpty(),
                isListening = isVoiceListening,
                isTranscribing = isVoiceTranscribing,
                level = { voiceRmsLevel },
                theme = theme,
                onDismiss = { voiceStatusBanner = null }
            )
        }

        fun commitAndSendDraft(textToSend: String) {
            val cleanText = textToSend.trim()
            val attachedList = attachedDraftFiles.toList()
            if (cleanText.isEmpty() && attachedList.isEmpty()) return
            val refTokens = attachedList.map { (_, path) ->
                val clean = path.trim().removeSuffix("/")
                if (clean.contains(" ")) "@\"$clean\"" else "@$clean"
            }
            val finalPrompt = when {
                refTokens.isEmpty() -> cleanText
                cleanText.isEmpty() -> "Analyze ${refTokens.joinToString(" ")}"
                else -> "${refTokens.joinToString(" ")}\n$cleanText"
            }
            val extraScopes = attachedList.map { it.second }.filter { it.isNotBlank() }
            attachedDraftFiles.clear()
            dispatchPrompt(finalPrompt, (pinnedVaultScopePaths + extraScopes).distinct())
        }

        // Live "/" slash-command & "@" Vault file autocomplete overlay directly above composer
        ComposerSuggestionsOverlay(
            prompt = prompt,
            knowledgeFilesList = knowledgeFilesList,
            theme = theme,
            onRunCommand = { cmd -> commitAndSendDraft(cmd) },
            onReplacePrompt = { text ->
                prompt = text
                promptSelection = TextRange(text.length)
            },
            onNeedKnowledgeFiles = { refreshKnowledgeScopeList(false) },
            onBrowseVault = { openVaultScopeSelector("ATTACH_REF") }
        )

        HomeFloatingComposerBar(
            prompt = prompt,
            promptSelection = promptSelection,
            focusRequester = composerFocusRequester,
            attachedFiles = attachedDraftFiles.toList(),
            onRemoveAttachedFile = { pathToRemove ->
                attachedDraftFiles.removeAll { it.second == pathToRemove }
            },
            onPromptFieldChange = { newText, newSelection ->
                val textChanged = newText != prompt
                prompt = newText
                promptSelection = newSelection
                if (textChanged && isHandsFreeActive && handsFree.state.value.isCapturingSpeech) {
                    // User started typing/editing while speaking: pause STT so live partials don't overwrite edits.
                    handsFree.pauseForEditing()
                }
                if (newText.isNotBlank() && !isVoiceListening && !isVoiceTranscribing) {
                    voiceStatusBanner = null
                }
                mascotController.onUserInputActive(newText.isNotBlank())
            },
            onFocusInput = {
                isStatusExpanded = false
                isMenuExpanded = false
            },
            isAutoMode = isAutoMode,
            isLocalMode = isLocalMode,
            isClusterMode = isClusterMode,
            isCloudMode = isCloudMode,
            cloudProviderIsSelfHosted = cloudProviderIsSelfHosted,
            cloudProviderName = cloudProviderName,
            isThinking = isThinking,
            isVoiceSupported = PlatformVoiceController.isVoiceInputSupported,
            isVoiceListening = isVoiceListening,
            isVoiceTranscribing = isVoiceTranscribing,
            isHandsFreeActive = isHandsFreeActive,
            handsFreeController = handsFree,
            onToggleVoice = { toggleVoiceInput { commitAndSendDraft(it) } },
            onToggleHandsFree = {
                if (isHandsFreeActive) handsFree.stop() else startHandsFreeSession()
            },
            onToggleQuickMode = { toggleQuickMode() },
            onOpenAttachVaultRef = { openVaultScopeSelector("ATTACH_REF") },
            onAttachDeviceFile = {
                scope.launch {
                    val res = AeginBridge.importFilesToSpaceWorkingDocs(normalizedSpaceId)
                    if (res.importedCount > 0) {
                        res.importedFileNames.forEach { fileName ->
                            val refPath = "working:$fileName"
                            if (attachedDraftFiles.none { it.second == refPath }) {
                                attachedDraftFiles.add(fileName to refPath)
                            }
                        }
                        voiceStatusBanner = "Added ${res.importedCount} working file(s) to this Space."
                    } else if (res.message.isNotBlank() && !res.message.contains("cancel", ignoreCase = true)) {
                        voiceStatusBanner = res.message
                    }
                }
            },
            onOpenCredentialVault = { showCredentialVaultDialog = true },
            onSend = {
                if (isVoiceListening) {
                    pendingAutoSendAfterVoice = true
                    isVoiceListening = false
                    isVoiceTranscribing = true
                    voiceStatusBanner = "Transcribing & sending..."
                    PlatformVoiceController.stopListening()
                } else if (isHandsFreeActive) {
                    val hfPhase = handsFree.state.value.phase
                    if (hfPhase == HandsFreePhase.LISTENING && handsFree.state.value.isCapturingSpeech) {
                        handsFree.sendCurrentUtteranceNow()
                    } else if (prompt.isNotBlank() || attachedDraftFiles.isNotEmpty()) {
                        handsFree.submitDraftPrompt(prompt)
                    }
                } else {
                    commitAndSendDraft(prompt)
                }
            },
            onStop = { cancelActivePrompt() },
            voiceImeIsDefault = voiceImeIsDefault,
            typingKeyboardLanguage = typingLanguage
        )

        // While Aegin Voice Input is the OS default keyboard it yields inside Aegin, so the tip points
        // the user at the composer's globe action and names the language to type the edit in; when the
        // paired keyboard cannot type that language, it warns instead.
        Text(
            text = when {
                voiceImeIsDefault && !pairedKeyboardOk ->
                    strings.composerVoiceImeMismatchTipFormat(typingLanguageLabel)
                voiceImeIsDefault -> strings.composerVoiceImeTipFormat(typingLanguageLabel)
                else -> strings.composerTip
            },
            color = theme.subText.copy(alpha = 0.78f),
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp)
        )

        // Compact Horizontal Strip: 3 Most Recent Spaces + "•••" (All Spaces)
        RecentSpacesStrip(
            allPersistedSpaces = allPersistedSpaces.toList(),
            normalizedSpaceId = normalizedSpaceId,
            activeSpaceName = activeSpaceName,
            isThinking = isThinking,
            theme = theme,
            onCollapseMenus = {
                isStatusExpanded = false
                isMenuExpanded = false
            },
            onSelectSpace = onSelectSpace,
            onAllSpaces = onNavigateToSpaces,
            onNewChatSpace = {
                isStatusExpanded = false
                isMenuExpanded = false
                newChatSpaceNameInput = ""
                showNewChatSpaceDialog = true
            }
        )
    } // end Section 5 inner Column
    } // end Section 5 dock container Column
}

/** HomeScreen callbacks used by [HomeComposerDockSection]; built in a plain (non-composable) function to avoid lambda memoization cost in HomeScreen. */
internal class HomeDockActions(
    val openVaultScopeSelector: (String) -> Unit,
    val dispatchKnowledgeShortcut: (String, String) -> Unit,
    val persistHandsFreeSetting: (String, Boolean) -> Unit,
    val dispatchPrompt: (String, List<String>) -> Unit,
    val refreshKnowledgeScopeList: (Boolean) -> Unit,
    val toggleVoiceInput: ((String) -> Unit) -> Unit,
    val startHandsFreeSession: () -> Unit,
    val toggleQuickMode: () -> Unit,
    val cancelActivePrompt: () -> Unit
)