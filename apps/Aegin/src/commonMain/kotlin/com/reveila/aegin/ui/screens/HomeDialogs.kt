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
import com.reveila.aegin.ui.theme.AeginColors
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import com.reveila.aegin.ui.i18n.uiText

// Dialogs & takeover windows extracted from HomeScreen to keep its DEX method size below ART's JIT limit.

@Composable
internal fun CapabilityMismatchDialog(
    mismatch: com.reveila.aegin.bridge.PromptCapabilityAssessment,
    theme: AeginColors,
    onDismiss: () -> Unit,
    onSwitchAndSend: (String) -> Unit
) {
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
                onDismiss()
            },
            title = { Text(uiText("Model Not Configured for Task")) },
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
                        text = uiText("Select a capable model to run this prompt:"),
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
                                text = if (chosenModel == "Auto") uiText("Auto (Smart Routing)") else chosenModel,
                                color = theme.text,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(uiText("Select ▾"), color = theme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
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
                                            text = if (opt == "Auto") uiText("Auto (Smart Routing)") else opt,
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
                        onDismiss()
                        onSwitchAndSend(target)
                    }
                ) {
                    Text(uiText("Switch & Send"))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onDismiss()
                    }
                ) {
                    Text(uiText("Cancel"))
                }
            }
        )
}

@Composable
internal fun NewChatSpaceDialog(
    name: String,
    theme: AeginColors,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onCreate: (targetSpaceId: String, cleanedName: String) -> Unit
) {
        val confirmCreateNewSpace = {
            val cleanedName = name.trim()
            if (cleanedName.isNotEmpty()) {
                val baseId = AeginBridge.normalizeSpaceId(cleanedName)
                val targetSpaceId = if (baseId == "main-space") {
                    "chat-${Clock.System.now().toEpochMilliseconds()}"
                } else {
                    baseId
                }
                onCreate(targetSpaceId, cleanedName)
            }
        }
        AlertDialog(
            onDismissRequest = { onDismiss() },
            containerColor = theme.card,
            titleContentColor = theme.text,
            textContentColor = theme.text,
            title = {
                Text(
                    text = uiText("New Chat Space"),
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = uiText("Give this chat space a name so it is easy to find in your recent spaces."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { onNameChange(it) },
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = uiText("e.g. Urgent Tasks, Q3 Roadmap, Taxes"),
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
                    enabled = name.trim().isNotEmpty(),
                    onClick = { confirmCreateNewSpace() }
                ) {
                    Text(uiText("Create Space"), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { onDismiss() }) {
                    Text(uiText("Cancel"))
                }
            }
        )
}

@Composable
internal fun GovernanceNoticeDialog(
    noticeMsg: String,
    theme: AeginColors,
    onDismiss: () -> Unit,
    onContinue: () -> Unit,
    onCancel: () -> Unit
) {
        AlertDialog(
            onDismissRequest = onDismiss,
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
                        text = uiText("Governance Policy Notice"),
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
                        onContinue()
                    }
                ) {
                    Text(uiText("Continue Anyway"), color = theme.primary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onCancel()
                    }
                ) {
                    Text(uiText("Cancel"))
                }
            }
        )
}

@Composable
internal fun LargeToolWindowHost(
    activeLargeWindow: ActiveLargeToolWindow,
    toolSnapshotState: MutableState<ToolHubSnapshot>,
    messages: MutableList<ChatMessage>,
    scope: CoroutineScope,
    onPersistMessages: () -> Unit,
    onSyncHistory: suspend () -> Unit,
    onClose: () -> Unit
) {
    var toolSnapshot by toolSnapshotState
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
                                onPersistMessages()
                            }
                            onSyncHistory()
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
                onClose = onClose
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
                onClose = onClose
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
                onClose = onClose
            )
        }

        ActiveLargeToolWindow.NONE -> Unit
    }
}
