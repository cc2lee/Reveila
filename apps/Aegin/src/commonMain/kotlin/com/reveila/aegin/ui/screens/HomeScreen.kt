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
import com.reveila.aegin.voice.PlatformVoiceController
import com.reveila.aegin.voice.VoiceCaptureMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock

data class ChatMessage(
    val id: String,
    val sender: String, // "user" | "agent" | "system"
    val text: String,
    val modeBadge: String = "",
    val timestampLabel: String = "Just now",
    val toolAttachment: ChatToolAttachment? = null,
    val isRetryableError: Boolean = false,
    val retryPrompt: String? = null,
    val turnId: String? = null,
    val turnStatus: TurnStatus? = null,
    val queuePosition: Int = 0,
    val promotedTaskId: String? = null
)

private data class QuickChipSpec(
    val label: String,
    val key: String,
    val icon: AeginIconType,
    val prompt: String
)

@Composable
fun HomeScreen(
    onNavigateToSettings: () -> Unit,
    onNavigateToSpaces: () -> Unit,
    onNavigateToTasks: (draftPrompt: String?) -> Unit = {},
    onOpenSecurityPortal: () -> Unit = {},
    onToggleTheme: () -> Unit,
    activeSpaceId: String = "main-space",
    activeSpaceName: String = "Assistant",
    onSelectSpace: (String, String) -> Unit = { _, _ -> },
    initialPrompt: String? = null,
    onConsumedInitialPrompt: () -> Unit = {},
    sharedDraftText: String? = null,
    onConsumedSharedDraft: () -> Unit = {}
) {
    val theme = LocalAeginColors.current
    val windowSizeClass = LocalAeginWindowSizeClass.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val mascotController = LocalAeginMascotController.current
    val mascotState by mascotController.state.collectAsState()

    var prompt by remember { mutableStateOf("") }
    var promptSelection by remember { mutableStateOf(TextRange.Zero) }
    val composerFocusRequester = remember { FocusRequester() }
    val attachedDraftFiles = remember { mutableStateListOf<Pair<String, String>>() }
    val normalizedSpaceId = remember(activeSpaceId) { AeginBridge.normalizeSpaceId(activeSpaceId) }
    val allTurnsBySpace by ChatTurnCoordinator.Default.turnsBySpace.collectAsState()
    val spaceTurns = allTurnsBySpace[normalizedSpaceId].orEmpty()
    val activeTurn = spaceTurns.firstOrNull { it.status.isActive() }
    val queuedTurnCount = spaceTurns.count { it.status == TurnStatus.QUEUED }
    val isThinking = activeTurn != null
    var activeTickNowMs by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(isThinking) {
        if (isThinking) {
            while (true) {
                activeTickNowMs = Clock.System.now().toEpochMilliseconds()
                delay(1000L)
            }
        }
    }
    LaunchedEffect(prompt) {
        val clampedStart = promptSelection.start.coerceIn(0, prompt.length)
        val clampedEnd = promptSelection.end.coerceIn(0, prompt.length)
        if (clampedStart != promptSelection.start || clampedEnd != promptSelection.end) {
            promptSelection = TextRange(clampedStart, clampedEnd)
        }
    }
    var vaultFolder by remember { mutableStateOf("Documents/Reveila") }
    var vaultStats by remember { mutableStateOf(VaultStats(1, 1, "READY")) }
    var activeSelection by remember { mutableStateOf("NONE") } // "NONE" | "AUTO" | "LOCAL" | "CLOUD"
    var isLocalReady by remember { mutableStateOf(false) }
    var isCloudReady by remember { mutableStateOf(false) }
    var isClusterPairedReady by remember { mutableStateOf(false) }
    var pairedClusterStatus by remember { mutableStateOf(PairedClusterStatus()) }
    var clusterToggleRequested by remember { mutableStateOf(false) }
    var isAutoReady by remember { mutableStateOf(false) }
    var cloudProviderName by remember { mutableStateOf("") }
    var cloudProviderIsSelfHosted by remember { mutableStateOf(false) }
    val configuredModelsList = remember { mutableStateListOf<com.reveila.aegin.bridge.LlmProviderConfig>() }
    var capabilityMismatchPrompt by remember { mutableStateOf<String?>(null) }
    var capabilityMismatchScope by remember { mutableStateOf<List<String>>(emptyList()) }
    var capabilityMismatchAssessment by remember { mutableStateOf<com.reveila.aegin.bridge.PromptCapabilityAssessment?>(null) }
    var pendingGovernanceConfirmPrompt by remember { mutableStateOf<String?>(null) }
    var pendingGovernanceConfirmScope by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingGovernanceConfirmMessage by remember { mutableStateOf<String?>(null) }
    var isStatusExpanded by remember { mutableStateOf(false) }
    var isMenuExpanded by remember { mutableStateOf(false) }
    var activeProcessNote by remember { mutableStateOf("Idle • Checking configured AI models...") }
    var activeInferenceStepLabel by remember { mutableStateOf("") }
    val allPersistedSpaces = remember { mutableStateListOf<SpaceThreadSummary>() }
    var toolSnapshot by remember { mutableStateOf(ToolHubSnapshot()) }
    var activeLargeWindow by remember { mutableStateOf(ActiveLargeToolWindow.NONE) }
    var isAuthorizingTool by remember { mutableStateOf(false) }
    var appEdition by remember { mutableStateOf("individual") }
    LaunchedEffect(Unit) {
        appEdition = AeginBridge.getAppEdition()
    }

    val isAutoMode = activeSelection == "AUTO"
    val isLocalMode = activeSelection == "LOCAL"
    val isCloudMode = activeSelection == "CLOUD"
    val externalModeTitle = if (cloudProviderIsSelfHosted) "Self-Hosted" else "Cloud"
    val isClusterMode = activeSelection == "CLUSTER"
    val hasNoActiveModel = activeSelection == "NONE"

    // Non-blocking background task telemetry & status reporting
    val inFlightTasks = remember { mutableStateListOf<TaskItem>() }
    val seenTaskEvents = remember { mutableSetOf<String>() }
    var initializedTaskEvents by remember { mutableStateOf(false) }
    var isVoiceListening by remember { mutableStateOf(false) }
    var isVoiceTranscribing by remember { mutableStateOf(false) }
    var pendingAutoSendAfterVoice by remember { mutableStateOf(false) }
    var voiceStatusBanner by remember { mutableStateOf<String?>(null) }
    var speakingMessageId by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            PlatformVoiceController.cancelListening()
            PlatformVoiceController.stopSpeaking()
        }
    }

    var voiceRmsLevel by remember { mutableStateOf(0f) }

    fun toggleVoiceInput(onAutoSend: (String) -> Unit = {}) {
        if (isVoiceTranscribing) return
        if (isVoiceListening) {
            pendingAutoSendAfterVoice = false
            isVoiceListening = false
            voiceRmsLevel = 0f
            if (PlatformVoiceController.isWhisperLocalAvailable) {
                isVoiceTranscribing = true
                voiceStatusBanner = "Transcribing locally with whisper.cpp..."
            }
            PlatformVoiceController.stopListening()
            return
        }
        pendingAutoSendAfterVoice = false
        voiceRmsLevel = 0f
        voiceStatusBanner = null
        scope.launch {
            val useSpecialistAudio = AeginBridge.hasAudioInputSpecialist()
            val mode = when {
                useSpecialistAudio -> VoiceCaptureMode.AUDIO_RECORD_WAV
                PlatformVoiceController.isWhisperLocalAvailable -> VoiceCaptureMode.WHISPER_LOCAL_PCM
                else -> VoiceCaptureMode.OS_SPEECH_RECOGNIZER
            }
            val prefixBeforeVoice = prompt.trim()
            isVoiceListening = true
            voiceStatusBanner = when (mode) {
                VoiceCaptureMode.AUDIO_RECORD_WAV -> "Listening (Audio Specialist)... tap Mic to transcribe"
                VoiceCaptureMode.WHISPER_LOCAL_PCM -> "Starting microphone..."
                VoiceCaptureMode.OS_SPEECH_RECOGNIZER -> "Listening... speak now"
            }
            PlatformVoiceController.startListening(
                mode = mode,
                onPartial = { partial ->
                    prompt = if (prefixBeforeVoice.isBlank()) partial else "$prefixBeforeVoice $partial"
                    mascotController.onUserInputActive(true)
                },
                onFinal = { finalText ->
                    isVoiceListening = false
                    isVoiceTranscribing = false
                    voiceRmsLevel = 0f
                    voiceStatusBanner = null
                    val combined = if (prefixBeforeVoice.isBlank()) finalText else "$prefixBeforeVoice $finalText"
                    val shouldAutoSend = pendingAutoSendAfterVoice
                    pendingAutoSendAfterVoice = false
                    if (shouldAutoSend && combined.isNotBlank()) {
                        prompt = ""
                        promptSelection = TextRange.Zero
                        onAutoSend(combined)
                    } else {
                        prompt = combined
                        promptSelection = TextRange(prompt.length)
                        mascotController.onUserInputActive(prompt.isNotBlank())
                    }
                },
                onAudioRecorded = { path ->
                    isVoiceListening = false
                    isVoiceTranscribing = true
                    voiceStatusBanner = "Transcribing audio with punctuation..."
                    scope.launch {
                        val (ok, resultText) = AeginBridge.transcribeVoiceFile(path)
                        isVoiceTranscribing = false
                        val shouldAutoSend = pendingAutoSendAfterVoice
                        pendingAutoSendAfterVoice = false
                        if (ok) {
                            voiceStatusBanner = null
                            val combined = if (prefixBeforeVoice.isBlank()) resultText else "$prefixBeforeVoice $resultText"
                            if (shouldAutoSend && combined.isNotBlank()) {
                                prompt = ""
                                promptSelection = TextRange.Zero
                                onAutoSend(combined)
                            } else {
                                prompt = combined
                                promptSelection = TextRange(prompt.length)
                                mascotController.onUserInputActive(prompt.isNotBlank())
                            }
                        } else {
                            voiceStatusBanner = resultText
                        }
                    }
                },
                onError = { err ->
                    isVoiceListening = false
                    isVoiceTranscribing = false
                    voiceRmsLevel = 0f
                    pendingAutoSendAfterVoice = false
                    voiceStatusBanner = err
                },
                onRmsLevel = { level ->
                    voiceRmsLevel = level
                },
                onStatusUpdate = { statusMsg ->
                    voiceStatusBanner = statusMsg
                }
            )
        }
    }

    var showSummarizeScopeDialog by remember { mutableStateOf(false) }
    var showCredentialVaultDialog by remember { mutableStateOf(false) }
    var showNewChatSpaceDialog by remember { mutableStateOf(false) }
    var newChatSpaceNameInput by remember { mutableStateOf("") }
    var vaultScopeDialogMode by remember { mutableStateOf("SUMMARIZE") } // "SUMMARIZE" | "ANALYZE" | "PIN"
    var pinnedVaultScopePaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var pinnedVaultScopeLabels by remember { mutableStateOf<List<String>>(emptyList()) }
    var knowledgeFilesList by remember { mutableStateOf<List<KnowledgeFileItem>>(emptyList()) }
    var isRefreshingScopeFiles by remember { mutableStateOf(false) }

    // Active persisted conversation Space & session key
    val activeThread = remember(normalizedSpaceId) { "space-$normalizedSpaceId" }

    val threadMessagesMap = remember {
        mutableStateMapOf(
            "main-space" to listOf(
                ChatMessage(
                    id = "init-main",
                    sender = "agent",
                    text = "Please configure and select an AI mode to begin. Tap \"No AI Model\" at the top-left or open Menu → Settings.",
                    modeBadge = ""
                )
            )
        )
    }

    val messages = remember { mutableStateListOf<ChatMessage>() }

    fun syncThreadMessages(spaceKey: String) {
        messages.clear()
        messages.addAll(threadMessagesMap[spaceKey] ?: emptyList())
    }

    fun buildMainGreetingMessage(spaceLabel: String = activeSpaceName): ChatMessage {
        return if (activeSelection == "NONE") {
            ChatMessage(
                id = "init-$normalizedSpaceId",
                sender = "agent",
                text = "Please configure and select an AI mode to begin. Tap \"No AI Model\" at the top-left or open Menu → Settings.",
                modeBadge = ""
            )
        } else {
            val activeBadge = when (activeSelection) {
                "AUTO" -> "Auto"
                "LOCAL" -> "On-Device"
                else -> cloudProviderName
            }
            val intro = com.reveila.aegin.ui.mascot.AeginMascotController.buildWarmGreeting(
                species = mascotState.species,
                isLocalMode = isLocalMode,
                spaceLabel = spaceLabel,
                isMainSpace = normalizedSpaceId == "main-space"
            )
            ChatMessage(
                id = "init-$normalizedSpaceId",
                sender = "agent",
                text = intro,
                modeBadge = activeBadge
            )
        }
    }

    fun parsePersistedAssistantMessage(role: String, rawContent: String): Pair<String, ChatToolAttachment?> {
        val trimmed = rawContent.trim()
        if (!role.equals("ASSISTANT", ignoreCase = true) || (!trimmed.startsWith("{") && !trimmed.startsWith("```"))) {
            return rawContent to null
        }
        return try {
            val parsed = AeginBridge.parseAgentReplyWithAttachment(trimmed)
            parsed.text.ifBlank { rawContent } to parsed.attachment
        } catch (_: Exception) {
            rawContent to null
        }
    }

    fun refreshMainGreetingCard() {
        val updated = buildMainGreetingMessage()
        val currentList = threadMessagesMap[normalizedSpaceId] ?: emptyList()
        if (currentList.size <= 1 && (currentList.isEmpty() || currentList[0].id.startsWith("init-"))) {
            threadMessagesMap[normalizedSpaceId] = listOf(updated)
            syncThreadMessages(normalizedSpaceId)
        }
    }

    fun persistCurrentThreadMessages() {
        threadMessagesMap[normalizedSpaceId] = messages.toList()
    }

    suspend fun loadActiveMode(preserveCurrentSelection: Boolean = false) {
        try {
            val savedProvider = AeginBridge.getStorageItem("selected_llm_provider")
            val rawLlm = AeginBridge.invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
            val (providers, wProv, _) = AeginBridge.parseLlmSettingsJson(rawLlm)
            val aProv = AeginBridge.extractAssistantLlm(rawLlm)

            val localConfig = providers.find {
                it.name == "On-Device Model" || it.type.equals("Local", ignoreCase = true)
            }
            val localCheck = AeginBridge.checkLocalModelAvailability(localConfig?.model.orEmpty())
            val localBackendTested = try {
                AeginBridge.invoke("LlmProviderFactory", "isProviderTested", listOf("On-Device Model"))
                    .trim().equals("true", ignoreCase = true)
            } catch (_: Exception) {
                localConfig?.tested == true
            }
            val localAvailable = localCheck.existsLocally || (localConfig?.tested == true && localBackendTested)

            val externalProviders = providers.filter {
                it.name != "On-Device Model" &&
                    !it.type.equals("Local", ignoreCase = true) &&
                    it.name != "Disable" &&
                    it.name != "Custom"
            }

            val configuredExternals = mutableListOf<Pair<com.reveila.aegin.bridge.LlmProviderConfig, Boolean>>()
            for (p in externalProviders) {
                val isConf = try {
                    AeginBridge.invoke("LlmProviderFactory", "isProviderConfigured", listOf(p.name))
                        .trim().equals("true", ignoreCase = true)
                } catch (_: Exception) {
                    (p.apiKey.isNotBlank() && !p.apiKey.startsWith("REF:")) ||
                        (p.type.equals("Self-Hosted", ignoreCase = true) && p.endpoint.isNotBlank())
                }
                if (isConf) {
                    val isTested = try {
                        AeginBridge.invoke("LlmProviderFactory", "isProviderTested", listOf(p.name))
                            .trim().equals("true", ignoreCase = true)
                    } catch (_: Exception) {
                        p.tested
                    }
                    configuredExternals.add(p to (isTested || p.tested))
                }
            }

            fun findConfiguredExternal(candidate: String?): String? {
                if (candidate.isNullOrBlank()) return null
                return configuredExternals.firstOrNull {
                    it.first.name.equals(candidate, ignoreCase = true)
                }?.first?.name
            }

            val clusterStatus = try {
                AeginBridge.getPairedClusterStatus()
            } catch (_: Exception) {
                null
            }
            if (clusterStatus != null) {
                pairedClusterStatus = clusterStatus
            }
            val clusterReady = clusterStatus != null &&
                clusterStatus.mode == "MOBILE_PAIRED" &&
                clusterStatus.leaderUrl.isNotBlank()

            isLocalReady = localAvailable
            isCloudReady = configuredExternals.isNotEmpty()
            isClusterPairedReady = clusterReady
            isAutoReady = localAvailable || configuredExternals.isNotEmpty() || clusterReady

            configuredModelsList.clear()
            if (localAvailable && localConfig != null) {
                configuredModelsList.add(localConfig)
            }
            configuredExternals.sortedByDescending { it.second }.forEach { (cfg, _) ->
                configuredModelsList.add(cfg)
            }

            cloudProviderName = findConfiguredExternal(aProv)
                ?: findConfiguredExternal(wProv)
                ?: findConfiguredExternal(savedProvider)
                ?: configuredExternals.sortedByDescending { it.second }.firstOrNull()?.first?.name
                ?: ""

            val currentSelectionTarget: String? = if (preserveCurrentSelection) {
                when (activeSelection) {
                    "AUTO" -> "Auto"
                    "LOCAL" -> "On-Device Model"
                    "CLOUD" -> cloudProviderName.takeIf { it.isNotBlank() }
                    else -> null
                }
            } else {
                null
            }
            val desiredTarget = currentSelectionTarget
                ?: savedProvider?.takeIf { it.isNotBlank() && !it.equals("Disable", ignoreCase = true) }
                ?: aProv.takeIf { it.isNotBlank() && !it.equals("Disable", ignoreCase = true) }
                ?: wProv.takeIf { it.isNotBlank() && !it.equals("Disable", ignoreCase = true) }
                ?: ""

            val matchedExternal = findConfiguredExternal(desiredTarget)
            activeSelection = when {
                !isAutoReady -> "NONE"
                desiredTarget.equals("Auto", ignoreCase = true) -> if (!localAvailable && !isCloudReady && clusterReady) "CLUSTER" else "AUTO"
                desiredTarget.equals("On-Device Model", ignoreCase = true) ||
                    desiredTarget.contains("Local", ignoreCase = true) -> when {
                    localAvailable -> "LOCAL"
                    clusterReady -> "CLUSTER"
                    else -> "NONE"
                }
                matchedExternal != null -> {
                    cloudProviderName = matchedExternal
                    "CLOUD"
                }
                clusterReady -> "CLUSTER"
                else -> "NONE"
            }
            cloudProviderIsSelfHosted = configuredExternals
                .firstOrNull { it.first.name.equals(cloudProviderName, ignoreCase = true) }
                ?.first?.type?.equals("Self-Hosted", ignoreCase = true) == true
            val resolvedExternalTitle = if (cloudProviderIsSelfHosted) "Self-Hosted" else "Cloud"

            activeProcessNote = when (activeSelection) {
                "AUTO" -> "Auto • Smart routing ready"
                "LOCAL" -> "On-Device • Private offline AI ready"
                "CLOUD" -> "$resolvedExternalTitle • $cloudProviderName ready"
                "CLUSTER" -> "Cluster • Connected to Lead (${clusterStatus?.leaderUrl?.removePrefix("http://")?.removePrefix("https://").orEmpty()})"
                else -> "No AI model configured — open Studio Configuration or join a Cluster"
            }
            refreshMainGreetingCard()
        } catch (_: Exception) {
            isLocalReady = false
            isCloudReady = false
            isClusterPairedReady = false
            isAutoReady = false
            cloudProviderName = ""
            cloudProviderIsSelfHosted = false
            activeSelection = "NONE"
            refreshMainGreetingCard()
        }
    }

    fun selectActiveMode(targetMode: String) {
        scope.launch {
            val targetProvider: String
            val modeKey: String
            val modeLabel: String
            val modeBadgeLabel: String
            when {
                targetMode.equals("Auto", ignoreCase = true) -> {
                    if (!isAutoReady) {
                        isStatusExpanded = false
                        onNavigateToSettings()
                        return@launch
                    }
                    activeSelection = "AUTO"
                    targetProvider = "Auto"
                    modeKey = "auto"
                    modeLabel = "Smart Auto"
                    modeBadgeLabel = "Auto"
                }
                targetMode.equals("On-Device Model", ignoreCase = true) -> {
                    if (!isLocalReady) {
                        isStatusExpanded = false
                        onNavigateToSettings()
                        return@launch
                    }
                    activeSelection = "LOCAL"
                    targetProvider = "On-Device Model"
                    modeKey = "local"
                    modeLabel = "On-Device AI (Offline)"
                    modeBadgeLabel = "On-Device"
                }
                else -> {
                    val chosen = targetMode.trim().ifBlank { cloudProviderName }
                    val matchedCfg = configuredModelsList.firstOrNull { it.name.equals(chosen, ignoreCase = true) }
                    if (chosen.isBlank() || (!isCloudReady && matchedCfg == null)) {
                        isStatusExpanded = false
                        onNavigateToSettings()
                        return@launch
                    }
                    cloudProviderName = matchedCfg?.name ?: chosen
                    cloudProviderIsSelfHosted = matchedCfg?.type?.equals("Self-Hosted", ignoreCase = true) == true
                    val extTitle = if (cloudProviderIsSelfHosted) "Self-Hosted" else "Cloud"
                    activeSelection = "CLOUD"
                    targetProvider = cloudProviderName
                    modeKey = "cloud"
                    modeLabel = "$extTitle ($cloudProviderName)"
                    modeBadgeLabel = cloudProviderName
                }
            }

            isStatusExpanded = false
            activeProcessNote = "Switched Assistant mode to $modeLabel"

            AeginBridge.setStorageItem("selected_llm_mode", modeKey)
            AeginBridge.setStorageItem("selected_llm_provider", targetProvider)

            try {
                // Only update Assistant's own mode; preserve Studio's Worker & Governance AI Model settings intact.
                val rawLlm = AeginBridge.invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
                val (providers, wProv, gProv) = AeginBridge.parseLlmSettingsJson(rawLlm)
                val payload = AeginBridge.buildLlmSettingsJson(
                    providers = providers,
                    workerProvider = wProv,
                    governanceProvider = gProv,
                    assistantProvider = targetProvider
                )
                AeginBridge.invoke("LlmProviderFactory", "saveSettings", listOf("llm.json", payload))
            } catch (_: Exception) {
            }

            if (messages.size <= 1 && (messages.isEmpty() || messages[0].id.startsWith("init-"))) {
                refreshMainGreetingCard()
            } else {
                messages.add(
                    ChatMessage(
                        id = Clock.System.now().toEpochMilliseconds().toString(),
                        sender = "agent",
                        text = when (modeKey) {
                            "auto" -> "Switched Assistant to Auto mode. Chats automatically choose the best AI for each request."
                            "local" -> "Switched Assistant to On-Device mode. Chats run privately on your device."
                            else -> "Switched Assistant to $cloudProviderName. Safety checks remain active."
                        },
                        modeBadge = modeBadgeLabel
                    )
                )
                persistCurrentThreadMessages()
            }
        }
    }

    fun toggleQuickMode() {
        if (!isAutoReady) {
            onNavigateToSettings()
            return
        }
        val availableModes = buildList {
            if (isAutoReady) add("Auto")
            configuredModelsList.forEach { cfg ->
                if (none { it.equals(cfg.name, ignoreCase = true) }) {
                    add(cfg.name)
                }
            }
        }
        if (availableModes.isEmpty()) {
            onNavigateToSettings()
            return
        }
        val currentTarget = when {
            isAutoMode -> "Auto"
            isLocalMode -> "On-Device Model"
            isCloudMode -> cloudProviderName
            else -> ""
        }
        val idx = availableModes.indexOfFirst { it.equals(currentTarget, ignoreCase = true) }
        val next = availableModes[(idx + 1) % availableModes.size]
        selectActiveMode(next)
    }

    suspend fun refreshVaultSummary() {
        try {
            val folderInfo = AeginBridge.getVaultFolder()
            if (folderInfo.folder.isNotBlank()) {
                vaultFolder = folderInfo.folder
            }
            val stats = AeginBridge.getVaultStats()
            vaultStats = stats
        } catch (_: Exception) {
        }
    }

    fun cleanInboundEmailDisplayText(raw: String): String {
        var text = raw.trim()
        // Strip legacy "Email from <addr> (Topic: <topic>):\n\n" prefix if present in older history
        if (text.startsWith("Email from ", ignoreCase = true)) {
            val sep = text.indexOf("\n\n")
            if (sep > 0 && text.substring(0, sep).contains("(Topic:", ignoreCase = true)) {
                text = text.substring(sep + 2).trim()
            }
        }
        // Strip raw MIME boundary/header artifacts from older persisted emails if present
        if (text.contains("Content-Type:", ignoreCase = true)) {
            val lines = text.lines()
            val cleaned = mutableListOf<String>()
            var skippingHeaders = false
            for (line in lines) {
                val t = line.trim()
                if (t.startsWith("--") && t.length >= 6) {
                    skippingHeaders = true
                    continue
                }
                if (skippingHeaders) {
                    if (t.isEmpty()) skippingHeaders = false
                    continue
                }
                if (t.startsWith("Content-Type:", ignoreCase = true) ||
                    t.startsWith("Content-Transfer-Encoding:", ignoreCase = true) ||
                    t.startsWith("MIME-Version:", ignoreCase = true)
                ) {
                    continue
                }
                cleaned.add(line)
            }
            val joined = cleaned.joinToString("\n").trim()
            if (joined.isNotBlank()) text = joined
        }
        return text
    }

    fun normalizeContextResetDividers(list: List<ChatMessage>): List<ChatMessage> {
        val result = mutableListOf<ChatMessage>()
        for (msg in list) {
            if (msg.sender == "context_reset") {
                // Skip leading reset markers (no prior conversation content above them)
                // and collapse consecutive duplicate reset markers into one.
                if (result.isEmpty() || result.last().sender == "context_reset") {
                    continue
                }
            }
            result.add(msg)
        }
        return result
    }

    suspend fun syncSpaceHistoryFromDb(
        spaceKey: String,
        spaceLabel: String,
        scrollToBottomOnLoad: Boolean = false
    ) {
        try {
            val history = AeginBridge.getSpaceHistory(spaceKey, 100)
            val isEmailSpace = spaceKey.equals("email", ignoreCase = true)
            val hydrated = history.mapIndexedNotNull { idx, entry ->
                when {
                    AeginBridge.isContextResetEntry(entry) -> ChatMessage(
                        id = "db-reset-$spaceKey-$idx-${entry.timestamp}",
                        sender = "context_reset",
                        text = "Context Reset • AI starts fresh from here",
                        modeBadge = "Context Reset"
                    )
                    AeginBridge.isConversationSummaryEntry(entry) -> ChatMessage(
                        id = "db-summary-$spaceKey-$idx-${entry.timestamp}",
                        sender = "summary",
                        text = AeginBridge.extractConversationSummaryText(entry.content),
                        modeBadge = "Earlier Summary"
                    )
                    entry.role.equals("USER", ignoreCase = true) -> {
                        if (entry.content.startsWith("Authorized tool execution finished with results:") ||
                            entry.content.startsWith("The AI has requested to call tools")
                        ) {
                            null
                        } else {
                            val displayUserText = if (isEmailSpace) {
                                cleanInboundEmailDisplayText(entry.content)
                            } else {
                                entry.content
                            }
                            ChatMessage(
                                id = "db-$spaceKey-$idx-${entry.timestamp}",
                                sender = "user",
                                text = displayUserText,
                                modeBadge = spaceLabel
                            )
                        }
                    }
                    entry.role.equals("ASSISTANT", ignoreCase = true) -> {
                        val (displayText, attachment) = parsePersistedAssistantMessage(entry.role, entry.content)
                        ChatMessage(
                            id = "db-$spaceKey-$idx-${entry.timestamp}",
                            sender = "agent",
                            text = displayText,
                            modeBadge = spaceLabel,
                            toolAttachment = attachment
                        )
                    }
                    else -> null
                }
            }
            if (hydrated.isNotEmpty() && !isThinking) {
                val prev = threadMessagesMap[spaceKey].orEmpty()
                val preservedEphemeral = prev.filter { m ->
                    m.promotedTaskId != null ||
                        m.turnStatus == TurnStatus.QUEUED ||
                        m.turnStatus == TurnStatus.PROMOTED_TO_TASK
                }.filterNot { eph ->
                    hydrated.any { it.id == eph.id || (it.sender == eph.sender && it.text == eph.text) }
                }
                val mergedHydrated = normalizeContextResetDividers(
                    if (preservedEphemeral.isEmpty()) hydrated else hydrated + preservedEphemeral
                )
                val hasChanged = prev.size != mergedHydrated.size ||
                    prev.lastOrNull()?.id != mergedHydrated.lastOrNull()?.id ||
                    prev.lastOrNull()?.text != mergedHydrated.lastOrNull()?.text
                val hasNewMessages = mergedHydrated.size > prev.size ||
                    (prev.isNotEmpty() && prev.lastOrNull()?.id != mergedHydrated.lastOrNull()?.id)
                if (hasChanged) {
                    threadMessagesMap[spaceKey] = mergedHydrated
                    syncThreadMessages(spaceKey)
                }
                if (spaceKey == normalizedSpaceId && messages.isNotEmpty()) {
                    if (scrollToBottomOnLoad) {
                        listState.scrollToItem(messages.lastIndex)
                    } else if (hasNewMessages) {
                        listState.animateScrollToItem(messages.lastIndex)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun refreshRecentSpaces() {
        try {
            val list = AeginBridge.listSpaces()
            allPersistedSpaces.clear()
            allPersistedSpaces.addAll(list)
        } catch (_: Exception) {
        }
    }

    fun applyTurnStateToMessages(turn: ChatTurnState) {
        val userIdx = messages.indexOfFirst { it.id == turn.userMsgId }
        if (userIdx >= 0) {
            val existingUser = messages[userIdx]
            if (existingUser.turnStatus != turn.status || existingUser.queuePosition != turn.queuePosition || existingUser.promotedTaskId != turn.promotedTaskId) {
                messages[userIdx] = existingUser.copy(
                    turnId = turn.turnId,
                    turnStatus = turn.status,
                    queuePosition = turn.queuePosition,
                    promotedTaskId = turn.promotedTaskId
                )
            }
        }

        val agentIdx = messages.indexOfFirst { it.id == turn.agentMsgId }
        when (turn.status) {
            TurnStatus.QUEUED -> {
                // Keep queued user prompt visible without adding an empty assistant placeholder yet.
            }
            TurnStatus.ROUTING, TurnStatus.STREAMING -> {
                val displayText = turn.streamedText.ifBlank { "Synthesizing response..." }
                val updated = ChatMessage(
                    id = turn.agentMsgId,
                    sender = "agent",
                    text = displayText,
                    modeBadge = turn.modeBadge,
                    toolAttachment = turn.toolAttachment ?: if (agentIdx >= 0) messages[agentIdx].toolAttachment else null,
                    turnId = turn.turnId,
                    turnStatus = turn.status,
                    promotedTaskId = turn.promotedTaskId
                )
                if (agentIdx >= 0) {
                    messages[agentIdx] = updated
                } else if (userIdx >= 0) {
                    messages.add(userIdx + 1, updated)
                } else {
                    messages.add(updated)
                }
            }
            TurnStatus.PROMOTED_TO_TASK -> {
                val promotedText = "Moved to Background Task. You can continue chatting here while it runs."
                val updated = ChatMessage(
                    id = turn.agentMsgId,
                    sender = "agent",
                    text = promotedText,
                    modeBadge = "Background Task",
                    turnId = turn.turnId,
                    turnStatus = turn.status,
                    promotedTaskId = turn.promotedTaskId
                )
                if (agentIdx >= 0) {
                    messages[agentIdx] = updated
                } else if (userIdx >= 0) {
                    messages.add(userIdx + 1, updated)
                } else {
                    messages.add(updated)
                }
                persistCurrentThreadMessages()
            }
            TurnStatus.COMPLETED -> {
                if (turn.governancePromptMessage != null) {
                    if (agentIdx >= 0) {
                        messages.removeAt(agentIdx)
                        persistCurrentThreadMessages()
                    }
                    pendingGovernanceConfirmPrompt = turn.rawPrompt
                    pendingGovernanceConfirmScope = turn.vaultScopePaths
                    pendingGovernanceConfirmMessage = turn.governancePromptMessage
                    activeProcessNote = "Awaiting your confirmation..."
                } else {
                    val updated = ChatMessage(
                        id = turn.agentMsgId,
                        sender = "agent",
                        text = turn.streamedText,
                        modeBadge = turn.modeBadge,
                        toolAttachment = turn.toolAttachment ?: if (agentIdx >= 0) messages[agentIdx].toolAttachment else null,
                        turnId = turn.turnId,
                        turnStatus = turn.status
                    )
                    if (agentIdx >= 0) {
                        messages[agentIdx] = updated
                    } else if (userIdx >= 0) {
                        messages.add(userIdx + 1, updated)
                    } else {
                        messages.add(updated)
                    }
                    persistCurrentThreadMessages()
                }
            }
            TurnStatus.FAILED_RETRYABLE -> {
                val updated = ChatMessage(
                    id = turn.agentMsgId,
                    sender = "system",
                    text = turn.streamedText,
                    modeBadge = "Connection Error",
                    isRetryableError = true,
                    retryPrompt = turn.rawPrompt,
                    turnId = turn.turnId,
                    turnStatus = turn.status
                )
                if (agentIdx >= 0) {
                    messages[agentIdx] = updated
                } else if (userIdx >= 0) {
                    messages.add(userIdx + 1, updated)
                } else {
                    messages.add(updated)
                }
                persistCurrentThreadMessages()
            }
            TurnStatus.CANCELLED -> {
                if (agentIdx >= 0) {
                    val existing = messages[agentIdx]
                    val updatedText = if (existing.text.isBlank() || existing.text == "Synthesizing response...") {
                        "Generation stopped by user."
                    } else if (existing.text.endsWith("*(Stopped)*")) {
                        existing.text
                    } else {
                        "${existing.text.trimEnd()}\n\n*(Stopped)*"
                    }
                    messages[agentIdx] = existing.copy(text = updatedText, turnStatus = TurnStatus.CANCELLED)
                    persistCurrentThreadMessages()
                }
            }
        }
    }

    LaunchedEffect(spaceTurns) {
        spaceTurns.forEach { applyTurnStateToMessages(it) }
        val active = spaceTurns.firstOrNull { it.status.isActive() }
        if (active != null && active.stepLabel.isNotBlank()) {
            activeInferenceStepLabel = active.stepLabel
        } else if (active == null) {
            activeInferenceStepLabel = ""
        }
    }

    fun cancelActivePrompt() {
        scope.launch {
            ChatTurnCoordinator.Default.cancelActiveTurn(normalizedSpaceId)
        }
        activeInferenceStepLabel = ""
        activeProcessNote = "Stopped by user."
        mascotController.onIdle()
    }

    fun cancelQueuedTurn(turnId: String) {
        scope.launch {
            ChatTurnCoordinator.Default.cancelTurn(normalizedSpaceId, turnId)
        }
    }

    fun promoteTurnToTask(turnId: String) {
        scope.launch {
            val promoted = ChatTurnCoordinator.Default.promoteToBackgroundTask(
                spaceId = normalizedSpaceId,
                turnId = turnId
            ) { turn ->
                AeginBridge.promotePromptToBackgroundTask(
                    prompt = turn.rawPrompt,
                    assistantMode = turn.assistantMode
                )
            }
            if (promoted != null) {
                applyTurnStateToMessages(promoted)
                activeInferenceStepLabel = ""
                activeProcessNote = "Moved to Background Task • Check Tasks tab for progress"
                mascotController.onIdle()
                try {
                    toolSnapshot = AeginBridge.getToolActivitySnapshot()
                } catch (_: Exception) {
                }
            } else {
                activeProcessNote = "Could not create background task — continuing inline."
            }
        }
    }

    fun resetActiveSpaceContext() {
        if (isThinking) return
        val targetSpaceId = normalizedSpaceId
        val targetSpaceName = activeSpaceName
        isStatusExpanded = false
        isMenuExpanded = false
        scope.launch {
            val ok = AeginBridge.resetSpaceContext(targetSpaceId, targetSpaceName)
            if (ok) {
                try {
                    toolSnapshot = AeginBridge.getToolActivitySnapshot()
                } catch (_: Exception) {
                }
                val nowMs = Clock.System.now().toEpochMilliseconds()
                val dividerMsg = ChatMessage(
                    id = "ctx-reset-$targetSpaceId-$nowMs",
                    sender = "context_reset",
                    text = "Context Reset • AI starts fresh from here",
                    modeBadge = "Context Reset"
                )
                if (normalizedSpaceId == targetSpaceId) {
                    if (messages.isNotEmpty() && messages.lastOrNull()?.sender != "context_reset") {
                        messages.add(dividerMsg)
                        persistCurrentThreadMessages()
                        listState.animateScrollToItem(messages.lastIndex)
                    }
                }
                activeProcessNote = "AI context cleared • Audit logs preserved"
            } else {
                activeProcessNote = "Unable to reset AI context right now."
            }
        }
    }

    fun extractPromptAtReferences(text: String): List<String> {
        val regex = Regex("(?:^|(?<=[\\s(\\[{,:;]))@(?:\"([^\"]+)\"|'([^']+)'|([A-Za-z0-9_./\\\\-]+))")
        val tokens = LinkedHashSet<String>()
        for (m in regex.findAll(text)) {
            val raw = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
                .trim()
                .trimEnd('.', ',', ';', ':', '?', '!', ')', ']')
            if (raw.isNotEmpty() && !raw.contains("@")) {
                tokens.add(raw)
            }
        }
        return tokens.toList()
    }

    suspend fun resolveAtReferencesToVaultPaths(text: String): List<String> {
        val tokens = extractPromptAtReferences(text)
        if (tokens.isEmpty()) return emptyList()
        val docs = if (knowledgeFilesList.isNotEmpty()) {
            knowledgeFilesList
        } else {
            runCatching { AeginBridge.listKnowledgeFiles() }.getOrDefault(emptyList())
                .also { if (it.isNotEmpty()) knowledgeFilesList = it }
        }
        if (docs.isEmpty()) return emptyList()
        val matched = LinkedHashSet<String>()
        for (rawToken in tokens) {
            val needle = rawToken.replace('\\', '/').trim().trimStart('/')
            if (needle.isEmpty()) continue
            val exact = docs.firstOrNull { it.relativePath.equals(needle, ignoreCase = true) }
            if (exact != null) {
                matched.add(exact.relativePath)
                continue
            }
            val folderPrefix = "${needle.trimEnd('/')}/"
            if (docs.any { it.relativePath.startsWith(folderPrefix, ignoreCase = true) }) {
                matched.add(folderPrefix)
                continue
            }
            val byName = docs.filter {
                it.relativePath.endsWith("/$needle", ignoreCase = true) ||
                    it.title.equals(needle, ignoreCase = true) ||
                    it.relativePath.substringAfterLast('/').substringBeforeLast('.').equals(needle, ignoreCase = true)
            }
            if (byName.isNotEmpty()) {
                byName.forEach { matched.add(it.relativePath) }
                continue
            }
            docs.filter {
                it.relativePath.contains(needle, ignoreCase = true) ||
                    it.title.contains(needle, ignoreCase = true)
            }.take(5).forEach { matched.add(it.relativePath) }
        }
        return matched.toList()
    }

    fun tryHandleInAppSlashCommand(trimmedInput: String): Boolean {
        if (!trimmedInput.startsWith("/")) return false
        val match = Regex("^/([a-zA-Z][a-zA-Z0-9_-]*)(?:\\s+(.*))?$", RegexOption.DOT_MATCHES_ALL).matchEntire(trimmedInput)
            ?: return false
        val cmd = match.groupValues[1].lowercase()
        val args = match.groupValues.getOrNull(2)?.trim().orEmpty()

        if (cmd == "stop" || (cmd == "kill" && args.isBlank())) {
            cancelActivePrompt()
            prompt = ""
            return true
        }

        if (cmd == "reset" || cmd == "clear-context" || cmd == "clearcontext") {
            prompt = ""
            resetActiveSpaceContext()
            return true
        }

        val nowMs = Clock.System.now().toEpochMilliseconds()
        messages.add(
            ChatMessage(
                id = nowMs.toString(),
                sender = "user",
                text = trimmedInput,
                modeBadge = "Command"
            )
        )
        prompt = ""
        persistCurrentThreadMessages()

        scope.launch {
            val replyText = when (cmd) {
                "help" -> buildString {
                    appendLine("Aegin Commands & @References:")
                    appendLine()
                    appendLine("• /status — Active model, Vault stats, and background task summary")
                    appendLine("• /tasks — List active, scheduled, and waiting-approval tasks")
                    appendLine("• /files [folder] — List Knowledge Vault files (alias: /vault)")
                    appendLine("• /model [name|list] — Show, list, or switch your active AI model")
                    appendLine("• /reset — Clear prior AI context in this space (keeps chat & audit logs)")
                    appendLine("• /stop — Abort active inference immediately")
                    appendLine("• /kill [taskId|all] — Stop inference, kill a task, or engage Global Kill Switch")
                    appendLine("• /help — Show this command reference")
                    appendLine()
                    append("Tip: Tap + or type @file / @folder (e.g. @expenses/q4.pdf) to focus Aegin on specific Knowledge Vault items.")
                }
                "status" -> {
                    refreshVaultSummary()
                    val tasks = runCatching { AeginBridge.getTasksDashboard().tasks }.getOrDefault(emptyList())
                    val running = tasks.count { it.status.equals("RUNNING", ignoreCase = true) }
                    val waiting = tasks.count { it.status.equals("WAITING_APPROVAL", ignoreCase = true) }
                    val activeModelLabel = when {
                        isAutoMode -> "Auto"
                        isLocalMode -> "On-Device Model"
                        else -> cloudProviderName.ifBlank { "Cloud" }
                    }
                    buildString {
                        appendLine("Aegin Status")
                        appendLine("• Active Model: $activeModelLabel")
                        appendLine("• Knowledge Vault: ${vaultStats.documentCount} document(s), ${vaultStats.chunkCount} indexed sections")
                        append("• Background Tasks: $running running, $waiting waiting approval (${tasks.size} total)")
                    }
                }
                "tasks" -> {
                    val tasks = runCatching { AeginBridge.getTasksDashboard().tasks }.getOrDefault(emptyList())
                    if (tasks.isEmpty()) {
                        "No background tasks are currently configured."
                    } else {
                        buildString {
                            appendLine("Background Tasks (${tasks.size}):")
                            tasks.take(20).forEach { t ->
                                appendLine("• [${t.status}] ${t.title.ifBlank { t.taskId }} (id: ${t.taskId})")
                            }
                        }.trim()
                    }
                }
                "files", "vault" -> {
                    val docs = runCatching { AeginBridge.listKnowledgeFiles() }.getOrDefault(emptyList())
                        .also { if (it.isNotEmpty()) knowledgeFilesList = it }
                    val filter = args.replace('\\', '/').trimStart('/')
                    val filtered = docs.filter { filter.isBlank() || it.relativePath.contains(filter, ignoreCase = true) }
                    if (filtered.isEmpty()) {
                        if (filter.isBlank()) "No documents are currently indexed in your Knowledge Vault."
                        else "No Vault documents matched '$filter'."
                    } else {
                        buildString {
                            appendLine("Knowledge Vault Files (${filtered.size}):")
                            filtered.take(30).forEach { d ->
                                val ref = if (d.relativePath.contains(" ")) "@\"${d.relativePath}\"" else "@${d.relativePath}"
                                appendLine("• $ref")
                            }
                            if (filtered.size > 30) appendLine("... and ${filtered.size - 30} more")
                        }.trim()
                    }
                }
                "model" -> {
                    val configured = configuredModelsList.map { it.name }
                    if (args.isBlank() || args.equals("list", ignoreCase = true)) {
                        val cur = when {
                            isAutoMode -> "Auto"
                            isLocalMode -> "On-Device Model"
                            else -> cloudProviderName.ifBlank { "None" }
                        }
                        "Active Model: $cur\nConfigured Models: Auto${if (configured.isNotEmpty()) ", ${configured.joinToString(", ")}" else ""}"
                    } else if (args.equals("auto", ignoreCase = true)) {
                        selectActiveMode("Auto")
                        "Switched active model to Auto."
                    } else {
                        val matched = configured.firstOrNull { it.equals(args, ignoreCase = true) }
                            ?: configured.firstOrNull { it.contains(args, ignoreCase = true) }
                        if (matched != null) {
                            selectActiveMode(matched)
                            "Switched active model to $matched."
                        } else {
                            "Model '$args' is not configured. Available: Auto${if (configured.isNotEmpty()) ", ${configured.joinToString(", ")}" else ""}."
                        }
                    }
                }
                "kill" -> {
                    if (args.equals("all", ignoreCase = true)) {
                        cancelActivePrompt()
                        runCatching { AeginBridge.invoke("AutonomousAgent", "emergencyStopAll", emptyList()) }
                        "Global Kill Switch engaged: halted active inference and background tasks."
                    } else {
                        val res = runCatching { AeginBridge.invoke("AutonomousAgent", "killTask", listOf(args)) }.getOrDefault("")
                        if (res.contains("\"error\"")) "Could not kill task '$args': $res"
                        else "Terminated background task '$args'."
                    }
                }
                else -> "Unknown command '/$cmd'. Type /help to see available commands."
            }
            messages.add(
                ChatMessage(
                    id = (Clock.System.now().toEpochMilliseconds() + 1).toString(),
                    sender = "agent",
                    text = replyText,
                    modeBadge = "Command"
                )
            )
            persistCurrentThreadMessages()
        }
        return true
    }

    fun dispatchPrompt(
        rawInput: String,
        vaultScopePaths: List<String> = emptyList(),
        skipCapabilityCheck: Boolean = false,
        confirmGovernanceOverride: Boolean = false
    ) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        if (trimmed.startsWith("/") && !confirmGovernanceOverride) {
            if (tryHandleInAppSlashCommand(trimmed)) return
        }
        val wirePrompt = if (confirmGovernanceOverride) {
            "[[AEGIN_GOVERNANCE_CONFIRMED]] $trimmed"
        } else {
            trimmed
        }

        val liveSelection = activeSelection
        val liveAutoMode = liveSelection == "AUTO"
        val liveLocalMode = liveSelection == "LOCAL"
        val liveClusterMode = liveSelection == "CLUSTER"
        val liveHasNoActiveModel = liveSelection == "NONE"
        val liveCloudProviderName = cloudProviderName

        if (liveHasNoActiveModel) {
            isStatusExpanded = true
            messages.add(
                ChatMessage(
                    id = Clock.System.now().toEpochMilliseconds().toString(),
                    sender = "agent",
                    text = "No AI model is configured yet. Select a mode above or open Menu → Settings to configure an On-Device or cloud AI model.",
                    modeBadge = "Setup Required"
                )
            )
            persistCurrentThreadMessages()
            return
        }

        if (!skipCapabilityCheck && !liveAutoMode && !liveClusterMode) {
            val activeProviderForCheck = if (liveLocalMode) "On-Device Model" else liveCloudProviderName
            if (activeProviderForCheck.isNotBlank()) {
                scope.launch {
                    val check = AeginBridge.assessPromptCapability(trimmed, activeProviderForCheck)
                    if (!check.isCapable) {
                        capabilityMismatchPrompt = trimmed
                        capabilityMismatchScope = vaultScopePaths
                        capabilityMismatchAssessment = check
                    } else {
                        dispatchPrompt(trimmed, vaultScopePaths, skipCapabilityCheck = true)
                    }
                }
                return
            }
        }

        val currentBadge = when {
            liveAutoMode -> "Auto"
            liveLocalMode -> "On-Device"
            else -> liveCloudProviderName
        }
        val currentAssistantMode = when {
            liveAutoMode -> "Auto"
            liveLocalMode -> "On-Device Model"
            else -> liveCloudProviderName
        }
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val turnId = "turn-$nowMs-${messages.size}"
        val userMsgId = "$nowMs-u-${messages.size}"
        val agentMsgId = "${nowMs + 1}-a-${messages.size}"
        val willQueue = isThinking || queuedTurnCount > 0

        if (!confirmGovernanceOverride) {
            val userMsg = ChatMessage(
                id = userMsgId,
                sender = "user",
                text = trimmed,
                modeBadge = currentBadge,
                turnId = turnId,
                turnStatus = if (willQueue) TurnStatus.QUEUED else TurnStatus.ROUTING,
                queuePosition = if (willQueue) queuedTurnCount + 1 else 0
            )
            messages.add(userMsg)
            persistCurrentThreadMessages()
        }
        prompt = ""
        if (!willQueue) {
            if (liveLocalMode || liveAutoMode) {
                mascotController.onLocalSlmRouting()
            } else {
                mascotController.onCoordinatingWithModel(liveCloudProviderName.ifBlank { "Cloud AI" })
            }
            activeInferenceStepLabel = when {
                liveAutoMode -> "Routing request..."
                liveLocalMode -> "Preparing local context..."
                else -> "Reasoning ($liveCloudProviderName)..."
            }
            activeProcessNote = when {
                liveAutoMode -> "Choosing the best AI for your request..."
                liveLocalMode -> "Searching your Knowledge Vault & thinking privately..."
                else -> "Routing prompt via $liveCloudProviderName..."
            }
        }

        val targetSpaceId = normalizedSpaceId
        val targetSpaceName = activeSpaceName
        val targetThread = activeThread
        val pinnedSnapshot = pinnedVaultScopePaths.toList()
        val lane = ChatTurnCoordinator.resolveLane(currentAssistantMode, liveLocalMode, liveAutoMode)

        val request = ChatTurnRequest(
            turnId = turnId,
            spaceId = targetSpaceId,
            spaceName = targetSpaceName,
            sessionId = targetThread,
            userMsgId = userMsgId,
            agentMsgId = agentMsgId,
            rawPrompt = trimmed,
            wirePrompt = wirePrompt,
            assistantMode = currentAssistantMode,
            modeBadge = currentBadge,
            vaultScopePaths = vaultScopePaths,
            confirmGovernanceOverride = confirmGovernanceOverride,
            tier = ExecutionTier.INLINE_TURN,
            lane = lane
        )

        val executor = TurnExecutor { turn, sink ->
            val browserBeforeMs = toolSnapshot.browser.updatedAtMs
            val atRefPaths = resolveAtReferencesToVaultPaths(turn.rawPrompt)
            val baseScope = if (turn.vaultScopePaths.isNotEmpty()) turn.vaultScopePaths else pinnedSnapshot
            val effectiveVaultScope = (baseScope + atRefPaths).distinct()
            AeginBridge.setVaultSearchScope(effectiveVaultScope)
            var replyIsRetryable = false

            try {
                val reply = if (liveLocalMode || liveAutoMode) {
                    mascotController.onLocalSlmRouting()
                    val streamedText = StringBuilder()
                    val streamStartMs = Clock.System.now().toEpochMilliseconds()
                    var chunkCount = 0
                    AeginBridge.streamPrompt(
                        prompt = turn.wirePrompt,
                        sessionId = turn.sessionId,
                        prevSummary = null,
                        assistantMode = turn.assistantMode,
                        spaceId = turn.spaceId,
                        spaceName = turn.spaceName
                    ).collect { piece ->
                        chunkCount++
                        if (chunkCount == 1) {
                            sink.onStep("Streaming response...")
                        }
                        val elapsedSec = ((Clock.System.now().toEpochMilliseconds() - streamStartMs).coerceAtLeast(100L)) / 1000f
                        val tps = chunkCount / elapsedSec
                        mascotController.onStreamingResponse(tokensPerSecond = tps)
                        streamedText.append(piece)
                        sink.onStreamText(streamedText.toString(), tps)
                    }
                    if (streamedText.isNotEmpty()) {
                        val combined = streamedText.toString()
                        replyIsRetryable = AeginBridge.looksLikeConnectivityError(combined)
                        combined
                    } else {
                        sink.onStep("Reasoning...")
                        mascotController.onCoordinatingWithModel(liveCloudProviderName.ifBlank { "AI Model" })
                        val detailed = AeginBridge.askAgentInSpaceDetailed(
                            prompt = turn.wirePrompt,
                            spaceId = turn.spaceId,
                            spaceName = turn.spaceName,
                            sessionId = turn.sessionId,
                            prevSummary = null,
                            assistantMode = turn.assistantMode
                        )
                        replyIsRetryable = detailed.retryable
                        detailed.text
                    }
                } else {
                    mascotController.onCoordinatingWithModel(liveCloudProviderName.ifBlank { "Cloud AI" })
                    sink.onStep("Reasoning ($liveCloudProviderName)...")
                    val detailed = AeginBridge.askAgentInSpaceDetailed(
                        prompt = turn.wirePrompt,
                        spaceId = turn.spaceId,
                        spaceName = turn.spaceName,
                        sessionId = turn.sessionId,
                        prevSummary = null,
                        assistantMode = turn.assistantMode
                    )
                    replyIsRetryable = detailed.retryable
                    detailed.text
                }

                val effectiveReply = if (reply.isBlank()) {
                    replyIsRetryable = true
                    "No response was received from the AI model. Please check your Internet or Reveila Cluster connectivity and retry."
                } else {
                    reply
                }

                if (!confirmGovernanceOverride &&
                    effectiveReply.startsWith("Governance Policy Notice") &&
                    effectiveReply.contains("Would you like to continue anyway?", ignoreCase = true)
                ) {
                    TurnExecutionResult(
                        text = "",
                        retryable = false,
                        governanceConfirmationMessage = effectiveReply
                    )
                } else if (replyIsRetryable) {
                    TurnExecutionResult(
                        text = effectiveReply,
                        retryable = true
                    )
                } else {
                    val postSnap = try {
                        AeginBridge.getToolActivitySnapshot().also { toolSnapshot = it }
                    } catch (_: Exception) {
                        toolSnapshot
                    }
                    val liveBrowserAttachment = if (postSnap.browser.updatedAtMs > browserBeforeMs && postSnap.browser.url.isNotBlank()) {
                        ChatToolAttachment(
                            tool = "virtual_browser",
                            url = postSnap.browser.url,
                            title = postSnap.browser.title,
                            statusCode = postSnap.browser.statusCode,
                            lastAction = postSnap.browser.lastAction,
                            contentPreview = postSnap.browser.contentPreview,
                            rawHtml = postSnap.browser.rawHtml
                        )
                    } else {
                        null
                    }
                    TurnExecutionResult(
                        text = effectiveReply,
                        toolAttachment = liveBrowserAttachment,
                        retryable = false
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                var fallbackRetryable = true
                val fallback = if (liveLocalMode || liveAutoMode) {
                    try {
                        val detailed = AeginBridge.askAgentInSpaceDetailed(
                            prompt = turn.wirePrompt,
                            spaceId = turn.spaceId,
                            spaceName = turn.spaceName,
                            sessionId = turn.sessionId,
                            prevSummary = null,
                            assistantMode = turn.assistantMode
                        )
                        fallbackRetryable = detailed.retryable || detailed.text.isBlank()
                        detailed.text.ifBlank {
                            "No response was received from the AI model. Please check your Internet or Reveila Cluster connectivity and retry."
                        }
                    } catch (inner: Exception) {
                        "Connection error: ${inner.message ?: "Engine unavailable"}. Please check your Internet or Reveila Cluster connectivity and retry."
                    }
                } else {
                    "Connection error: ${e.message ?: "LLM request failed or timed out"}. Please check your Internet or Reveila Cluster connectivity and retry."
                }
                TurnExecutionResult(
                    text = fallback,
                    retryable = fallbackRetryable
                )
            } finally {
                AeginBridge.setVaultSearchScope(emptyList())
            }
        }

        ChatTurnCoordinator.Default.enqueue(
            request = request,
            executor = executor,
            onTurnFinished = { finalTurn ->
                scope.launch {
                    when (finalTurn.status) {
                        TurnStatus.COMPLETED -> {
                            activeProcessNote = "Ready • ${vaultStats.chunkCount} indexed sections"
                            mascotController.onHappySuccess()
                            delay(1800L)
                            if (!isThinking && mascotController.state.value.phase == com.reveila.aegin.ui.mascot.AeginMascotPhase.HAPPY_SUCCESS) {
                                mascotController.onIdle()
                            }
                        }
                        TurnStatus.FAILED_RETRYABLE -> {
                            mascotController.onError("Check connectivity & retry")
                            activeProcessNote = "Connection issue • Check connectivity and retry"
                        }
                        TurnStatus.PROMOTED_TO_TASK -> {
                            activeProcessNote = "Moved to Background Task • Check Tasks tab for progress"
                        }
                        else -> {}
                    }
                    try {
                        toolSnapshot = AeginBridge.getToolActivitySnapshot()
                    } catch (_: Exception) {
                    }
                    syncSpaceHistoryFromDb(targetSpaceId, targetSpaceName)
                    refreshRecentSpaces()
                }
            }
        )
    }

    fun refreshKnowledgeScopeList(forceRescan: Boolean) {
        scope.launch {
            isRefreshingScopeFiles = true
            try {
                if (forceRescan) {
                    AeginBridge.scanVault()
                }
                refreshVaultSummary()
                val docs = AeginBridge.listKnowledgeFiles()
                if (docs.isEmpty() && !forceRescan) {
                    AeginBridge.scanVault()
                    refreshVaultSummary()
                    knowledgeFilesList = AeginBridge.listKnowledgeFiles()
                } else {
                    knowledgeFilesList = docs
                }
            } catch (_: Exception) {
                knowledgeFilesList = emptyList()
            } finally {
                isRefreshingScopeFiles = false
            }
        }
    }

    fun openVaultScopeSelector(mode: String = "SUMMARIZE") {
        vaultScopeDialogMode = mode
        showSummarizeScopeDialog = true
        refreshKnowledgeScopeList(forceRescan = false)
    }

    fun dispatchKnowledgeShortcut(shortcutLabel: String, shortcutPrompt: String) {
        if (hasNoActiveModel) {
            dispatchPrompt(shortcutPrompt)
            return
        }
        scope.launch {
            refreshVaultSummary()
            if (vaultStats.documentCount <= 0) {
                messages.add(
                    ChatMessage(
                        id = Clock.System.now().toEpochMilliseconds().toString(),
                        sender = "user",
                        text = shortcutPrompt,
                        modeBadge = ""
                    )
                )
                messages.add(
                    ChatMessage(
                        id = (Clock.System.now().toEpochMilliseconds() + 1).toString(),
                        sender = "agent",
                        text = "No files are indexed in your Knowledge Vault ($vaultFolder) yet, so \"$shortcutLabel\" has nothing to scan.\n\nAdd supported files (.pdf, .docx, .txt, .md, .log, .csv, .json, .xml, .yaml, .html) to that folder, choose a folder in Menu → Settings, or paste your text directly in this chat.",
                        modeBadge = "Knowledge Vault"
                    )
                )
                persistCurrentThreadMessages()
                delay(50)
                if (messages.isNotEmpty()) {
                    listState.animateScrollToItem(messages.lastIndex)
                }
            } else {
                val effectivePrompt = if (pinnedVaultScopePaths.isNotEmpty() && pinnedVaultScopeLabels.isNotEmpty()) {
                    "$shortcutPrompt (Focus strictly on: ${pinnedVaultScopeLabels.joinToString(", ")}.)"
                } else {
                    shortcutPrompt
                }
                dispatchPrompt(effectivePrompt, vaultScopePaths = pinnedVaultScopePaths)
            }
        }
    }

    var engineReady by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        delay(120)
        try {
            AeginBridge.startService()
        } catch (_: Exception) {
        }
        engineReady = true

        val setupDone = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            AeginBridge.getStorageItem("reveila_setup_completed")
        }
        if (setupDone != "true") {
            try {
                AeginBridge.ensureVaultDirectory("Documents/Reveila")
                val stats = AeginBridge.getVaultStats()
                vaultStats = stats
            } catch (_: Exception) {
            }
        }
        refreshVaultSummary()
        refreshRecentSpaces()
        loadActiveMode()
        if (activeSelection == "NONE") {
            delay(800)
            loadActiveMode()
        }
        delay(600)

        // Background task telemetry loop (never locks up interactive Assistant chat)
        while (true) {
            try {
                val dashboard = AeginBridge.getTasksDashboard()
                val activeSandboxes = dashboard.tasks.filter {
                    it.status == "RUNNING" || it.status == "SUSPENDED"
                }
                inFlightTasks.clear()
                inFlightTasks.addAll(activeSandboxes)

                if (!initializedTaskEvents) {
                    dashboard.notifications.forEach { seenTaskEvents.add(it.eventId) }
                    initializedTaskEvents = true
                } else {
                    val newEvents = dashboard.notifications
                        .filter { !seenTaskEvents.contains(it.eventId) }
                        .sortedBy { it.timestamp }
                    for (evt in newEvents) {
                        seenTaskEvents.add(evt.eventId)
                        if (evt.status in listOf("COMPLETED", "WAITING_APPROVAL", "FAILED", "KILLED")) {
                            val statusIcon = when (evt.status) {
                                "COMPLETED" -> "✅"
                                "WAITING_APPROVAL" -> "⚠️"
                                "KILLED" -> "⏹"
                                else -> "❌"
                            }
                            val friendlyEvtStatus = AeginDisplayMapper.taskStatus(evt.status)
                            val cardText = buildString {
                                appendLine("$statusIcon Background Task $friendlyEvtStatus: ${evt.title}")
                                if (evt.summary.isNotBlank()) {
                                    append(evt.summary)
                                }
                            }.trim()
                            messages.add(
                                ChatMessage(
                                    id = evt.eventId,
                                    sender = "agent",
                                    text = cardText,
                                    modeBadge = "Task • $friendlyEvtStatus",
                                    toolAttachment = evt.toolAttachment
                                )
                            )
                            persistCurrentThreadMessages()
                        }
                    }
                }
            } catch (_: Exception) {
            }
            try {
                toolSnapshot = AeginBridge.getToolActivitySnapshot()
            } catch (_: Exception) {
            }
            try {
                pairedClusterStatus = AeginBridge.getPairedClusterStatus()
            } catch (_: Exception) {
            }
            val fastToolTick = isThinking ||
                toolSnapshot.waitingForUserInput ||
                toolSnapshot.terminal.status == "RUNNING" ||
                toolSnapshot.downloads.items.any { it.status == "DOWNLOADING" }
            delay(
                when {
                    isThinking -> 450L
                    fastToolTick -> 750L
                    inFlightTasks.isNotEmpty() -> 1000L
                    else -> 2400L
                }
            )
        }
    }

    var hydratedSpaceId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(engineReady, normalizedSpaceId) {
        val cached = threadMessagesMap[normalizedSpaceId]
        if (cached != null) {
            syncThreadMessages(normalizedSpaceId)
        } else {
            val initMsg = buildMainGreetingMessage()
            threadMessagesMap[normalizedSpaceId] = listOf(initMsg)
            syncThreadMessages(normalizedSpaceId)
        }

        if (!engineReady) return@LaunchedEffect
        try {
            syncSpaceHistoryFromDb(normalizedSpaceId, activeSpaceName, scrollToBottomOnLoad = true)
        } finally {
            hydratedSpaceId = normalizedSpaceId
            refreshRecentSpaces()
        }

        // Live-sync active space & space pills so background channels (e.g. Email) appear automatically
        while (true) {
            delay(4000L)
            if (!isThinking) {
                syncSpaceHistoryFromDb(normalizedSpaceId, activeSpaceName, scrollToBottomOnLoad = false)
                refreshRecentSpaces()
            }
        }
    }

    // Standard auto-scroll to the newest item (prompt, "Querying model..." indicator, tool cards, or reply) across all chat spaces
    LaunchedEffect(
        normalizedSpaceId,
        messages.size,
        messages.lastOrNull()?.id,
        messages.lastOrNull()?.text?.length,
        isThinking,
        toolSnapshot.browser.isVisible,
        toolSnapshot.terminal.isVisible,
        toolSnapshot.downloads.isVisible
    ) {
        if (messages.isEmpty() && !isThinking) return@LaunchedEffect
        // Let LazyColumn commit the newly composed items (including thinking_indicator + chat_bottom_anchor)
        delay(30L)
        val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        if (lastIdx > 0) {
            listState.animateScrollToItem(lastIdx)
        }
    }

    LaunchedEffect(activeSelection, cloudProviderName) {
        refreshMainGreetingCard()
    }

    LaunchedEffect(isStatusExpanded) {
        if (!isStatusExpanded) {
            clusterToggleRequested = false
        }
    }

    LaunchedEffect(hydratedSpaceId, initialPrompt) {
        if (hydratedSpaceId != normalizedSpaceId) return@LaunchedEffect
        val toRun = if (!initialPrompt.isNullOrBlank()) {
            onConsumedInitialPrompt()
            initialPrompt
        } else {
            null
        }
        if (!toRun.isNullOrBlank()) {
            dispatchPrompt(toRun)
        }
    }

    LaunchedEffect(sharedDraftText) {
        val incoming = sharedDraftText?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val merged = if (prompt.isBlank()) incoming else "${prompt.trimEnd()}\n\n$incoming"
        prompt = merged
        promptSelection = TextRange(merged.length)
        onConsumedSharedDraft()
        try {
            composerFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .imePadding()
    ) {
        // ─────────────────────────────────────────────────────────────────────
        // 1. TOP HEADER: MODEL PILL (LEFT) • CENTERED ROBOT DOG • TOOLS (RIGHT)
        // ─────────────────────────────────────────────────────────────────────
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(theme.headerBg)
                .drawBehind {
                    if (!theme.isDark) {
                        val center = Offset(size.width * 0.50f, size.height * 0.44f)
                        val glowRadius = (size.height * 1.45f).coerceAtLeast(size.width * 0.24f)
                        drawRect(
                            brush = Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.00f to Color(0xFFF6FAFF).copy(alpha = 0.78f),
                                    0.42f to Color(0xFFEAF3FC).copy(alpha = 0.44f),
                                    0.76f to Color(0xFFE0ECF8).copy(alpha = 0.14f),
                                    1.00f to Color.Transparent
                                ),
                                center = center,
                                radius = glowRadius
                            )
                        )
                    }
                }
        ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (isStatusExpanded) isStatusExpanded = false
                    if (isMenuExpanded) isMenuExpanded = false
                }
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 0.dp)
        ) {
            val isWideDesktop = maxWidth >= 600.dp
            val isFloatingClassicDog = mascotState.species == com.reveila.aegin.ui.mascot.AeginCompanionSpecies.CLASSIC_DOG
            val headerMascotSize = when {
                isFloatingClassicDog && isWideDesktop -> 88.dp
                isFloatingClassicDog -> 74.dp
                isWideDesktop -> 64.dp
                else -> 50.dp
            }
            val isLeadNode = pairedClusterStatus.mode == "DESKTOP_LEAD" || pairedClusterStatus.isServerRunning
            val isClusterMember = !isLeadNode && pairedClusterStatus.mode == "MOBILE_PAIRED"
            val isClusterHealthy = when {
                isLeadNode -> pairedClusterStatus.isServerRunning && !hasNoActiveModel
                isClusterMember -> pairedClusterStatus.leaderReachable && !hasNoActiveModel
                else -> !hasNoActiveModel
            }
            val pillIndicatorColor = when {
                hasNoActiveModel -> theme.warning
                isAutoMode -> theme.success
                isLocalMode -> theme.primary
                isClusterMode -> theme.accent
                isCloudMode && cloudProviderIsSelfHosted -> theme.success
                isCloudMode -> theme.cyan
                else -> theme.warning
            }
            val pillBorderColor = when {
                isStatusExpanded -> theme.primary
                !isClusterHealthy -> theme.warning.copy(alpha = 0.65f)
                isLeadNode || isClusterMember -> theme.success.copy(alpha = 0.55f)
                else -> theme.glassBorder
            }
            val maxPillChars = if (isWideDesktop) 18 else 13
            val rawPillLabel = when {
                isAutoMode -> "Auto"
                isLocalMode -> "On-Device"
                isClusterMode -> "Cluster"
                isCloudMode -> cloudProviderName.ifBlank { externalModeTitle }
                else -> "No AI Model"
            }
            val cappedPillLabel = if (rawPillLabel.length > maxPillChars) {
                rawPillLabel.take(maxPillChars - 1).trimEnd() + "…"
            } else {
                rawPillLabel
            }

            // Very Left: Unified AI Model Selector Pill (icon + capped model name)
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .widthIn(max = if (isWideDesktop) 168.dp else 136.dp)
                    .clip(CircleShape)
                    .background(theme.card)
                    .border(
                        width = 1.dp,
                        color = pillBorderColor,
                        shape = CircleShape
                    )
                    .clickable {
                        isMenuExpanded = false
                        val opening = !isStatusExpanded
                        isStatusExpanded = opening
                        if (opening) {
                            scope.launch { loadActiveMode(preserveCurrentSelection = true) }
                        }
                    }
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val pillIcon: AeginIconType? = when {
                    hasNoActiveModel -> null
                    isAutoMode -> AeginIconType.BOLT
                    isLocalMode -> AeginIconType.DEVICE
                    isClusterMode -> AeginIconType.CLUSTER
                    isCloudMode && cloudProviderIsSelfHosted -> AeginIconType.SELF_HOSTED
                    isCloudMode -> AeginIconType.CLOUD
                    else -> null
                }
                if (pillIcon != null) {
                    AeginVectorIcon(
                        type = pillIcon,
                        tint = pillIndicatorColor,
                        size = 13.dp,
                        strokeWidth = 1.6.dp
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(pillIndicatorColor)
                    )
                }
                Text(
                    text = cappedPillLabel,
                    color = when {
                        hasNoActiveModel -> theme.subText
                        (isLeadNode || isClusterMember) && !isClusterHealthy -> theme.warning
                        else -> theme.text
                    },
                    style = TextStyle(
                        fontSize = 11.sp,
                        lineHeight = 11.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                            alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                            trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
                        )
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = if (isStatusExpanded) "▴" else "▾",
                    color = theme.subText,
                    fontSize = 10.sp
                )
            }

        // Center Top: App Icon / Mascot (non-clickable brand centerpiece)
            val isMascotBusyNow = isThinking ||
                (toolSnapshot.inference.active && toolSnapshot.inference.label.isNotBlank()) ||
                inFlightTasks.any { it.status == "RUNNING" }
            val effectiveMascotState = if (isMascotBusyNow && !mascotState.isBusy) {
                mascotState.copy(
                    phase = if (isLocalMode) com.reveila.aegin.ui.mascot.AeginMascotPhase.ROUTING_LOCAL
                    else com.reveila.aegin.ui.mascot.AeginMascotPhase.COORDINATING_CLOUD,
                    statusLabel = activeInferenceStepLabel.ifBlank { "Working..." }
                )
            } else {
                mascotState
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .zIndex(10f)
            ) {
                AeginRobotDogMascot(
                    state = effectiveMascotState,
                    mode = if (isWideDesktop) AeginMascotMode.COMPANION else AeginMascotMode.SMALL_BADGE,
                    size = headerMascotSize,
                    showTelemetryEffects = true,
                    floatingPopOut = true,
                    isEnterpriseEdition = appEdition.equals("enterprise", ignoreCase = true)
                )
            }

            // Right Controls: "+ New Chat" (Desktop & Mobile) + Theme Toggle & Menu (Compact/Mobile only)
            Row(
                modifier = Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val startFreshChat = {
                    isStatusExpanded = false
                    isMenuExpanded = false
                    newChatSpaceNameInput = ""
                    showNewChatSpaceDialog = true
                }

                if (windowSizeClass.hasPersistentNavChrome) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable(enabled = !isThinking) { resetActiveSpaceContext() }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "↺",
                            color = if (isThinking) theme.subText else theme.cyan,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = "Reset Context",
                            color = if (isThinking) theme.subText else theme.text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable { startFreshChat() }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "+",
                            color = theme.primary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = "New Chat",
                            color = theme.text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    // Compact/Mobile: "+" New Chat icon button + Theme Toggle + Sandwich Menu
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable { startFreshChat() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "+",
                            color = theme.primary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Theme Toggle Button
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .clickable {
                                isStatusExpanded = false
                                isMenuExpanded = false
                                onToggleTheme()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(
                            type = if (theme.isDark) AeginIconType.SUN else AeginIconType.MOON,
                            tint = theme.text,
                            size = 18.dp,
                            strokeWidth = 1.65.dp
                        )
                    }

                    // Sandwich Menu Button
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isMenuExpanded) theme.cyan.copy(alpha = 0.16f) else theme.card)
                            .border(
                                width = 1.dp,
                                color = if (isMenuExpanded) theme.cyan else theme.glassBorder,
                                shape = CircleShape
                            )
                            .clickable {
                                isStatusExpanded = false
                                isMenuExpanded = !isMenuExpanded
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.MENU,
                            tint = if (isMenuExpanded) theme.cyan else theme.text,
                            size = 16.dp
                        )
                    }
                }
            }
        }

        // Tight status / "Powered by Reveila" line seated directly under the centered icon,
        // above the header section's bottom divider line.
        val backendInferenceStep = toolSnapshot.inference
            .takeIf { it.active && it.label.isNotBlank() }
            ?.label
        val runningTaskStep = inFlightTasks
            .firstOrNull { it.status == "RUNNING" && it.currentStep.isNotBlank() }
            ?.let { AeginDisplayMapper.taskStep(it.currentStep, isSuspended = false) }
        // Sync companion greeting when user changes companion species in Settings
        LaunchedEffect(mascotState.species) {
            refreshMainGreetingCard()
        }

        // Sync expressive Forging / Self-Healing states from live inference step label
        LaunchedEffect(backendInferenceStep) {
            val step = backendInferenceStep?.lowercase().orEmpty()
            when {
                step.contains("forge") || step.contains("compil") ->
                    mascotController.onForgingPlugin(backendInferenceStep ?: "Forging plugin...")
                step.contains("heal") || step.contains("patch") || step.contains("diagnos") ->
                    mascotController.onSelfHealing(backendInferenceStep ?: "Guarding & healing...")
            }
        }

        val isPillActive = isThinking || backendInferenceStep != null || runningTaskStep != null
        val overlayPillText = when {
            backendInferenceStep != null -> backendInferenceStep
            isThinking && activeInferenceStepLabel.isNotBlank() -> activeInferenceStepLabel
            isThinking -> "Reasoning..."
            runningTaskStep != null -> runningTaskStep
            else -> "Powered by Reveila"
        }
        val glowColor = if (isLocalMode) theme.primary else theme.cyan
        val letterColor = if (theme.isDark) Color.White else Color(0xFF0B1220)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 0.dp, bottom = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 276.dp)
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = isPillActive to overlayPillText,
                    transitionSpec = {
                        fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(140))
                    },
                    label = "reveila_status_strip_pill"
                ) { (active, labelText) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (active) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(9.dp),
                                strokeWidth = 1.4.dp,
                                color = glowColor
                            )
                        }
                        Text(
                            text = labelText,
                            color = letterColor,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                            letterSpacing = if (active) 0.15.sp else 0.35.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(theme.border)
        )
        } // end Top Header Column

        // Body container allowing outside taps anywhere below the pill to dismiss the mode drawer
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {

        // ─────────────────────────────────────────────────────────────────────
        // 3.5. NON-BLOCKING LIVE BACKGROUND TASK SANDBOX BANNER
        // ─────────────────────────────────────────────────────────────────────
        AnimatedVisibility(
            visible = inFlightTasks.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                inFlightTasks.forEach { bgTask ->
                    val isRunning = bgTask.status == "RUNNING"
                    val accent = if (isRunning) theme.cyan else theme.warning
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(accent.copy(alpha = 0.12f))
                            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                            .clickable { onNavigateToTasks(null) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = theme.cyan
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(theme.warning)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${bgTask.title} • ${AeginDisplayMapper.taskStatus(bgTask.status)}",
                                    color = theme.text,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = AeginDisplayMapper.taskStep(bgTask.currentStep, isSuspended = !isRunning),
                                    color = theme.subText,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (isRunning) theme.warning.copy(alpha = 0.2f)
                                        else theme.success.copy(alpha = 0.2f)
                                    )
                                    .border(1.dp, if (isRunning) theme.warning else theme.success, CircleShape)
                                    .clickable {
                                        scope.launch {
                                            if (isRunning) {
                                                AeginBridge.pauseTask(bgTask.taskId)
                                            } else {
                                                AeginBridge.resumeTask(bgTask.taskId)
                                            }
                                            val refreshed = AeginBridge.getTasksDashboard()
                                            inFlightTasks.clear()
                                            inFlightTasks.addAll(
                                                refreshed.tasks.filter { it.status == "RUNNING" || it.status == "SUSPENDED" }
                                            )
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                AeginIconLabel(
                                    icon = if (isRunning) AeginIconType.PAUSE else AeginIconType.PLAY,
                                    text = if (isRunning) "Pause" else "Resume",
                                    tint = if (isRunning) theme.warning else theme.success,
                                    iconSize = 11.dp,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    spacing = 4.dp
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(theme.danger.copy(alpha = 0.2f))
                                    .border(1.dp, theme.danger, CircleShape)
                                    .clickable {
                                        scope.launch {
                                            AeginBridge.killTask(bgTask.taskId)
                                            val refreshed = AeginBridge.getTasksDashboard()
                                            inFlightTasks.clear()
                                            inFlightTasks.addAll(
                                                refreshed.tasks.filter { it.status == "RUNNING" || it.status == "SUSPENDED" }
                                            )
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                AeginIconLabel(
                                    icon = AeginIconType.STOP,
                                    text = "Stop",
                                    tint = theme.danger,
                                    iconSize = 11.dp,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    spacing = 4.dp
                                )
                            }
                        }
                    }
                }
            }
        }

        // ─────────────────────────────────────────────────────────────────────
        // 3.55. ACTIVE MULTI-STEP WORKFLOW CHECKLIST
        // ─────────────────────────────────────────────────────────────────────
        ActiveWorkflowChecklistBanner(
            workflow = toolSnapshot.workflow,
            onCancelWorkflow = {
                scope.launch {
                    toolSnapshot = AeginBridge.cancelActiveWorkflow(spaceId = normalizedSpaceId)
                }
            }
        )

        // ─────────────────────────────────────────────────────────────────────
        // 3.6. HIGH-VISIBILITY WAITING FOR USER INPUT / AUTHORIZATION BANNER
        // ─────────────────────────────────────────────────────────────────────
        WaitingForUserBanner(
            snapshot = toolSnapshot,
            isBusy = isAuthorizingTool || isThinking,
            onAuthorizeDecision = { reqId, decision, user, pass, sKey, sVal, editedScript ->
                if (!isAuthorizingTool) {
                    isAuthorizingTool = true
                    scope.launch {
                        try {
                            val res = AeginBridge.resolvePendingToolAuthorization(
                                requestId = reqId,
                                decision = decision,
                                username = user,
                                password = pass,
                                secretKey = sKey,
                                secretValue = sVal,
                                editedScript = editedScript
                            )
                            toolSnapshot = AeginBridge.getToolActivitySnapshot()
                            if (res.answer.isNotBlank()) {
                                messages.add(
                                    ChatMessage(
                                        id = "auth-res-${Clock.System.now().toEpochMilliseconds()}",
                                        sender = "agent",
                                        text = res.answer,
                                        modeBadge = if (decision == "DENY") "Denied" else "Tool Result"
                                    )
                                )
                                persistCurrentThreadMessages()
                            }
                            syncSpaceHistoryFromDb(normalizedSpaceId, activeSpaceName)
                        } finally {
                            isAuthorizingTool = false
                        }
                    }
                }
            },
            onOpenBrowserWindow = {
                activeLargeWindow = ActiveLargeToolWindow.BROWSER
                scope.launch {
                    toolSnapshot = if (toolSnapshot.browser.waitingForUser) {
                        AeginBridge.browserUserAction("takeover")
                    } else {
                        AeginBridge.getToolActivitySnapshot()
                    }
                }
            },
            onOpenTerminalWindow = { activeLargeWindow = ActiveLargeToolWindow.TERMINAL }
        )

        // ─────────────────────────────────────────────────────────────────────
        // 4. CONVERSATION STREAM + MUSE-INSPIRED HERO EMPTY STATE
        // ─────────────────────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 820.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                val isUser = msg.sender == "user"
                val isSystem = msg.sender == "system"
                val isSummary = msg.sender == "summary"
                val isContextReset = msg.sender == "context_reset"

                if (isContextReset) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(1.dp)
                                .background(theme.cyan.copy(alpha = 0.35f))
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.cyan.copy(alpha = 0.12f))
                                .border(1.dp, theme.cyan.copy(alpha = 0.35f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = msg.text.ifBlank { "Context Reset • AI starts fresh from here" },
                                color = theme.cyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(1.dp)
                                .background(theme.cyan.copy(alpha = 0.35f))
                        )
                    }
                } else if (isSummary) {
                    // Collapsible Earlier Conversation Summary Banner (collapsed by default)
                    var summaryExpanded by remember(msg.id) { mutableStateOf(false) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(theme.cardAlt.copy(alpha = 0.72f))
                            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                            .clickable { summaryExpanded = !summaryExpanded }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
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
                                    type = AeginIconType.SPARKLES,
                                    tint = theme.cyan,
                                    size = 13.dp
                                )
                                Text(
                                    text = "Earlier Conversation Summary",
                                    color = theme.cyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Text(
                                text = if (summaryExpanded) "▾" else "▸",
                                color = theme.subText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (summaryExpanded) {
                            FormattedChatText(
                                text = msg.text,
                                baseColor = theme.subText,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                onOpenUrl = { clickedUrl ->
                                    activeLargeWindow = ActiveLargeToolWindow.BROWSER
                                    scope.launch {
                                        toolSnapshot = AeginBridge.browserUserAction("navigate", url = clickedUrl)
                                    }
                                }
                            )
                        }
                    }
                } else if (isUser) {
                    // User Message Bubble (Right-aligned, asymmetric Muse pill)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier.widthIn(max = 310.dp)
                        ) {
                            val userBubbleShape = RoundedCornerShape(
                                topStart = 22.dp,
                                topEnd = 22.dp,
                                bottomStart = 22.dp,
                                bottomEnd = 6.dp
                            )
                            val userBubbleAccent = if (isLocalMode) theme.primary else theme.cyan
                            val userBubbleBrush = Brush.linearGradient(
                                colors = if (theme.isDark) {
                                    listOf(
                                        lerp(theme.cardAlt, userBubbleAccent, 0.34f),
                                        lerp(theme.card, userBubbleAccent, 0.24f)
                                    )
                                } else {
                                    listOf(
                                        lerp(theme.cardAlt, userBubbleAccent, 0.18f),
                                        lerp(theme.card, userBubbleAccent, 0.12f)
                                    )
                                }
                            )
                            Box(
                                modifier = Modifier
                                    .clip(userBubbleShape)
                                    .background(userBubbleBrush)
                                    .border(
                                        1.dp,
                                        userBubbleAccent.copy(alpha = if (theme.isDark) 0.42f else 0.34f),
                                        userBubbleShape
                                    )
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = msg.text,
                                        color = theme.text,
                                        fontSize = 15.sp,
                                        lineHeight = 21.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                            if (msg.turnStatus == TurnStatus.QUEUED && msg.turnId != null) {
                                Row(
                                    modifier = Modifier.padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(theme.card)
                                            .border(1.dp, theme.glassBorder, CircleShape)
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = if (msg.queuePosition > 0) "Queued #${msg.queuePosition}" else "Queued",
                                            color = theme.subText,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(theme.cyan.copy(alpha = 0.14f))
                                            .border(1.dp, theme.cyan.copy(alpha = 0.45f), CircleShape)
                                            .clickable { promoteTurnToTask(msg.turnId) }
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "↗ Task",
                                            color = theme.cyan,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(theme.danger.copy(alpha = 0.14f))
                                            .border(1.dp, theme.danger.copy(alpha = 0.45f), CircleShape)
                                            .clickable { cancelQueuedTurn(msg.turnId) }
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "×",
                                            color = theme.danger,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            } else if (msg.turnStatus == TurnStatus.CANCELLED) {
                                Text(
                                    text = "Cancelled",
                                    color = theme.subText,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(top = 3.dp, end = 4.dp)
                                )
                            }
                        }
                    }
                } else {
                    // Full-width Assistant / System Message Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                if (isSystem) theme.danger.copy(alpha = 0.12f) else theme.card
                            )
                            .border(
                                width = 1.dp,
                                color = if (isSystem) theme.danger.copy(alpha = 0.4f) else theme.glassBorder,
                                shape = RoundedCornerShape(18.dp)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (isSystem) "System Alert" else "Aegin",
                                        color = if (isSystem) theme.danger else theme.text,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    val badgeLabel = msg.modeBadge.trim()
                                    if (badgeLabel.isNotEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(
                                                    when {
                                                        isAutoMode -> theme.success.copy(alpha = 0.14f)
                                                        isLocalMode -> theme.primary.copy(alpha = 0.14f)
                                                        else -> theme.cyan.copy(alpha = 0.14f)
                                                    }
                                                )
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = badgeLabel,
                                                color = when {
                                                    isAutoMode -> theme.success
                                                    isLocalMode -> theme.primary
                                                    else -> theme.cyan
                                                },
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }

                            FormattedChatText(
                                text = msg.text,
                                baseColor = theme.text,
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                onOpenUrl = { clickedUrl ->
                                    activeLargeWindow = ActiveLargeToolWindow.BROWSER
                                    scope.launch {
                                        toolSnapshot = AeginBridge.browserUserAction("navigate", url = clickedUrl)
                                    }
                                }
                            )

                            val browserAttachment = msg.toolAttachment?.takeIf {
                                it.tool.equals("virtual_browser", ignoreCase = true) &&
                                    (it.url.isNotBlank() || it.rawHtml.isNotBlank())
                            }
                            if (browserAttachment != null) {
                                val openAttachedBrowser: () -> Unit = {
                                    activeLargeWindow = ActiveLargeToolWindow.BROWSER
                                    scope.launch {
                                        toolSnapshot = if (browserAttachment.rawHtml.isNotBlank()) {
                                            AeginBridge.browserUserAction(
                                                action = "sync_webview",
                                                url = browserAttachment.url,
                                                rawHtml = browserAttachment.rawHtml
                                            )
                                        } else {
                                            AeginBridge.browserUserAction(
                                                action = "navigate",
                                                url = browserAttachment.url
                                            )
                                        }
                                    }
                                }
                                // Avoid duplicating the same news/web list in two formats when the text answer
                                // already summarizes the content: show a compact source pill instead of a full preview card.
                                val isRedundantFeedOrSummaryPreview = msg.text.trim().length >= 80 &&
                                    !browserAttachment.rawHtml.contains("<!-- reveila-mermaid-html -->", ignoreCase = true)
                                if (isRedundantFeedOrSummaryPreview) {
                                    val sourceLabel = browserAttachment.title
                                        .ifBlank { browserAttachment.url.removePrefix("https://").removePrefix("http://").substringBefore("/") }
                                        .ifBlank { "Web Source" }
                                        .take(36)
                                    AeginPillButton(
                                        text = "Source: $sourceLabel • Open",
                                        leadingIcon = AeginIconType.CLOUD,
                                        onClick = openAttachedBrowser
                                    )
                                } else {
                                    MiniBrowserCard(
                                        state = browserAttachment.toBrowserLiveState(),
                                        onClick = openAttachedBrowser
                                    )
                                }
                            }

                            if (msg.promotedTaskId != null) {
                                AeginPillButton(
                                    text = "View Background Task →",
                                    leadingIcon = AeginIconType.CLOUD,
                                    onClick = { onNavigateToTasks(null) }
                                )
                            }

                            if (!msg.id.startsWith("init-") && !isThinking && msg.text.isNotBlank()) {
                                val clipboardManager = LocalClipboardManager.current
                                var copiedRecently by remember(msg.id) { mutableStateOf(false) }
                                LaunchedEffect(copiedRecently) {
                                    if (copiedRecently) {
                                        delay(1800)
                                        copiedRecently = false
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (msg.isRetryableError && !msg.retryPrompt.isNullOrBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(theme.primary.copy(alpha = 0.16f))
                                                .border(
                                                    width = 1.dp,
                                                    color = theme.primary.copy(alpha = 0.55f),
                                                    shape = CircleShape
                                                )
                                                .clickable {
                                                    dispatchPrompt(msg.retryPrompt)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = "↻ Retry",
                                                color = theme.primary,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(theme.inputBg)
                                            .border(
                                                width = 1.dp,
                                                color = if (copiedRecently) theme.success.copy(alpha = 0.5f) else theme.glassBorder,
                                                shape = CircleShape
                                            )
                                            .clickable {
                                                clipboardManager.setText(AnnotatedString(msg.text))
                                                copiedRecently = true
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        AeginIconLabel(
                                            icon = if (copiedRecently) AeginIconType.CHECK else AeginIconType.COPY,
                                            text = if (copiedRecently) "Copied" else "Copy",
                                            tint = if (copiedRecently) theme.success else theme.subText,
                                            iconSize = 12.dp,
                                            strokeWidth = 1.5.dp,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            spacing = 5.dp
                                        )
                                    }
                                    if (PlatformVoiceController.isTtsSupported) {
                                        val isThisSpeaking = speakingMessageId == msg.id
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(theme.inputBg)
                                                .border(
                                                    width = 1.dp,
                                                    color = if (isThisSpeaking) theme.cyan.copy(alpha = 0.7f) else theme.glassBorder,
                                                    shape = CircleShape
                                                )
                                                .clickable {
                                                    if (isThisSpeaking) {
                                                        PlatformVoiceController.stopSpeaking()
                                                        speakingMessageId = null
                                                    } else {
                                                        speakingMessageId = msg.id
                                                        PlatformVoiceController.speak(msg.text) {
                                                            if (speakingMessageId == msg.id) {
                                                                speakingMessageId = null
                                                            }
                                                        }
                                                    }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            val listenTint = if (isThisSpeaking) theme.cyan else theme.subText
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                AeginVectorIcon(
                                                    type = if (isThisSpeaking) AeginIconType.STOP else AeginIconType.SPEAKER,
                                                    tint = listenTint,
                                                    size = 12.dp,
                                                    strokeWidth = 1.5.dp
                                                )
                                                Text(
                                                    text = if (isThisSpeaking) "Stop" else "Listen",
                                                    color = listenTint,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                    }
                }
            }

            if (toolSnapshot.browser.isVisible || toolSnapshot.terminal.isVisible || toolSnapshot.downloads.items.isNotEmpty() || toolSnapshot.downloads.isVisible) {
                val lastHasSameBrowserCard = messages.lastOrNull()?.toolAttachment?.let { att ->
                    att.tool.equals("virtual_browser", ignoreCase = true) &&
                        att.url.isNotBlank() &&
                        att.url.equals(toolSnapshot.browser.url, ignoreCase = true)
                } == true
                item(key = "live_tool_mini_cards") {
                    LiveToolMiniCardsPanel(
                        snapshot = toolSnapshot,
                        isLocalMode = isLocalMode,
                        suppressBrowserCard = lastHasSameBrowserCard,
                        onOpenWindow = { win -> activeLargeWindow = win }
                    )
                }
            }

            if (activeTurn != null) {
                val offerBackground = ChatTurnCoordinator.shouldOfferBackgroundPromotion(activeTurn, activeTickNowMs)
                val thinkingLabel = activeTurn.stepLabel.takeIf { it.isNotBlank() }
                    ?: if (isLocalMode) "Thinking privately on your device..." else "Querying $cloudProviderName..."
                item(key = "thinking_indicator") {
                    Row(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .clip(CircleShape)
                            .background(theme.card)
                            .border(1.dp, theme.glassBorder, CircleShape)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = if (isLocalMode) theme.primary else theme.cyan
                        )
                        Text(
                            text = if (queuedTurnCount > 0) "$thinkingLabel • $queuedTurnCount queued" else thinkingLabel,
                            color = theme.subText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        if (offerBackground) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(theme.cyan.copy(alpha = 0.16f))
                                    .border(1.dp, theme.cyan.copy(alpha = 0.55f), CircleShape)
                                    .clickable { promoteTurnToTask(activeTurn.turnId) }
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "↗ Background",
                                    color = theme.cyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.danger.copy(alpha = 0.16f))
                                .border(1.dp, theme.danger.copy(alpha = 0.55f), CircleShape)
                                .clickable { cancelActivePrompt() }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "■ Stop",
                                color = theme.danger,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (!isThinking && messages.isNotEmpty() && messages.lastOrNull()?.sender != "context_reset") {
                item(key = "inline_reset_context_action") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.card.copy(alpha = 0.88f))
                                .border(1.dp, theme.glassBorder, CircleShape)
                                .clickable { resetActiveSpaceContext() }
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "↺",
                                color = theme.cyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Black
                            )
                            Text(
                                text = "Reset Context",
                                color = theme.subText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            item(key = "chat_bottom_anchor") {
                Spacer(modifier = Modifier.height(2.dp))
            }
        }

        } // end centered conversation stream Box

        // ─────────────────────────────────────────────────────────────────────
        // 5. QUICK SUGGESTION CHIPS + FLOATING PILL COMPOSER + RECENT SPACES STRIP
        // ─────────────────────────────────────────────────────────────────────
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
                pillsEnabled = !isThinking && !hasNoActiveModel,
                pinnedFolderCount = pinnedVaultScopePaths.size,
                onOpenFolderPin = { openVaultScopeSelector("PIN") },
                onDispatchShortcut = { key, shortcutPrompt -> dispatchKnowledgeShortcut(key, shortcutPrompt) }
            )

            // Floating Pill Composer Bar (extracted to keep HomeScreen DEX register count well below ART limits)
            if (!voiceStatusBanner.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isVoiceListening) {
                        val barFactors = listOf(0.45f, 0.8f, 1.0f, 0.75f, 0.5f)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.height(16.dp)
                        ) {
                            barFactors.forEach { factor ->
                                val hDp = (4f + (voiceRmsLevel.coerceIn(0f, 1f) * factor * 12f)).dp
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(hDp)
                                        .clip(CircleShape)
                                        .background(if (voiceRmsLevel > 0.03f) theme.cyan else theme.danger.copy(alpha = 0.75f))
                                )
                            }
                        }
                    }
                    Text(
                        text = voiceStatusBanner.orEmpty(),
                        color = if (isVoiceListening) theme.danger else theme.cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (!isVoiceListening && !isVoiceTranscribing) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.cardAlt)
                                .border(1.dp, theme.glassBorder, CircleShape)
                                .clickable { voiceStatusBanner = null }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "Dismiss",
                                color = theme.text,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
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
                dispatchPrompt(finalPrompt, vaultScopePaths = (pinnedVaultScopePaths + extraScopes).distinct())
            }

            HomeFloatingComposerBar(
                prompt = prompt,
                promptSelection = promptSelection,
                focusRequester = composerFocusRequester,
                attachedFiles = attachedDraftFiles.toList(),
                onRemoveAttachedFile = { pathToRemove ->
                    attachedDraftFiles.removeAll { it.second == pathToRemove }
                },
                onPromptFieldChange = { newText, newSelection ->
                    prompt = newText
                    promptSelection = newSelection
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
                onToggleVoice = { toggleVoiceInput(onAutoSend = { commitAndSendDraft(it) }) },
                onToggleQuickMode = { toggleQuickMode() },
                onOpenAttachVaultRef = { openVaultScopeSelector("ATTACH_REF") },
                onAttachDeviceFile = {
                    scope.launch {
                        val beforeIds = AeginBridge.listKnowledgeFiles().map { it.id }.toSet()
                        val res = AeginBridge.importFilesToVault()
                        if (res.importedCount > 0) {
                            refreshVaultSummary()
                            val afterFiles = AeginBridge.listKnowledgeFiles()
                            val newlyAdded = afterFiles.filter { it.id !in beforeIds }
                            if (newlyAdded.isNotEmpty()) {
                                newlyAdded.forEach { f ->
                                    val displayName = f.title.ifBlank { f.relativePath.replace('\\', '/').substringAfterLast('/') }
                                    val refPath = f.relativePath.ifBlank { displayName }
                                    if (attachedDraftFiles.none { it.second == refPath }) {
                                        attachedDraftFiles.add(displayName to refPath)
                                    }
                                }
                            } else if (res.targetPath.isNotBlank()) {
                                val fallbackName = res.targetPath.replace('\\', '/').substringAfterLast('/')
                                if (attachedDraftFiles.none { it.second == res.targetPath }) {
                                    attachedDraftFiles.add(fallbackName to res.targetPath)
                                }
                            }
                            voiceStatusBanner = "Attached ${res.importedCount} file(s) from device."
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
                    } else {
                        commitAndSendDraft(prompt)
                    }
                },
                onStop = { cancelActivePrompt() }
            )

            Text(
                text = "Tip: Tap + or type @file to reference Vault docs • Type /help for commands",
                color = theme.subText.copy(alpha = 0.78f),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            // Compact Horizontal Strip: 3 Most Recent Spaces + "•••" (All Spaces)
            val recentSpaces = remember(allPersistedSpaces.toList(), normalizedSpaceId, activeSpaceName) {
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
                val reservedForOverflowAndGaps = 46.dp + (8.dp * spaceCount)
                val perPillMaxWidth = ((maxWidth - reservedForOverflowAndGaps) / spaceCount)
                    .coerceIn(72.dp, if (maxWidth >= 500.dp) 148.dp else 124.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .horizontalScroll(rememberScrollState()),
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
                                        isStatusExpanded = false
                                        isMenuExpanded = false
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
                                    text = spaceItem.spaceName,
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
                                isStatusExpanded = false
                                isMenuExpanded = false
                                onNavigateToSpaces()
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
        } // end Section 5 inner Column
        } // end Section 5 dock container Column
        } // end inner content Column

            if (isStatusExpanded || isMenuExpanded) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            isStatusExpanded = false
                            isMenuExpanded = false
                        }
                )
            }

            // Floating Mode Selection Card (closes when tapping outside or selecting a mode)
            androidx.compose.animation.AnimatedVisibility(
                visible = isStatusExpanded,
                modifier = Modifier.align(
                    if (windowSizeClass.hasPersistentNavChrome) Alignment.TopStart else Alignment.TopCenter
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
                            text = "Select AI Model",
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
                                        if (!isAutoMode) selectActiveMode("Auto") else isStatusExpanded = false
                                    } else {
                                        isStatusExpanded = false
                                        onNavigateToSettings()
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AeginVectorIcon(type = AeginIconType.BOLT, tint = theme.success, size = 16.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto",
                                    color = theme.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (isAutoReady) "Smart routing across your models" else "No models configured yet",
                                    color = theme.subText,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isAutoMode && isAutoReady) {
                                Text("✓", color = theme.success, fontSize = 13.sp, fontWeight = FontWeight.Black)
                            }
                        }

                        // 2. Configured & ready models from llm.json with location icon
                        configuredModelsList.forEach { cfg ->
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
                                isLocalCfg -> "On-Device"
                                isSelfHostedCfg -> "Self-Hosted"
                                else -> "Cloud"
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
                                        if (!isSelectedCfg) selectActiveMode(cfg.name) else isStatusExpanded = false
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
                                    val modelDetail = cfg.model.trim().ifBlank { cfg.provider }
                                    if (modelDetail.isNotBlank()) {
                                        Text(
                                            text = modelDetail,
                                            color = theme.subText,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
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
                                    isStatusExpanded = false
                                    onNavigateToSettings()
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AeginVectorIcon(type = AeginIconType.SETTINGS, tint = theme.primary, size = 14.dp)
                            Text(
                                text = "Configure Models...",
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
                                text = "Cluster Option",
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
                                text = "Enable Cluster",
                                color = if (isClusterEnabled) theme.text else theme.subText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Switch(
                                checked = isClusterEnabled,
                                onCheckedChange = { enable ->
                                    if (enable) {
                                        clusterToggleRequested = true
                                    } else {
                                        clusterToggleRequested = false
                                        if (!isStandalone) {
                                            scope.launch {
                                                try {
                                                    pairedClusterStatus = AeginBridge.disablePairedClusterMode()
                                                    loadActiveMode()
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
                                    title = "Lead",
                                    subtitle = when {
                                        isLeadNode && pairedClusterStatus.isServerRunning -> when {
                                            pairedClusterStatus.connectedNodesCount > 1 ->
                                                "Active • ${pairedClusterStatus.connectedNodesCount} nodes incl. self"
                                            pairedClusterStatus.connectedNodesCount == 1 ->
                                                "Active • 1 node (self)"
                                            else -> "Active"
                                        }
                                        isLeadNode -> "Paused"
                                        !pairedClusterStatus.isDesktopHost -> "Desktop only"
                                        else -> ""
                                    },
                                    accentColor = if (isLeadNode && !pairedClusterStatus.isServerRunning) theme.warning else theme.success,
                                    selected = isLeadNode,
                                    enabled = pairedClusterStatus.isDesktopHost || isLeadNode,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                    onClick = {
                                        isStatusExpanded = false
                                        clusterToggleRequested = false
                                        onNavigateToSettings()
                                    }
                                )

                                IntelligenceLayerTile(
                                    icon = AeginIconType.CLUSTER,
                                    title = "Member",
                                    subtitle = when {
                                        isClusterMember && pairedClusterStatus.leaderReachable -> "Active • Connected"
                                        isClusterMember -> "Offline"
                                        else -> ""
                                    },
                                    accentColor = if (isClusterMember && !pairedClusterStatus.leaderReachable) theme.warning else theme.success,
                                    selected = isClusterMember,
                                    enabled = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                    onClick = {
                                        isStatusExpanded = false
                                        clusterToggleRequested = false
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
                                        if (pairedClusterStatus.computePower.isNotBlank()) add("${pairedClusterStatus.computePower.lowercase().replaceFirstChar { it.titlecase() }} compute")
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
                                        isStatusExpanded = false
                                        clusterToggleRequested = false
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
                                    text = "Configure →",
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
            androidx.compose.animation.AnimatedVisibility(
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
                        title = "Reset AI Context",
                        subtitle = "Start fresh without deleting history",
                        onClick = {
                            resetActiveSpaceContext()
                        }
                    )
                    SandwichMenuItem(
                        iconType = AeginIconType.SPACES,
                        accentColor = theme.cyan,
                        title = "Spaces",
                        subtitle = "All chat threads & templates",
                        onClick = {
                            isMenuExpanded = false
                            onNavigateToSpaces()
                        }
                    )
                    SandwichMenuItem(
                        iconType = AeginIconType.BOLT,
                        accentColor = theme.primary,
                        title = "Tasks",
                        subtitle = "Scheduled automations & approvals",
                        onClick = {
                            isMenuExpanded = false
                            onNavigateToTasks(null)
                        }
                    )
                    SandwichMenuItem(
                        iconType = AeginIconType.SETTINGS,
                        accentColor = theme.violet,
                        title = "Settings",
                        subtitle = "AI models & Knowledge Vault",
                        onClick = {
                            isMenuExpanded = false
                            onNavigateToSettings()
                        }
                    )
                    SandwichMenuItem(
                        iconType = AeginIconType.SHIELD,
                        accentColor = theme.success,
                        title = "Privacy & Safety",
                        subtitle = "On-device protection & activity",
                        onClick = {
                            isMenuExpanded = false
                            onOpenSecurityPortal()
                        }
                    )
                }
            }
        }
    }

    // Capability Mismatch Alert: when user-selected model cannot handle the prompt's task type
    capabilityMismatchAssessment?.let { mismatch ->
        val pendingText = capabilityMismatchPrompt ?: ""
        val pendingScope = capabilityMismatchScope
        val options = remember(mismatch) {
            buildList {
                addAll(mismatch.capableProviders)
                if (none { it.equals("Auto", ignoreCase = true) }) {
                    add("Auto")
                }
            }
        }
        var chosenModel by remember(mismatch) { mutableStateOf(options.firstOrNull() ?: "Auto") }
        var dropdownOpen by remember(mismatch) { mutableStateOf(false) }
        val friendlyCap = if (mismatch.isCustomCapability) {
            mismatch.requiredCapability
        } else {
            AeginDisplayMapper.taskCategory(mismatch.requiredCapability)
        }

        AlertDialog(
            onDismissRequest = {
                capabilityMismatchAssessment = null
                capabilityMismatchPrompt = null
            },
            title = { Text("Model Not Configured for Task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val displayReason = mismatch.reason
                        .takeIf { it.isNotBlank() }
                        ?.let { raw ->
                            if (!mismatch.isCustomCapability && mismatch.requiredCapability.isNotBlank()) {
                                raw.replace(mismatch.requiredCapability, friendlyCap)
                            } else {
                                raw
                            }
                        }
                        ?: "${mismatch.selectedProvider} does not support '$friendlyCap'."
                    Text(
                        text = displayReason,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Select a capable model to run this prompt:",
                        color = theme.subText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .border(1.dp, theme.glassBorder, RoundedCornerShape(10.dp))
                                .clickable { dropdownOpen = true }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (chosenModel == "Auto") "Auto (Smart Routing)" else chosenModel,
                                color = theme.text,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text("Select ▾", color = theme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        DropdownMenu(
                            expanded = dropdownOpen,
                            onDismissRequest = { dropdownOpen = false },
                            modifier = Modifier.background(theme.card)
                        ) {
                            options.forEach { opt ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (opt == "Auto") "Auto (Smart Routing)" else opt,
                                            color = if (opt == chosenModel) theme.primary else theme.text,
                                            fontSize = 12.sp,
                                            fontWeight = if (opt == chosenModel) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    onClick = {
                                        chosenModel = opt
                                        dropdownOpen = false
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = chosenModel
                        capabilityMismatchAssessment = null
                        capabilityMismatchPrompt = null
                        selectActiveMode(target)
                        scope.launch {
                            delay(150)
                            dispatchPrompt(pendingText, pendingScope, skipCapabilityCheck = true)
                        }
                    }
                ) {
                    Text("Switch & Send")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        capabilityMismatchAssessment = null
                        capabilityMismatchPrompt = null
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showNewChatSpaceDialog) {
        val confirmCreateNewSpace = {
            val cleanedName = newChatSpaceNameInput.trim()
            if (cleanedName.isNotEmpty()) {
                val baseId = AeginBridge.normalizeSpaceId(cleanedName)
                val targetSpaceId = if (baseId == "main-space") {
                    "chat-${Clock.System.now().toEpochMilliseconds()}"
                } else {
                    baseId
                }
                showNewChatSpaceDialog = false
                newChatSpaceNameInput = ""
                onSelectSpace(targetSpaceId, cleanedName)
            }
        }
        AlertDialog(
            onDismissRequest = { showNewChatSpaceDialog = false },
            containerColor = theme.card,
            titleContentColor = theme.text,
            textContentColor = theme.text,
            title = {
                Text(
                    text = "New Chat Space",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Give this chat space a name so it is easy to find in your recent spaces.",
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    OutlinedTextField(
                        value = newChatSpaceNameInput,
                        onValueChange = { newChatSpaceNameInput = it },
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "e.g. Urgent Tasks, Q3 Roadmap, Taxes",
                                color = theme.subText.copy(alpha = 0.7f),
                                fontSize = 13.sp
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { confirmCreateNewSpace() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newChatSpaceNameInput.trim().isNotEmpty(),
                    onClick = { confirmCreateNewSpace() }
                ) {
                    Text("Create Space", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewChatSpaceDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingGovernanceConfirmMessage?.let { noticeMsg ->
        AlertDialog(
            onDismissRequest = {
                pendingGovernanceConfirmMessage = null
                pendingGovernanceConfirmPrompt = null
            },
            containerColor = theme.card,
            titleContentColor = theme.text,
            textContentColor = theme.text,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AeginVectorIcon(type = AeginIconType.SHIELD, tint = theme.warning, size = 18.dp)
                    Text(
                        text = "Governance Policy Notice",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            },
            text = {
                Text(
                    text = noticeMsg,
                    color = theme.subText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val toProceed = pendingGovernanceConfirmPrompt.orEmpty()
                        val scopeToProceed = pendingGovernanceConfirmScope
                        pendingGovernanceConfirmMessage = null
                        pendingGovernanceConfirmPrompt = null
                        if (toProceed.isNotBlank()) {
                            dispatchPrompt(
                                rawInput = toProceed,
                                vaultScopePaths = scopeToProceed,
                                skipCapabilityCheck = true,
                                confirmGovernanceOverride = true
                            )
                        }
                    }
                ) {
                    Text("Continue Anyway", color = theme.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingGovernanceConfirmMessage = null
                        pendingGovernanceConfirmPrompt = null
                        activeProcessNote = "Cancelled by governance notice."
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    when (activeLargeWindow) {
        ActiveLargeToolWindow.BROWSER -> {
            LargeBrowserTakeoverDialog(
                state = toolSnapshot.browser,
                onTakeOver = {
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("takeover") }
                },
                onReturnControlWithCapture = { url, cookieHeader, rawHtml ->
                    scope.launch {
                        toolSnapshot = AeginBridge.browserUserAction(
                            action = "return_control",
                            url = url,
                            cookieHeader = cookieHeader,
                            rawHtml = rawHtml
                        )
                        val resumed = AeginBridge.resumeAfterBrowserTakeover()
                        if (resumed != null) {
                            toolSnapshot = AeginBridge.getToolActivitySnapshot()
                            if (resumed.answer.isNotBlank()) {
                                messages.add(
                                    ChatMessage(
                                        id = "browser-resume-${Clock.System.now().toEpochMilliseconds()}",
                                        sender = "agent",
                                        text = resumed.answer,
                                        modeBadge = "Resumed"
                                    )
                                )
                                persistCurrentThreadMessages()
                            }
                            syncSpaceHistoryFromDb(normalizedSpaceId, activeSpaceName)
                        }
                    }
                },
                onNavigateUrl = { url ->
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("navigate", url = url) }
                },
                onBack = {
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("back") }
                },
                onReload = {
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("reload") }
                },
                onClickElement = { target ->
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("click", target = target) }
                },
                onTypeElement = { target, text ->
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("type", target = target, text = text) }
                },
                onSubmitForm = { form ->
                    scope.launch { toolSnapshot = AeginBridge.browserUserAction("submit", form = form.orEmpty()) }
                },
                onClose = { activeLargeWindow = ActiveLargeToolWindow.NONE }
            )
        }

        ActiveLargeToolWindow.TERMINAL -> {
            LargeTerminalTakeoverDialog(
                state = toolSnapshot.terminal,
                onTakeOver = {
                    scope.launch { toolSnapshot = AeginBridge.terminalUserAction("takeover") }
                },
                onReturnControl = {
                    scope.launch { toolSnapshot = AeginBridge.terminalUserAction("return_control") }
                },
                onExecuteScript = { script, workingDir ->
                    scope.launch { toolSnapshot = AeginBridge.terminalUserAction("execute", script = script, workingDir = workingDir) }
                },
                onStop = {
                    scope.launch { toolSnapshot = AeginBridge.terminalUserAction("stop") }
                },
                onClearOutput = {
                    scope.launch { toolSnapshot = AeginBridge.terminalUserAction("clear") }
                },
                onClose = { activeLargeWindow = ActiveLargeToolWindow.NONE }
            )
        }

        ActiveLargeToolWindow.DOWNLOADS -> {
            LargeDownloadTakeoverDialog(
                state = toolSnapshot.downloads,
                onTakeOver = {
                    scope.launch { toolSnapshot = AeginBridge.downloadUserAction("takeover") }
                },
                onReturnControl = {
                    scope.launch { toolSnapshot = AeginBridge.downloadUserAction("return_control") }
                },
                onPauseDownload = { id ->
                    scope.launch { toolSnapshot = AeginBridge.downloadUserAction("pause", downloadId = id) }
                },
                onResumeDownload = { id ->
                    scope.launch { toolSnapshot = AeginBridge.downloadUserAction("resume", downloadId = id) }
                },
                onCancelDownload = { id ->
                    scope.launch { toolSnapshot = AeginBridge.downloadUserAction("cancel", downloadId = id) }
                },
                onCleanupTemp = {
                    scope.launch { toolSnapshot = AeginBridge.downloadUserAction("cleanup_temp") }
                },
                onClose = { activeLargeWindow = ActiveLargeToolWindow.NONE }
            )
        }

        ActiveLargeToolWindow.NONE -> Unit
    }

    CredentialVaultInputDialog(
        visible = showCredentialVaultDialog,
        initialUrl = toolSnapshot.browser.url.takeIf { it.startsWith("http", ignoreCase = true) }.orEmpty(),
        onDismiss = { showCredentialVaultDialog = false },
        onSavedAndReferenceInChat = { safeRefPrompt, receiptMsg ->
            prompt = if (prompt.isBlank()) safeRefPrompt else "$prompt\n$safeRefPrompt"
            activeProcessNote = receiptMsg
        },
        onSavedOnly = { receiptMsg ->
            activeProcessNote = receiptMsg
        }
    )

    VaultScopeSelectorDialog(
        visible = showSummarizeScopeDialog,
        vaultFolder = vaultFolder,
        files = knowledgeFilesList,
        isRefreshing = isRefreshingScopeFiles,
        dialogTitle = when (vaultScopeDialogMode) {
            "ATTACH_REF" -> "Reference Vault File or Folder"
            "ANALYZE" -> "Analyze Folder Relationships"
            "PIN" -> "Pin Folder Scope for Chat"
            else -> "Summarize Files"
        },
        confirmButtonLabel = when (vaultScopeDialogMode) {
            "ATTACH_REF" -> "+ Insert @Ref"
            "ANALYZE" -> "Analyze"
            "PIN" -> "Apply Filter"
            else -> "Summarize"
        },
        initialSelectedScopePaths = if (vaultScopeDialogMode == "PIN") pinnedVaultScopePaths else emptyList(),
        onRefresh = { refreshKnowledgeScopeList(forceRescan = true) },
        onOpenSettings = onNavigateToSettings,
        onDismiss = { showSummarizeScopeDialog = false },
        onConfirmScope = { scopePaths, scopeLabels ->
            showSummarizeScopeDialog = false
            when (vaultScopeDialogMode) {
                "ATTACH_REF" -> {
                    scopePaths
                        .filter { it.isNotBlank() && it != "__ROOT__" }
                        .forEachIndexed { idx, p ->
                            val clean = p.trim().removeSuffix("/")
                            val label = scopeLabels.getOrNull(idx)?.takeIf { it.isNotBlank() }
                                ?: clean.replace('\\', '/').substringAfterLast('/')
                            if (attachedDraftFiles.none { it.second == clean }) {
                                attachedDraftFiles.add(label to clean)
                            }
                        }
                }
                "PIN" -> {
                    val isRootOnly = scopePaths.size == 1 && scopePaths.first() == "__ROOT__"
                    if (scopePaths.isEmpty() || isRootOnly) {
                        pinnedVaultScopePaths = emptyList()
                        pinnedVaultScopeLabels = emptyList()
                    } else {
                        pinnedVaultScopePaths = scopePaths
                        pinnedVaultScopeLabels = scopeLabels
                    }
                }
                "ANALYZE" -> {
                    val scopeDesc = if (scopePaths.isEmpty()) {
                        "all files in my Knowledge Vault"
                    } else {
                        "all files in ${scopeLabels.joinToString(", ")}"
                    }
                    val targetPrompt = "Analyze relationships, cause-and-effect patterns, key drivers, and ranked totals/breakdowns across $scopeDesc. Cite specific filenames and exact figures/dates."
                    dispatchPrompt(targetPrompt, vaultScopePaths = scopePaths)
                }
                else -> {
                    val targetPrompt = if (scopePaths.isEmpty()) {
                        "Summarize the key insights and decisions from all files in my Knowledge Vault."
                    } else {
                        "Summarize the key insights and decisions from the selected scope in my Knowledge Vault (${scopeLabels.joinToString(", ")})."
                    }
                    dispatchPrompt(targetPrompt, vaultScopePaths = scopePaths)
                }
            }
        }
    )

    PlatformBackHandler(enabled = showNewChatSpaceDialog || showSummarizeScopeDialog || isStatusExpanded || isMenuExpanded || activeLargeWindow != ActiveLargeToolWindow.NONE) {
        when {
            showNewChatSpaceDialog -> showNewChatSpaceDialog = false
            showSummarizeScopeDialog -> showSummarizeScopeDialog = false
            activeLargeWindow != ActiveLargeToolWindow.NONE -> activeLargeWindow = ActiveLargeToolWindow.NONE
            else -> {
                isStatusExpanded = false
                isMenuExpanded = false
            }
        }
    }
}

@Composable
private fun SandwichMenuItem(
    iconType: AeginIconType,
    accentColor: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val theme = LocalAeginColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accentColor.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            AeginVectorIcon(
                type = iconType,
                tint = accentColor,
                size = 16.dp
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = theme.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = theme.subText,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun HomeQuickActionPillsBar(
    pillsEnabled: Boolean,
    pinnedFolderCount: Int,
    onOpenFolderPin: () -> Unit,
    onDispatchShortcut: (key: String, prompt: String) -> Unit
) {
    val theme = LocalAeginColors.current
    val resolvedTheme = LocalAeginTheme.current
    val pillStyle = resolvedTheme.pillButton
    val quickChips = remember {
        listOf(
            QuickChipSpec("Summarize", "Summarize Files", AeginIconType.SPARKLES, "Summarize the key insights and decisions from the files in my Knowledge Vault."),
            QuickChipSpec("Analyze", "Analyze Folder", AeginIconType.THREAD, "Analyze relationships, cause-and-effect patterns, key drivers, and ranked breakdowns across all files in scope. Cite specific filenames, dates, and figures."),
            QuickChipSpec("Actions", "Action Items", AeginIconType.BOLT, "Review the files in my Knowledge Vault and list the most urgent action items."),
            QuickChipSpec("Milestones", "Find Milestones", AeginIconType.CHECK, "Search the files in my Knowledge Vault for project plans, roadmaps, and key milestones."),
            QuickChipSpec("Privacy", "Privacy Check", AeginIconType.SHIELD, "Review the files in my Knowledge Vault and flag any sensitive or confidential details.")
        )
    }
    val hasPinnedScope = pinnedFolderCount > 0

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val folderTint = when {
            !pillsEnabled -> pillStyle.disabledIcon
            hasPinnedScope -> pillStyle.selectedIcon
            else -> pillStyle.enabledIcon
        }
        // Circular icon-only Folder scope button (driven by configurable pill button tokens)
        Box(
            modifier = Modifier
                .size(32.dp)
                .clickable(enabled = pillsEnabled, onClick = onOpenFolderPin),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(
                        when {
                            !pillsEnabled -> pillStyle.disabledBackground
                            hasPinnedScope -> pillStyle.selectedBackground
                            else -> pillStyle.enabledBackground
                        }
                    )
                    .border(
                        width = pillStyle.borderWidth,
                        color = when {
                            !pillsEnabled -> pillStyle.disabledBorder
                            hasPinnedScope -> pillStyle.selectedBorder
                            else -> pillStyle.enabledBorder
                        },
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                AeginVectorIcon(
                    type = AeginIconType.FOLDERS_STACK,
                    tint = folderTint,
                    size = 15.dp,
                    strokeWidth = 1.7.dp
                )
            }
            if (hasPinnedScope) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .clip(CircleShape)
                        .background(if (pillsEnabled) pillStyle.selectedBorder else pillStyle.disabledText)
                        .padding(horizontal = 4.dp, vertical = 0.5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$pinnedFolderCount",
                        color = theme.onPrimary,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Black,
                        lineHeight = 9.sp
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            quickChips.forEach { chip ->
                AeginPillButton(
                    text = chip.label,
                    leadingIcon = chip.icon,
                    enabled = pillsEnabled,
                    onClick = { onDispatchShortcut(chip.key, chip.prompt) }
                )
            }
        }
    }
}

@Composable
private fun IntelligenceLayerTile(
    title: String,
    subtitle: String,
    accentColor: Color,
    selected: Boolean,
    enabled: Boolean,
    icon: AeginIconType? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val theme = LocalAeginColors.current
    val bgColor = when {
        !enabled -> theme.surfaceElevated.copy(alpha = 0.45f)
        selected -> accentColor.copy(alpha = 0.14f)
        else -> theme.inputBg
    }
    val borderColor = when {
        !enabled -> theme.border.copy(alpha = 0.4f)
        selected -> accentColor
        else -> theme.border
    }
    val titleColor = when {
        !enabled -> theme.subText.copy(alpha = 0.55f)
        selected -> accentColor
        else -> theme.text
    }
    val subColor = if (!enabled) theme.subText.copy(alpha = 0.5f) else theme.subText

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                AeginVectorIcon(
                    type = icon,
                    tint = titleColor,
                    size = 14.dp,
                    strokeWidth = 1.7.dp
                )
            }
            Text(
                text = title,
                color = titleColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = subColor,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun HomeFloatingComposerBar(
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
    onToggleVoice: () -> Unit = {},
    onToggleQuickMode: () -> Unit,
    onAttachDeviceFile: () -> Unit = {},
    onOpenAttachVaultRef: () -> Unit = {},
    onOpenCredentialVault: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit = {}
) {
    val theme = LocalAeginColors.current
    val resolvedTheme = LocalAeginTheme.current
    var showAttachMenu by remember { mutableStateOf(false) }

    val isActive = prompt.isNotBlank() || attachedFiles.isNotEmpty() || isVoiceListening
    val composerShape = RoundedCornerShape(24.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(composerShape)
            .background(theme.card)
            .border(
                width = 1.dp,
                color = if (isActive) {
                    if (isLocalMode) theme.primary.copy(alpha = 0.6f) else theme.cyan.copy(alpha = 0.6f)
                } else {
                    theme.glassBorder
                },
                shape = composerShape
            )
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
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
                    if (it.isFocused) onFocusInput()
                },
            placeholder = {
                Text(
                    text = when {
                        isAutoMode -> "Ask Aegin (Auto)..."
                        isLocalMode -> "Ask Aegin (On-Device)..."
                        isClusterMode -> "Ask Aegin (Cluster)..."
                        isCloudMode -> "Ask Aegin ($cloudProviderName)..."
                        else -> "Configure AI Model in Studio..."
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

        // Bottom toolbar row: mode/attach/key on left, line-art mic & send on right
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
                                            text = "Attach File from Device",
                                            color = theme.text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Image, PDF, Audio, CSV, Docs…",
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
                                            text = "Reference from Knowledge Vault",
                                            color = theme.text,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Pick existing Vault files or folders",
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
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isVoiceSupported) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isVoiceListening -> theme.danger
                                    isVoiceTranscribing -> theme.cyan.copy(alpha = 0.25f)
                                    else -> theme.cardAlt
                                }
                            )
                            .border(
                                1.dp,
                                if (isVoiceListening) theme.danger else theme.glassBorder,
                                CircleShape
                            )
                            .clickable(enabled = !isVoiceTranscribing, onClick = onToggleVoice),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            isVoiceListening -> {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color.White)
                                )
                            }
                            isVoiceTranscribing -> {
                                Text(
                                    text = "…",
                                    color = theme.text,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            else -> {
                                AeginVectorIcon(
                                    type = AeginIconType.MIC,
                                    tint = theme.text,
                                    size = 15.dp,
                                    strokeWidth = 1.7.dp
                                )
                            }
                        }
                    }
                }

                val hasDraft = prompt.isNotBlank() || attachedFiles.isNotEmpty() || isVoiceListening
                val canSend = hasDraft && !isVoiceTranscribing
                val showStopButton = isThinking && !hasDraft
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
