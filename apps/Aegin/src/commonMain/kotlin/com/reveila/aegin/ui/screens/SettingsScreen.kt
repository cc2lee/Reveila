package com.reveila.aegin.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.bridge.ModelTierCatalog
import com.reveila.aegin.bridge.AeginDisplayMapper
import com.reveila.aegin.bridge.DeviceCapabilityReport
import com.reveila.aegin.bridge.LlmProviderConfig
import com.reveila.aegin.bridge.LocalModelCheckResult
import com.reveila.aegin.bridge.LocalModelDownloadState
import com.reveila.aegin.bridge.LocalModelManifestEntry
import androidx.compose.foundation.layout.windowInsetsPadding
import com.reveila.aegin.ui.PlatformBackHandler
import com.reveila.aegin.ui.components.ScrollableRowWithEdgeHint
import com.reveila.aegin.ui.components.SkillsStoreModal
import com.reveila.aegin.ui.components.SupportContactCard
import com.reveila.aegin.ui.components.SupportPlanAndSkillsSection
import com.reveila.aegin.ui.components.VaultFolderPickerDialog
import com.reveila.aegin.ui.theme.AeginBrandPreset
import com.reveila.aegin.ui.theme.AeginIconLabel
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginPillButton
import com.reveila.aegin.ui.theme.AeginPillButtonVariant
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.i18n.AeginStrings
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFor
import com.reveila.aegin.ui.i18n.uiTextFormat
import com.reveila.aegin.ui.i18n.uiTextFormatFor
import com.reveila.aegin.ui.i18n.LocalAppLanguage
import com.reveila.aegin.ui.i18n.VoiceLanguagePreference
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.aegin.ui.theme.LocalAeginTheme
import com.reveila.aegin.ui.theme.LocalAeginWindowSizeClass
import com.reveila.aegin.ui.theme.pillMinWidthAtLeastHeight
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onClose: () -> Unit,
    onOpenSecurityPortal: () -> Unit,
    activeTab: String = "General",
    onSelectTab: ((String) -> Unit)? = null,
    availableThemePresets: List<AeginBrandPreset> = emptyList(),
    selectedThemePresetId: String = "",
    isDarkMode: Boolean = true,
    onSelectThemePreset: (String) -> Unit = {},
    onToggleDarkMode: (Boolean) -> Unit = {},
    appLanguage: AppLanguage = AppLanguage.ENGLISH,
    onSelectAppLanguage: (AppLanguage) -> Unit = {},
    voiceLanguagePref: VoiceLanguagePreference = VoiceLanguagePreference.MATCH_APP,
    onSelectVoiceLanguagePref: (VoiceLanguagePreference) -> Unit = {}
) {
    val theme = LocalAeginColors.current
    val resolvedTheme = LocalAeginTheme.current
    val strings = LocalAeginStrings.current
    val settingsLanguage = LocalAppLanguage.current
    val scope = rememberCoroutineScope()

    val tabs = listOf("General", "Security", "Advanced", "Help")
    var localActiveTab by remember(activeTab) { mutableStateOf(activeTab) }
    var showSkillsStoreModal by remember { mutableStateOf(false) }
    val currentTab = if (onSelectTab != null) activeTab else localActiveTab
    fun selectTab(tab: String) {
        localActiveTab = tab
        onSelectTab?.invoke(tab)
    }
    var isBiometricEnabled by remember { mutableStateOf(false) }
    var biometricSupport by remember {
        mutableStateOf(com.reveila.aegin.bridge.BiometricSupportStatus(isSupported = false, reason = "Checking biometric support..."))
    }
    var isLoadingProviders by remember { mutableStateOf(true) }
    val providersList = remember { mutableStateListOf<LlmProviderConfig>() }
    val configuredMap = remember { mutableStateMapOf<String, Boolean>() }
    val testedMap = remember { mutableStateMapOf<String, Boolean>() }

    var workerProvider by remember { mutableStateOf("Auto") }
    var selectedModelName by remember { mutableStateOf("On-Device Model") }
    var governanceProvider by remember { mutableStateOf("Disable") }
    var governanceAction by remember { mutableStateOf("BLOCK") }
    var assistantProvider by remember { mutableStateOf("") }

    var vaultFolder by remember { mutableStateOf("Documents/Reveila") }
    var vaultStatusNotice by remember { mutableStateOf("") }
    var isVaultAppPrivate by remember { mutableStateOf(false) }
    var isVaultWritable by remember { mutableStateOf(true) }
    var isImportingVaultFiles by remember { mutableStateOf(false) }
    var showCustomVaultDialog by remember { mutableStateOf(false) }
    var vaultDocCount by remember { mutableStateOf(0) }
    var vaultChunkCount by remember { mutableStateOf(0) }
    var isVaultScanning by remember { mutableStateOf(false) }
    var aiDocsFolder by remember { mutableStateOf("") }
    var aiDocsDefaultPath by remember { mutableStateOf("") }
    var isAiDocsDefault by remember { mutableStateOf(true) }
    var isAiDocsWritable by remember { mutableStateOf(true) }
    var aiDocsStatusNotice by remember { mutableStateOf("") }
    var aiDocsFileCount by remember { mutableStateOf(0) }
    var isSavingAiDocs by remember { mutableStateOf(false) }
    var showCustomAiDocsDialog by remember { mutableStateOf(false) }
    var browserSearchUrlDraft by remember { mutableStateOf(com.reveila.aegin.bridge.BrowserSearchConfig.DEFAULT_DUCKDUCKGO_URL) }
    var savedBrowserSearchUrl by remember { mutableStateOf(com.reveila.aegin.bridge.BrowserSearchConfig.DEFAULT_DUCKDUCKGO_URL) }
    var browserSearchPresets by remember { mutableStateOf(com.reveila.aegin.bridge.BrowserSearchConfig.defaultPresets()) }
    var isSavingBrowserSearch by remember { mutableStateOf(false) }

    var isWorkerModalVisible by remember { mutableStateOf(false) }
    var isGovModalVisible by remember { mutableStateOf(false) }
    var isModelCatalogModalVisible by remember { mutableStateOf(false) }
    var isEditModalVisible by remember { mutableStateOf(false) }
    var isAddingNewProvider by remember { mutableStateOf(false) }
    var editData by remember { mutableStateOf(LlmProviderConfig(name = "")) }
    var editOriginalApiKey by remember { mutableStateOf("") }
    var isTestingEditConnection by remember { mutableStateOf(false) }
    var editTestFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testingModelFromCard by remember { mutableStateOf<String?>(null) }

    var isRunning by remember { mutableStateOf(false) }
    var isSuspended by remember { mutableStateOf(false) }
    var storageMountPath by remember { mutableStateOf("/data/user/0/com.reveila.aegin/files") }
    var capabilities by remember { mutableStateOf(DeviceCapabilityReport()) }

    var alertTitle by remember { mutableStateOf<String?>(null) }
    var alertMessage by remember { mutableStateOf<String?>(null) }
    var showConfirmDeleteDialog by remember { mutableStateOf(false) }
    var showConfirmResetDialog by remember { mutableStateOf(false) }

    var localModelCatalog by remember { mutableStateOf<List<LocalModelManifestEntry>>(emptyList()) }
    var localModelCheck by remember { mutableStateOf<LocalModelCheckResult?>(null) }
    var pendingModelDownloadPrompt by remember { mutableStateOf<LocalModelCheckResult?>(null) }
    var pairedStatus by remember { mutableStateOf(com.reveila.aegin.bridge.PairedClusterStatus()) }
    var pairingInputDraft by remember { mutableStateOf("") }
    var desktopRemoteUrlDraft by remember { mutableStateOf("") }
    var isPairingBusy by remember { mutableStateOf(false) }
    var isInstallingLocalRuntime by remember { mutableStateOf(false) }
    var detectedLocalApps by remember { mutableStateOf<List<com.reveila.aegin.bridge.DetectedLocalLlmApp>>(emptyList()) }
    var alertChannels by remember { mutableStateOf(AeginBridge.defaultAlertChannels()) }
    var chatConnectors by remember { mutableStateOf(AeginBridge.defaultChatConnectors()) }
    var selectedConnectorId by remember { mutableStateOf("EmailConnector") }
    var editingChatConnector by remember { mutableStateOf<com.reveila.aegin.bridge.ChatConnectorPluginConfig?>(null) }
    var showAddConnectorDialog by remember { mutableStateOf(false) }
    var testingConnectorId by remember { mutableStateOf<String?>(null) }
    var isSavingConnector by remember { mutableStateOf(false) }
    var appEdition by remember { mutableStateOf("individual") }
    var governancePolicy by remember { mutableStateOf(com.reveila.aegin.bridge.GovernancePolicyConfig()) }
    var isSavingGovernancePolicy by remember { mutableStateOf(false) }
    var editingAlertChannel by remember { mutableStateOf<com.reveila.aegin.bridge.AlertChannelConfig?>(null) }
    var isAddingCustomChannel by remember { mutableStateOf(false) }
    var testingAlertChannelId by remember { mutableStateOf<String?>(null) }
    var isSavingAlertChannel by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            appEdition = AeginBridge.getAppEdition()
            alertChannels = AeginBridge.getAlertChannels()
            chatConnectors = AeginBridge.listChatConnectors()
            if (chatConnectors.none { it.pluginId == selectedConnectorId }) {
                selectedConnectorId = chatConnectors.firstOrNull()?.pluginId ?: "EmailConnector"
            }
            governancePolicy = AeginBridge.getGovernancePolicy()
        } catch (_: Exception) {
        }
    }

    fun showAlert(title: String, message: String) {
        alertTitle = title
        alertMessage = message
    }

    fun activeLocalModelName(): String {
        val modelName = providersList.find { it.name == "On-Device Model" }?.model.orEmpty()
        return modelName.ifBlank { capabilities.recommendedModel }
    }

    fun refreshLocalModelCheckAndPrompt(promptIfMissing: Boolean) {
        scope.launch {
            try {
                val res = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                localModelCheck = res
                val dlStatus = AeginBridge.observeLocalModelDownloadState().value.status
                val dlActive = dlStatus == "DOWNLOADING" || dlStatus == "VERIFYING"
                if (promptIfMissing && !res.existsLocally && !dlActive) {
                    pendingModelDownloadPrompt = res
                }
            } catch (_: Exception) {
            }
        }
    }

    suspend fun persistSettingsPreservingAssistant() {
        try {
            val configJson = AeginBridge.buildLlmSettingsJson(
                providers = providersList,
                workerProvider = workerProvider,
                governanceProvider = governanceProvider,
                assistantProvider = assistantProvider.takeIf { it.isNotBlank() },
                governanceAction = governanceAction
            )
            AeginBridge.invoke("LlmProviderFactory", "saveSettings", listOf("llm.json", configJson))
        } catch (_: Exception) {
        }
    }

    fun startLocalModelDownload(modelName: String, deleteExistingModels: Boolean = true) {
        scope.launch {
            val trimmed = modelName.trim()
            if (trimmed.isNotBlank()) {
                var modelChanged = false
                val localIdx = providersList.indexOfFirst { it.name == "On-Device Model" }
                if (localIdx >= 0) {
                    val cur = providersList[localIdx]
                    if (!cur.model.equals(trimmed, ignoreCase = true)) {
                        modelChanged = true
                        val mergedOpts = if (cur.modelOptions.any { it.equals(trimmed, ignoreCase = true) }) {
                            cur.modelOptions
                        } else {
                            cur.modelOptions + trimmed
                        }
                        providersList[localIdx] = cur.copy(
                            model = trimmed,
                            modelOptions = mergedOpts,
                            tested = false,
                            testedFingerprint = ""
                        )
                    }
                }
                if (isEditModalVisible && editData.name == "On-Device Model" &&
                    !editData.model.equals(trimmed, ignoreCase = true)
                ) {
                    modelChanged = true
                    editData = editData.copy(model = trimmed, tested = false, testedFingerprint = "")
                }
                if (modelChanged) {
                    launch { persistSettingsPreservingAssistant() }
                }
            }
            val ok = try {
                AeginBridge.downloadLocalModel(modelName, deleteExistingModels)
            } catch (e: Exception) {
                showAlert(uiTextFor(settingsLanguage, "Model download failed"), e.message ?: uiTextFormatFor(settingsLanguage, "Unable to download {0}.", modelName))
                false
            }
            try {
                localModelCheck = AeginBridge.checkLocalModelAvailability(modelName)
                capabilities = AeginBridge.getDeviceCapabilities()
            } catch (_: Exception) {
            }
            if (!ok) {
                val dlState = AeginBridge.observeLocalModelDownloadState().value
                if (dlState.status == "FAILED" && dlState.message.isNotBlank()) {
                    showAlert(uiTextFor(settingsLanguage, "Model download failed"), dlState.message)
                }
            }
        }
    }

    suspend fun refreshConfiguredAndTestedStates() {
        for (p in providersList) {
            val isLocal = p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model"
            val isConf = if (isLocal) {
                (localModelCheck?.existsLocally == true) ||
                    ((p.endpoint.startsWith("http://") || p.endpoint.startsWith("https://")) && p.model.isNotBlank())
            } else {
                try {
                    AeginBridge.invoke("LlmProviderFactory", "isProviderConfigured", listOf(p.name))
                        .trim().equals("true", ignoreCase = true)
                } catch (_: Exception) {
                    if (p.type.equals("Self-Hosted", ignoreCase = true)) {
                        p.endpoint.isNotBlank() && p.model.isNotBlank()
                    } else {
                        p.apiKey.isNotBlank() && !p.apiKey.startsWith("REF:") && p.endpoint.isNotBlank()
                    }
                }
            }
            configuredMap[p.name] = isConf

            val backendTested = try {
                AeginBridge.invoke("LlmProviderFactory", "isProviderTested", listOf(p.name))
                    .trim().equals("true", ignoreCase = true)
            } catch (_: Exception) {
                p.tested
            }
            testedMap[p.name] = isConf && if (isLocal) {
                (backendTested || p.tested) && (localModelCheck?.existsLocally == true || p.endpoint.startsWith("http"))
            } else {
                backendTested
            }
        }
    }

    fun startCustomLocalModelDownload(rawUrl: String, deleteExistingModels: Boolean = false) {
        val spec = AeginBridge.parseCustomGgufUrl(rawUrl)
        if (spec == null) {
            showAlert(
                uiTextFor(settingsLanguage, "Invalid GGUF URL"),
                uiTextFor(settingsLanguage, "Enter a direct .gguf URL (https://.../model.gguf) or Hugging Face path (owner/repo/model.gguf).")
            )
            return
        }
        scope.launch {
            val trimmed = spec.filename
            var modelChanged = false
            val localIdx = providersList.indexOfFirst { it.name == "On-Device Model" }
            if (localIdx >= 0) {
                val cur = providersList[localIdx]
                val mergedOpts = if (cur.modelOptions.any { it.equals(trimmed, ignoreCase = true) }) {
                    cur.modelOptions
                } else {
                    cur.modelOptions + trimmed
                }
                if (!cur.model.equals(trimmed, ignoreCase = true) || mergedOpts.size != cur.modelOptions.size) {
                    modelChanged = true
                    providersList[localIdx] = cur.copy(
                        model = trimmed,
                        modelOptions = mergedOpts,
                        tested = false,
                        testedFingerprint = ""
                    )
                }
            }
            if (isEditModalVisible && editData.name == "On-Device Model") {
                val mergedOpts = if (editData.modelOptions.any { it.equals(trimmed, ignoreCase = true) }) {
                    editData.modelOptions
                } else {
                    editData.modelOptions + trimmed
                }
                if (!editData.model.equals(trimmed, ignoreCase = true) || mergedOpts.size != editData.modelOptions.size) {
                    modelChanged = true
                    editData = editData.copy(
                        model = trimmed,
                        modelOptions = mergedOpts,
                        tested = false,
                        testedFingerprint = ""
                    )
                }
            }
            if (modelChanged) {
                launch { persistSettingsPreservingAssistant() }
            }
            val ok = try {
                AeginBridge.downloadCustomLocalModel(rawUrl, deleteExistingModels)
            } catch (e: Exception) {
                showAlert(uiTextFor(settingsLanguage, "Custom model download failed"), e.message ?: uiTextFormatFor(settingsLanguage, "Unable to download {0}.", spec.filename))
                false
            }
            try {
                localModelCheck = AeginBridge.checkLocalModelAvailability(trimmed)
                capabilities = AeginBridge.getDeviceCapabilities()
                refreshConfiguredAndTestedStates()
            } catch (_: Exception) {
            }
            if (!ok) {
                val dlState = AeginBridge.observeLocalModelDownloadState().value
                if (dlState.status == "FAILED" && dlState.message.isNotBlank()) {
                    showAlert(uiTextFor(settingsLanguage, "Custom model download failed"), dlState.message)
                }
            }
        }
    }

    suspend fun runConnectionTestAndPersist(providerName: String, showFeedbackDialog: Boolean): Boolean {
        val target = providersList.find { it.name.equals(providerName, ignoreCase = true) } ?: return false
        testingModelFromCard = target.name
        return try {
            val result = AeginBridge.testProviderConnection(target)
            val idx = providersList.indexOfFirst { it.name.equals(target.name, ignoreCase = true) }
            if (idx >= 0) {
                providersList[idx] = providersList[idx].copy(
                    tested = result.ok,
                    testedFingerprint = if (result.ok) result.fingerprint else ""
                )
            }
            if (result.ok) {
                configuredMap[target.name] = true
                testedMap[target.name] = true
                AeginBridge.setStorageItem("reveila_setup_completed", "true")
            } else {
                testedMap[target.name] = false
                if (workerProvider.equals(target.name, ignoreCase = true)) {
                    workerProvider = "Auto"
                }
                if (governanceProvider.equals(target.name, ignoreCase = true)) {
                    governanceProvider = "Disable"
                }
            }
            persistSettingsPreservingAssistant()
            refreshConfiguredAndTestedStates()
            if (showFeedbackDialog) {
                showAlert(
                    if (result.ok) uiTextFor(settingsLanguage, "Connection verified") else uiTextFor(settingsLanguage, "Connection test failed"),
                    result.message
                )
            }
            result.ok
        } finally {
            testingModelFromCard = null
        }
    }

    LaunchedEffect(Unit) {
        AeginBridge.observeLocalModelDownloadState()
            .map { it.status to it.modelName }
            .distinctUntilChanged()
            .collect { (status, dlModelName) ->
                if (status == "COMPLETED" ||
                    status == "FAILED" ||
                    status == "PAUSED" ||
                    status == "CANCELLED"
                ) {
                    try {
                        val targetName = dlModelName.ifBlank { activeLocalModelName() }
                        if (status == "COMPLETED" && targetName.isNotBlank()) {
                            val localIdx = providersList.indexOfFirst { it.name == "On-Device Model" }
                            if (localIdx >= 0 && !providersList[localIdx].model.equals(targetName, ignoreCase = true)) {
                                providersList[localIdx] = providersList[localIdx].copy(model = targetName)
                            }
                            if (isEditModalVisible && editData.name == "On-Device Model" &&
                                !editData.model.equals(targetName, ignoreCase = true)
                            ) {
                                editData = editData.copy(model = targetName)
                            }
                        }
                        localModelCheck = AeginBridge.checkLocalModelAvailability(targetName)
                        capabilities = AeginBridge.getDeviceCapabilities()
                        if (status == "COMPLETED" && localModelCheck?.existsLocally == true) {
                            runConnectionTestAndPersist("On-Device Model", showFeedbackDialog = false)
                        } else {
                            refreshConfiguredAndTestedStates()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
    }

    LaunchedEffect(isEditModalVisible, editData.name, editData.model) {
        if (isEditModalVisible && editData.name == "On-Device Model") {
            try {
                val target = editData.model.ifBlank { capabilities.recommendedModel }
                localModelCheck = AeginBridge.checkLocalModelAvailability(target)
            } catch (_: Exception) {
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            biometricSupport = AeginBridge.getBiometricSupportStatus()
        } catch (_: Exception) {
            biometricSupport = com.reveila.aegin.bridge.BiometricSupportStatus(
                isSupported = false,
                reason = "Biometric authentication is unavailable on this device."
            )
        }
        isBiometricEnabled = biometricSupport.isSupported && AeginBridge.getStorageItem("use_biometrics") == "true"

        try {
            val status = AeginBridge.getEngineStatus()
            isRunning = status.initialized
            storageMountPath = status.storageMountPath
        } catch (_: Exception) {
            isRunning = true
        }

        try {
            capabilities = AeginBridge.getDeviceCapabilities()
        } catch (_: Exception) {
        }

        try {
            localModelCatalog = AeginBridge.getLocalModelCatalog()
        } catch (_: Exception) {
        }

        try {
            val v = AeginBridge.getVaultFolder()
            val effectivePath = v.resolvedPath.ifBlank { v.folder }
            if (effectivePath.isNotBlank()) vaultFolder = effectivePath
            vaultStatusNotice = v.statusNotice
            isVaultAppPrivate = v.isAppPrivateStorage
            isVaultWritable = v.isWritable
        } catch (_: Exception) {
        }

        try {
            // Fast delta-sync on Settings open so externally added/removed files refresh automatically
            AeginBridge.scanVault()
            val s = AeginBridge.getVaultStats()
            vaultDocCount = s.documentCount
            vaultChunkCount = s.chunkCount
        } catch (_: Exception) {
        }

        try {
            val aiDocsCfg = AeginBridge.getAiDocsFolder()
            aiDocsFolder = aiDocsCfg.resolvedPath.ifBlank { aiDocsCfg.folder }
            aiDocsDefaultPath = aiDocsCfg.defaultPath
            isAiDocsDefault = aiDocsCfg.isDefault
            isAiDocsWritable = aiDocsCfg.isWritable
            aiDocsStatusNotice = aiDocsCfg.statusNotice
            aiDocsFileCount = aiDocsCfg.fileCount
        } catch (_: Exception) {
        }

        try {
            val browserCfg = AeginBridge.getBrowserConfig()
            browserSearchUrlDraft = browserCfg.defaultSearchUrl
            savedBrowserSearchUrl = browserCfg.defaultSearchUrl
            if (browserCfg.presets.isNotEmpty()) {
                browserSearchPresets = browserCfg.presets
            }
        } catch (_: Exception) {
        }

        try {
            pairedStatus = AeginBridge.getPairedClusterStatus()
            desktopRemoteUrlDraft = pairedStatus.remoteUrl
        } catch (_: Exception) {
        }

        try {
            detectedLocalApps = AeginBridge.detectLocalDesktopLlmApps()
        } catch (_: Exception) {
        }

        try {
            val res = AeginBridge.invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
            val (parsed, wProv, gProv) = AeginBridge.parseLlmSettingsJson(res, capabilities)
            providersList.clear()
            providersList.addAll(parsed.filter { it.name != "Custom" })
            workerProvider = wProv
            governanceProvider = gProv
            governanceAction = AeginBridge.getGovernanceAction()
            assistantProvider = AeginBridge.extractAssistantLlm(res)
            // Select a model this device can actually use; never default to the embedded On-Device
            // Model on hardware that cannot run it (leave the selection empty and prompt instead).
            val preferredWorker = wProv.takeIf { it != "Auto" && it != "Disable" && providersList.any { p -> p.name == it } }
            selectedModelName = preferredWorker?.takeIf { name ->
                val p = providersList.firstOrNull { it.name.equals(name, ignoreCase = true) }
                val isLocalModel = p != null && (p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model")
                p != null && (!isLocalModel || capabilities.canRunLocalGguf)
            }
                ?: providersList
                    .filter { p -> p.name != "Disable" && p.name != "Custom" }
                    .firstOrNull { p ->
                        val isLocalModel = p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model"
                        if (isLocalModel && !capabilities.canRunLocalGguf) return@firstOrNull false
                        if (p.tested) return@firstOrNull true
                        if (isLocalModel) {
                            false
                        } else if (p.type.equals("Self-Hosted", ignoreCase = true)) {
                            p.endpoint.isNotBlank() && p.model.isNotBlank()
                        } else {
                            p.endpoint.isNotBlank() && p.model.isNotBlank() &&
                                p.apiKey.isNotBlank() && !p.apiKey.startsWith("REF:")
                        }
                    }
                    ?.name
                ?: ""
        } catch (_: Exception) {
            val (defaults, wProv, gProv) = AeginBridge.parseLlmSettingsJson("{}", capabilities)
            providersList.clear()
            providersList.addAll(defaults.filter { it.name != "Custom" })
            workerProvider = wProv
            governanceProvider = gProv
            governanceAction = AeginBridge.getGovernanceAction()
            selectedModelName = ""
        } finally {
            isLoadingProviders = false
            val localIdx = providersList.indexOfFirst { it.name.equals("On-Device Model", ignoreCase = true) }
            if (localIdx >= 0 && capabilities.recommendedModel.endsWith(".gguf", ignoreCase = true)) {
                val curLocal = providersList[localIdx]
                val staged = capabilities.stagedModels
                val curDownloaded = staged.any { it.equals(curLocal.model, ignoreCase = true) }
                if (!curDownloaded &&
                    (curLocal.model.isBlank() ||
                        curLocal.model.equals("gemma-2-2b-it-Q4_K_M.gguf", ignoreCase = true)) &&
                    !curLocal.model.equals(capabilities.recommendedModel, ignoreCase = true)
                ) {
                    providersList[localIdx] = curLocal.copy(model = capabilities.recommendedModel)
                }
            }
            try {
                localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
            } catch (_: Exception) {
            }
            refreshConfiguredAndTestedStates()
            // With verified/configured states now known, fall back to the best usable model when the
            // initial heuristic found none (never to an unsupported On-Device Model).
            if (selectedModelName.isBlank()) {
                selectedModelName = providersList
                    .filter { p -> p.name != "Disable" && p.name != "Custom" }
                    .firstOrNull { p ->
                        val isLocalModel = p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model"
                        val supported = !isLocalModel || capabilities.canRunLocalGguf
                        supported && testedMap[p.name] == true
                    }
                    ?.name
                    ?: providersList
                        .filter { p -> p.name != "Disable" && p.name != "Custom" }
                        .firstOrNull { p ->
                            val isLocalModel = p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model"
                            val supported = !isLocalModel || capabilities.canRunLocalGguf
                            supported && configuredMap[p.name] == true
                        }
                        ?.name
                    ?: ""
            }
            val localFile = activeLocalModelName()
            val localSafetyReady = (localModelCheck?.existsLocally == true) &&
                (localModelCatalog.firstOrNull {
                    it.effectiveFilename().equals(localFile, ignoreCase = true)
                }?.safetyReviewCapable ?: ModelTierCatalog.isSafetyReviewCapableModel(localFile))
            val hasPrivateSelfHosted = providersList.any { p ->
                p.type.equals("Self-Hosted", ignoreCase = true) &&
                    p.endpoint.isNotBlank() &&
                    p.model.isNotBlank() &&
                    !isPublicCloudEndpoint(p.endpoint)
            }
            if ((governanceProvider.equals("Auto", ignoreCase = true) && !localSafetyReady && !hasPrivateSelfHosted) ||
                (governanceProvider.equals("On-Device Model", ignoreCase = true) && !localSafetyReady)
            ) {
                governanceProvider = "Disable"
                persistSettingsPreservingAssistant()
            }
        }

        while (true) {
            try {
                val status = AeginBridge.getEngineStatus()
                isRunning = status.initialized
                storageMountPath = status.storageMountPath
                if (isRunning) {
                    val suspStr = AeginBridge.invoke("OrchestrationService", "isSuspended", emptyList())
                    isSuspended = suspStr.trim().equals("true", ignoreCase = true)
                }
            } catch (_: Exception) {
            }
            delay(4000L)
        }
    }

    fun isProviderConfigured(pName: String): Boolean {
        if (isLoadingProviders) return false
        if (pName == "Auto") return true
        if (pName == "Disable" || pName == "Custom" || pName == "+ New") return false
        val p = providersList.find { it.name == pName } ?: return false
        if (p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model") {
            return capabilities.canRunLocalGguf && (localModelCheck?.existsLocally == true)
        }
        if (p.type.equals("Self-Hosted", ignoreCase = true)) {
            return p.endpoint.isNotBlank() && p.model.isNotBlank()
        }
        if (configuredMap.containsKey(pName)) return configuredMap[pName] == true
        return p.endpoint.isNotBlank() && p.model.isNotBlank() && p.apiKey.isNotBlank() && !p.apiKey.startsWith("REF:")
    }

    fun isProviderTested(pName: String): Boolean {
        if (isLoadingProviders) return false
        if (pName == "Auto") return true
        if (!isProviderConfigured(pName)) return false
        return testedMap[pName] == true
    }

    fun eligibleCandidateNames(): List<String> =
        providersList.filter { it.name != "Disable" && it.name != "Custom" && isProviderTested(it.name) }.map { it.name }

    fun openAddNewProviderModal() {
        isAddingNewProvider = true
        editOriginalApiKey = ""
        editTestFeedback = null
        editData = LlmProviderConfig(
            name = "",
            type = "Cloud",
            provider = "OpenAI",
            endpoint = "https://api.openai.com/v1/chat/completions",
            model = "",
            modelOptions = emptyList(),
            temperature = 0.7,
            apiKey = "",
            intentOptions = AeginBridge.DEFAULT_CLOUD_INTENTS,
            tested = false,
            testedFingerprint = ""
        )
        isEditModalVisible = true
    }

    fun openEditModal(providerName: String) {
        if (providerName == "Disable" || providerName == "Auto" || providerName == "Custom") return
        val provider = providersList.find { it.name == providerName }
        if (provider != null) {
            isAddingNewProvider = false
            editOriginalApiKey = provider.apiKey
            val keyDisplay = if (provider.apiKey.startsWith("REF:")) "" else provider.apiKey
            val isLocal = provider.type.equals("Local", ignoreCase = true) || provider.name == "On-Device Model"
            val isSelfHosted = !isLocal && provider.type.equals("Self-Hosted", ignoreCase = true)
            val resolvedType = when {
                isLocal -> "Local"
                isSelfHosted -> "Self-Hosted"
                else -> "Cloud"
            }
            val initialIntents = provider.intentOptions.ifEmpty {
                if (isLocal || isSelfHosted) AeginBridge.DEFAULT_LOCAL_INTENTS else AeginBridge.DEFAULT_CLOUD_INTENTS
            }
            val currentlyTested = isProviderTested(provider.name)
            editTestFeedback = if (currentlyTested) {
                true to "Verified & ready for Worker / Governance."
            } else {
                null
            }
            editData = provider.copy(
                type = resolvedType,
                apiKey = if (isLocal) "" else keyDisplay,
                intentOptions = initialIntents,
                tested = currentlyTested,
                testedFingerprint = if (currentlyTested) provider.testedFingerprint else ""
            )
            isEditModalVisible = true
        }
    }

    fun effectiveDialogConfig(): LlmProviderConfig {
        val isLocal = editData.type.equals("Local", ignoreCase = true) || editData.name.trim() == "On-Device Model"
        val isSelfHosted = !isLocal && editData.type.equals("Self-Hosted", ignoreCase = true)
        val effectiveApiKey = when {
            isLocal -> ""
            editData.apiKey.isNotBlank() -> editData.apiKey.trim()
            editOriginalApiKey.startsWith("REF:") -> editOriginalApiKey
            else -> ""
        }
        return editData.copy(
            name = editData.name.trim(),
            type = when {
                isLocal -> "Local"
                isSelfHosted -> "Self-Hosted"
                else -> "Cloud"
            },
            provider = when {
                isLocal -> ""
                isSelfHosted -> "OpenAI"
                else -> editData.provider.ifBlank { editData.name.trim() }
            },
            model = editData.model.trim(),
            endpoint = editData.endpoint.trim(),
            apiKey = effectiveApiKey
        )
    }

    fun handleTestEditConnection() {
        val candidate = effectiveDialogConfig()
        if (candidate.name.isBlank()) {
            editTestFeedback = false to "Please enter a Provider Name before testing."
            return
        }
        scope.launch {
            isTestingEditConnection = true
            editTestFeedback = null
            try {
                if (candidate.type == "Local") {
                    localModelCheck = AeginBridge.checkLocalModelAvailability(candidate.model.ifBlank { capabilities.recommendedModel })
                }
                val result = AeginBridge.testProviderConnection(candidate)
                editTestFeedback = result.ok to result.message
                editData = editData.copy(
                    tested = result.ok,
                    testedFingerprint = if (result.ok) result.fingerprint else ""
                )
            } finally {
                isTestingEditConnection = false
            }
        }
    }

    fun handleSaveProviderEdit() {
        val candidate = effectiveDialogConfig()
        if (candidate.name.isBlank()) {
            showAlert(uiTextFor(settingsLanguage, "Validation error"), uiTextFor(settingsLanguage, "Please enter a provider name before saving."))
            return
        }
        if (isAddingNewProvider && providersList.any { it.name.equals(candidate.name, ignoreCase = true) }) {
            showAlert(uiTextFor(settingsLanguage, "Duplicate provider"), uiTextFormatFor(settingsLanguage, "A provider named '{0}' already exists.", candidate.name))
            return
        }
        val mergedOptions = if (candidate.model.isNotBlank() && candidate.modelOptions.none { it == candidate.model }) {
            candidate.modelOptions + candidate.model
        } else {
            candidate.modelOptions
        }
        val savedEdit = candidate.copy(modelOptions = mergedOptions)
        val idx = providersList.indexOfFirst { it.name.equals(savedEdit.name, ignoreCase = true) }
        if (idx >= 0) {
            providersList[idx] = savedEdit
        } else {
            providersList.add(savedEdit)
        }
        selectedModelName = savedEdit.name
        isAddingNewProvider = false
        isEditModalVisible = false
        scope.launch {
            try {
                if (savedEdit.name == "On-Device Model") {
                    val res = AeginBridge.checkLocalModelAvailability(savedEdit.model.ifBlank { capabilities.recommendedModel })
                    localModelCheck = res
                    val dlStatus = AeginBridge.observeLocalModelDownloadState().value.status
                val dlActive = dlStatus == "DOWNLOADING" || dlStatus == "VERIFYING"
                    if (!res.existsLocally && !dlActive && !savedEdit.endpoint.startsWith("http")) {
                        pendingModelDownloadPrompt = res
                    }
                }
                assistantProvider = workerProvider
                AeginBridge.setStorageItem("selected_llm_provider", workerProvider)
                AeginBridge.setStorageItem(
                    "selected_llm_mode",
                    when {
                        workerProvider.equals("Auto", ignoreCase = true) -> "auto"
                        workerProvider.equals("On-Device Model", ignoreCase = true) -> "local"
                        else -> "cloud"
                    }
                )
                persistSettingsPreservingAssistant()
                refreshConfiguredAndTestedStates()

                val isConf = configuredMap[savedEdit.name] == true
                if (savedEdit.tested && isConf) {
                    AeginBridge.setStorageItem("reveila_setup_completed", "true")
                } else if (!savedEdit.tested && isConf) {
                    val passed = runConnectionTestAndPersist(savedEdit.name, showFeedbackDialog = false)
                    if (!passed) {
                        showAlert(
                            uiTextFor(settingsLanguage, "Verification needed"),
                            uiTextFormatFor(settingsLanguage, "'{0}' was saved, but connection verification failed. Run Test connection before assigning it to Worker or Governance AI Model.", savedEdit.name)
                        )
                    }
                } else if (!savedEdit.tested) {
                    if (workerProvider.equals(savedEdit.name, ignoreCase = true)) workerProvider = "Auto"
                    if (governanceProvider.equals(savedEdit.name, ignoreCase = true)) governanceProvider = "Disable"
                    persistSettingsPreservingAssistant()
                    refreshConfiguredAndTestedStates()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun autoSaveAssignedModels(
        newWorker: String = workerProvider,
        newGovernance: String = governanceProvider
    ) {
        scope.launch {
            try {
                assistantProvider = newWorker
                AeginBridge.setStorageItem("selected_llm_provider", newWorker)
                AeginBridge.setStorageItem(
                    "selected_llm_mode",
                    when {
                        newWorker.equals("Auto", ignoreCase = true) -> "auto"
                        newWorker.equals("On-Device Model", ignoreCase = true) -> "local"
                        else -> "cloud"
                    }
                )
                persistSettingsPreservingAssistant()
                refreshConfiguredAndTestedStates()
            } catch (e: Exception) {
                showAlert(uiTextFor(settingsLanguage, "Error"), uiTextFormatFor(settingsLanguage, "Failed to save AI model assignment: {0}", e.message))
            }
        }
    }

    fun handleSaveAndScanVault(targetFolder: String = vaultFolder) {
        scope.launch {
            isVaultScanning = true
            try {
                val res = AeginBridge.setVaultFolder(targetFolder)
                val refreshedCfg = AeginBridge.getVaultFolder()
                val effectivePath = refreshedCfg.resolvedPath.ifBlank { res.folder.ifBlank { targetFolder } }
                vaultFolder = effectivePath
                vaultStatusNotice = refreshedCfg.statusNotice
                isVaultAppPrivate = refreshedCfg.isAppPrivateStorage
                isVaultWritable = refreshedCfg.isWritable
                val stats = AeginBridge.getVaultStats()
                vaultDocCount = stats.documentCount
                vaultChunkCount = stats.chunkCount
                val unextractableSuffix = if (res.unextractableFiles.isNotEmpty()) {
                    val sample = res.unextractableFiles.take(3).joinToString(", ")
                    val more = if (res.unextractableFiles.size > 3) " (+${res.unextractableFiles.size - 3} more)" else ""
                    "\n\n⚠️ ${res.unextractableFiles.size} file(s) had no extractable text (likely scanned or image-only PDF): $sample$more."
                } else {
                    ""
                }
                val noticeSuffix = if (refreshedCfg.statusNotice.isNotBlank()) "\n\n${refreshedCfg.statusNotice}" else ""
                showAlert(
                    uiTextFor(settingsLanguage, "Files indexed"),
                    uiTextFormatFor(settingsLanguage, "Knowledge Vault: '{0}'. Files indexed: {1}, searchable sections: {2}.", effectivePath, res.filesScanned, stats.chunkCount) + unextractableSuffix + noticeSuffix
                )
            } catch (e: Exception) {
                showAlert(uiTextFor(settingsLanguage, "Indexing error"), e.message ?: uiTextFor(settingsLanguage, "Failed to index Knowledge Vault."))
            } finally {
                isVaultScanning = false
            }
        }
    }

    val importFilesAlertTitle = uiText("Import Files")
    fun handleImportFilesToVault() {
        scope.launch {
            isImportingVaultFiles = true
            try {
                val result = AeginBridge.importFilesToVault()
                val refreshedCfg = AeginBridge.getVaultFolder()
                val effectivePath = refreshedCfg.resolvedPath.ifBlank { refreshedCfg.folder }
                if (effectivePath.isNotBlank()) vaultFolder = effectivePath
                vaultStatusNotice = refreshedCfg.statusNotice
                isVaultAppPrivate = refreshedCfg.isAppPrivateStorage
                isVaultWritable = refreshedCfg.isWritable
                val stats = AeginBridge.getVaultStats()
                vaultDocCount = stats.documentCount
                vaultChunkCount = stats.chunkCount
                if (result.importedCount > 0) {
                    showAlert(
                        "Files imported",
                        "${result.message}\n\nDocuments indexed: ${stats.documentCount} (${stats.chunkCount} searchable sections)."
                    )
                } else if (result.message.isNotBlank() && result.message != "No files selected.") {
                    showAlert(importFilesAlertTitle, result.message)
                }
            } catch (e: Exception) {
                showAlert(uiTextFor(settingsLanguage, "Import Error"), e.message ?: uiTextFor(settingsLanguage, "Failed to copy files into Knowledge Vault."))
            } finally {
                isImportingVaultFiles = false
            }
        }
    }

    fun handleToggleSuspend(value: Boolean) {
        scope.launch {
            try {
                AeginBridge.invoke("OrchestrationService", "toggleSuspend", listOf(value.toString()))
                isSuspended = value
                showAlert(
                    if (value) uiTextFor(settingsLanguage, "System suspended") else uiTextFor(settingsLanguage, "System resumed"),
                    if (value) uiTextFor(settingsLanguage, "All background AI tasks are paused.") else uiTextFor(settingsLanguage, "System restored to normal operation.")
                )
            } catch (e: Exception) {
                showAlert(uiTextFor(settingsLanguage, "Error"), uiTextFormatFor(settingsLanguage, "Failed to toggle suspend state: {0}", e.message))
            }
        }
    }

    fun toggleBiometrics(value: Boolean) {
        scope.launch {
            if (value) {
                val ok = AeginBridge.authenticateBiometric()
                isBiometricEnabled = ok
                AeginBridge.setStorageItem("use_biometrics", ok.toString())
            } else {
                isBiometricEnabled = false
                AeginBridge.setStorageItem("use_biometrics", "false")
            }
        }
    }

    Scaffold(
        containerColor = theme.bg,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(theme.bg),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val windowSizeClass = LocalAeginWindowSizeClass.current
                // Studio Header Bar + Segmented Pill Tab Bar (tinted header pane for light/dark contrast)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(theme.headerBg),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!windowSizeClass.hasPersistentNavChrome) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(theme.card)
                                    .border(1.dp, theme.glassBorder, CircleShape)
                                    .clickable { onClose() },
                                contentAlignment = Alignment.Center
                            ) {
                                AeginVectorIcon(
                                    type = AeginIconType.BACK,
                                    tint = theme.text,
                                    size = 15.dp
                                )
                            }
                        }
                        Column {
                            Text(
                                text = strings.settingsHeaderTitle,
                                color = theme.text,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Black
                            )
                            val fileCountLabel = if (vaultDocCount == 1) uiText("1 file") else "$vaultDocCount files"
                            Text(
                                text = uiTextFormat("Background AI: {0} • Knowledge Vault: {1}", AeginDisplayMapper.localize(AeginDisplayMapper.providerDisplayName(workerProvider), LocalAppLanguage.current), fileCountLabel),
                                color = theme.subText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Segmented Pill Tab Bar
                Row(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 4.dp, bottom = 10.dp)
                        .clip(CircleShape)
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, CircleShape)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tabs.forEach { tab ->
                        val isSelected = currentTab == tab
                        val tabLabel = when (tab) {
                            "General" -> strings.settingsTabGeneral
                            "Security" -> strings.settingsTabPrivacy
                            "Help" -> strings.settingsTabHelp
                            else -> strings.settingsTabDiagnostics
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) resolvedTheme.pillButton.primaryEnabledBrush
                                    else androidx.compose.ui.graphics.Brush.linearGradient(
                                        listOf(Color.Transparent, Color.Transparent)
                                    )
                                )
                                .clickable { selectTab(tab) }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tabLabel,
                                color = if (isSelected) resolvedTheme.pillButton.primaryEnabledText else theme.subText,
                                style = androidx.compose.ui.text.TextStyle(
                                    fontSize = 12.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                                        alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                                        trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both
                                    )
                                )
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(theme.border)
                )
                } // end Studio Header + Tab Bar Column

        // Content
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (currentTab == "General") {
                val eligibleModels = providersList.filter { it.name != "Disable" && it.name != "Custom" }

                // 0. LANGUAGE & VOICE LANGUAGE SELECTOR
                LanguageAndVoiceSettingsCard(
                    appLanguage = appLanguage,
                    onSelectAppLanguage = onSelectAppLanguage,
                    voiceLanguagePref = voiceLanguagePref,
                    onSelectVoiceLanguagePref = onSelectVoiceLanguagePref
                )

                // 1. UNIFIED AI SETUP (Model Catalog + Worker & Governance Assignments)
                AiSetupCard(
                    models = eligibleModels,
                    selectedModelName = selectedModelName,
                    testingModelName = testingModelFromCard,
                    localModelCheck = localModelCheck,
                    recommendedLocalModel = capabilities.recommendedModel,
                    isProviderConfigured = ::isProviderConfigured,
                    isProviderTested = ::isProviderTested,
                    onOpenSelectModal = { isModelCatalogModalVisible = true },
                    onOpenEditModal = ::openEditModal,
                    onTestConnection = { name ->
                        scope.launch { runConnectionTestAndPersist(name, showFeedbackDialog = true) }
                    },
                    onDownloadLocalModel = { refreshLocalModelCheckAndPrompt(promptIfMissing = true) },
                    onPauseLocalDownload = {
                        scope.launch {
                            val currentModel = AeginBridge.observeLocalModelDownloadState().value.modelName
                            AeginBridge.pauseLocalModelDownload(currentModel)
                            localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                            refreshConfiguredAndTestedStates()
                        }
                    },
                    onCancelLocalDownload = {
                        scope.launch {
                            val target = AeginBridge.observeLocalModelDownloadState().value.modelName.ifBlank { activeLocalModelName() }
                            AeginBridge.cancelLocalModelDownload(target)
                            localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                            capabilities = AeginBridge.getDeviceCapabilities()
                            refreshConfiguredAndTestedStates()
                        }
                    },
                    onOpenAddNewModal = ::openAddNewProviderModal,
                    workerProvider = workerProvider,
                    governanceProvider = governanceProvider,
                    governanceAction = governanceAction,
                    isEnterpriseEdition = appEdition.equals("enterprise", ignoreCase = true),
                    onGovernanceActionChange = { nextAction ->
                        governanceAction = nextAction
                        scope.launch { persistSettingsPreservingAssistant() }
                    },
                    isLoadingProviders = isLoadingProviders,
                    isWorkerVerified = isProviderTested(workerProvider),
                    isGovVerified = governanceProvider == "Disable" || isProviderTested(governanceProvider),
                    onOpenWorkerSelectModal = { isWorkerModalVisible = true },
                    onOpenGovSelectModal = { isGovModalVisible = true },
                    capabilities = capabilities,
                    localModelCatalog = localModelCatalog,
                    isInstallingRuntime = isInstallingLocalRuntime,
                    onInstallLocalRuntime = {
                        scope.launch {
                            isInstallingLocalRuntime = true
                            try {
                                val (ok, msg) = AeginBridge.installLocalRuntime()
                                capabilities = AeginBridge.getDeviceCapabilities()
                                localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                                refreshConfiguredAndTestedStates()
                                showAlert(if (ok) uiTextFor(settingsLanguage, "Runtime Installed") else uiTextFor(settingsLanguage, "Install Failed"), msg)
                            } catch (e: Exception) {
                                showAlert(uiTextFor(settingsLanguage, "Install Failed"), e.message ?: uiTextFor(settingsLanguage, "Unable to install On-Device AI runtime."))
                            } finally {
                                isInstallingLocalRuntime = false
                            }
                        }
                    }
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.VAULT,
                        text = uiText("Knowledge Vault (Reference Library)"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Your curated, read-only reference library (authoritative docs such as policies, specs, manuals, and records). Aegin searches relevant files on demand — pin specific files or subfolders to a Space for active working context. Supports PDF, DOCX, TXT, MD, CSV, JSON, XML, YAML, and HTML."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )

                    OutlinedTextField(
                        value = vaultFolder,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text(uiText("Active Folder Path"), color = theme.subText) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedContainerColor = theme.inputBg,
                            unfocusedContainerColor = theme.inputBg,
                            focusedBorderColor = theme.primary,
                            unfocusedBorderColor = theme.border
                        )
                    )

                    if (vaultStatusNotice.isNotBlank()) {
                        val noticeColor = if (!isVaultWritable) theme.danger else Color(0xFFF59E0B)
                        Text(
                            text = "${if (!isVaultWritable) "⚠️" else "ℹ️"} $vaultStatusNotice",
                            color = noticeColor,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(noticeColor.copy(alpha = 0.08f))
                                .border(1.dp, noticeColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val normalizedVault = vaultFolder.trim().replace('\\', '/').trimEnd('/')
                        val isDefaultSelected = normalizedVault.equals("Documents/Reveila", ignoreCase = true) ||
                            normalizedVault.equals("Documents/Reveila Vault", ignoreCase = true) ||
                            normalizedVault.equals("Documents/ReveilaVault", ignoreCase = true) ||
                            normalizedVault.endsWith("/Documents/Reveila", ignoreCase = true) ||
                            normalizedVault.endsWith("/reveila/ReveilaVault", ignoreCase = true)
                        val isCustomSelected = !isDefaultSelected

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (isDefaultSelected) theme.primary.copy(alpha = 0.15f) else theme.inputBg)
                                .border(
                                    1.dp,
                                    if (isDefaultSelected) theme.primary else theme.border,
                                    CircleShape
                                )
                                .clickable {
                                    vaultFolder = "Documents/Reveila"
                                    scope.launch {
                                        AeginBridge.ensureVaultDirectory("Documents/Reveila")
                                    }
                                    handleSaveAndScanVault("Documents/Reveila")
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Default",
                                color = if (isDefaultSelected) theme.primary else theme.subText,
                                fontWeight = if (isDefaultSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (isCustomSelected) theme.primary.copy(alpha = 0.15f) else theme.inputBg)
                                .border(
                                    1.dp,
                                    if (isCustomSelected) theme.primary else theme.border,
                                    CircleShape
                                )
                                .clickable {
                                    showCustomVaultDialog = true
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Custom",
                                color = if (isCustomSelected) theme.primary else theme.subText,
                                fontWeight = if (isCustomSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(theme.inputBg)
                                .padding(12.dp)
                        ) {
                            Text(uiText("Documents"), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = "$vaultDocCount",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Black,
                                color = theme.text
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(theme.inputBg)
                                .padding(12.dp)
                        ) {
                            Text(uiText("Indexed Sections"), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = "$vaultChunkCount",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Black,
                                color = theme.text
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(resolvedTheme.pillButton.primaryEnabledBrush)
                                .clickable(enabled = !isVaultScanning && !isImportingVaultFiles) { handleSaveAndScanVault() }
                                .pillMinWidthAtLeastHeight()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isVaultScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = resolvedTheme.pillButton.primaryEnabledText
                                )
                            } else {
                                Text(
                                    text = "Re-Index",
                                    color = resolvedTheme.pillButton.primaryEnabledText,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(theme.cyan.copy(alpha = 0.14f))
                                .border(1.dp, theme.cyan.copy(alpha = 0.5f), CircleShape)
                                .clickable(enabled = !isImportingVaultFiles && !isVaultScanning) { handleImportFilesToVault() }
                                .pillMinWidthAtLeastHeight()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isImportingVaultFiles) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = theme.cyan
                                )
                            } else {
                                AeginIconLabel(
                                    icon = AeginIconType.PLUS,
                                    text = uiText("Import Files"),
                                    tint = theme.cyan,
                                    iconSize = 13.dp,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    spacing = 5.dp
                                )
                            }
                        }
                    }
                }

                // AI Generated Docs (Persistent AI Memory) Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.CLIPBOARD,
                        text = uiText("AI Generated Docs (AI Memory)"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Stores Aegin's outputs and persistent AI memory — including summaries, drafted documents, saved notes, exports, and personal profile details you ask Aegin to remember."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )

                    OutlinedTextField(
                        value = aiDocsFolder,
                        onValueChange = { aiDocsFolder = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text(uiText("AI Generated Docs Folder Path"), color = theme.subText) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedContainerColor = theme.inputBg,
                            unfocusedContainerColor = theme.inputBg,
                            focusedBorderColor = theme.primary,
                            unfocusedBorderColor = theme.border
                        )
                    )

                    if (aiDocsStatusNotice.isNotBlank()) {
                        val noticeColor = if (!isAiDocsWritable) theme.danger else Color(0xFFF59E0B)
                        Text(
                            text = "${if (!isAiDocsWritable) "⚠️" else "ℹ️"} $aiDocsStatusNotice",
                            color = noticeColor,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(noticeColor.copy(alpha = 0.08f))
                                .border(1.dp, noticeColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isCustomAiDocs = !isAiDocsDefault
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (isAiDocsDefault) theme.primary.copy(alpha = 0.15f) else theme.inputBg)
                                .border(
                                    1.dp,
                                    if (isAiDocsDefault) theme.primary else theme.border,
                                    CircleShape
                                )
                                .clickable(enabled = !isSavingAiDocs) {
                                    scope.launch {
                                        isSavingAiDocs = true
                                        try {
                                            val cfg = AeginBridge.resetAiDocsFolderToDefault()
                                            aiDocsFolder = cfg.resolvedPath.ifBlank { cfg.folder }
                                            aiDocsDefaultPath = cfg.defaultPath
                                            isAiDocsDefault = cfg.isDefault
                                            isAiDocsWritable = cfg.isWritable
                                            aiDocsStatusNotice = cfg.statusNotice
                                            aiDocsFileCount = cfg.fileCount
                                            showAlert(uiTextFor(settingsLanguage, "AI Generated Docs"), uiTextFormatFor(settingsLanguage, "Reset to default persistent folder:\n{0}", cfg.resolvedPath))
                                        } catch (e: Exception) {
                                            showAlert(uiTextFor(settingsLanguage, "AI Generated Docs"), uiTextFormatFor(settingsLanguage, "Failed to reset folder: {0}", e.message ?: uiTextFor(settingsLanguage, "Unknown error")))
                                        } finally {
                                            isSavingAiDocs = false
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Default",
                                color = if (isAiDocsDefault) theme.primary else theme.subText,
                                fontWeight = if (isAiDocsDefault) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (isCustomAiDocs) theme.primary.copy(alpha = 0.15f) else theme.inputBg)
                                .border(
                                    1.dp,
                                    if (isCustomAiDocs) theme.primary else theme.border,
                                    CircleShape
                                )
                                .clickable(enabled = !isSavingAiDocs) {
                                    showCustomAiDocsDialog = true
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Custom",
                                color = if (isCustomAiDocs) theme.primary else theme.subText,
                                fontWeight = if (isCustomAiDocs) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(resolvedTheme.pillButton.primaryEnabledBrush)
                                .clickable(enabled = !isSavingAiDocs) {
                                    scope.launch {
                                        isSavingAiDocs = true
                                        try {
                                            val cfg = AeginBridge.setAiDocsFolder(aiDocsFolder)
                                            aiDocsFolder = cfg.resolvedPath.ifBlank { cfg.folder }
                                            aiDocsDefaultPath = cfg.defaultPath
                                            isAiDocsDefault = cfg.isDefault
                                            isAiDocsWritable = cfg.isWritable
                                            aiDocsStatusNotice = cfg.statusNotice
                                            aiDocsFileCount = cfg.fileCount
                                            showAlert(uiTextFor(settingsLanguage, "AI Generated Docs"), uiTextFormatFor(settingsLanguage, "Saved AI Generated Docs folder:\n{0}", cfg.resolvedPath))
                                        } catch (e: Exception) {
                                            showAlert(uiTextFor(settingsLanguage, "AI Generated Docs"), uiTextFormatFor(settingsLanguage, "Failed to save folder: {0}", e.message ?: uiTextFor(settingsLanguage, "Unknown error")))
                                        } finally {
                                            isSavingAiDocs = false
                                        }
                                    }
                                }
                                .pillMinWidthAtLeastHeight()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSavingAiDocs) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = resolvedTheme.pillButton.primaryEnabledText
                                )
                            } else {
                                Text(
                                    text = uiText("Save Path"),
                                    color = resolvedTheme.pillButton.primaryEnabledText,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp,
                                    maxLines = 1
                                )
                            }
                        }

                        Text(
                            text = if (aiDocsFileCount == 1) uiTextFormat("{0} file saved", aiDocsFileCount) else uiTextFormat("{0} files saved", aiDocsFileCount),
                            color = theme.subText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Web Search Default URL Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.GLOBE,
                        text = uiText("Web Search"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Choose the default search engine used for web and news lookups. Individual tasks (like News Brief) can override this with their own saved URL."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    var userDefinedSearchSelected by remember { mutableStateOf(false) }
                    val knownPresetUrls = remember(browserSearchPresets) {
                        browserSearchPresets.mapNotNull { it.url.trim().takeIf { u -> u.isNotEmpty() } }.toSet()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        browserSearchPresets.forEach { preset ->
                            val isCustomPreset = preset.id == "custom" || preset.url.isBlank()
                            val trimmedDraft = browserSearchUrlDraft.trim()
                            val selected = if (isCustomPreset) {
                                userDefinedSearchSelected || (trimmedDraft.isNotEmpty() && trimmedDraft !in knownPresetUrls)
                            } else {
                                !userDefinedSearchSelected && trimmedDraft == preset.url
                            }
                            AeginPillButton(
                                text = preset.label,
                                onClick = {
                                    if (isCustomPreset) {
                                        userDefinedSearchSelected = true
                                        if (browserSearchUrlDraft.isBlank()) {
                                            browserSearchUrlDraft = com.reveila.aegin.bridge.BrowserSearchConfig.DEFAULT_DUCKDUCKGO_URL
                                        }
                                    } else {
                                        userDefinedSearchSelected = false
                                        browserSearchUrlDraft = preset.url
                                        scope.launch {
                                            isSavingBrowserSearch = true
                                            try {
                                                val saved = AeginBridge.saveBrowserConfig(preset.url)
                                                browserSearchUrlDraft = saved.defaultSearchUrl
                                                savedBrowserSearchUrl = saved.defaultSearchUrl
                                            } catch (e: Exception) {
                                                showAlert(uiTextFor(settingsLanguage, "Save Error"), e.message ?: uiTextFor(settingsLanguage, "Could not save web search URL."))
                                            } finally {
                                                isSavingBrowserSearch = false
                                            }
                                        }
                                    }
                                },
                                selected = selected,
                                variant = AeginPillButtonVariant.SURFACE,
                                fontSize = 11.sp
                            )
                        }
                    }
                    OutlinedTextField(
                        value = browserSearchUrlDraft,
                        onValueChange = {
                            browserSearchUrlDraft = it
                            val trimmed = it.trim()
                            if (trimmed.isNotEmpty() && trimmed !in knownPresetUrls) {
                                userDefinedSearchSelected = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        placeholder = {
                            Text(
                                "Enter a search URL template with {query} (defaults to DuckDuckGo)",
                                color = theme.subText,
                                fontSize = 12.sp
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedContainerColor = theme.inputBg,
                            unfocusedContainerColor = theme.inputBg,
                            focusedBorderColor = theme.cyan,
                            unfocusedBorderColor = theme.border
                        )
                    )
                    val hasUnsavedCustomSearchUrl = browserSearchUrlDraft.trim() != savedBrowserSearchUrl.trim()
                    if (userDefinedSearchSelected || hasUnsavedCustomSearchUrl) {
                        AeginPillButton(
                            text = when {
                                isSavingBrowserSearch -> "Saving..."
                                !hasUnsavedCustomSearchUrl -> "Saved"
                                else -> "Save Search URL"
                            },
                            variant = AeginPillButtonVariant.PRIMARY,
                            enabled = !isSavingBrowserSearch && hasUnsavedCustomSearchUrl,
                            fontSize = 12.sp,
                            onClick = {
                                scope.launch {
                                    isSavingBrowserSearch = true
                                    try {
                                        val effectiveUrl = browserSearchUrlDraft.trim()
                                            .ifBlank { com.reveila.aegin.bridge.BrowserSearchConfig.DEFAULT_DUCKDUCKGO_URL }
                                        val saved = AeginBridge.saveBrowserConfig(effectiveUrl)
                                        browserSearchUrlDraft = saved.defaultSearchUrl
                                        savedBrowserSearchUrl = saved.defaultSearchUrl
                                        showAlert(
                                            uiTextFor(settingsLanguage, "Web Search Updated"),
                                            uiTextFormatFor(settingsLanguage, "Default web search URL saved:\n{0}", saved.defaultSearchUrl)
                                        )
                                    } catch (e: Exception) {
                                        showAlert(uiTextFor(settingsLanguage, "Save Error"), e.message ?: uiTextFor(settingsLanguage, "Could not save web search URL."))
                                    } finally {
                                        isSavingBrowserSearch = false
                                    }
                                }
                            }
                        )
                    }
                }

                // 0c. CONNECT APPS (Plugin-Driven Chat Connectors: type = "chat-connector")
                ChatConnectorPluginsCard(
                    connectors = chatConnectors,
                    selectedConnectorId = selectedConnectorId,
                    testingConnectorId = testingConnectorId,
                    onSelectConnector = { selectedConnectorId = it },
                    onAddNewConnector = { showAddConnectorDialog = true },
                    onToggleEnabled = { connector, enabled ->
                        chatConnectors = chatConnectors.map {
                            if (it.pluginId == connector.pluginId) it.copy(enabled = enabled) else it
                        }
                        scope.launch {
                            val (ok, msg) = AeginBridge.saveChatConnectorConfig(
                                pluginId = connector.pluginId,
                                enabled = enabled,
                                values = connector.values
                            )
                            if (ok) {
                                chatConnectors = AeginBridge.listChatConnectors()
                            } else {
                                showAlert(uiTextFor(settingsLanguage, "Save Failed"), msg)
                            }
                        }
                    },
                    onConfigure = { connector -> editingChatConnector = connector },
                    onTest = { connector ->
                        scope.launch {
                            testingConnectorId = connector.pluginId
                            try {
                                val (ok, msg) = AeginBridge.testChatConnector(connector.pluginId)
                                showAlert(if (ok) uiTextFor(settingsLanguage, "Connector Test Passed") else uiTextFor(settingsLanguage, "Connector Test Failed"), msg)
                            } finally {
                                testingConnectorId = null
                            }
                        }
                    }
                )

                editingChatConnector?.let { connectorToEdit ->
                    ChatConnectorConfigDialog(
                        connector = connectorToEdit,
                        isSaving = isSavingConnector,
                        onDismiss = { editingChatConnector = null },
                        onSave = { enabled, updatedValues ->
                            scope.launch {
                                isSavingConnector = true
                                try {
                                    val (ok, msg) = AeginBridge.saveChatConnectorConfig(
                                        pluginId = connectorToEdit.pluginId,
                                        enabled = enabled,
                                        values = updatedValues
                                    )
                                    if (ok) {
                                        chatConnectors = AeginBridge.listChatConnectors()
                                        editingChatConnector = null
                                        showAlert(uiTextFor(settingsLanguage, "Connector Saved"), uiTextFormatFor(settingsLanguage, "{0} settings stored securely.", connectorToEdit.displayName))
                                    } else {
                                        showAlert(uiTextFor(settingsLanguage, "Save Failed"), msg)
                                    }
                                } finally {
                                    isSavingConnector = false
                                }
                            }
                        }
                    )
                }

                if (showAddConnectorDialog) {
                    AlertDialog(
                        onDismissRequest = { showAddConnectorDialog = false },
                        title = { Text(uiText("Add Chat Connector Plugin")) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = uiText("Aegin discovers external chat connectors as standard Reveila Plugins with \"type\": \"chat-connector\"."),
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = uiText("To add Slack, Teams, WhatsApp, Telegram, or Discord:\n") +
                                        "1. Place the plugin manifest JSON (declaring \"type\": \"chat-connector\" and \"configFields\") in <system.home>/configs/plugins/.\n" +
                                        "2. Place its plugin JAR in <system.home>/plugins/.\n" +
                                        "3. Click Rescan Plugins below — it will appear in the Connect Apps dropdown with its own configuration form.",
                                    fontSize = 12.sp,
                                    color = theme.subText
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        chatConnectors = AeginBridge.listChatConnectors()
                                        if (chatConnectors.none { it.pluginId == selectedConnectorId }) {
                                            selectedConnectorId = chatConnectors.firstOrNull()?.pluginId ?: "EmailConnector"
                                        }
                                        showAddConnectorDialog = false
                                    }
                                }
                            ) {
                                Text(uiText("Rescan Plugins"))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showAddConnectorDialog = false }) {
                                Text(uiText("Close"))
                            }
                        }
                    )
                }

                // 0b. DESKTOP COMPANION PAIRING (Desktop Lead / Pair Desktop)
                DesktopCompanionPairingCard(
                    pairedStatus = pairedStatus,
                    desktopRemoteUrlDraft = desktopRemoteUrlDraft,
                    onDesktopRemoteUrlChange = { desktopRemoteUrlDraft = it },
                    pairingInputDraft = pairingInputDraft,
                    onPairingInputChange = { pairingInputDraft = it },
                    isPairingBusy = isPairingBusy,
                    onEnableDesktopLead = {
                        scope.launch {
                            isPairingBusy = true
                            try {
                                pairedStatus = AeginBridge.enableDesktopLeadMode(
                                    port = pairedStatus.port,
                                    remoteUrl = desktopRemoteUrlDraft
                                )
                            } catch (e: Exception) {
                                showAlert(uiTextFor(settingsLanguage, "Lead Mode Error"), e.message ?: uiTextFor(settingsLanguage, "Failed to start Cluster Lead."))
                            } finally {
                                isPairingBusy = false
                            }
                        }
                    },
                    onDisablePairedMode = {
                        scope.launch {
                            isPairingBusy = true
                            try {
                                pairedStatus = AeginBridge.disablePairedClusterMode()
                            } finally {
                                isPairingBusy = false
                            }
                        }
                    },
                    onScanWifi = {
                        scope.launch {
                            isPairingBusy = true
                            try {
                                val found = AeginBridge.discoverLanDesktopLeads()
                                if (found.isNotEmpty()) {
                                    pairingInputDraft = found.first()
                                    showAlert(uiTextFor(settingsLanguage, "Lead Node Found"), uiTextFormatFor(settingsLanguage, "Discovered a Cluster Lead on Wi-Fi: {0}", found.first()))
                                } else {
                                    showAlert(uiTextFor(settingsLanguage, "Not Found"), uiTextFor(settingsLanguage, "No Cluster Lead found on Wi-Fi. Ensure a Lead Node is active on the same network."))
                                }
                            } finally {
                                isPairingBusy = false
                            }
                        }
                    },
                    onPairDesktop = {
                        scope.launch {
                            isPairingBusy = true
                            try {
                                pairedStatus = AeginBridge.pairWithDesktop(pairingInputDraft)
                                showAlert(uiTextFor(settingsLanguage, "Cluster Connection"), pairedStatus.statusMessage)
                            } catch (e: Exception) {
                                showAlert(uiTextFor(settingsLanguage, "Connection Failed"), e.message ?: uiTextFor(settingsLanguage, "Unable to connect to Cluster Lead."))
                            } finally {
                                isPairingBusy = false
                            }
                        }
                    }
                )

                // 0. APPEARANCE & CORPORATE BRAND THEME (app_theme.json)
                if (availableThemePresets.isNotEmpty()) {
                    AppearanceThemeCard(
                        presets = availableThemePresets,
                        selectedPresetId = selectedThemePresetId,
                        isDarkMode = isDarkMode,
                        onSelectPreset = onSelectThemePreset,
                        onToggleDarkMode = onToggleDarkMode
                    )
                }

                // 0b. COMPANION PERSONALITY SELECTOR (Classic Dog, Lumi Fox, Nyx Owl, A + Key)
                val companionController = com.reveila.aegin.ui.mascot.LocalAeginMascotController.current
                val companionState by companionController.state.collectAsState()
                com.reveila.aegin.ui.components.CompanionSelectorCard(
                    selectedSpecies = companionState.species,
                    onSelectSpecies = { species ->
                        companionController.setSpecies(species)
                        scope.launch {
                            AeginBridge.setStorageItem("aegin_companion_species", species.id)
                        }
                    }
                )

            }


            if (currentTab == "Security") {
                // 1. QUICK PRIVACY CONTROLS (most frequently used toggles on top)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.LOCK,
                        text = uiText("Quick Privacy Controls"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.inputBg)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = uiText("Pause Background AI"),
                                color = theme.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = uiText("Temporarily pause scheduled tasks and document indexing."),
                                color = theme.subText,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Switch(
                            checked = isSuspended,
                            onCheckedChange = { handleToggleSuspend(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = theme.primary,
                                uncheckedThumbColor = theme.subText,
                                uncheckedTrackColor = theme.card,
                                uncheckedBorderColor = theme.border
                            )
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.inputBg)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = uiText("Biometric App Lock"),
                                color = if (biometricSupport.isSupported) theme.text else theme.subText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (biometricSupport.isSupported) {
                                    uiText("Require fingerprint or face authentication when opening Aegin.")
                                } else {
                                    biometricSupport.reason.ifBlank { uiText("Not supported on this device.") }
                                },
                                color = theme.subText,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Switch(
                            checked = biometricSupport.isSupported && isBiometricEnabled,
                            enabled = biometricSupport.isSupported,
                            onCheckedChange = { if (biometricSupport.isSupported) toggleBiometrics(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = theme.primary,
                                uncheckedThumbColor = theme.subText,
                                uncheckedTrackColor = theme.card,
                                uncheckedBorderColor = theme.border
                            )
                        )
                    }
                }

                // 2. SECURITY EVENTS (activity, approvals & protections)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.CLIPBOARD,
                        text = uiText("Privacy & Safety Audit Logs"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Inspect active on-device privacy protections, pending action approvals, and recent safety audit events."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    AeginPillButton(
                        text = uiText("Open Audit Logs"),
                        onClick = { onOpenSecurityPortal() },
                        variant = AeginPillButtonVariant.SURFACE,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                // 3. GOVERNANCE POLICY (detailed rules & risk thresholds)
                GovernancePolicyEditorCard(
                    policy = governancePolicy,
                    appEdition = appEdition,
                    isSaving = isSavingGovernancePolicy,
                    onSavePolicy = { updated ->
                        scope.launch {
                            isSavingGovernancePolicy = true
                            try {
                                val (ok, msg) = AeginBridge.saveGovernancePolicy(updated)
                                if (ok) {
                                    governancePolicy = AeginBridge.getGovernancePolicy()
                                    showAlert(uiTextFor(settingsLanguage, "Policy Saved"), msg)
                                } else {
                                    showAlert(uiTextFor(settingsLanguage, "Save Failed"), msg)
                                }
                            } finally {
                                isSavingGovernancePolicy = false
                            }
                        }
                    },
                    onResetDefaults = {
                        scope.launch {
                            isSavingGovernancePolicy = true
                            try {
                                val (ok, msg) = AeginBridge.resetGovernancePolicy()
                                if (ok) {
                                    governancePolicy = AeginBridge.getGovernancePolicy()
                                    showAlert(uiTextFor(settingsLanguage, "Policy Reset"), msg)
                                } else {
                                    showAlert(uiTextFor(settingsLanguage, "Reset Failed"), msg)
                                }
                            } finally {
                                isSavingGovernancePolicy = false
                            }
                        }
                    }
                )
            }

            if (currentTab == "Advanced") {
                // 1. SYSTEM & ENGINE HEALTH (at-a-glance status tiles + quick index sync)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val engineStatusLabel = when {
                        !isRunning -> uiText("Stopped")
                        isSuspended -> uiText("Paused")
                        else -> uiText("Healthy")
                    }
                    val engineStatusColor = when {
                        !isRunning -> theme.danger
                        isSuspended -> theme.warning
                        else -> theme.success
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AeginIconLabel(
                            icon = AeginIconType.BOLT,
                            text = uiText("System Health"),
                            tint = theme.cyan,
                            textColor = theme.text,
                            iconSize = 15.dp,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = engineStatusLabel,
                            color = engineStatusColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(engineStatusColor.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Edition"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = appEdition.replaceFirstChar { it.uppercase() },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.text
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Cluster Mode"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            val linked = pairedStatus.isServerRunning || pairedStatus.leaderReachable
                            Text(
                                text = if (linked) "Connected" else "Standalone",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (linked) theme.success else theme.text
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Knowledge Index"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = uiTextFormat("{0} files • {1} sections", vaultDocCount, vaultChunkCount),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.text
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(resolvedTheme.pillButton.primaryEnabledBrush)
                            .clickable {
                                scope.launch {
                                    try {
                                        AeginBridge.invoke("OrchestrationService", "triggerVaultScan", emptyList())
                                        AeginBridge.scanVault()
                                        val stats = AeginBridge.getVaultStats()
                                        vaultDocCount = stats.documentCount
                                        vaultChunkCount = stats.chunkCount
                                        showAlert(uiTextFor(settingsLanguage, "Index Sync"), uiTextFormatFor(settingsLanguage, "Knowledge Vault scan completed ({0} files, {1} sections).", vaultDocCount, vaultChunkCount))
                                    } catch (e: Exception) {
                                        showAlert(uiTextFor(settingsLanguage, "Scan Failed"), e.message ?: uiTextFor(settingsLanguage, "Error triggering scan"))
                                    }
                                }
                            }
                            .pillMinWidthAtLeastHeight()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = uiText("Re-Scan Knowledge Index"),
                            color = resolvedTheme.pillButton.primaryEnabledText,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 1b. SELF-HEALING & SELF-IMPROVEMENT (error-watching & self-forging sub-items)
                com.reveila.aegin.ui.components.SelfHealingAndImprovementCard(
                    onNotify = { title, msg -> showAlert(title, msg) }
                )

                // 2. ON-DEVICE AI HARDWARE READINESS (scannable metric tiles)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AeginIconLabel(
                            icon = AeginIconType.PULSE,
                            text = uiText("On-Device AI Readiness"),
                            tint = theme.cyan,
                            textColor = theme.text,
                            iconSize = 15.dp,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val readyColor = if (capabilities.canRunLocalGguf) theme.success else theme.warning
                        Text(
                            text = if (capabilities.canRunLocalGguf) "Ready" else "Limited",
                            color = readyColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(readyColor.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Hardware Tier"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = AeginDisplayMapper.localize(AeginDisplayMapper.hardwareTier(capabilities.hardwareTier), LocalAppLanguage.current),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.text
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Recommended Model"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = AeginDisplayMapper.modelDisplayName(capabilities.recommendedModel),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    val gpuSummary = when {
                        capabilities.hasDiscreteGpu && capabilities.gpuName.isNotBlank() ->
                            "${capabilities.gpuName} (${capabilities.gpuVramGb} GB)"
                        capabilities.hasUnifiedMemoryGpu ->
                            "${capabilities.gpuName.ifBlank { "Unified GPU" }} (${capabilities.gpuVramGb} GB)"
                        capabilities.supportsVulkanCompute -> "Vulkan"
                        else -> "CPU"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Memory (RAM)"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = uiTextFormat("{0} GB free / {1} GB", capabilities.availableRamGb, capabilities.totalRamGb),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.text
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .padding(10.dp)
                        ) {
                            Text(uiText("Disk Storage"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                            Text(
                                text = uiTextFormat("{0} GB free", capabilities.freeDiskGb),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.text
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.inputBg)
                            .padding(10.dp)
                    ) {
                        Text(uiText("Processor & Graphics"), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = theme.subText)
                        Text(
                            text = uiTextFormat("{0}{1} • {2}", capabilities.cpuAbi, if (capabilities.cpuCores > 0) uiTextFormat(" ({0} cores)", capabilities.cpuCores) else "", gpuSummary),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = theme.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (capabilities.downgradedReason.isNotBlank()) {
                        Text(
                            text = "ℹ️ ${capabilities.downgradedReason}",
                            color = theme.warning,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }

                // 3. STORAGE LOCATIONS (quiet technical reference for debugging)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.VAULT,
                        text = uiText("Storage Locations"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(uiText("Offline Models"), color = theme.subText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = capabilities.modelsStagingPath.ifBlank { "$storageMountPath/models" },
                            color = theme.text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(uiText("Knowledge Vault"), color = theme.subText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = vaultFolder,
                            color = theme.text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(uiText("System Data"), color = theme.subText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = storageMountPath,
                            color = theme.text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }

                // 4. DANGER ZONE (Reset at the very bottom)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.danger.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.WARNING,
                        text = uiText("Reset Application"),
                        tint = theme.danger,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Choose between a soft reset (keeps downloaded models & Knowledge Vault) or a full factory reset."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(theme.danger.copy(alpha = 0.14f))
                            .border(1.dp, theme.danger.copy(alpha = 0.55f), CircleShape)
                            .clickable { showConfirmResetDialog = true }
                            .pillMinWidthAtLeastHeight()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = uiText("Reset Options..."),
                            color = theme.danger,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (currentTab == "Help") {
                var buildVersion by remember { mutableStateOf("") }
                LaunchedEffect(Unit) {
                    buildVersion = AeginBridge.getBuildVersion()
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.warning.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = uiText("AI Disclaimer"),
                        color = theme.warning,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Aegin relies on Large Language Models (LLMs) for reasoning, summarization, and action decisions, so the quality and reliability of outcomes depend directly on the capabilities of the LLM you configure. While AI is powerful, it can still make mistakes — always apply your own judgment and verify any result that does not make sense. If you notice unexpected behavior such as hallucinations, fabricated facts, or stubborn tool-calling loops, try upgrading or switching to a more capable LLM (or using Reset Context to start fresh) before contacting support."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = strings.helpVoiceTitle,
                        color = theme.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = strings.helpVoiceIntro,
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        text = strings.helpVoiceAudioModes,
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        text = strings.helpVoiceWakeWords,
                        color = theme.text,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                    Text(
                        text = strings.helpVoiceControls,
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = uiText("How Your 3 Document Folders Work"),
                        color = theme.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("1. Knowledge Vault (Reference Library — Truth)\nCurated, read-only reference docs (policies, contracts, manuals, records) in Documents/Reveila (or your custom folder). Aegin searches relevant files on demand and never modifies them. Auto-syncs when you return to the app."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        text = uiText("2. Space Working Docs (Active Source Inputs)\nFiles attached via + in chat or placed in Documents/Reveila-Working/<space>/. Isolated per Space so temporary statements, receipts, or drafts never pollute your Reference Library. Read live on every turn."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Text(
                        text = uiText("3. AI Memory (AI Generated Docs)\nAegin's read/write folder (Documents/Reveila-Memory) for summaries, reports, notes, and personal details you ask Aegin to remember permanently. Read live — edit or delete files anytime in your OS file manager."),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                // Aegin Support Plan, Priority Tickets & Skills Store
                SupportPlanAndSkillsSection(
                    buildVersion = buildVersion,
                    onOpenSkillsStore = { showSkillsStoreModal = true }
                )

                // Sovereign In-App Updates (Direct/Sideload APK, Desktop Installer, or Store Redirect)
                var appUpdateStatus by remember { mutableStateOf<com.reveila.aegin.bridge.AppUpdateStatus?>(null) }
                var isCheckingAppUpdate by remember { mutableStateOf(false) }
                var isInstallingAppUpdate by remember { mutableStateOf(false) }
                var appUpdateFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.border, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = uiText("App Updates"),
                                color = theme.text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = buildString {
                                    append("Current version: ${buildVersion.ifBlank { appUpdateStatus?.currentVersion ?: "1.0.0" }}")
                                    appUpdateStatus?.distributionChannel?.takeIf { it.isNotBlank() }?.let { ch ->
                                        val label = when (ch) {
                                            "direct" -> "Direct / Sideload"
                                            "play" -> "Google Play"
                                            "desktop" -> "Desktop"
                                            "appstore" -> "App Store"
                                            else -> ch
                                        }
                                        append(" • $label")
                                    }
                                },
                                color = theme.subText,
                                fontSize = 11.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                                .clickable(enabled = !isCheckingAppUpdate && !isInstallingAppUpdate) {
                                    scope.launch {
                                        isCheckingAppUpdate = true
                                        appUpdateFeedback = null
                                        try {
                                            appUpdateStatus = AeginBridge.checkForAppUpdate()
                                        } catch (e: Exception) {
                                            appUpdateFeedback = false to (e.message ?: "Unable to check for updates.")
                                        } finally {
                                            isCheckingAppUpdate = false
                                        }
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = if (isCheckingAppUpdate) "Checking..." else uiText("Check for Updates"),
                                color = theme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    appUpdateStatus?.let { st ->
                        when {
                            st.updateAvailable -> {
                                Text(
                                    text = uiTextFormat("Version {0} is available", st.latestVersion) +
                                        (if (st.source.isNotBlank()) uiTextFormat(" via {0}", st.source) else "") +
                                        (if (st.signatureVerified) uiText(" (Ed25519 verified)") else "") + ".",
                                    color = theme.success,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (st.releaseNotes.isNotBlank()) {
                                    Text(
                                        text = st.releaseNotes,
                                        color = theme.subText,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (isInstallingAppUpdate) theme.border else theme.primary)
                                        .clickable(enabled = !isInstallingAppUpdate) {
                                            scope.launch {
                                                isInstallingAppUpdate = true
                                                appUpdateFeedback = null
                                                try {
                                                    appUpdateFeedback = AeginBridge.downloadAndInstallAppUpdate(st)
                                                } catch (e: Exception) {
                                                    appUpdateFeedback = false to (e.message ?: "Update installation failed.")
                                                } finally {
                                                    isInstallingAppUpdate = false
                                                }
                                            }
                                        }
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = when {
                                            isInstallingAppUpdate -> "Downloading & Verifying Update..."
                                            st.supportsInAppInstall -> uiTextFormat("Download & Install v{0}", st.latestVersion)
                                            st.distributionChannel == "play" -> "Open Google Play Store"
                                            else -> "Update via App Store"
                                        },
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            st.error.isNotBlank() -> {
                                Text(
                                    text = st.error,
                                    color = theme.subText,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            else -> {
                                Text(
                                    text = uiTextFormat("✓ You are on the latest version ({0}).", st.currentVersion),
                                    color = theme.success,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    appUpdateFeedback?.let { (ok, msg) ->
                        Text(
                            text = msg,
                            color = if (ok) theme.success else theme.warning,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                    }
                }

                // Open-Source Software & Model License Disclosures (MIT Compliance)
                var showMitLicenseText by remember { mutableStateOf(false) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(theme.card)
                        .border(1.dp, theme.border, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = uiText("Open-Source Software Notices"),
                        color = theme.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiText("Aegin includes the following open-source libraries and on-device model weights:"),
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    listOf(
                        Triple("whisper.cpp", "MIT License • Copyright (c) 2023-2026 The ggml authors", "On-device speech-to-text transcription engine (github.com/ggml-org/whisper.cpp)."),
                        Triple("OpenAI Whisper Models", "MIT License • Copyright (c) 2022 OpenAI", "On-device voice recognition weights (ggml-tiny.en / ggml-base.en)."),
                        Triple("llama.cpp & ggml", "MIT License • Copyright (c) 2023-2026 The ggml authors", "On-device GGUF LLM inference engine (github.com/ggml-org/llama.cpp).")
                    ).forEach { (libName, licenseLine, desc) ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.inputBg)
                                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = libName,
                                color = theme.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = licenseLine,
                                color = theme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = desc,
                                color = theme.subText,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                    if (showMitLicenseText) {
                        Text(
                            text = "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the \"Software\"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions: The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software. THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED.",
                            color = theme.subText,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.cardAlt)
                                .padding(10.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AeginPillButton(
                            text = if (showMitLicenseText) uiText("Hide MIT Text") else uiText("View MIT License"),
                            onClick = { showMitLicenseText = !showMitLicenseText },
                            variant = AeginPillButtonVariant.SURFACE,
                            fontSize = 11.sp
                        )
                    }
                }

                SupportContactCard(buildVersion = buildVersion)
            }
        }
            }
        }
    }

    if (showSkillsStoreModal) {
        SkillsStoreModal(onDismiss = { showSkillsStoreModal = false })
    }

    // Worker AI Model Selection Modal (Auto + Configured & Tested models only)
    if (isWorkerModalVisible) {
        val testedCandidates = eligibleCandidateNames()
        val workerItems = listOf("Auto") + testedCandidates
        ProviderListDialog(
            title = uiText("Select Worker Model"),
            items = workerItems,
            isConfigured = { isProviderConfigured(it) },
            isTested = { isProviderTested(it) },
            highlightedItem = workerProvider,
            emptyHint = if (testedCandidates.isEmpty()) {
                "No verified AI models yet. Select a model in AI Setup above, configure it, and run Test connection."
            } else null,
            onSelect = { chosen ->
                workerProvider = chosen
                isWorkerModalVisible = false
                autoSaveAssignedModels(newWorker = chosen)
            },
            onCancel = { isWorkerModalVisible = false }
        )
    }

    // Governance AI Model Selection Modal (Disable, optional Auto when private safety model is available + Capable Verified models)
    if (isGovModalVisible) {
        val localModelFile = providersList.find { it.name == "On-Device Model" }?.model
            ?.ifBlank { capabilities.recommendedModel }.orEmpty()
        val localCanAudit = (localModelCheck?.existsLocally == true) &&
            (localModelCatalog.firstOrNull {
                it.effectiveFilename().equals(localModelFile, ignoreCase = true)
            }?.safetyReviewCapable ?: ModelTierCatalog.isSafetyReviewCapableModel(localModelFile))
        val hasPrivateSelfHosted = providersList.any { p ->
            p.type.equals("Self-Hosted", ignoreCase = true) &&
                isProviderConfigured(p.name) &&
                !isPublicCloudEndpoint(p.endpoint)
        }

        val testedCandidates = eligibleCandidateNames().filter { candidate ->
            if (candidate.equals("On-Device Model", ignoreCase = true)) localCanAudit else true
        }
        val govChoices = buildList {
            add("Disable")
            if (localCanAudit || hasPrivateSelfHosted) {
                add("Auto")
            }
            addAll(testedCandidates)
        }
        ProviderListDialog(
            title = uiText("Select Governance Model"),
            items = govChoices,
            isConfigured = { isProviderConfigured(it) },
            isTested = { isProviderTested(it) },
            highlightedItem = governanceProvider,
            emptyHint = if (testedCandidates.isEmpty()) {
                "Embedded On-Device model is too small or not downloaded for reliable AI Safety Review. Connect a Self-Hosted private-network model (or a 7B+ desktop On-Device model) and run Test connection, or keep Safety Review set to Off."
            } else null,
            onSelect = { chosen ->
                governanceProvider = chosen
                isGovModalVisible = false
                autoSaveAssignedModels(newGovernance = chosen)
            },
            onCancel = { isGovModalVisible = false }
        )
    }

    // Unified AI Models Dropdown Selection Modal
    if (isModelCatalogModalVisible) {
        val allModels = providersList
            .filter { it.name != "Disable" && it.name != "Custom" }
            .map { it.name } + listOf("+ New")
        ProviderListDialog(
            title = uiText("Select AI model"),
            items = allModels,
            isConfigured = { isProviderConfigured(it) },
            isTested = { isProviderTested(it) },
            highlightedItem = selectedModelName,
            onSelect = { chosen ->
                isModelCatalogModalVisible = false
                if (chosen == "+ New") {
                    openAddNewProviderModal()
                } else {
                    selectedModelName = chosen
                    if (!isProviderConfigured(chosen)) {
                        openEditModal(chosen)
                    }
                }
            },
            onCancel = { isModelCatalogModalVisible = false }
        )
    }

    // Edit / Add Provider Modal
    if (isEditModalVisible) {
        EditProviderDialog(
            editData = editData,
            isAddingNewProvider = isAddingNewProvider,
            hasExistingSecretRef = !isAddingNewProvider && editOriginalApiKey.startsWith("REF:"),
            isTestingConnection = isTestingEditConnection,
            testFeedback = editTestFeedback,
            localModelCatalog = localModelCatalog,
            stagedGgufNames = capabilities.stagedModels.map { it.substringBefore(" (").trim() },
            localModelCheck = localModelCheck,
            recommendedLocalModel = capabilities.recommendedModel,
            capabilities = capabilities,
            isInstallingRuntime = isInstallingLocalRuntime,
            detectedLocalApps = detectedLocalApps,
            onConnectDetectedApp = { app ->
                val defaultModel = app.models.firstOrNull()?.takeIf { it.isNotBlank() } ?: "llama3.2"
                val newCfg = LlmProviderConfig(
                    name = app.appName,
                    type = "Self-Hosted",
                    provider = "OpenAI",
                    endpoint = app.endpoint,
                    model = defaultModel,
                    modelOptions = app.models.ifEmpty { listOf(defaultModel) },
                    temperature = 0.7,
                    apiKey = "",
                    intentOptions = AeginBridge.DEFAULT_LOCAL_INTENTS + listOf("CLOUD_DEEP_REASONING"),
                    tested = false,
                    testedFingerprint = ""
                )
                val existingIdx = providersList.indexOfFirst { it.name.equals(app.appName, ignoreCase = true) }
                if (existingIdx >= 0) {
                    providersList[existingIdx] = newCfg
                } else {
                    providersList.add(newCfg)
                }
                selectedModelName = app.appName
                isEditModalVisible = false
                scope.launch {
                    persistSettingsPreservingAssistant()
                    refreshConfiguredAndTestedStates()
                    runConnectionTestAndPersist(app.appName, showFeedbackDialog = true)
                }
            },
            onInstallLocalRuntime = {
                scope.launch {
                    isInstallingLocalRuntime = true
                    try {
                        val (ok, msg) = AeginBridge.installLocalRuntime()
                        capabilities = AeginBridge.getDeviceCapabilities()
                        localModelCheck = AeginBridge.checkLocalModelAvailability(
                            editData.model.ifBlank { capabilities.recommendedModel }
                        )
                        refreshConfiguredAndTestedStates()
                        showAlert(if (ok) uiTextFor(settingsLanguage, "Runtime Installed") else uiTextFor(settingsLanguage, "Install Failed"), msg)
                    } catch (e: Exception) {
                        showAlert(uiTextFor(settingsLanguage, "Install Failed"), e.message ?: uiTextFor(settingsLanguage, "Unable to install On-Device AI runtime."))
                    } finally {
                        isInstallingLocalRuntime = false
                    }
                }
            },
            onEditDataChange = { updated ->
                val modelChanged = updated.model != editData.model
                val connectionChanged = updated.type != editData.type ||
                    updated.provider != editData.provider ||
                    updated.endpoint != editData.endpoint ||
                    modelChanged ||
                    updated.apiKey != editData.apiKey
                if (connectionChanged) {
                    editTestFeedback = null
                    editData = updated.copy(tested = false, testedFingerprint = "")
                } else {
                    editData = updated
                }
                if (modelChanged && updated.name.equals("On-Device Model", ignoreCase = true)) {
                    scope.launch {
                        try {
                            capabilities = AeginBridge.getDeviceCapabilities()
                            localModelCheck = AeginBridge.checkLocalModelAvailability(
                                updated.model.ifBlank { capabilities.recommendedModel }
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
            },
            onTestConnection = ::handleTestEditConnection,
            onDownloadLocalModel = {
                val targetName = editData.model.ifBlank { capabilities.recommendedModel }
                scope.launch {
                    try {
                        val res = AeginBridge.checkLocalModelAvailability(targetName)
                        localModelCheck = res
                        val dlStatus = AeginBridge.observeLocalModelDownloadState().value.status
                val dlActive = dlStatus == "DOWNLOADING" || dlStatus == "VERIFYING"
                        if (!res.existsLocally && !dlActive) {
                            pendingModelDownloadPrompt = res
                        }
                    } catch (_: Exception) {
                    }
                }
            },
            onDownloadCustomLocalModel = { rawUrl, replaceExisting ->
                startCustomLocalModelDownload(rawUrl, deleteExistingModels = replaceExisting)
            },
            onPauseLocalDownload = {
                scope.launch {
                    val currentModel = AeginBridge.observeLocalModelDownloadState().value.modelName
                    AeginBridge.pauseLocalModelDownload(currentModel)
                    localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                    refreshConfiguredAndTestedStates()
                }
            },
            onCancelLocalDownload = {
                scope.launch {
                    val target = AeginBridge.observeLocalModelDownloadState().value.modelName.ifBlank {
                        editData.model.ifBlank { capabilities.recommendedModel }
                    }
                    AeginBridge.cancelLocalModelDownload(target)
                    localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                    capabilities = AeginBridge.getDeviceCapabilities()
                    refreshConfiguredAndTestedStates()
                }
            },
            onSave = ::handleSaveProviderEdit,
            onRequestDelete = { showConfirmDeleteDialog = true },
            onDismiss = {
                isAddingNewProvider = false
                isEditModalVisible = false
            }
        )
    }

    if (showConfirmDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDeleteDialog = false },
            title = { Text(uiText("Remove AI Model?")) },
            text = { Text(uiTextFormat("Are you sure you want to remove '{0}'?", AeginDisplayMapper.localize(AeginDisplayMapper.providerDisplayName(editData.name), LocalAppLanguage.current))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val deletedName = editData.name
                        providersList.removeAll { it.name.equals(deletedName, ignoreCase = true) }
                        configuredMap.remove(deletedName)
                        testedMap.remove(deletedName)
                        if (workerProvider.equals(deletedName, ignoreCase = true)) {
                            workerProvider = "Auto"
                        }
                        if (governanceProvider.equals(deletedName, ignoreCase = true)) {
                            governanceProvider = "Disable"
                        }
                        if (assistantProvider.equals(deletedName, ignoreCase = true)) {
                            assistantProvider = "Auto"
                        }
                        if (selectedModelName.equals(deletedName, ignoreCase = true)) {
                            selectedModelName = providersList
                                .firstOrNull { it.name != "Disable" && it.name != "Custom" }
                                ?.name ?: "On-Device Model"
                        }
                        showConfirmDeleteDialog = false
                        isAddingNewProvider = false
                        isEditModalVisible = false
                        scope.launch {
                            persistSettingsPreservingAssistant()
                            refreshConfiguredAndTestedStates()
                        }
                    }
                ) {
                    Text(uiText("Delete"), color = theme.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDeleteDialog = false }) {
                    Text(uiText("Cancel"))
                }
            }
        )
    }

    if (showConfirmResetDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmResetDialog = false },
            title = { Text(uiText("Choose Reset Level")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = uiText("Select how much local state to clear:"),
                        color = theme.subText,
                        fontSize = 12.sp
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.inputBg)
                            .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                            .clickable {
                                showConfirmResetDialog = false
                                scope.launch {
                                    try {
                                        AeginBridge.invoke("OrchestrationService", "resetApplication", emptyList())
                                        AeginBridge.invoke("KnowledgeVault", "clear", emptyList())
                                        AeginBridge.clearStorage()
                                        vaultDocCount = 0
                                        vaultChunkCount = 0
                                        showAlert(
                                            uiTextFor(settingsLanguage, "Soft Reset Complete"),
                                            uiTextFor(settingsLanguage, "Chat sessions, search index, and preferences were cleared. Downloaded GGUF models and Knowledge Vault files were preserved.")
                                        )
                                    } catch (e: Exception) {
                                        showAlert(uiTextFor(settingsLanguage, "Reset Warning"), e.message ?: uiTextFor(settingsLanguage, "Reset executed."))
                                    }
                                }
                            }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = uiText("Soft Reset (Keep Models & Vault)"),
                            color = theme.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = uiText("Clears chat sessions, search index, and saved preferences. Preserves downloaded GGUF models and Knowledge Vault files."),
                            color = theme.subText,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.danger.copy(alpha = 0.08f))
                            .border(1.dp, theme.danger.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                            .clickable {
                                showConfirmResetDialog = false
                                scope.launch {
                                    try {
                                        val (ok, msg) = AeginBridge.factoryResetEnvironment()
                                        vaultDocCount = 0
                                        vaultChunkCount = 0
                                        localModelCheck = AeginBridge.checkLocalModelAvailability(activeLocalModelName())
                                        capabilities = AeginBridge.getDeviceCapabilities()
                                        showAlert(if (ok) uiTextFor(settingsLanguage, "Factory Reset Complete") else uiTextFor(settingsLanguage, "Reset Warning"), msg)
                                    } catch (e: Exception) {
                                        showAlert(uiTextFor(settingsLanguage, "Reset Warning"), e.message ?: uiTextFor(settingsLanguage, "Factory reset failed."))
                                    }
                                }
                            }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = uiText("Full Factory Reset (Wipe Everything)"),
                            color = theme.danger,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = uiText("Deletes all configs, logs, downloaded GGUF models, and app-private vault data, returning Reveila to its original unconfigured state."),
                            color = theme.subText,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showConfirmResetDialog = false }) {
                    Text(uiText("Cancel"))
                }
            }
        )
    }

    val pendingPrompt = pendingModelDownloadPrompt
    if (pendingPrompt != null) {
        val formattedSize = AeginBridge.formatByteSize(pendingPrompt.approxSizeBytes)
        val remainingBytes = (pendingPrompt.approxSizeBytes - pendingPrompt.partialBytes).coerceAtLeast(0L)
        val hasInsufficientStorage = pendingPrompt.availableStorageBytes in 0 until remainingBytes
        val isStorageTight = !hasInsufficientStorage &&
            pendingPrompt.availableStorageBytes >= 0L &&
            pendingPrompt.availableStorageBytes < (remainingBytes + 1_500_000_000L)
        val wifiNotice = if (!pendingPrompt.isWifiConnected || pendingPrompt.isMeteredNetwork) {
            "⚠️ You are not currently on an unmetered Wi-Fi network. Offline AI model files are very large ($formattedSize) and can use substantial mobile data. Consider switching to Wi-Fi before downloading."
        } else {
            "ℹ️ Offline AI model files can be very large ($formattedSize). Stay connected to Wi-Fi while downloading."
        }
        val existingOtherGgufs = capabilities.stagedModels.filter { staged ->
            val fname = staged.substringBefore(" (").trim()
            fname.endsWith(".gguf", ignoreCase = true) && !fname.equals(pendingPrompt.modelName, ignoreCase = true)
        }
        var deleteExistingAfterDownload by remember(pendingPrompt.modelName) { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { pendingModelDownloadPrompt = null },
            title = { Text(uiText("Download Offline AI Model?")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val friendlyModelName = AeginDisplayMapper.modelDisplayName(pendingPrompt.modelName)
                    Text(
                        text = buildString {
                            if (pendingPrompt.partialBytes > 0L) {
                                append("$friendlyModelName has a partial download (${AeginBridge.formatByteSize(pendingPrompt.partialBytes)}) ready to resume (${AeginBridge.formatByteSize(remainingBytes)} remaining).")
                            } else {
                                append("$friendlyModelName is not downloaded on this device yet.")
                            }
                        },
                        fontSize = 13.sp
                    )
                    if (existingOtherGgufs.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(theme.inputBg)
                                .border(1.dp, theme.glassBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = uiText("Delete existing GGUF model(s) after download"),
                                    color = theme.text,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (deleteExistingAfterDownload) {
                                        "Will remove ${existingOtherGgufs.joinToString(", ")} to save disk space."
                                    } else {
                                        "Will keep ${existingOtherGgufs.joinToString(", ")} so you can swap back and forth."
                                    },
                                    color = theme.subText,
                                    fontSize = 11.sp
                                )
                            }
                            Switch(
                                checked = deleteExistingAfterDownload,
                                onCheckedChange = { deleteExistingAfterDownload = it }
                            )
                        }
                    }
                    if (pendingPrompt.availableStorageBytes >= 0L) {
                        Text(
                            text = if (hasInsufficientStorage) {
                                "⚠️ Insufficient storage: needs ${AeginBridge.formatByteSize(remainingBytes)} more, but only ${AeginBridge.formatByteSize(pendingPrompt.availableStorageBytes)} is free."
                            } else if (isStorageTight) {
                                "⚠️ Free storage: ${AeginBridge.formatByteSize(pendingPrompt.availableStorageBytes)} (tight for offline AI; ${AeginBridge.formatByteSize(remainingBytes + 1_500_000_000L)} recommended)."
                            } else {
                                "Free device storage: ${AeginBridge.formatByteSize(pendingPrompt.availableStorageBytes)}"
                            },
                            color = when {
                                hasInsufficientStorage -> theme.danger
                                isStorageTight -> Color(0xFFF59E0B)
                                else -> theme.subText
                            },
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = wifiNotice,
                        color = if (!pendingPrompt.isWifiConnected || pendingPrompt.isMeteredNetwork) Color(0xFFF59E0B) else theme.subText,
                        fontSize = 12.sp
                    )
                    if (pendingPrompt.downloadUrl.isNotBlank()) {
                        Text(
                            text = uiTextFormat("Source: {0}", pendingPrompt.downloadUrl),
                            color = theme.subText,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pendingPrompt.downloadUrl.isNotBlank() && !hasInsufficientStorage,
                    onClick = {
                        val targetModel = pendingPrompt.modelName
                        val shouldDeleteExisting = deleteExistingAfterDownload
                        pendingModelDownloadPrompt = null
                        startLocalModelDownload(targetModel, shouldDeleteExisting)
                    }
                ) {
                    Text(if (pendingPrompt.partialBytes > 0L) uiText("Resume download") else uiText("Download now"))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingModelDownloadPrompt = null }) {
                    Text(uiText("Later"))
                }
            }
        )
    }

    if (alertTitle != null && alertMessage != null) {
        AlertDialog(
            onDismissRequest = {
                alertTitle = null
                alertMessage = null
            },
            title = { Text(alertTitle ?: "") },
            text = { Text(alertMessage ?: "") },
            confirmButton = {
                TextButton(
                    onClick = {
                        alertTitle = null
                        alertMessage = null
                    }
                ) {
                    Text(uiText("OK"))
                }
            }
        )
    }

    VaultFolderPickerDialog(
        visible = showCustomVaultDialog,
        initialFolderPath = vaultFolder,
        onDismiss = { showCustomVaultDialog = false },
        onFolderSelected = { chosenPath ->
            vaultFolder = chosenPath
            showCustomVaultDialog = false
            handleSaveAndScanVault(chosenPath)
        }
    )

    VaultFolderPickerDialog(
        visible = showCustomAiDocsDialog,
        initialFolderPath = aiDocsFolder.ifBlank { aiDocsDefaultPath },
        onDismiss = { showCustomAiDocsDialog = false },
        onFolderSelected = { chosenPath ->
            aiDocsFolder = chosenPath
            showCustomAiDocsDialog = false
            scope.launch {
                isSavingAiDocs = true
                try {
                    val cfg = AeginBridge.setAiDocsFolder(chosenPath)
                    aiDocsFolder = cfg.resolvedPath.ifBlank { cfg.folder }
                    aiDocsDefaultPath = cfg.defaultPath
                    isAiDocsDefault = cfg.isDefault
                    isAiDocsWritable = cfg.isWritable
                    aiDocsStatusNotice = cfg.statusNotice
                    aiDocsFileCount = cfg.fileCount
                } catch (_: Exception) {
                } finally {
                    isSavingAiDocs = false
                }
            }
        }
    )

    PlatformBackHandler {
        when {
            pendingModelDownloadPrompt != null -> pendingModelDownloadPrompt = null
            alertTitle != null -> {
                alertTitle = null
                alertMessage = null
            }
            showConfirmDeleteDialog -> showConfirmDeleteDialog = false
            showConfirmResetDialog -> showConfirmResetDialog = false
            showCustomVaultDialog -> showCustomVaultDialog = false
            showCustomAiDocsDialog -> showCustomAiDocsDialog = false
            isEditModalVisible -> {
                isAddingNewProvider = false
                isEditModalVisible = false
            }
            isModelCatalogModalVisible -> isModelCatalogModalVisible = false
            isWorkerModalVisible -> isWorkerModalVisible = false
            isGovModalVisible -> isGovModalVisible = false
            else -> onClose()
        }
    }
}

@Composable
private fun ProviderSelectorRow(
    label: String,
    description: String,
    selectedProvider: String,
    isLoading: Boolean,
    isVerified: Boolean,
    onOpenSelectModal: () -> Unit,
    showEditButton: Boolean = false,
    onOpenEditModal: () -> Unit = {},
    onCustomNameChange: (String) -> Unit = {}
) {
    val theme = LocalAeginColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            color = theme.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = description,
            color = theme.subText,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (selectedProvider == "Custom") {
                OutlinedTextField(
                    value = "",
                    onValueChange = onCustomNameChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(uiText("Enter custom provider name")) },
                    trailingIcon = {
                        Text(
                            text = "▼",
                            modifier = Modifier.clickable { onOpenSelectModal() }.padding(8.dp),
                            color = theme.subText
                        )
                    }
                )
            } else {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.inputBg)
                        .border(1.dp, theme.border, RoundedCornerShape(8.dp))
                        .clickable { onOpenSelectModal() }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = AeginDisplayMapper.localize(AeginDisplayMapper.providerDisplayName(selectedProvider), LocalAppLanguage.current),
                            color = theme.text,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (selectedProvider != "Disable" && selectedProvider != "Auto" && selectedProvider != "Custom") {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isLoading -> theme.mutedText
                                            isVerified -> theme.success
                                            else -> theme.warning
                                        }
                                    )
                            )
                        }
                    }
                    Text("▼", color = theme.subText, fontSize = 12.sp)
                }
            }

            if (showEditButton && selectedProvider != "Disable" && selectedProvider != "Auto" && selectedProvider != "Custom") {
                AeginPillButton(
                    text = "Edit",
                    onClick = { onOpenEditModal() },
                    variant = AeginPillButtonVariant.PRIMARY,
                    fontSize = 12.sp
                )
            }
        }
        if (!isLoading && selectedProvider != "Disable" && selectedProvider != "Auto" && selectedProvider != "Custom" && !isVerified) {
            Text(
                text = uiTextFormat("'{0}' is not verified yet — configure and pass Test connection under AI Setup, or choose Auto.", selectedProvider),
                color = theme.warning,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun ProviderListDialog(
    title: String,
    items: List<String>,
    isConfigured: (String) -> Boolean,
    isTested: (String) -> Boolean = isConfigured,
    emptyHint: String? = null,
    /**
     * Item the dialog should scroll to when it opens (e.g. the currently selected model), so the
     * user immediately sees the valid selection instead of having to hunt for it in a long list.
     */
    highlightedItem: String? = null,
    onSelect: (String) -> Unit,
    onCancel: () -> Unit
) {
    val theme = LocalAeginColors.current
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(highlightedItem) {
        val target = highlightedItem ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.equals(target, ignoreCase = true) }
        if (index > 0) {
            // Rows are a uniform height, so scroll by index to bring the current selection into view.
            val rowHeightPx = with(density) { 50.dp.toPx() }
            runCatching { scrollState.animateScrollTo((index * rowHeightPx).toInt()) }
        }
    }
    Dialog(onDismissRequest = onCancel) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(theme.card)
                .border(1.dp, theme.border, RoundedCornerShape(16.dp))
                .verticalScroll(scrollState)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, color = theme.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            items.forEach { item ->
                val configured = isConfigured(item)
                val tested = isTested(item)
                val badgeText: String?
                val badgeColor: Color
                when {
                    item == "Auto" -> {
                        badgeText = "Auto"
                        badgeColor = theme.cyan
                    }
                    item == "Disable" -> {
                        badgeText = "Off"
                        badgeColor = theme.subText
                    }
                    item == "+ New" -> {
                        badgeText = "New"
                        badgeColor = theme.cyan
                    }
                    item == "Custom" -> {
                        badgeText = null
                        badgeColor = theme.subText
                    }
                    tested -> {
                        badgeText = "Verified"
                        badgeColor = theme.success
                    }
                    configured -> {
                        badgeText = uiText("Needs Test")
                        badgeColor = Color(0xFFF59E0B)
                    }
                    else -> {
                        badgeText = uiText("Setup Needed")
                        badgeColor = theme.danger
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelect(item) }
                        .padding(vertical = 12.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (item == "+ New") uiText("+ Add New AI") else AeginDisplayMapper.localize(AeginDisplayMapper.providerDisplayName(item), LocalAppLanguage.current),
                        color = theme.text,
                        fontSize = 14.sp
                    )
                    if (badgeText != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(badgeColor.copy(alpha = 0.15f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = badgeText,
                                color = badgeColor,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Black
                            )
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(theme.border))
            }
            if (!emptyHint.isNullOrBlank()) {
                Text(
                    text = emptyHint,
                    color = theme.subText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, theme.border, RoundedCornerShape(8.dp))
                    .clickable { onCancel() }
                    .padding(12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(uiText("Cancel"), color = theme.subText, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun AiSetupCard(
    models: List<LlmProviderConfig>,
    selectedModelName: String,
    testingModelName: String?,
    localModelCheck: LocalModelCheckResult?,
    recommendedLocalModel: String,
    isProviderConfigured: (String) -> Boolean,
    isProviderTested: (String) -> Boolean,
    onOpenSelectModal: () -> Unit,
    onOpenEditModal: (String) -> Unit,
    onTestConnection: (String) -> Unit,
    onDownloadLocalModel: () -> Unit,
    onPauseLocalDownload: () -> Unit,
    onCancelLocalDownload: () -> Unit,
    onOpenAddNewModal: () -> Unit,
    workerProvider: String,
    governanceProvider: String,
    governanceAction: String = "BLOCK",
    isEnterpriseEdition: Boolean = false,
    onGovernanceActionChange: (String) -> Unit = {},
    isLoadingProviders: Boolean,
    isWorkerVerified: Boolean,
    isGovVerified: Boolean,
    onOpenWorkerSelectModal: () -> Unit,
    onOpenGovSelectModal: () -> Unit,
    capabilities: DeviceCapabilityReport = DeviceCapabilityReport(),
    localModelCatalog: List<LocalModelManifestEntry> = emptyList(),
    isInstallingRuntime: Boolean = false,
    onInstallLocalRuntime: () -> Unit = {}
) {
    val theme = LocalAeginColors.current
    val strings = LocalAeginStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AeginIconLabel(
            icon = AeginIconType.ROBOT,
            text = uiText("Configure AI Providers"),
            tint = theme.cyan,
            textColor = theme.text,
            iconSize = 15.dp,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = uiText("Choose an AI provider to edit its properties."),
            color = theme.subText,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )

        // Never auto-select a model this device cannot run (e.g. "On-Device Model" on unsupported
        // hardware): leave the selection empty and show a prompt instead of an unusable model.
        val activeModel = models
            .find { it.name.equals(selectedModelName, ignoreCase = true) }
            ?.takeIf { model ->
                val isLocalModel = model.type.equals("Local", ignoreCase = true) ||
                    model.name.equals("On-Device Model", ignoreCase = true)
                !isLocalModel || capabilities.canRunLocalGguf
            }
        val activeName = activeModel?.name.orEmpty()
        val isLocal = activeModel != null && (activeModel.type.equals("Local", ignoreCase = true) || activeModel.name == "On-Device Model")
        val isConfigured = activeModel != null && isProviderConfigured(activeModel.name)
        val isTested = activeModel != null && isProviderTested(activeModel.name)
        val isTestingThis = activeModel != null && testingModelName.equals(activeModel.name, ignoreCase = true)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.inputBg)
                    .border(1.dp, theme.border, RoundedCornerShape(8.dp))
                    .clickable { onOpenSelectModal() }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (activeName.isNotBlank()) AeginDisplayMapper.localize(AeginDisplayMapper.providerDisplayName(activeName), LocalAppLanguage.current) else uiText("Select AI Model"),
                        color = theme.text,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeModel != null) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isTested -> theme.success
                                        isConfigured -> theme.warning
                                        else -> theme.danger
                                    }
                                )
                        )
                    }
                }
                Text("▼", color = theme.subText, fontSize = 12.sp)
            }

            AeginPillButton(
                text = "Edit",
                onClick = { if (activeModel != null) onOpenEditModal(activeModel.name) },
                enabled = activeModel != null,
                variant = AeginPillButtonVariant.PRIMARY,
                fontSize = 12.sp
            )
        }

        if (activeModel != null) {
            val statusText = when {
                isTested -> "Ready To Use"
                isConfigured -> "Test Required"
                else -> "Setup Required"
            }
            val statusColor = when {
                isTested -> theme.success
                isConfigured -> theme.warning
                else -> theme.danger
            }

            Text(
                text = statusText,
                color = statusColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )

            if (isLocal && activeModel.model.isNotBlank()) {
                Text(
                    text = uiTextFormat("GGUF Profile: {0}", AeginDisplayMapper.modelDisplayName(activeModel.model)),
                    color = theme.text,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (activeModel.intentOptions.isNotEmpty()) {
                val friendlyCapabilities = activeModel.intentOptions.joinToString(", ") {
                    AeginBridge.formatIntentLabel(it)
                }
                Text(
                    text = uiTextFormat("Capabilities: {0}", friendlyCapabilities),
                    color = theme.subText,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isLocal) {
                LocalModelDownloadBanner(
                    isModelReadyLocally = localModelCheck?.existsLocally == true,
                    onPauseLocalDownload = onPauseLocalDownload,
                    onCancelLocalDownload = onCancelLocalDownload
                )
            }

            if (isLocal) {
                val activeLocalFilename = activeModel.model.ifBlank { recommendedLocalModel }
                val catalogMatch = localModelCatalog.firstOrNull {
                    it.effectiveFilename().equals(activeLocalFilename, ignoreCase = true)
                }
                val cautionText = catalogMatch?.resolvedCautionMessage()
                    ?: ModelTierCatalog.cautionMessageForModel(activeLocalFilename)
                if (!capabilities.canRunLocalGguf) {
                    Text(
                        text = "⚠️ ${capabilities.statusSummary}",
                        color = theme.warning,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                } else if (cautionText.isNotBlank()) {
                    Text(
                        text = "⚠️ $cautionText",
                        color = theme.warning,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }
        } else {
            // No usable model selected (e.g. only On-Device Model exists and this device cannot run
            // it): prompt the user to pick a model instead of showing unsupported model details.
            Text(
                text = strings.aiProvidersSelectPrompt,
                color = theme.subText,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isLocal && !capabilities.canRunLocalGguf &&
                capabilities.statusSummary.contains("llama-server", ignoreCase = true)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isInstallingRuntime) theme.border else theme.primary)
                        .clickable(enabled = !isInstallingRuntime) { onInstallLocalRuntime() }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    if (isInstallingRuntime) {
                        Text(
                            text = uiText("Installing Runtime..."),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        AeginIconLabel(
                            icon = AeginIconType.DOWNLOAD,
                            text = uiText("Install Runtime"),
                            tint = Color.White,
                            iconSize = 13.dp,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            spacing = 5.dp
                        )
                    }
                }
            } else if (isLocal &&
                capabilities.canRunLocalGguf &&
                localModelCheck?.existsLocally == false
            ) {
                LocalModelDownloadActionButtons(
                    partialBytes = localModelCheck.partialBytes,
                    onDownloadLocalModel = onDownloadLocalModel,
                    onCancelLocalDownload = onCancelLocalDownload
                )
            }

            if (activeModel != null && isConfigured) {
                AeginPillButton(
                    text = when {
                        isTestingThis -> "Testing..."
                        isTested -> "✓ Re-Test"
                        else -> "Test Connection"
                    },
                    onClick = { onTestConnection(activeModel.name) },
                    enabled = !isTestingThis,
                    variant = AeginPillButtonVariant.SURFACE,
                    fontSize = 12.sp
                )
            }

            AeginPillButton(
                text = uiText("+ New"),
                onClick = { onOpenAddNewModal() },
                variant = AeginPillButtonVariant.SURFACE,
                fontSize = 12.sp
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AeginIconLabel(
            icon = AeginIconType.BOLT,
            text = uiText("Assign AI Models"),
            tint = theme.cyan,
            textColor = theme.text,
            iconSize = 15.dp,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        ProviderSelectorRow(
            label = uiText("Worker Model"),
            description = uiText("Default model for automated tasks and smart routing."),
            selectedProvider = workerProvider,
            isLoading = isLoadingProviders,
            isVerified = isWorkerVerified,
            onOpenSelectModal = onOpenWorkerSelectModal
        )

        ProviderSelectorRow(
            label = uiText("Governance Model"),
            description = uiText("Reviews requests and tasks for safety and policy risks (prefers private on-device or self-hosted models)."),
            selectedProvider = governanceProvider,
            isLoading = isLoadingProviders,
            isVerified = isGovVerified,
            onOpenSelectModal = onOpenGovSelectModal
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = uiText("ON POLICY MATCH"),
                color = theme.accent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black
            )
            val effectiveAction = if (isEnterpriseEdition) "BLOCK" else governanceAction
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    Triple("BLOCK", "Block Prompt", theme.danger),
                    Triple("CONFIRM", "Confirm Continue", theme.warning)
                ).forEach { (actionVal, label, chipColor) ->
                    val selected = effectiveAction.equals(actionVal, ignoreCase = true)
                    val enabled = !isEnterpriseEdition || actionVal == "BLOCK"
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) chipColor.copy(alpha = 0.16f) else theme.inputBg
                            )
                            .border(
                                width = 1.dp,
                                color = if (selected) chipColor else theme.border,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = enabled) {
                                if (!selected) onGovernanceActionChange(actionVal)
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = when {
                                !enabled -> theme.subText.copy(alpha = 0.45f)
                                selected -> chipColor
                                else -> theme.subText
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Text(
                text = when {
                    isEnterpriseEdition -> "Enterprise edition enforces Block Prompt for all policy rejections."
                    effectiveAction.equals("CONFIRM", ignoreCase = true) ->
                        "Alerts you with the flagged keyword(s) and lets you choose Cancel or Continue Anyway (prompt injections & unsafe commands are still blocked)."
                    else ->
                        "Immediately blocks prompts flagged by your governance policy or Governance Model (default)."
                },
                color = theme.subText,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        val localProviderCfg = models.find { it.name.equals("On-Device Model", ignoreCase = true) }
        val localFile = localProviderCfg?.model?.ifBlank { recommendedLocalModel }.orEmpty()
        val localSafetyCapable = localModelCatalog.firstOrNull {
            it.effectiveFilename().equals(localFile, ignoreCase = true)
        }?.safetyReviewCapable ?: ModelTierCatalog.isSafetyReviewCapableModel(localFile)
        val hasSelfHosted = models.any { it.type.equals("Self-Hosted", ignoreCase = true) && isProviderConfigured(it.name) }
        val selectedGovCfg = models.find { it.name.equals(governanceProvider, ignoreCase = true) }
        val govNotice: Pair<String, Color>? = when {
            governanceProvider.equals("On-Device Model", ignoreCase = true) && !localSafetyCapable ->
                "⚠️ Embedded model (${AeginDisplayMapper.modelDisplayName(localFile)}) is not powerful enough for reliable AI Safety Review. Deterministic policy guardrails remain active; set to 'Disable' or connect a Self-Hosted private-network model." to theme.warning
            selectedGovCfg != null && selectedGovCfg.type.equals("Cloud", ignoreCase = true) ->
                "ℹ️ Privacy notice: Using cloud provider '${selectedGovCfg.name}' for Safety Review sends prompts off-device. For full privacy, use a Self-Hosted model on your private network or a 7B+ desktop On-Device model." to theme.subText
            (governanceProvider.equals("Disable", ignoreCase = true) ||
                (governanceProvider.equals("Auto", ignoreCase = true) && !localSafetyCapable && !hasSelfHosted)) ->
                "🛡️ Deterministic policy guardrails remain active on-device. Connect a Self-Hosted private-network model or a 7B+ desktop On-Device model to enable private AI Safety Review." to theme.subText
            else -> null
        }
        if (govNotice != null) {
            Text(
                text = govNotice.first,
                color = govNotice.second,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
    }
}

private fun isPublicCloudEndpoint(endpoint: String): Boolean {
    val lower = endpoint.trim().lowercase()
    if (lower.isEmpty()) return false
    return lower.contains("api.openai.com") ||
        lower.contains("generativelanguage.googleapis.com") ||
        lower.contains("api.deepseek.com") ||
        lower.contains("dashscope.aliyuncs.com") ||
        lower.contains("api.anthropic.com") ||
        lower.contains("api.groq.com") ||
        lower.contains("api.mistral.ai") ||
        lower.contains("openrouter.ai")
}

private fun mergeLocalGgufChoices(
    language: AppLanguage,
    catalog: List<LocalModelManifestEntry>,
    providerOptions: List<String>,
    currentModel: String,
    stagedGgufNames: List<String> = emptyList()
): List<LocalModelManifestEntry> {
    val result = mutableListOf<LocalModelManifestEntry>()
    val seen = mutableSetOf<String>()
    for (entry in catalog) {
        val fname = entry.effectiveFilename().trim()
        if (fname.isNotEmpty() && seen.add(fname.lowercase())) {
            result.add(entry.copy(filename = fname))
        }
    }
    // Always surface already-downloaded custom GGUFs and the currently selected model,
    // while avoiding appending off-target manifest entries when the platform catalog is loaded.
    val extras = if (result.isNotEmpty()) {
        stagedGgufNames + listOf(currentModel)
    } else {
        stagedGgufNames + providerOptions + listOf(currentModel)
    }
    for (raw in extras) {
        val fname = raw.trim()
        if (fname.endsWith(".gguf", ignoreCase = true) && seen.add(fname.lowercase())) {
            result.add(
                LocalModelManifestEntry(
                    modelId = fname.removeSuffix(".gguf").removeSuffix(".GGUF"),
                    displayName = uiTextFormatFor(language, "{0} (Custom GGUF)", fname.removeSuffix(".gguf").removeSuffix(".GGUF")),
                    filename = fname
                )
            )
        }
    }
    return result
}

@Composable
private fun LocalModelDownloadBanner(
    isModelReadyLocally: Boolean = false,
    onPauseLocalDownload: () -> Unit,
    onCancelLocalDownload: () -> Unit
) {
    val theme = LocalAeginColors.current
    val modelDownloadState by AeginBridge.observeLocalModelDownloadState().collectAsState()
    if (isModelReadyLocally && modelDownloadState.status == "VERIFYING") return
    if (modelDownloadState.status == "DOWNLOADING" || modelDownloadState.status == "VERIFYING") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(theme.cyan.copy(alpha = 0.08f))
                .border(1.dp, theme.cyan.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = modelDownloadState.message.ifBlank { uiTextFormat("Downloading {0}...", modelDownloadState.modelName) },
                    color = theme.text,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${AeginBridge.formatByteSize(modelDownloadState.downloadedBytes)} / ${AeginBridge.formatByteSize(modelDownloadState.totalBytes)}",
                    color = theme.cyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (modelDownloadState.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { (modelDownloadState.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (modelDownloadState.status == "DOWNLOADING") {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, theme.warning, RoundedCornerShape(6.dp))
                            .clickable { onPauseLocalDownload() }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        AeginIconLabel(
                            icon = AeginIconType.PAUSE,
                            text = "Pause",
                            tint = theme.warning,
                            iconSize = 11.dp,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            spacing = 4.dp
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .border(1.dp, theme.danger, RoundedCornerShape(6.dp))
                        .clickable { onCancelLocalDownload() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(uiText("✕ Cancel"), color = theme.danger, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    } else if (modelDownloadState.status == "FAILED" && modelDownloadState.message.isNotBlank()) {
        Text(
            text = modelDownloadState.message,
            color = theme.danger,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
    } else if (modelDownloadState.status == "PAUSED" && modelDownloadState.message.isNotBlank()) {
        Text(
            text = modelDownloadState.message,
            color = theme.warning,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
    }
}

@Composable
private fun LocalModelDownloadActionButtons(
    partialBytes: Long,
    onDownloadLocalModel: () -> Unit,
    onCancelLocalDownload: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isDownloading by remember {
        AeginBridge.observeLocalModelDownloadState()
            .map { it.status == "DOWNLOADING" || it.status == "VERIFYING" }
            .distinctUntilChanged()
    }.collectAsState(
        initial = AeginBridge.observeLocalModelDownloadState().value.let {
            it.status == "DOWNLOADING" || it.status == "VERIFYING"
        }
    )
    if (isDownloading) return

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(theme.cyan)
            .clickable { onDownloadLocalModel() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        AeginIconLabel(
            icon = if (partialBytes > 0L) AeginIconType.PLAY else AeginIconType.DOWNLOAD,
            text = if (partialBytes > 0L) "Resume (${AeginBridge.formatByteSize(partialBytes)})" else uiText("Download Offline AI"),
            tint = Color.White,
            iconSize = 13.dp,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            spacing = 5.dp
        )
    }
    if (partialBytes > 0L) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, theme.danger, RoundedCornerShape(8.dp))
                .clickable { onCancelLocalDownload() }
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(
                text = uiText("✕ Cancel"),
                color = theme.danger,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun EditProviderDialog(
    editData: LlmProviderConfig,
    isAddingNewProvider: Boolean,
    hasExistingSecretRef: Boolean,
    isTestingConnection: Boolean,
    testFeedback: Pair<Boolean, String>?,
    localModelCatalog: List<LocalModelManifestEntry>,
    stagedGgufNames: List<String>,
    localModelCheck: LocalModelCheckResult?,
    recommendedLocalModel: String,
    capabilities: DeviceCapabilityReport = DeviceCapabilityReport(),
    isInstallingRuntime: Boolean = false,
    detectedLocalApps: List<com.reveila.aegin.bridge.DetectedLocalLlmApp> = emptyList(),
    onConnectDetectedApp: (com.reveila.aegin.bridge.DetectedLocalLlmApp) -> Unit = {},
    onInstallLocalRuntime: () -> Unit = {},
    onEditDataChange: (LlmProviderConfig) -> Unit,
    onTestConnection: () -> Unit,
    onDownloadLocalModel: () -> Unit,
    onDownloadCustomLocalModel: (String, Boolean) -> Unit = { _, _ -> },
    onPauseLocalDownload: () -> Unit,
    onCancelLocalDownload: () -> Unit,
    onSave: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isDeviceModel = !isAddingNewProvider && editData.name == "On-Device Model"
    val isSelfHosted = !isDeviceModel && editData.type.equals("Self-Hosted", ignoreCase = true)
    val isLocalProvider = isDeviceModel

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(theme.card)
                .border(1.dp, theme.border, RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isAddingNewProvider) {
                    val headerIcon = when {
                        isDeviceModel -> AeginIconType.DEVICE
                        isSelfHosted -> AeginIconType.SELF_HOSTED
                        else -> AeginIconType.CLOUD
                    }
                    val headerTint = when {
                        isDeviceModel -> theme.primary
                        isSelfHosted -> theme.success
                        else -> theme.cyan
                    }
                    AeginVectorIcon(type = headerIcon, tint = headerTint, size = 18.dp, strokeWidth = 1.8.dp)
                }
                Text(
                    text = when {
                        isAddingNewProvider -> "➕ Add Cloud or Self-Hosted AI"
                        isDeviceModel -> "On-Device Model"
                        else -> "Configure ${editData.name}"
                    },
                    color = theme.text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (isDeviceModel) {
                val modelDownloadState by AeginBridge.observeLocalModelDownloadState().collectAsState()
                val isDlRunning = modelDownloadState.status == "DOWNLOADING" || modelDownloadState.status == "VERIFYING"
                val isReadyLocally = localModelCheck?.existsLocally == true &&
                    localModelCheck.modelName.equals(editData.model.ifBlank { recommendedLocalModel }, ignoreCase = true)
                val targetName = editData.model.ifBlank { recommendedLocalModel }
                val hasOtherStaged = stagedGgufNames.any { !it.equals(targetName, ignoreCase = true) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.primary.copy(alpha = 0.12f))
                        .border(1.dp, theme.primary.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.LOCK,
                        text = uiText("On-Device AI"),
                        tint = theme.primary,
                        iconSize = 12.dp,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        spacing = 5.dp
                    )
                    Text(
                        text = uiText("Runs offline directly on this device for full privacy, unlike cloud providers that send requests off-device."),
                        color = theme.subText,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                    if (isDlRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${AeginDisplayMapper.localize(AeginDisplayMapper.downloadStatus(modelDownloadState.status), LocalAppLanguage.current)} ${modelDownloadState.percent}%",
                                color = theme.cyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (modelDownloadState.status == "DOWNLOADING") {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .border(1.dp, theme.warning, RoundedCornerShape(6.dp))
                                            .clickable { onPauseLocalDownload() }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        AeginIconLabel(
                                            icon = AeginIconType.PAUSE,
                                            text = "Pause",
                                            tint = theme.warning,
                                            iconSize = 10.dp,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            spacing = 4.dp
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .border(1.dp, theme.danger, RoundedCornerShape(6.dp))
                                        .clickable { onCancelLocalDownload() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(uiText("✕ Cancel"), color = theme.danger, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    } else if (!capabilities.canRunLocalGguf) {
                        Text(
                            text = "⚠️ ${capabilities.statusSummary}",
                            color = theme.warning,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                        if (capabilities.statusSummary.contains("llama-server", ignoreCase = true)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isInstallingRuntime) theme.border else theme.primary)
                                    .clickable(enabled = !isInstallingRuntime) { onInstallLocalRuntime() }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isInstallingRuntime) {
                                    Text(
                                        text = uiText("Installing On-Device AI Runtime..."),
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                } else {
                                    AeginIconLabel(
                                        icon = AeginIconType.DOWNLOAD,
                                        text = uiText("Install On-Device AI Runtime (llama-server)"),
                                        tint = Color.White,
                                        iconSize = 13.dp,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        spacing = 6.dp
                                    )
                                }
                            }
                        }
                    } else if (!isReadyLocally) {
                        val partial = localModelCheck?.partialBytes ?: 0L
                        val friendlyTarget = AeginDisplayMapper.modelDisplayName(targetName)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when {
                                    partial > 0L -> "Partial '$friendlyTarget' (${AeginBridge.formatByteSize(partial)})"
                                    hasOtherStaged -> "$friendlyTarget not downloaded yet (replaces existing model)."
                                    else -> "$friendlyTarget not downloaded locally."
                                },
                                color = Color(0xFFF59E0B),
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(theme.cyan)
                                        .clickable { onDownloadLocalModel() }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    AeginIconLabel(
                                        icon = if (partial > 0L) AeginIconType.PLAY else AeginIconType.DOWNLOAD,
                                        text = if (partial > 0L) "Resume" else "Download",
                                        tint = Color.White,
                                        iconSize = 12.dp,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        spacing = 5.dp
                                    )
                                }
                                if (partial > 0L) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .border(1.dp, theme.danger, RoundedCornerShape(6.dp))
                                            .clickable { onCancelLocalDownload() }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = uiText("✕ Cancel"),
                                            color = theme.danger,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = uiText("✓ Offline AI model and runtime are ready on this device."),
                            color = theme.success,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    val selectedEntry = localModelCatalog.firstOrNull {
                        it.effectiveFilename().equals(targetName, ignoreCase = true)
                    }
                    val cautionMsg = selectedEntry?.resolvedCautionMessage()
                        ?: ModelTierCatalog.cautionMessageForModel(targetName)
                    if (capabilities.canRunLocalGguf && cautionMsg.isNotBlank()) {
                        Text(
                            text = "⚠️ $cautionMsg",
                            color = theme.warning,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }

                if (detectedLocalApps.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.success.copy(alpha = 0.10f))
                            .border(1.dp, theme.success.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = uiText("✨ Already Running a Self-Hosted AI App?"),
                            color = theme.success,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = uiText("Connect directly without downloading duplicate model files:"),
                            color = theme.subText,
                            fontSize = 10.sp
                        )
                        detectedLocalApps.forEach { app ->
                            val modelHint = if (app.models.isNotEmpty()) {
                                "${app.models.first()} (${app.models.size} available)"
                            } else {
                                "Ready on localhost"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.appName,
                                        color = theme.text,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = modelHint,
                                        color = theme.subText,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(theme.success)
                                        .clickable { onConnectDetectedApp(app) }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(uiText("Connect"), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            } else {
                if (isAddingNewProvider) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(uiText("Provider Name"), color = theme.text, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            value = editData.name,
                            onValueChange = { onEditDataChange(editData.copy(name = it)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = { Text(uiText("e.g. Anthropic, OpenRouter, Ollama Server"), color = theme.subText, fontSize = 13.sp) }
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.accent.copy(alpha = 0.12f))
                        .border(1.dp, theme.accent.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = uiText("HOSTING TYPE"),
                        color = theme.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            Triple("Cloud", AeginIconType.CLOUD, theme.cyan),
                            Triple("Self-Hosted", AeginIconType.SELF_HOSTED, theme.success)
                        ).forEach { (typeVal, typeIcon, chipColor) ->
                            val selected = if (typeVal == "Self-Hosted") isSelfHosted else !isSelfHosted
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) chipColor.copy(alpha = 0.18f) else theme.card)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) chipColor else theme.border,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        if (!selected) {
                                            onEditDataChange(editData.copy(type = typeVal))
                                        }
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    AeginVectorIcon(
                                        type = typeIcon,
                                        tint = if (selected) chipColor else theme.subText,
                                        size = 14.dp,
                                        strokeWidth = 1.7.dp
                                    )
                                    Text(
                                        text = typeVal,
                                        color = if (selected) chipColor else theme.subText,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = if (isSelfHosted) {
                            "Private LAN / localhost / VPN / Tailscale server (e.g. Ollama, LM Studio, vLLM). API key is optional."
                        } else {
                            "Public Cloud API (${editData.name.ifBlank { "cloud service" }}). API key required."
                        },
                        color = theme.subText,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }

            if (!isLocalProvider) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isSelfHosted) uiText("API KEY (OPTIONAL)") else uiText("API KEY"),
                        color = theme.text,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black
                    )
                    OutlinedTextField(
                        value = editData.apiKey,
                        onValueChange = { onEditDataChange(editData.copy(apiKey = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = when {
                                    hasExistingSecretRef -> "Stored securely (leave blank to keep existing key)"
                                    isSelfHosted -> "Optional bearer token"
                                    else -> "Paste your API key here"
                                },
                                color = theme.subText,
                                fontSize = 13.sp
                            )
                        },
                        visualTransformation = PasswordVisualTransformation()
                    )
                    val keyHint = when {
                        isSelfHosted -> "Leave blank if your self-hosted server does not require authentication"
                        editData.name == "Google Gemini" -> "Get an API key from Google AI Studio (aistudio.google.com)"
                        editData.name == "OpenAI" -> "Get an API key from OpenAI Platform (platform.openai.com)"
                        editData.name == "DeepSeek" -> "Get an API key from DeepSeek Platform (platform.deepseek.com)"
                        editData.name == "Qwen" -> "Get an API key from Alibaba Cloud DashScope (dashscope.aliyun.com)"
                        else -> "Enter your commercial provider API key"
                    }
                    Text(
                        text = keyHint,
                        color = theme.subText,
                        fontSize = 10.sp
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isDeviceModel) uiText("OFFLINE AI MODEL (GGUF)") else uiText("MODEL NAME"),
                    color = theme.text,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black
                )
                if (isDeviceModel) {
                    var isModelDropdownExpanded by remember { mutableStateOf(false) }
                    var showCustomGgufForm by remember { mutableStateOf(false) }
                    var customGgufUrl by remember { mutableStateOf("") }
                    var replaceExistingOnCustom by remember { mutableStateOf(false) }
                    val customDownloadState by AeginBridge.observeLocalModelDownloadState().collectAsState()
                    val isCustomDlRunning = customDownloadState.status == "DOWNLOADING" || customDownloadState.status == "VERIFYING"
                    val ggufUiLanguage = LocalAppLanguage.current
                    val ggufChoices = remember(localModelCatalog, editData.modelOptions, editData.model, stagedGgufNames, ggufUiLanguage) {
                        mergeLocalGgufChoices(ggufUiLanguage, localModelCatalog, editData.modelOptions, editData.model, stagedGgufNames)
                    }
                    val currentFilename = editData.model.ifBlank { recommendedLocalModel }
                    val currentEntry = ggufChoices.firstOrNull {
                        it.effectiveFilename().equals(currentFilename, ignoreCase = true)
                    }
                    val currentTitle = currentEntry?.displayName?.ifBlank { null }
                        ?: AeginDisplayMapper.modelDisplayName(currentFilename)
                    val currentSize = currentEntry?.approxSizeBytes?.takeIf { it > 0L }
                        ?.let { " • ${AeginBridge.formatByteSize(it)}" } ?: ""
                    val currentRam = currentEntry?.minRamGb?.takeIf { it > 0.0 }
                        ?.let { " • ${it.toInt()} GB+ RAM" } ?: ""

                    // Compact Dropdown Trigger
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.inputBg)
                            .border(
                                width = 1.dp,
                                color = if (isModelDropdownExpanded) theme.primary else theme.border,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable { isModelDropdownExpanded = !isModelDropdownExpanded }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = currentTitle,
                                color = theme.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$currentFilename$currentSize$currentRam",
                                color = theme.subText,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isModelDropdownExpanded) "▴" else "▾",
                            color = theme.subText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Expandable Dropdown Options
                    if (isModelDropdownExpanded && ggufChoices.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.bg)
                                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                                .padding(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ggufChoices.forEach { entry ->
                                val fname = entry.effectiveFilename()
                                val isSelected = currentFilename.equals(fname, ignoreCase = true)
                                val isStaged = stagedGgufNames.any { it.equals(fname, ignoreCase = true) } ||
                                    (localModelCheck?.existsLocally == true &&
                                        localModelCheck.modelName.equals(fname, ignoreCase = true))
                                val sizeText = if (entry.approxSizeBytes > 0L) {
                                    " • ${AeginBridge.formatByteSize(entry.approxSizeBytes)}"
                                } else {
                                    ""
                                }
                                val ramCompatible = entry.isCompatibleWithRam(capabilities.totalRamGb)
                                val ramHint = if (entry.minRamGb > 0.0) uiTextFormat(" • {0} GB+ RAM", entry.minRamGb.toInt()) else ""
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            when {
                                                !ramCompatible -> theme.inputBg.copy(alpha = 0.4f)
                                                isSelected -> theme.primary.copy(alpha = 0.14f)
                                                else -> Color.Transparent
                                            }
                                        )
                                        .clickable(enabled = ramCompatible) {
                                            isModelDropdownExpanded = false
                                            onEditDataChange(editData.copy(model = fname))
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = entry.displayName.ifBlank { AeginDisplayMapper.modelDisplayName(fname) },
                                            color = when {
                                                !ramCompatible -> theme.subText
                                                isSelected -> theme.primary
                                                else -> theme.text
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "$fname$sizeText$ramHint",
                                            color = theme.subText,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    val badgeLabel = when {
                                        !ramCompatible -> "Needs ${entry.minRamGb.toInt()} GB"
                                        isStaged -> "Downloaded"
                                        isSelected -> "✓"
                                        else -> ""
                                    }
                                    if (badgeLabel.isNotEmpty()) {
                                        val badgeColor = when {
                                            !ramCompatible -> theme.warning
                                            isStaged -> theme.success
                                            else -> theme.primary
                                        }
                                        Text(
                                            text = badgeLabel,
                                            color = badgeColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Custom GGUF URL Downloader (Hugging Face / Direct GGUF Link)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, theme.border, RoundedCornerShape(8.dp))
                            .clickable { showCustomGgufForm = !showCustomGgufForm }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiText("➕ Download Custom GGUF (Hugging Face / URL)"),
                            color = theme.cyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (showCustomGgufForm) "▴" else "▾",
                            color = theme.subText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (showCustomGgufForm) {
                        val parsedSpec = remember(customGgufUrl) { AeginBridge.parseCustomGgufUrl(customGgufUrl) }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(theme.bg)
                                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = uiText("Paste a direct .gguf URL or Hugging Face path (e.g. bartowski/Qwen4-35B-A3B-GGUF/Qwen4-35B-A3B-Q4_K_M.gguf)."),
                                color = theme.subText,
                                fontSize = 10.sp,
                                lineHeight = 14.sp
                            )
                            OutlinedTextField(
                                value = customGgufUrl,
                                onValueChange = { customGgufUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                placeholder = {
                                    Text(
                                        "https://huggingface.co/.../model.gguf",
                                        color = theme.subText,
                                        fontSize = 12.sp
                                    )
                                }
                            )
                            if (customGgufUrl.isNotBlank()) {
                                if (parsedSpec != null) {
                                    Text(
                                        text = uiTextFormat("✓ Will save as: {0}", parsedSpec.filename),
                                        color = theme.success,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Text(
                                        text = uiText("⚠️ Must end with .gguf (direct https:// URL or Hugging Face owner/repo/file.gguf)."),
                                        color = theme.warning,
                                        fontSize = 10.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { replaceExistingOnCustom = !replaceExistingOnCustom },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (replaceExistingOnCustom) "☑" else "☐",
                                    color = if (replaceExistingOnCustom) theme.primary else theme.subText,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = uiText("Delete other downloaded models after download to save space"),
                                    color = theme.subText,
                                    fontSize = 10.sp
                                )
                            }
                            val canStartCustom = parsedSpec != null && !isCustomDlRunning
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (canStartCustom) theme.cyan else theme.border)
                                    .clickable(enabled = canStartCustom) {
                                        onDownloadCustomLocalModel(customGgufUrl.trim(), replaceExistingOnCustom)
                                        showCustomGgufForm = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isCustomDlRunning) uiText("Download in progress...") else uiText("⬇️ Download Custom GGUF"),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                } else {
                    var modelDropdownExpanded by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = editData.model,
                            onValueChange = { onEditDataChange(editData.copy(model = it)) },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        if (editData.modelOptions.isNotEmpty()) {
                            Box {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(theme.border)
                                        .clickable { modelDropdownExpanded = true }
                                        .padding(horizontal = 10.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = uiText("Select ▾"),
                                        color = theme.text,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                DropdownMenu(
                                    expanded = modelDropdownExpanded,
                                    onDismissRequest = { modelDropdownExpanded = false },
                                    modifier = Modifier.background(theme.card)
                                ) {
                                    editData.modelOptions.forEach { option ->
                                        val isCurrent = option == editData.model
                                        DropdownMenuItem(
                                            text = {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = option,
                                                        color = if (isCurrent) theme.primary else theme.text,
                                                        fontSize = 12.sp,
                                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                                                    )
                                                    if (isCurrent) {
                                                        Text(
                                                            text = "✓",
                                                            color = theme.primary,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                            },
                                            onClick = {
                                                onEditDataChange(editData.copy(model = option))
                                                modelDropdownExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!isDeviceModel) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = uiText("Endpoint URL"),
                        color = theme.text,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black
                    )
                    OutlinedTextField(
                        value = editData.endpoint,
                        onValueChange = { onEditDataChange(editData.copy(endpoint = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isDeviceModel) uiText("SUPPORTED ON-DEVICE CAPABILITIES") else "CAPABILITIES",
                    color = theme.text,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = if (isDeviceModel) {
                        "Automatically managed for offline on-device models. Cloud-only tasks (Live Web Info, Deep Analysis, Multi-Step Workflow) automatically route to a Cloud or Self-Hosted AI."
                    } else {
                        "Choose what this model can handle. On-Device AI is preferred when available."
                    },
                    color = theme.subText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )

                val visibleIntents = if (isDeviceModel) {
                    AeginBridge.DEFAULT_LOCAL_INTENTS
                } else {
                    AeginBridge.PREDEFINED_TASK_INTENTS
                }

                visibleIntents.forEach { intentKey ->
                    val isSelected = isDeviceModel || editData.intentOptions.any { it.equals(intentKey, ignoreCase = true) }
                    val isCloudIntent = intentKey.startsWith("CLOUD_")
                    val accentColor = if (isCloudIntent) theme.cyan else theme.success
                    val friendlyLabel = AeginDisplayMapper.localize(AeginDisplayMapper.taskCategory(intentKey), LocalAppLanguage.current)
                    val intentDesc = AeginDisplayMapper.localize(AeginDisplayMapper.taskCategoryDescription(intentKey), LocalAppLanguage.current)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSelected) accentColor.copy(alpha = 0.14f)
                                else theme.inputBg
                            )
                            .border(
                                width = 1.dp,
                                color = if (isSelected) accentColor else theme.border,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .then(
                                if (!isDeviceModel) {
                                    Modifier.clickable {
                                        val updated = if (isSelected) {
                                            editData.intentOptions.filterNot { it.equals(intentKey, ignoreCase = true) }
                                        } else {
                                            editData.intentOptions + intentKey
                                        }
                                        onEditDataChange(editData.copy(intentOptions = updated))
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = friendlyLabel,
                                color = if (isSelected) accentColor else theme.text,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = intentDesc,
                                color = theme.subText,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (isSelected) "✓" else "+",
                            color = if (isSelected) accentColor else theme.subText,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }

                // Custom user-defined capabilities (e.g. "Video Generation", "Image Generation", "SQL Analytics")
                val customIntents = editData.intentOptions.filter { cap ->
                    AeginBridge.PREDEFINED_TASK_INTENTS.none { it.equals(cap, ignoreCase = true) }
                }
                customIntents.forEach { customCap ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.primary.copy(alpha = 0.14f))
                            .border(1.dp, theme.primary, RoundedCornerShape(10.dp))
                            .clickable {
                                val updated = editData.intentOptions.filterNot { it.equals(customCap, ignoreCase = true) }
                                onEditDataChange(editData.copy(intentOptions = updated))
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = customCap,
                                color = theme.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = uiText("Custom capability • Tap to remove"),
                                color = theme.subText,
                                fontSize = 10.sp
                            )
                        }
                        Text(
                            text = "×",
                            color = theme.primary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }

                var customCapDraft by remember { mutableStateOf("") }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customCapDraft,
                        onValueChange = { customCapDraft = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = uiText("Add custom capability (e.g. Video Generation)"),
                                color = theme.mutedText,
                                fontSize = 11.sp
                            )
                        }
                    )
                    AeginPillButton(
                        text = "Add",
                        leadingIcon = AeginIconType.PLUS,
                        enabled = customCapDraft.trim().isNotEmpty(),
                        onClick = {
                            val clean = customCapDraft.trim()
                            if (clean.isNotEmpty() && editData.intentOptions.none { it.equals(clean, ignoreCase = true) }) {
                                onEditDataChange(editData.copy(intentOptions = editData.intentOptions + clean))
                            }
                            customCapDraft = ""
                        }
                    )
                }
            }

            if (testFeedback != null) {
                val (ok, msg) = testFeedback
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background((if (ok) theme.success else theme.danger).copy(alpha = 0.12f))
                        .border(1.dp, (if (ok) theme.success else theme.danger).copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (ok) "✓ $msg" else "⚠️ $msg",
                        color = if (ok) theme.success else theme.danger,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 15.sp
                    )
                }
            }

            val isSelectedLocalReady = localModelCheck?.existsLocally == true &&
                localModelCheck.modelName.equals(editData.model.ifBlank { recommendedLocalModel }, ignoreCase = true)
            val canTestConnection = !isTestingConnection &&
                (!isDeviceModel || (capabilities.canRunLocalGguf && isSelectedLocalReady))

            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .border(1.dp, if (canTestConnection) theme.cyan else theme.border, CircleShape)
                    .background(if (canTestConnection) theme.cyan.copy(alpha = 0.1f) else theme.inputBg)
                    .clickable(enabled = canTestConnection) { onTestConnection() }
                    .pillMinWidthAtLeastHeight()
                    .padding(horizontal = 18.dp, vertical = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isTestingConnection) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = theme.cyan)
                        Text(uiText("Testing Connection..."), color = theme.cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    AeginIconLabel(
                        icon = AeginIconType.FLASK,
                        text = uiText("Test Connection"),
                        tint = if (canTestConnection) theme.cyan else theme.subText,
                        iconSize = 13.dp,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        spacing = 6.dp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val modalPillStyle = LocalAeginTheme.current.pillButton
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(modalPillStyle.primaryEnabledBrush)
                        .clickable(enabled = !isTestingConnection) { onSave() }
                        .pillMinWidthAtLeastHeight()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(uiText("Save"), color = modalPillStyle.primaryEnabledText, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .border(1.dp, theme.border, CircleShape)
                        .clickable(enabled = !isTestingConnection) { onDismiss() }
                        .pillMinWidthAtLeastHeight()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(uiText("Cancel"), color = theme.subText, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (!isAddingNewProvider && !isDeviceModel) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(theme.danger.copy(alpha = 0.12f))
                        .border(1.dp, theme.danger.copy(alpha = 0.45f), CircleShape)
                        .clickable { onRequestDelete() }
                        .padding(11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(uiText("Delete Provider"), color = theme.danger, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun LanguageAndVoiceSettingsCard(
    appLanguage: AppLanguage,
    onSelectAppLanguage: (AppLanguage) -> Unit,
    voiceLanguagePref: VoiceLanguagePreference,
    onSelectVoiceLanguagePref: (VoiceLanguagePreference) -> Unit
) {
    val theme = LocalAeginColors.current
    val strings = LocalAeginStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.glassBorder, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AeginVectorIcon(type = AeginIconType.GLOBE, tint = theme.cyan, size = 16.dp)
            Text(
                text = strings.languageCardTitle,
                color = theme.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = strings.languageCardSubtitle,
            color = theme.subText,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )

        Text(
            text = strings.appLanguageLabel,
            color = theme.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        ScrollableRowWithEdgeHint(
            modifier = Modifier.fillMaxWidth(),
            edgeBackground = theme.card,
            chevronColor = theme.cyan,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppLanguage.entries.forEach { lang ->
                val selected = appLanguage == lang
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) theme.primary.copy(alpha = 0.20f) else theme.inputBg)
                        .border(1.dp, if (selected) theme.primary else theme.glassBorder, CircleShape)
                        .clickable { onSelectAppLanguage(lang) }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = lang.nativeLabel,
                        color = if (selected) theme.primary else theme.text,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        Text(
            text = strings.voiceLanguageLabel,
            color = theme.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        ScrollableRowWithEdgeHint(
            modifier = Modifier.fillMaxWidth(),
            edgeBackground = theme.card,
            chevronColor = theme.cyan,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val options = listOf(
                VoiceLanguagePreference.MATCH_APP to strings.voiceLangMatchApp,
                VoiceLanguagePreference.ENGLISH to strings.voiceLangEnglish,
                VoiceLanguagePreference.MANDARIN to strings.voiceLangMandarin,
                VoiceLanguagePreference.AUTO to strings.voiceLangAuto
            )
            options.forEach { (pref, label) ->
                val selected = voiceLanguagePref == pref
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) theme.cyan.copy(alpha = 0.18f) else theme.inputBg)
                        .border(1.dp, if (selected) theme.cyan else theme.glassBorder, CircleShape)
                        .clickable { onSelectVoiceLanguagePref(pref) }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = label,
                        color = if (selected) theme.cyan else theme.text,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
        Text(
            text = strings.voiceLanguageHint,
            color = theme.subText,
            fontSize = 10.sp,
            lineHeight = 15.sp
        )
        if (PlatformEngineBridge.isVoiceInputImeSupported()) {
            val typingLanguage = resolveTypingKeyboardLanguage(
                voiceLanguage = voiceLanguagePref.resolve(appLanguage),
                appLanguage = appLanguage
            )
            var pairedKeyboardLabel by remember(typingLanguage) {
                mutableStateOf(currentPairedKeyboardLabel(typingLanguage))
            }
            var showKeyboardChooser by remember { mutableStateOf(false) }
            // Sub-heading matches the section labels used in other Settings cards (e.g. "Assign AI
            // Models"): bold 13.sp in the primary text colour. The card's 10.dp spacing leaves a gap
            // after the heading before the paired-keyboard row below it.
            Text(
                text = strings.settingsTypingKeyboardLabel,
                color = theme.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = pairedKeyboardLabel ?: strings.settingsTypingKeyboardNone,
                    color = theme.subText,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.cyan.copy(alpha = 0.16f))
                        .border(1.dp, theme.cyan.copy(alpha = 0.65f), CircleShape)
                        .clickable { showKeyboardChooser = true }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (pairedKeyboardLabel == null) {
                            strings.settingsTypingKeyboardChoose
                        } else {
                            strings.settingsTypingKeyboardChange
                        },
                        color = theme.cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (showKeyboardChooser) {
                VoiceInputKeyboardChooserDialog(
                    strings = strings,
                    pairedKeyboardId = currentPairedKeyboardId(typingLanguage),
                    onDismiss = { showKeyboardChooser = false },
                    onSelected = { option ->
                        saveVoiceInputKeyboardChoice(option, typingLanguage)
                        pairedKeyboardLabel = option.label
                        showKeyboardChooser = false
                    },
                    onOpenSettings = {
                        showKeyboardChooser = false
                        runCatching { PlatformEngineBridge.openInputMethodSettings() }
                    }
                )
            }
            // Android only: explain that the Aegin Voice keyboard is on-demand for other apps and
            // that Aegin Voice itself yields inside Aegin so typing uses the regular keyboard.
            Text(
                text = strings.voiceInputKeyboardOnDemandHint,
                color = theme.subText,
                fontSize = 10.sp,
                lineHeight = 15.sp
            )
        }
    }
}

@Composable
private fun AppearanceThemeCard(
    presets: List<AeginBrandPreset>,
    selectedPresetId: String,
    isDarkMode: Boolean,
    onSelectPreset: (String) -> Unit,
    onToggleDarkMode: (Boolean) -> Unit
) {
    val theme = LocalAeginColors.current
    val resolvedTheme = LocalAeginTheme.current
    val strings = LocalAeginStrings.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.border, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                AeginIconLabel(
                    icon = AeginIconType.PALETTE,
                    text = strings.appThemesTitle,
                    tint = theme.cyan,
                    textColor = theme.text,
                    iconSize = 15.dp,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = strings.appThemesSubtitleFormat(resolvedTheme.typography.fontFamilyName),
                    color = theme.mutedText,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AeginPillButton(
                    text = strings.themeDark,
                    leadingIcon = AeginIconType.MOON,
                    selected = isDarkMode,
                    variant = if (isDarkMode) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                    onClick = { onToggleDarkMode(true) }
                )
                AeginPillButton(
                    text = strings.themeLight,
                    leadingIcon = AeginIconType.SUN,
                    selected = !isDarkMode,
                    variant = if (!isDarkMode) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                    onClick = { onToggleDarkMode(false) }
                )
            }
        }

        // Theme presets can overflow on narrow phones: the shared scroll row fades the edge and shows
        // a chevron whenever more presets are available off-screen.
        ScrollableRowWithEdgeHint(
            modifier = Modifier.fillMaxWidth(),
            edgeBackground = theme.card,
            chevronColor = theme.cyan,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { preset ->
                val isSelected = preset.id.equals(selectedPresetId, ignoreCase = true)
                val previewColors = preset.forMode(isDarkMode).colors
                Column(
                    modifier = Modifier
                        .width(168.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) theme.primary.copy(alpha = 0.12f) else theme.cardAlt)
                        .border(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) theme.primary else theme.border,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectPreset(preset.id) }
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(previewColors.bg)
                                    .border(1.dp, theme.border, CircleShape)
                            )
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(previewColors.primary)
                            )
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(previewColors.accent)
                            )
                        }
                        if (isSelected) {
                            AeginVectorIcon(
                                type = AeginIconType.CHECK,
                                tint = theme.primary,
                                size = 13.dp
                            )
                        }
                    }
                    Text(
                        text = localizedThemePresetName(preset.id, preset.displayName, strings),
                        color = theme.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (preset.description.isNotBlank()) {
                        Text(
                            text = localizedThemePresetDesc(preset.id, preset.description, strings),
                            color = theme.subText,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatConnectorPluginsCard(
    connectors: List<com.reveila.aegin.bridge.ChatConnectorPluginConfig>,
    selectedConnectorId: String,
    testingConnectorId: String?,
    onSelectConnector: (String) -> Unit,
    onAddNewConnector: () -> Unit,
    onToggleEnabled: (com.reveila.aegin.bridge.ChatConnectorPluginConfig, Boolean) -> Unit,
    onConfigure: (com.reveila.aegin.bridge.ChatConnectorPluginConfig) -> Unit,
    onTest: (com.reveila.aegin.bridge.ChatConnectorPluginConfig) -> Unit
) {
    val theme = LocalAeginColors.current
    var dropdownExpanded by remember { mutableStateOf(false) }
    val selected = connectors.firstOrNull { it.pluginId == selectedConnectorId } ?: connectors.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.border, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = uiText("Connect Apps"),
                    color = theme.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "PLUGINS",
                    color = theme.cyan,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            Text(
                text = uiText("Choose an installed chat connector plugin (type=chat-connector) or add a new one. Secret fields are encrypted via SecretManager."),
                color = theme.mutedText,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        // Connector selector dropdown + "Add New"
        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(theme.inputBg)
                    .border(1.dp, theme.glassBorder, RoundedCornerShape(10.dp))
                    .clickable { dropdownExpanded = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selected?.displayName ?: uiText("Select a Chat Connector"),
                        color = theme.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (selected != null) {
                        Text(
                            text = uiTextFormat("{0} • v{1} by {2}", selected.pluginId, selected.version, selected.author),
                            color = theme.subText,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = uiText("Select ▾"),
                    color = theme.primary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            DropdownMenu(
                expanded = dropdownExpanded,
                onDismissRequest = { dropdownExpanded = false },
                modifier = Modifier.background(theme.card)
            ) {
                connectors.forEach { item ->
                    val isCurrent = item.pluginId == selected?.pluginId
                    DropdownMenuItem(
                        text = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        color = if (isCurrent) theme.primary else theme.text,
                                        fontSize = 12.sp,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium
                                    )
                                    Text(
                                        text = if (item.isBuiltInDefault) uiText("Default connector") else "Plugin • v${item.version}",
                                        color = theme.subText,
                                        fontSize = 10.sp
                                    )
                                }
                                if (isCurrent) {
                                    Text("✓", color = theme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        },
                        onClick = {
                            onSelectConnector(item.pluginId)
                            dropdownExpanded = false
                        }
                    )
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            text = uiText("+ Add New Connector..."),
                            color = theme.cyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    },
                    onClick = {
                        dropdownExpanded = false
                        onAddNewConnector()
                    }
                )
            }
        }

        // Selected connector detail & action row
        selected?.let { conn ->
            val isConfigured = conn.isConfigured()
            val isTesting = testingConnectorId == conn.pluginId
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(theme.cardAlt)
                    .border(
                        width = 1.dp,
                        color = if (conn.enabled && isConfigured) theme.success.copy(alpha = 0.45f) else theme.border,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = conn.displayName,
                                color = theme.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            val badgeText = when {
                                conn.enabled && isConfigured -> "ACTIVE"
                                isConfigured -> "READY"
                                else -> "NOT SET"
                            }
                            val badgeColor = when {
                                conn.enabled && isConfigured -> theme.success
                                isConfigured -> theme.cyan
                                else -> theme.mutedText
                            }
                            Text(
                                text = badgeText,
                                color = badgeColor,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        if (conn.description.isNotBlank()) {
                            Text(
                                text = conn.description,
                                color = theme.subText,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AeginPillButton(
                            text = if (isTesting) "Testing..." else "Test",
                            enabled = conn.enabled && isConfigured && !isTesting,
                            onClick = { onTest(conn) }
                        )
                        AeginPillButton(
                            text = "Configure",
                            variant = if (isConfigured) AeginPillButtonVariant.SURFACE else AeginPillButtonVariant.PRIMARY,
                            onClick = { onConfigure(conn) }
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (conn.enabled) "Enabled" else "Off",
                            color = theme.subText,
                            fontSize = 11.sp
                        )
                        Switch(
                            checked = conn.enabled,
                            onCheckedChange = { onToggleEnabled(conn, it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = theme.onPrimary,
                                checkedTrackColor = theme.primary
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatConnectorConfigDialog(
    connector: com.reveila.aegin.bridge.ChatConnectorPluginConfig,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, values: Map<String, String>) -> Unit
) {
    val theme = LocalAeginColors.current
    var enabled by remember(connector) { mutableStateOf(connector.enabled || !connector.isConfigured()) }
    val fieldValues = remember(connector) {
        mutableStateMapOf<String, String>().apply {
            connector.configFields.forEach { field ->
                this[field.name] = connector.values[field.name] ?: field.defaultValue
            }
        }
    }

    Dialog(onDismissRequest = { if (!isSaving) onDismiss() }) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(theme.card)
                .border(1.dp, theme.border, RoundedCornerShape(18.dp))
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiTextFormat("Configure {0}", connector.displayName),
                        color = theme.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = uiTextFormat("Plugin: {0} • v{1}", connector.pluginId, connector.version),
                        color = theme.subText,
                        fontSize = 10.sp
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(uiText("Enabled"), color = theme.subText, fontSize = 11.sp)
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = theme.onPrimary,
                            checkedTrackColor = theme.primary
                        )
                    )
                }
            }

            if (connector.configFields.isEmpty()) {
                Text(
                    text = uiText("This connector plugin does not declare any configuration fields."),
                    color = theme.subText,
                    fontSize = 12.sp
                )
            } else {
                connector.configFields.forEach { field ->
                    val currentVal = fieldValues[field.name] ?: ""
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = buildString {
                                append(field.label)
                                if (field.required) append(" *")
                                if (field.secret) append(" (encrypted)")
                            },
                            color = theme.text,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        OutlinedTextField(
                            value = currentVal,
                            onValueChange = { fieldValues[field.name] = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = {
                                if (field.placeholder.isNotBlank()) {
                                    Text(field.placeholder, color = theme.mutedText, fontSize = 12.sp)
                                }
                            },
                            visualTransformation = if (field.secret && !currentVal.startsWith("REF:")) {
                                PasswordVisualTransformation()
                            } else {
                                androidx.compose.ui.text.input.VisualTransformation.None
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    enabled = !isSaving,
                    onClick = onDismiss
                ) {
                    Text(uiText("Cancel"))
                }
                Spacer(Modifier.width(8.dp))
                AeginPillButton(
                    text = if (isSaving) "Saving..." else "Save",
                    enabled = !isSaving,
                    variant = AeginPillButtonVariant.PRIMARY,
                    onClick = { onSave(enabled, fieldValues.toMap()) }
                )
            }
        }
    }
}

@Composable
private fun ProactiveAlertChannelsCard(
    channels: List<com.reveila.aegin.bridge.AlertChannelConfig>,
    appEdition: String,
    testingChannelId: String?,
    onToggleEnabled: (com.reveila.aegin.bridge.AlertChannelConfig, Boolean) -> Unit,
    onConfigure: (com.reveila.aegin.bridge.AlertChannelConfig) -> Unit,
    onAddCustomChannel: () -> Unit,
    onTest: (com.reveila.aegin.bridge.AlertChannelConfig) -> Unit
) {
    val theme = LocalAeginColors.current
    val isEnterprise = appEdition.equals("enterprise", ignoreCase = true)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.border, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.PLUG,
                        text = uiText("Connect Apps"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isEnterprise) {
                        Text(
                            text = "ENTERPRISE",
                            color = theme.accent,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
                Text(
                    text = if (isEnterprise) {
                        "Enterprise edition: sign in to IT-approved channels from channels.json. Custom webhooks are disabled."
                    } else {
                        "Connect WhatsApp, Slack, Teams, Email, or custom webhooks (Discord, ntfy, Zapier). Secrets are encrypted via SecretManager."
                    },
                    color = theme.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            if (!isEnterprise) {
                AeginPillButton(
                    text = "Custom",
                    leadingIcon = AeginIconType.PLUS,
                    onClick = onAddCustomChannel
                )
            }
        }

        Text(
            text = uiText("💡 Text Shortcuts (Email / Slack / Teams / WhatsApp): Use @file or @folder to reference Knowledge Vault docs, or send /help for instant commands (/status, /tasks, /files, /model, /stop, /kill, /approve, /deny)."),
            color = theme.subText,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(theme.inputBg)
                .border(1.dp, theme.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp)
        )

        channels.forEach { ch ->
            val isConfigured = ch.hasCredentialsConfigured()
            val isTesting = testingChannelId == ch.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(theme.cardAlt)
                    .border(
                        width = 1.dp,
                        color = if (ch.enabled && isConfigured) theme.success.copy(alpha = 0.45f) else theme.border,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = ch.displayName(),
                            color = theme.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val badgeText = when {
                            ch.enabled && isConfigured -> "ACTIVE"
                            isConfigured -> "READY"
                            else -> "NOT SET"
                        }
                        val badgeColor = when {
                            ch.enabled && isConfigured -> theme.success
                            isConfigured -> theme.cyan
                            else -> theme.mutedText
                        }
                        Text(
                            text = badgeText,
                            color = badgeColor,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    val subtitle = when (ch.type.uppercase()) {
                        "SLACK" -> "Channel: ${ch.channel.ifBlank { "#alerts" }} • Min: ${ch.minSeverity}"
                        "MICROSOFT_TEAMS" -> "Adaptive Card Webhook • Min: ${ch.minSeverity}"
                        "WHATSAPP" -> "Phone: ${ch.channel.ifBlank { "Not set" }} • Min: ${ch.minSeverity}"
                        "EMAIL" -> "${ch.to.joinToString(", ").ifBlank { "No recipients" }} • Min: ${ch.minSeverity}"
                        else -> "Min: ${ch.minSeverity}"
                    }
                    Text(
                        text = subtitle,
                        color = theme.subText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AeginPillButton(
                        text = if (isTesting) "Sending..." else "Test",
                        enabled = ch.enabled && isConfigured && !isTesting,
                        onClick = { onTest(ch) }
                    )
                    AeginPillButton(
                        text = "Configure",
                        variant = if (isConfigured) AeginPillButtonVariant.SURFACE else AeginPillButtonVariant.PRIMARY,
                        onClick = { onConfigure(ch) }
                    )
                    Switch(
                        checked = ch.enabled,
                        onCheckedChange = { onToggleEnabled(ch, it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = theme.onPrimary,
                            checkedTrackColor = theme.primary
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun AlertChannelConfigDialog(
    initial: com.reveila.aegin.bridge.AlertChannelConfig,
    isNewCustom: Boolean = false,
    canDelete: Boolean = false,
    isSaving: Boolean,
    onDismiss: () -> Unit,
    onDelete: (com.reveila.aegin.bridge.AlertChannelConfig) -> Unit = {},
    onSave: (com.reveila.aegin.bridge.AlertChannelConfig) -> Unit
) {
    val theme = LocalAeginColors.current
    val isSlack = initial.type.equals("SLACK", ignoreCase = true)
    val isTeams = initial.type.equals("MICROSOFT_TEAMS", ignoreCase = true)
    val isWhatsApp = initial.type.equals("WHATSAPP", ignoreCase = true)
    val isEmail = initial.type.equals("EMAIL", ignoreCase = true)
    val isCustom = initial.type.equals("CUSTOM_WEBHOOK", ignoreCase = true)

    var channelId by remember(initial) { mutableStateOf(initial.id) }
    var enabled by remember(initial) { mutableStateOf(initial.enabled || !initial.hasCredentialsConfigured()) }
    var endpoint by remember(initial) { mutableStateOf(initial.endpoint) }
    var apiKey by remember(initial) { mutableStateOf(initial.apiKey) }
    var channel by remember(initial) { mutableStateOf(initial.channel) }
    var fromAddr by remember(initial) { mutableStateOf(initial.from) }
    var toCsv by remember(initial) { mutableStateOf(initial.to.joinToString(", ")) }
    var minSeverity by remember(initial) { mutableStateOf(initial.minSeverity.ifBlank { "SUCCESS" }) }

    val severities = listOf("INFO", "SUCCESS", "WARNING", "ACTION_REQUIRED", "CRITICAL")

    Dialog(onDismissRequest = { if (!isSaving) onDismiss() }) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(theme.card)
                .border(1.dp, theme.border, RoundedCornerShape(18.dp))
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isNewCustom) uiText("Add Custom Webhook Channel") else "Configure ${initial.displayName()}",
                    color = theme.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(uiText("Enabled"), color = theme.subText, fontSize = 11.sp)
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = theme.onPrimary,
                            checkedTrackColor = theme.primary
                        )
                    )
                }
            }

            if (isNewCustom) {
                OutlinedTextField(
                    value = channelId,
                    onValueChange = { channelId = it },
                    label = { Text(uiText("Channel ID (e.g. discord-home, ntfy-phone)"), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = theme.text,
                        unfocusedTextColor = theme.text,
                        focusedContainerColor = theme.inputBg,
                        unfocusedContainerColor = theme.inputBg,
                        focusedBorderColor = theme.primary,
                        unfocusedBorderColor = theme.border
                    )
                )
            }

            OutlinedTextField(
                value = endpoint,
                onValueChange = { endpoint = it },
                label = {
                    Text(
                        when {
                            isSlack -> "Slack Webhook URL (or https://slack.com/api/chat.postMessage)"
                            isTeams -> "Microsoft Teams Webhook / Workflow URL"
                            isWhatsApp -> "WhatsApp Cloud API URL (https://graph.facebook.com/v20.0/<PHONE_ID>/messages)"
                            isCustom -> "Custom Webhook URL (Discord, ntfy, Zapier, etc.)"
                            else -> "Email Gateway Endpoint URL (e.g. Resend / SendGrid)"
                        },
                        fontSize = 11.sp
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = theme.text,
                    unfocusedTextColor = theme.text,
                    focusedContainerColor = theme.inputBg,
                    unfocusedContainerColor = theme.inputBg,
                    focusedBorderColor = theme.primary,
                    unfocusedBorderColor = theme.border
                )
            )

            if (isSlack || isWhatsApp) {
                OutlinedTextField(
                    value = channel,
                    onValueChange = { channel = it },
                    label = {
                        Text(
                            if (isWhatsApp) "Recipient Phone Number (E.164 digits, e.g. 15550199)" else "Target Channel (e.g. #alerts)",
                            fontSize = 11.sp
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = theme.text,
                        unfocusedTextColor = theme.text,
                        focusedContainerColor = theme.inputBg,
                        unfocusedContainerColor = theme.inputBg,
                        focusedBorderColor = theme.primary,
                        unfocusedBorderColor = theme.border
                    )
                )
            }

            if (isSlack || isWhatsApp || isEmail || isCustom) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            when {
                                isSlack -> "Bot Token (Optional if using Incoming Webhook)"
                                isWhatsApp -> "WhatsApp Cloud API Access Token (encrypted via SecretManager)"
                                isCustom -> "Bearer Token / Secret (Optional)"
                                else -> "Email Gateway API Key"
                            },
                            fontSize = 11.sp
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (apiKey.startsWith("REF:")) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = theme.text,
                        unfocusedTextColor = theme.text,
                        focusedContainerColor = theme.inputBg,
                        unfocusedContainerColor = theme.inputBg,
                        focusedBorderColor = theme.primary,
                        unfocusedBorderColor = theme.border
                    )
                )
            }

            if (isEmail) {
                OutlinedTextField(
                    value = fromAddr,
                    onValueChange = { fromAddr = it },
                    label = { Text(uiText("From Address (e.g. alerts@yourdomain.com)"), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = theme.text,
                        unfocusedTextColor = theme.text,
                        focusedContainerColor = theme.inputBg,
                        unfocusedContainerColor = theme.inputBg,
                        focusedBorderColor = theme.primary,
                        unfocusedBorderColor = theme.border
                    )
                )
                OutlinedTextField(
                    value = toCsv,
                    onValueChange = { toCsv = it },
                    label = { Text(uiText("Recipient Emails (comma-separated)"), fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = theme.text,
                        unfocusedTextColor = theme.text,
                        focusedContainerColor = theme.inputBg,
                        unfocusedContainerColor = theme.inputBg,
                        focusedBorderColor = theme.primary,
                        unfocusedBorderColor = theme.border
                    )
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = uiText("Minimum Alert Severity"),
                    color = theme.subText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    severities.forEach { sev ->
                        AeginPillButton(
                            text = sev,
                            selected = minSeverity.equals(sev, ignoreCase = true),
                            variant = if (minSeverity.equals(sev, ignoreCase = true)) {
                                AeginPillButtonVariant.PRIMARY
                            } else {
                                AeginPillButtonVariant.SURFACE
                            },
                            onClick = { minSeverity = sev }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AeginPillButton(
                    text = if (isSaving) "Saving..." else uiText("Save Credentials"),
                    variant = AeginPillButtonVariant.PRIMARY,
                    enabled = !isSaving,
                    onClick = {
                        val parsedTo = toCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        onSave(
                            initial.copy(
                                id = channelId.trim().ifBlank { initial.id },
                                enabled = enabled,
                                endpoint = endpoint.trim(),
                                apiKey = apiKey.trim(),
                                channel = channel.trim(),
                                from = fromAddr.trim(),
                                to = parsedTo,
                                minSeverity = minSeverity
                            )
                        )
                    }
                )
                AeginPillButton(
                    text = "Cancel",
                    enabled = !isSaving,
                    onClick = onDismiss
                )
            }
            if (canDelete) {
                AeginPillButton(
                    text = uiText("Remove Custom Channel"),
                    enabled = !isSaving,
                    onClick = { onDelete(initial) }
                )
            }
        }
    }
}

private val KNOWN_KEYWORD_ACRONYMS = setOf("SSN", "API", "JWT", "PII", "DLP", "AWS", "ID", "HIPAA", "PCI", "SOC2", "GDPR", "PIN", "CVV")

private fun formatRestrictedKeywordLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return trimmed
    // Preserve user's natural mixed-case entry (e.g. "Project Apollo")
    val hasLower = trimmed.any { it.isLowerCase() }
    if (hasLower && !trimmed.contains('_')) return trimmed
    return trimmed.split('_', ' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { part ->
            val upper = part.uppercase()
            if (upper in KNOWN_KEYWORD_ACRONYMS) {
                upper
            } else {
                part.lowercase().replaceFirstChar { it.uppercase() }
            }
        }
}

@Composable
private fun GovernancePolicyEditorCard(
    policy: com.reveila.aegin.bridge.GovernancePolicyConfig,
    appEdition: String,
    isSaving: Boolean,
    onSavePolicy: (com.reveila.aegin.bridge.GovernancePolicyConfig) -> Unit,
    onResetDefaults: () -> Unit
) {
    val theme = LocalAeginColors.current
    val isEnterprise = appEdition.equals("enterprise", ignoreCase = true)

    var draftKeywords by remember(policy) { mutableStateOf(policy.restrictedKeywords) }
    var newKeywordDraft by remember { mutableStateOf("") }
    var alertThreshold by remember(policy) { mutableStateOf(policy.alertThreshold) }
    var hitlThreshold by remember(policy) { mutableStateOf(policy.hitlApprovalThreshold) }
    var blockThreshold by remember(policy) { mutableStateOf(policy.blockThreshold) }
    var retentionDays by remember(policy) { mutableStateOf(policy.auditLogRetentionDays) }
    var toolApprovalLevel by remember(policy) { mutableStateOf(policy.toolApprovalLevel) }

    val activePreset = when {
        hitlThreshold <= 0.68 -> "STRICT"
        hitlThreshold >= 0.88 -> "RELAXED"
        else -> "BALANCED"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.border, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AeginIconLabel(
                        icon = AeginIconType.SHIELD,
                        text = uiText("Governance Policy"),
                        tint = theme.cyan,
                        textColor = theme.text,
                        iconSize = 15.dp,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isEnterprise) {
                        Text(
                            text = uiText("ENTERPRISE • READ-ONLY"),
                            color = theme.accent,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
                Text(
                    text = if (isEnterprise) {
                        "Managed by Enterprise IT policy (${policy.policyName}). Local edits are disabled."
                    } else {
                        "Tailor restricted keywords & safety sensitivity for your personal workflow. Core prompt-injection and destructive-command guardrails remain protected."
                    },
                    color = theme.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        // Core protected guardrails summary
        Text(
            text = uiTextFormat("Protected core rules: {0} prompt-injection patterns • {1} blocked shell commands • {2} DLP patterns", policy.promptInjectionPatternCount, policy.prohibitedCommandCount, policy.sensitiveDataPatternCount),
            color = theme.subText,
            fontSize = 10.sp
        )

        // Tool Approval Popup Level
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = uiText("Tool Approval Popups"),
                color = theme.subText,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "STRICT" to "Strict",
                    "BALANCED" to "Balanced",
                    "HIGH_RISK_ONLY" to "Dangerous Only",
                    "AUTONOMOUS" to "Autonomous"
                ).forEach { (levelKey, label) ->
                    val selected = toolApprovalLevel.equals(levelKey, ignoreCase = true)
                    AeginPillButton(
                        text = label,
                        enabled = !isEnterprise && !isSaving,
                        selected = selected,
                        variant = if (selected) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                        onClick = { toolApprovalLevel = levelKey }
                    )
                }
            }
            val approvalLevelDesc = when (toolApprovalLevel.uppercase()) {
                "BALANCED" -> "Auto-allows routine API/web/download actions; prompts for shell commands, deletes, and secrets."
                "HIGH_RISK_ONLY" -> "Prompts only for extremely dangerous or destructive actions (e.g. rm -rf, format, sudo, secret deletion) and missing credentials."
                "AUTONOMOUS" -> "Auto-approves all tool actions; prompts only when credentials or user input are missing."
                else -> "Prompts before every non-read-only tool action unless permanently allowed."
            }
            Text(
                text = approvalLevelDesc,
                color = theme.mutedText,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
        }

        // Safety sensitivity presets
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = uiTextFormat("Safety Sensitivity (Alert {0}% • Approval {1}% • Block {2}%)", (alertThreshold * 100).toInt(), (hitlThreshold * 100).toInt(), (blockThreshold * 100).toInt()),
                color = theme.subText,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    Triple("STRICT", "Strict", Triple(0.55, 0.65, 0.85)),
                    Triple("BALANCED", "Balanced", Triple(0.75, 0.80, 0.95)),
                    Triple("RELAXED", "Relaxed", Triple(0.85, 0.90, 0.98))
                ).forEach { (key, label, values) ->
                    val selected = activePreset == key
                    AeginPillButton(
                        text = label,
                        enabled = !isEnterprise && !isSaving,
                        selected = selected,
                        variant = if (selected) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                        onClick = {
                            alertThreshold = values.first
                            hitlThreshold = values.second
                            blockThreshold = values.third
                        }
                    )
                }
            }
        }

        // Audit log retention
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = uiTextFormat("Audit Log Retention ({0} days)", retentionDays),
                color = theme.subText,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(30, 90, 365).forEach { days ->
                    val selected = retentionDays == days
                    AeginPillButton(
                        text = uiTextFormat("{0}d", days),
                        enabled = !isEnterprise && !isSaving,
                        selected = selected,
                        variant = if (selected) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                        onClick = { retentionDays = days }
                    )
                }
            }
        }

        // Restricted keywords
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = uiTextFormat("Restricted Keywords ({0})", draftKeywords.size),
                color = theme.subText,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (draftKeywords.isEmpty()) {
                Text(uiText("No custom restricted keywords."), color = theme.mutedText, fontSize = 11.sp)
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    draftKeywords.forEach { kw ->
                        val displayKw = formatRestrictedKeywordLabel(kw)
                        AeginPillButton(
                            text = if (isEnterprise) displayKw else "$displayKw ×",
                            enabled = !isEnterprise && !isSaving,
                            onClick = {
                                draftKeywords = draftKeywords.filterNot { it.equals(kw, ignoreCase = true) }
                            }
                        )
                    }
                }
            }

            if (!isEnterprise) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newKeywordDraft,
                        onValueChange = { newKeywordDraft = it },
                        placeholder = { Text(uiText("Add keyword (e.g. Tax ID, Secret Project)"), color = theme.mutedText, fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedContainerColor = theme.inputBg,
                            unfocusedContainerColor = theme.inputBg,
                            focusedBorderColor = theme.primary,
                            unfocusedBorderColor = theme.border
                        )
                    )
                    AeginPillButton(
                        text = "Add",
                        leadingIcon = AeginIconType.PLUS,
                        enabled = !isSaving && newKeywordDraft.trim().isNotEmpty(),
                        onClick = {
                            val clean = newKeywordDraft.trim()
                            if (clean.isNotEmpty() && draftKeywords.none { it.equals(clean, ignoreCase = true) }) {
                                draftKeywords = draftKeywords + clean
                            }
                            newKeywordDraft = ""
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AeginPillButton(
                        text = if (isSaving) "Saving..." else uiText("Save Policy"),
                        variant = AeginPillButtonVariant.PRIMARY,
                        enabled = !isSaving,
                        onClick = {
                            onSavePolicy(
                                policy.copy(
                                    restrictedKeywords = draftKeywords,
                                    alertThreshold = alertThreshold,
                                    hitlApprovalThreshold = hitlThreshold,
                                    blockThreshold = blockThreshold,
                                    auditLogRetentionDays = retentionDays,
                                    toolApprovalLevel = toolApprovalLevel
                                )
                            )
                        }
                    )
                    AeginPillButton(
                        text = uiText("Reset Defaults"),
                        enabled = !isSaving,
                        onClick = onResetDefaults
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopCompanionPairingCard(
    pairedStatus: com.reveila.aegin.bridge.PairedClusterStatus,
    desktopRemoteUrlDraft: String,
    onDesktopRemoteUrlChange: (String) -> Unit,
    pairingInputDraft: String,
    onPairingInputChange: (String) -> Unit,
    isPairingBusy: Boolean,
    onEnableDesktopLead: () -> Unit,
    onDisablePairedMode: () -> Unit,
    onScanWifi: () -> Unit,
    onPairDesktop: () -> Unit
) {
    val theme = LocalAeginColors.current
    val clipboardManager = LocalClipboardManager.current
    var copiedFeedback by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(2000L)
            copiedFeedback = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.card)
            .border(1.dp, theme.border, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                AeginIconLabel(
                    icon = AeginIconType.LINK,
                    text = "Cluster",
                    tint = theme.cyan,
                    textColor = theme.text,
                    iconSize = 15.dp,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = pairedStatus.statusMessage,
                    color = theme.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            val isLinked = pairedStatus.isServerRunning || pairedStatus.mode == "MOBILE_PAIRED"
            Text(
                text = if (isLinked) uiText("Cluster Active") else "Standalone",
                color = if (isLinked) theme.success else theme.mutedText,
                fontSize = 9.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }

        if (pairedStatus.isDesktopHost) {
            OutlinedTextField(
                value = desktopRemoteUrlDraft,
                onValueChange = onDesktopRemoteUrlChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(uiText("Optional Remote URL (Tailscale / Relay)"), fontSize = 11.sp) },
                placeholder = { Text(uiText("e.g. http://my-pc.tailnet:8080"), fontSize = 11.sp) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = theme.text,
                    unfocusedTextColor = theme.text,
                    focusedContainerColor = theme.inputBg,
                    unfocusedContainerColor = theme.inputBg,
                    focusedBorderColor = theme.primary,
                    unfocusedBorderColor = theme.border
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AeginPillButton(
                    text = if (pairedStatus.isServerRunning) uiText("Refresh Cluster") else uiText("Host Cluster Lead"),
                    variant = AeginPillButtonVariant.PRIMARY,
                    enabled = !isPairingBusy,
                    onClick = onEnableDesktopLead
                )
                if (pairedStatus.isServerRunning) {
                    AeginPillButton(
                        text = uiText("Leave Cluster"),
                        enabled = !isPairingBusy,
                        onClick = onDisablePairedMode
                    )
                }
            }

            if (pairedStatus.pairingPayloadJson.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = uiText("Cluster Join Code (Paste On Edge / Worker)"),
                        color = theme.subText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black
                    )
                    AeginPillButton(
                        text = if (copiedFeedback) uiText("Copied ✓") else "Copy",
                        leadingIcon = if (copiedFeedback) AeginIconType.CHECK else null,
                        variant = if (copiedFeedback) AeginPillButtonVariant.PRIMARY else AeginPillButtonVariant.SURFACE,
                        onClick = {
                            clipboardManager.setText(AnnotatedString(pairedStatus.pairingPayloadJson))
                            copiedFeedback = true
                        }
                    )
                }
                SelectionContainer {
                    Text(
                        text = pairedStatus.pairingPayloadJson,
                        color = theme.primary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.inputBg)
                            .border(1.dp, theme.border, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    )
                }
            }
        } else {
            OutlinedTextField(
                value = pairingInputDraft,
                onValueChange = onPairingInputChange,
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4,
                label = { Text(uiText("Cluster Leader URL or Join Code"), fontSize = 11.sp) },
                placeholder = { Text(uiText("Paste join code, LAN URL, or https://my-server.example.com"), fontSize = 11.sp) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = theme.text,
                    unfocusedTextColor = theme.text,
                    focusedContainerColor = theme.inputBg,
                    unfocusedContainerColor = theme.inputBg,
                    focusedBorderColor = theme.primary,
                    unfocusedBorderColor = theme.border
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AeginPillButton(
                    text = uiText("Scan Wi-Fi"),
                    enabled = !isPairingBusy,
                    onClick = onScanWifi
                )
                AeginPillButton(
                    text = uiText("Join Cluster"),
                    variant = AeginPillButtonVariant.PRIMARY,
                    enabled = !isPairingBusy && pairingInputDraft.isNotBlank(),
                    onClick = onPairDesktop
                )
            }
            if (pairedStatus.mode == "MOBILE_PAIRED") {
                AeginPillButton(
                    text = uiText("Disconnect (Standalone)"),
                    enabled = !isPairingBusy,
                    onClick = onDisablePairedMode
                )
            }
        }
    }
}

/** Localized display name for the built-in theme presets (unknown ids fall back to the catalog text). */
private fun localizedThemePresetName(presetId: String, fallback: String, strings: AeginStrings): String =
    when (presetId.trim().lowercase()) {
        "aegin-default" -> strings.themePresetDefaultName
        "enterprise-cobalt" -> strings.themePresetCobaltName
        "emerald-fintech" -> strings.themePresetEmeraldName
        "executive-serif" -> strings.themePresetSerifName
        else -> fallback
    }

/** Localized description for the built-in theme presets (unknown ids fall back to the catalog text). */
private fun localizedThemePresetDesc(presetId: String, fallback: String, strings: AeginStrings): String =
    when (presetId.trim().lowercase()) {
        "aegin-default" -> strings.themePresetDefaultDesc
        "enterprise-cobalt" -> strings.themePresetCobaltDesc
        "emerald-fintech" -> strings.themePresetEmeraldDesc
        "executive-serif" -> strings.themePresetSerifDesc
        else -> fallback
    }

