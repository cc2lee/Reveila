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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.bridge.LlmProviderConfig
import com.reveila.aegin.bridge.VaultFolderConfig
import com.reveila.aegin.ui.components.VaultFolderPickerDialog
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.mascot.AeginMascotMode
import com.reveila.aegin.ui.mascot.AeginMascotPhase
import com.reveila.aegin.ui.mascot.AeginMascotState
import com.reveila.aegin.ui.mascot.AeginRobotDogMascot
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginPillButton
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.LocalAeginColors
import kotlinx.coroutines.launch
import com.reveila.aegin.ui.i18n.uiText
import com.reveila.aegin.ui.i18n.uiTextFormat

/**
 * First-Run Setup Wizard: verifies the two essential prerequisites before entering chat:
 * 1. A verified, writable Knowledge Vault folder.
 * 2. At least one tested & ready AI model (Cloud API key or On-Device / Self-Hosted model).
 */
@Composable
fun FirstRunSetupWizardScreen(
    appLanguage: AppLanguage = AppLanguage.ENGLISH,
    onSelectAppLanguage: (AppLanguage) -> Unit = {},
    onComplete: () -> Unit,
    onOpenFullSettings: () -> Unit,
    onSkipForNow: () -> Unit
) {
    val theme = LocalAeginColors.current
    val strings = LocalAeginStrings.current
    val scope = rememberCoroutineScope()

    var isChecking by remember { mutableStateOf(true) }
    var appEdition by remember { mutableStateOf("individual") }
    var vaultConfig by remember { mutableStateOf(VaultFolderConfig(folder = "", isWritable = false)) }
    var showVaultPicker by remember { mutableStateOf(false) }
    var isUpdatingVault by remember { mutableStateOf(false) }
    var vaultActionMessage by remember { mutableStateOf<String?>(null) }

    val allProviders = remember { mutableStateListOf<LlmProviderConfig>() }
    var workerProvider by remember { mutableStateOf("Auto") }
    var governanceProvider by remember { mutableStateOf("Disable") }
    var readyModelName by remember { mutableStateOf<String?>(null) }
    var readyModelType by remember { mutableStateOf("") }

    // Inline Quick Cloud Setup state
    val quickCloudChoices = remember { listOf("DeepSeek", "OpenAI", "Google Gemini", "Qwen") }
    var selectedQuickProvider by remember { mutableStateOf("DeepSeek") }
    var quickApiKey by remember { mutableStateOf("") }
    var isTestingQuickModel by remember { mutableStateOf(false) }
    var quickModelFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var canRunOnDevice by remember { mutableStateOf(false) }

    suspend fun refreshReadiness() {
        isChecking = true
        try {
            appEdition = try {
                AeginBridge.getAppEdition()
            } catch (_: Exception) {
                "individual"
            }

            vaultConfig = try {
                AeginBridge.getVaultFolder()
            } catch (_: Exception) {
                VaultFolderConfig(folder = "", isWritable = false, statusNotice = "Unable to verify vault folder.")
            }

            val rawLlm = try {
                AeginBridge.invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
            } catch (_: Exception) {
                ""
            }
            val (providers, wProv, gProv) = AeginBridge.parseLlmSettingsJson(rawLlm)
            allProviders.clear()
            allProviders.addAll(providers)
            workerProvider = wProv
            governanceProvider = gProv

            // 1. Check On-Device Model readiness (only on hardware-eligible 12 GB+ / desktop devices)
            val deviceCaps = try {
                AeginBridge.getDeviceCapabilities()
            } catch (_: Exception) {
                null
            }
            canRunOnDevice = deviceCaps?.canRunLocalGguf ?: false

            val localCfg = providers.firstOrNull {
                it.name.equals("On-Device Model", ignoreCase = true) || it.type.equals("Local", ignoreCase = true)
            }
            val localCheck = if (canRunOnDevice) {
                try {
                    AeginBridge.checkLocalModelAvailability(localCfg?.model.orEmpty())
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
            val localBackendTested = if (canRunOnDevice) {
                try {
                    AeginBridge.invoke("LlmProviderFactory", "isProviderTested", listOf("On-Device Model"))
                        .trim().equals("true", ignoreCase = true)
                } catch (_: Exception) {
                    localCfg?.tested == true
                }
            } else {
                false
            }
            val localReady = canRunOnDevice && localCheck?.existsLocally == true && (localCfg?.tested == true || localBackendTested)

            // 2. Check Cloud / Self-Hosted readiness (supports vaulted REF: API keys via backend isProviderConfigured)
            var foundReadyName: String? = null
            var foundReadyType = ""
            for (p in providers) {
                val isLocal = p.name.equals("On-Device Model", ignoreCase = true) || p.type.equals("Local", ignoreCase = true)
                if (isLocal) continue
                val isSelfHosted = p.type.equals("Self-Hosted", ignoreCase = true)
                val isConfigured = try {
                    AeginBridge.invoke("LlmProviderFactory", "isProviderConfigured", listOf(p.name))
                        .trim().equals("true", ignoreCase = true)
                } catch (_: Exception) {
                    isSelfHosted || (p.apiKey.isNotBlank() && !p.apiKey.startsWith("REF:"))
                }
                if (!isConfigured) continue
                val backendTested = try {
                    AeginBridge.invoke("LlmProviderFactory", "isProviderTested", listOf(p.name))
                        .trim().equals("true", ignoreCase = true)
                } catch (_: Exception) {
                    p.tested
                }
                if (p.tested || backendTested) {
                    foundReadyName = p.name
                    foundReadyType = if (isSelfHosted) "Self-Hosted" else "Cloud"
                    break
                }
            }

            if (foundReadyName != null) {
                readyModelName = foundReadyName
                readyModelType = foundReadyType
            } else if (localReady) {
                readyModelName = "On-Device Model"
                readyModelType = "On-Device"
            } else {
                readyModelName = null
                readyModelType = ""
            }
        } finally {
            isChecking = false
        }
    }

    LaunchedEffect(Unit) {
        refreshReadiness()
    }

    val isVaultReady = vaultConfig.isWritable
    val isModelReady = readyModelName != null
    val allEssentialsReady = isVaultReady && isModelReady

    fun handleQuickCloudSaveAndTest() {
        val trimmedKey = quickApiKey.trim()
        if (trimmedKey.isBlank()) {
            quickModelFeedback = false to "Please paste your $selectedQuickProvider API key first."
            return
        }
        scope.launch {
            isTestingQuickModel = true
            quickModelFeedback = null
            try {
                val existing = allProviders.firstOrNull { it.name.equals(selectedQuickProvider, ignoreCase = true) }
                val baseConfig = existing ?: when (selectedQuickProvider) {
                    "OpenAI" -> LlmProviderConfig(
                        name = "OpenAI",
                        type = "Cloud",
                        provider = "OpenAI",
                        endpoint = "https://api.openai.com/v1/chat/completions",
                        model = "gpt-4o",
                        modelOptions = listOf("gpt-4o", "gpt-4o-mini"),
                        intentOptions = AeginBridge.DEFAULT_CLOUD_INTENTS
                    )
                    "Google Gemini" -> LlmProviderConfig(
                        name = "Google Gemini",
                        type = "Cloud",
                        provider = "Gemini",
                        endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                        model = "gemini-2.5-flash",
                        modelOptions = listOf("gemini-2.5-flash", "gemini-2.5-pro"),
                        intentOptions = AeginBridge.DEFAULT_CLOUD_INTENTS
                    )
                    "Qwen" -> LlmProviderConfig(
                        name = "Qwen",
                        type = "Cloud",
                        provider = "Qwen",
                        endpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                        model = "qwen-plus",
                        modelOptions = listOf("qwen-plus", "qwen-turbo", "qwen-max"),
                        intentOptions = AeginBridge.DEFAULT_CLOUD_INTENTS
                    )
                    else -> LlmProviderConfig(
                        name = "DeepSeek",
                        type = "Cloud",
                        provider = "DeepSeek",
                        endpoint = "https://api.deepseek.com/chat/completions",
                        model = "deepseek-chat",
                        modelOptions = listOf("deepseek-chat", "deepseek-reasoner"),
                        intentOptions = AeginBridge.DEFAULT_CLOUD_INTENTS
                    )
                }

                val candidate = baseConfig.copy(
                    apiKey = trimmedKey,
                    intentOptions = baseConfig.intentOptions.ifEmpty { AeginBridge.DEFAULT_CLOUD_INTENTS }
                )
                val testResult = AeginBridge.testProviderConnection(candidate)
                if (!testResult.ok) {
                    quickModelFeedback = false to testResult.message.ifBlank { "Connection test failed. Please verify your API key." }
                    return@launch
                }

                val verified = candidate.copy(
                    tested = true,
                    testedFingerprint = testResult.fingerprint
                )
                val idx = allProviders.indexOfFirst { it.name.equals(verified.name, ignoreCase = true) }
                if (idx >= 0) {
                    allProviders[idx] = verified
                } else {
                    allProviders.add(verified)
                }

                val payload = AeginBridge.buildLlmSettingsJson(
                    providers = allProviders.toList(),
                    workerProvider = workerProvider,
                    governanceProvider = governanceProvider,
                    assistantProvider = verified.name
                )
                AeginBridge.invoke("LlmProviderFactory", "saveSettings", listOf("llm.json", payload))
                AeginBridge.setStorageItem("selected_llm_mode", "cloud")
                AeginBridge.setStorageItem("selected_llm_provider", verified.name)
                if (vaultConfig.isWritable) {
                    AeginBridge.setStorageItem("reveila_setup_completed", "true")
                }
                readyModelName = verified.name
                readyModelType = "Cloud"
                quickApiKey = ""
                quickModelFeedback = true to "${verified.name} connected and verified!"
                refreshReadiness()
                // Ensure verified state remains active even if backend reload lags briefly
                if (readyModelName == null) {
                    readyModelName = verified.name
                    readyModelType = "Cloud"
                }
            } catch (e: Exception) {
                quickModelFeedback = false to (e.message ?: "Failed to save and test connection.")
            } finally {
                isTestingQuickModel = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Language Switcher right at the top of First-Run Onboarding
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(theme.card)
                        .border(1.dp, theme.glassBorder, CircleShape)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AppLanguage.entries.forEach { lang ->
                        val selected = appLanguage == lang
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) theme.primary.copy(alpha = 0.22f) else Color.Transparent)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) theme.primary else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable { onSelectAppLanguage(lang) }
                                .padding(horizontal = 11.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = lang.nativeLabel,
                                color = if (selected) theme.primary else theme.subText,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // 1. Mascot & Welcome Header
            AeginRobotDogMascot(
                state = AeginMascotState(
                    phase = when {
                        isTestingQuickModel || isUpdatingVault -> AeginMascotPhase.COORDINATING_CLOUD
                        allEssentialsReady -> AeginMascotPhase.HAPPY_SUCCESS
                        else -> AeginMascotPhase.IDLE
                    },
                    statusLabel = if (allEssentialsReady) "Ready" else "Setup"
                ),
                mode = AeginMascotMode.COMPANION,
                size = 84.dp,
                showTelemetryEffects = true,
                floatingPopOut = true,
                isEnterpriseEdition = appEdition.equals("enterprise", ignoreCase = true)
            )

            Text(
                text = strings.wizardWelcomeTitle,
                color = theme.text,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center
            )
            Text(
                text = strings.wizardWelcomeSubtitle,
                color = theme.subText,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            if (isChecking) {
                Row(
                    modifier = Modifier.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = theme.primary)
                    Text(strings.wizardChecking, color = theme.subText, fontSize = 12.sp)
                }
            }

            // 2. Essential Check #1: Writable Knowledge Vault
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(theme.card)
                    .border(
                        width = 1.dp,
                        color = if (isVaultReady) theme.success.copy(alpha = 0.45f) else theme.warning.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(16.dp)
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AeginVectorIcon(
                            type = AeginIconType.VAULT,
                            tint = if (isVaultReady) theme.success else theme.warning,
                            size = 18.dp
                        )
                        Text(
                            text = strings.wizardVaultTitle,
                            color = theme.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    SetupStatusPill(
                        label = if (isVaultReady) strings.wizardReadyBadge else strings.wizardNeedsFolderBadge,
                        isReady = isVaultReady
                    )
                }

                val activeVaultPath = vaultConfig.resolvedPath.ifBlank { vaultConfig.folder }
                if (activeVaultPath.isNotBlank()) {
                    Text(
                        text = activeVaultPath,
                        color = theme.subText,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val vaultHelpText = when {
                    isVaultReady && vaultConfig.isAppPrivateStorage -> strings.wizardVaultReadyPrivate
                    isVaultReady -> strings.wizardVaultReadyVerified
                    else -> vaultConfig.statusNotice.ifBlank { strings.wizardVaultChoosePrompt }
                }
                Text(
                    text = vaultHelpText,
                    color = if (isVaultReady) theme.mutedText else theme.warning,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )

                vaultActionMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = theme.cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        enabled = !isUpdatingVault,
                        onClick = { showVaultPicker = true }
                    ) {
                        Text(
                            text = if (isUpdatingVault) strings.wizardUpdating else strings.wizardChooseFolder,
                            color = theme.primary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 3. Essential Check #2: At least one tested AI Model
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(theme.card)
                    .border(
                        width = 1.dp,
                        color = if (isModelReady) theme.success.copy(alpha = 0.45f) else theme.warning.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        AeginVectorIcon(
                            type = AeginIconType.SPARKLES,
                            tint = if (isModelReady) theme.success else theme.warning,
                            size = 18.dp
                        )
                        Text(
                            text = strings.wizardModelTitle,
                            color = theme.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    SetupStatusPill(
                        label = if (isModelReady) strings.wizardReadyBadge else strings.wizardRequiredBadge,
                        isReady = isModelReady
                    )
                }

                if (isModelReady) {
                    Text(
                        text = "$readyModelName ($readyModelType) ${strings.wizardReadyBadge}",
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onOpenFullSettings) {
                            Text(strings.wizardManageModels, color = theme.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Text(
                        text = strings.wizardModelConnectHelp,
                        color = theme.subText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )

                    // Quick provider selector chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        quickCloudChoices.forEach { providerName ->
                            val selected = selectedQuickProvider == providerName
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) theme.primary.copy(alpha = 0.16f) else theme.inputBg)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) theme.primary else theme.glassBorder,
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        selectedQuickProvider = providerName
                                        quickModelFeedback = null
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = providerName,
                                    color = if (selected) theme.primary else theme.text,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = quickApiKey,
                        onValueChange = {
                            quickApiKey = it
                            quickModelFeedback = null
                        },
                        label = { Text(uiTextFormat("{0} API Key", selectedQuickProvider), fontSize = 12.sp) },
                        placeholder = { Text(strings.wizardPasteApiKey, fontSize = 12.sp) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = theme.primary,
                            unfocusedBorderColor = theme.glassBorder,
                            focusedTextColor = theme.text,
                            unfocusedTextColor = theme.text,
                            focusedContainerColor = theme.inputBg,
                            unfocusedContainerColor = theme.inputBg
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    quickModelFeedback?.let { (ok, msg) ->
                        Text(
                            text = msg,
                            color = if (ok) theme.success else theme.danger,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = onOpenFullSettings) {
                            Text(
                                text = if (canRunOnDevice) strings.wizardOnDeviceOrOllama else uiText("Self-Hosted / Cluster"),
                                color = theme.subText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        AeginPillButton(
                            text = if (isTestingQuickModel) strings.wizardTesting else strings.wizardSaveAndTest,
                            onClick = { handleQuickCloudSaveAndTest() },
                            enabled = !isTestingQuickModel && quickApiKey.isNotBlank()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // 4. Primary Continue CTA + Secondary Skip
            AeginPillButton(
                text = strings.wizardSaveAndContinue,
                onClick = {
                    AeginBridge.setStorageItem("reveila_setup_completed", "true")
                    onComplete()
                },
                enabled = allEssentialsReady,
                modifier = Modifier.fillMaxWidth()
            )

            if (!allEssentialsReady) {
                TextButton(
                    onClick = {
                        AeginBridge.setStorageItem("reveila_setup_completed", "true")
                        onSkipForNow()
                    }
                ) {
                    Text(
                        text = strings.wizardSkipForNow,
                        color = theme.mutedText,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }

    VaultFolderPickerDialog(
        visible = showVaultPicker,
        initialFolderPath = vaultConfig.resolvedPath.ifBlank { vaultConfig.folder },
        onDismiss = { showVaultPicker = false },
        onFolderSelected = { chosenPath ->
            showVaultPicker = false
            scope.launch {
                isUpdatingVault = true
                vaultActionMessage = null
                try {
                    val previousPath = vaultConfig.resolvedPath.ifBlank { vaultConfig.folder }
                    AeginBridge.setVaultFolder(chosenPath)
                    refreshReadiness()
                    val updatedPath = vaultConfig.resolvedPath.ifBlank { vaultConfig.folder }
                    val fellBackToAppPrivate = vaultConfig.isAppPrivateStorage &&
                        !chosenPath.equals(updatedPath, ignoreCase = true) &&
                        !updatedPath.endsWith(chosenPath.trimEnd('/', '\\'), ignoreCase = true)
                    vaultActionMessage = when {
                        !vaultConfig.isWritable ->
                            "Selected folder is not writable. Please pick another."
                        fellBackToAppPrivate ->
                            "'$chosenPath' isn't writable under Android storage permissions — keeping Aegin's app-private vault. Use 'Import Files' in Settings to add documents."
                        updatedPath != previousPath ->
                            "Vault folder updated and verified."
                        else ->
                            "Vault folder verified and ready."
                    }
                } catch (e: Exception) {
                    vaultActionMessage = e.message ?: "Unable to update vault folder."
                } finally {
                    isUpdatingVault = false
                }
            }
        }
    )
}

@Composable
private fun SetupStatusPill(
    label: String,
    isReady: Boolean
) {
    val theme = LocalAeginColors.current
    val accent = if (isReady) theme.success else theme.warning
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.15f))
            .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
