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

/**
 * Plain (key-less, constant-initialized) UI state of [HomeScreen], hoisted into one object so HomeScreen
 * needs a single emember slot instead of one per field. This shrinks HomeScreen's generated method well
 * below Android ART's JIT compiler instruction limit. HomeScreen binds locals with ar x by ui.x.
 */
internal class HomeScreenStateHolder {
    val prompt = mutableStateOf("")
    val promptSelection = mutableStateOf(TextRange.Zero)
    val composerFocusRequester = FocusRequester()
    val attachedDraftFiles = mutableStateListOf<Pair<String, String>>()
    val activeTickNowMs = mutableStateOf(Clock.System.now().toEpochMilliseconds())
    val vaultFolder = mutableStateOf("Documents/Reveila")
    val vaultStats = mutableStateOf(VaultStats(1, 1, "READY"))
    val activeSelection = mutableStateOf("NONE") // "NONE" | "AUTO" | "LOCAL" | "CLOUD"
    val isLocalReady = mutableStateOf(false)
    val isCloudReady = mutableStateOf(false)
    val isClusterPairedReady = mutableStateOf(false)
    val pairedClusterStatus = mutableStateOf(PairedClusterStatus())
    val clusterToggleRequested = mutableStateOf(false)
    val isAutoReady = mutableStateOf(false)
    val cloudProviderName = mutableStateOf("")
    val cloudProviderIsSelfHosted = mutableStateOf(false)
    val configuredModelsList = mutableStateListOf<com.reveila.aegin.bridge.LlmProviderConfig>()
    val capabilityMismatchPrompt = mutableStateOf<String?>(null)
    val capabilityMismatchScope = mutableStateOf<List<String>>(emptyList())
    val capabilityMismatchAssessment = mutableStateOf<com.reveila.aegin.bridge.PromptCapabilityAssessment?>(null)
    val pendingGovernanceConfirmPrompt = mutableStateOf<String?>(null)
    val pendingGovernanceConfirmScope = mutableStateOf<List<String>>(emptyList())
    val pendingGovernanceConfirmMessage = mutableStateOf<String?>(null)
    val isStatusExpanded = mutableStateOf(false)
    val isMenuExpanded = mutableStateOf(false)
    val activeProcessNote = mutableStateOf("")
    val activeInferenceStepLabel = mutableStateOf("")
    val allPersistedSpaces = mutableStateListOf<SpaceThreadSummary>()
    val activeLargeWindow = mutableStateOf(ActiveLargeToolWindow.NONE)
    val isAuthorizingTool = mutableStateOf(false)
    val appEdition = mutableStateOf("individual")
    val inFlightTasks = mutableStateListOf<TaskItem>()
    val seenTaskEvents = mutableSetOf<String>()
    val initializedTaskEvents = mutableStateOf(false)
    val isVoiceListening = mutableStateOf(false)
    val isVoiceTranscribing = mutableStateOf(false)
    val pendingAutoSendAfterVoice = mutableStateOf(false)
    val voiceStatusBanner = mutableStateOf<String?>(null)
    val voiceRmsLevel = mutableStateOf(0f)
    /** True while the Aegin Voice Input IME is the OS default keyboard (Android; false elsewhere). */
    val voiceImeIsDefault = mutableStateOf(false)
    val showSummarizeScopeDialog = mutableStateOf(false)
    val showCredentialVaultDialog = mutableStateOf(false)
    val showNewChatSpaceDialog = mutableStateOf(false)
    val newChatSpaceNameInput = mutableStateOf("")
    val vaultScopeDialogMode = mutableStateOf("SUMMARIZE") // "SUMMARIZE" | "ANALYZE" | "PIN" | "SPACE_SHORTCUT" | "ATTACH_REF"
    val pinnedVaultScopePaths = mutableStateOf<List<String>>(emptyList())
    val pinnedVaultScopeLabels = mutableStateOf<List<String>>(emptyList())
    val pendingShortcutSpec = mutableStateOf<Pair<String, String>?>(null)
    val knowledgeFilesList = mutableStateOf<List<KnowledgeFileItem>>(emptyList())
    val isRefreshingScopeFiles = mutableStateOf(false)
    val messages = mutableStateListOf<ChatMessage>()
    val engineReady = mutableStateOf(false)
    val hydratedSpaceId = mutableStateOf<String?>(null)
}