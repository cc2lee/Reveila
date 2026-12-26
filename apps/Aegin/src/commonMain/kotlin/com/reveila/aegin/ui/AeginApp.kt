package com.reveila.aegin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.bridge.SpaceThreadSummary
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.LocalAeginStrings
import com.reveila.aegin.ui.i18n.LocalAppLanguage
import com.reveila.aegin.ui.i18n.VoiceLanguagePreference
import com.reveila.aegin.ui.i18n.stringsFor
import com.reveila.aegin.ui.mascot.AeginMascotController
import com.reveila.aegin.ui.mascot.LocalAeginMascotController
import com.reveila.aegin.voice.PlatformVoiceController
import com.reveila.aegin.ui.screens.FirstRunSetupWizardScreen
import com.reveila.aegin.ui.screens.HomeScreen
import com.reveila.aegin.ui.screens.SecurityPortalModal
import com.reveila.aegin.ui.screens.SettingsScreen
import com.reveila.aegin.ui.screens.SpacesScreen
import com.reveila.aegin.ui.screens.TasksScreen
import com.reveila.aegin.ui.theme.AeginIconType
import com.reveila.aegin.ui.theme.AeginThemeConfigLoader
import com.reveila.aegin.ui.theme.AeginVectorIcon
import com.reveila.aegin.ui.theme.AeginWindowSizeClass
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.aegin.ui.theme.LocalAeginTheme
import com.reveila.aegin.ui.theme.LocalAeginWindowSizeClass

enum class AeginRoute {
    SETUP_WIZARD,
    HOME,
    SPACES,
    TASKS,
    SETTINGS,
    SECURITY_MODAL
}

@Composable
fun AeginApp(
    mascotController: AeginMascotController = remember { AeginMascotController() },
    windowController: AeginWindowController = remember { AeginWindowController() },
    themeJsonOverride: String? = null,
    initialPresetId: String? = null,
    sharedDraftText: String? = null,
    onConsumedSharedDraft: () -> Unit = {},
    onDarkThemeChanged: (Boolean) -> Unit = {}
) {
    var themeCatalog by remember(themeJsonOverride) {
        mutableStateOf(
            if (themeJsonOverride != null) {
                AeginThemeConfigLoader.parseJson(themeJsonOverride)
            } else {
                AeginThemeConfigLoader.defaultCatalog()
            }
        )
    }
    var selectedPresetId by remember(themeJsonOverride, initialPresetId) {
        mutableStateOf(initialPresetId ?: themeCatalog.defaultPresetId)
    }
    var isDark by remember(themeJsonOverride) {
        mutableStateOf(themeCatalog.defaultIsDark)
    }
    var userChangedMode by remember { mutableStateOf(false) }
    var userChangedPreset by remember { mutableStateOf(false) }
    var appLanguage by remember { mutableStateOf(AppLanguage.ENGLISH) }
    var voiceLanguagePref by remember { mutableStateOf(VoiceLanguagePreference.MATCH_APP) }
    var currentRoute by remember { mutableStateOf(AeginRoute.HOME) }
    var previousRoute by remember { mutableStateOf(AeginRoute.HOME) }
    var settingsOpenedFromWizard by remember { mutableStateOf(false) }
    var settingsActiveTab by remember { mutableStateOf("General") }
    var activeSpaceId by remember { mutableStateOf("main-space") }
    var activeSpaceName by remember { mutableStateOf("Assistant") }
    var pendingSpacePrompt by remember { mutableStateOf<String?>(null) }
    var pendingTaskDraftPrompt by remember { mutableStateOf<String?>(null) }

    // Load brand presets & tokens from composeResources/files/app_theme.json unless overridden
    LaunchedEffect(themeJsonOverride) {
        if (themeJsonOverride == null) {
            val loaded = AeginThemeConfigLoader.loadFromResources()
            themeCatalog = loaded
            if (!userChangedPreset && initialPresetId == null) {
                selectedPresetId = loaded.defaultPresetId
            }
            if (!userChangedMode) {
                isDark = loaded.defaultIsDark
            }
        }
    }

    val effectiveVoiceLanguage = remember(appLanguage, voiceLanguagePref) {
        voiceLanguagePref.resolve(appLanguage)
    }
    LaunchedEffect(effectiveVoiceLanguage) {
        PlatformVoiceController.setVoiceLanguage(effectiveVoiceLanguage)
    }

    LaunchedEffect(isDark) {
        onDarkThemeChanged(isDark)
    }

    LaunchedEffect(sharedDraftText) {
        if (!sharedDraftText.isNullOrBlank() && currentRoute != AeginRoute.HOME) {
            currentRoute = AeginRoute.HOME
        }
    }

    // Non-blocking startup activation of the Reveila background engine + first-run readiness check
    var engineStarted by remember { mutableStateOf(false) }
    var startupVaultNotice by remember { mutableStateOf<String?>(null) }
    var isBiometricLocked by remember { mutableStateOf(false) }
    val appScope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120)
        try {
            val useBio = AeginBridge.getStorageItem("use_biometrics") == "true"
            if (useBio && AeginBridge.getBiometricSupportStatus().isSupported) {
                isBiometricLocked = true
                val unlocked = AeginBridge.authenticateBiometric()
                if (unlocked) {
                    isBiometricLocked = false
                }
            }
        } catch (_: Exception) {
        }
        try {
            val savedAppLang = AeginBridge.getStorageItem("app_language")
            if (savedAppLang != null) {
                appLanguage = AppLanguage.fromCode(savedAppLang)
            }
            val savedVoicePref = AeginBridge.getStorageItem("voice_language_pref")
            if (savedVoicePref != null) {
                voiceLanguagePref = VoiceLanguagePreference.fromCode(savedVoicePref)
            }
        } catch (_: Exception) {
        }
        try {
            val savedSpecies = AeginBridge.getStorageItem("aegin_companion_species")
            mascotController.setSpeciesById(savedSpecies)
        } catch (_: Exception) {
        }
        engineStarted = try {
            AeginBridge.startService()
        } catch (_: Exception) {
            false
        }
        try {
            val setupCompleted = AeginBridge.getStorageItem("reveila_setup_completed")
                ?.equals("true", ignoreCase = true) == true
            val vaultCfg = AeginBridge.getVaultFolder()

            var hasReadyModel = false
            try {
                val rawLlm = AeginBridge.invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
                val (providers, _, _) = AeginBridge.parseLlmSettingsJson(rawLlm)
                val localCfg = providers.firstOrNull {
                    it.name.equals("On-Device Model", ignoreCase = true) || it.type.equals("Local", ignoreCase = true)
                }
                val localCheck = AeginBridge.checkLocalModelAvailability(localCfg?.model.orEmpty())
                val localBackendTested = try {
                    AeginBridge.invoke("LlmProviderFactory", "isProviderTested", listOf("On-Device Model"))
                        .trim().equals("true", ignoreCase = true)
                } catch (_: Exception) {
                    localCfg?.tested == true
                }
                if (localCheck.existsLocally && (localCfg?.tested == true || localBackendTested)) {
                    hasReadyModel = true
                } else {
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
                            hasReadyModel = true
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            }

            if (!setupCompleted) {
                if (vaultCfg.isWritable && hasReadyModel) {
                    AeginBridge.setStorageItem("reveila_setup_completed", "true")
                } else {
                    currentRoute = AeginRoute.SETUP_WIZARD
                }
            } else if (!vaultCfg.isWritable) {
                startupVaultNotice = buildString {
                    append(vaultCfg.statusNotice.ifBlank { "Configured Knowledge Vault folder is not writable." })
                    val actualPath = vaultCfg.resolvedPath.ifBlank { vaultCfg.folder }
                    if (actualPath.isNotBlank()) {
                        append("\n\nActive folder:\n$actualPath")
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    val resolvedTheme = remember(themeCatalog, selectedPresetId, isDark) {
        themeCatalog.resolve(presetId = selectedPresetId, isDark = isDark)
    }
    val colors = resolvedTheme.colors
    val materialScheme = remember(resolvedTheme) { resolvedTheme.toMaterialColorScheme() }
    val materialTypography = remember(resolvedTheme) { resolvedTheme.typography.toMaterialTypography() }

    val sidebarSpaces = remember { mutableStateListOf<SpaceThreadSummary>() }
    LaunchedEffect(engineStarted, currentRoute, activeSpaceId) {
        if (!engineStarted) return@LaunchedEffect
        try {
            val loadedSpaces = AeginBridge.listSpaces()
            sidebarSpaces.clear()
            sidebarSpaces.addAll(loadedSpaces.take(8))
        } catch (_: Exception) {
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
    ) {
        val windowSizeClass = AeginWindowSizeClass.fromWidth(maxWidth)
        val strings = remember(appLanguage) { stringsFor(appLanguage) }
        val setAppLanguage: (AppLanguage) -> Unit = { lang ->
            appLanguage = lang
            runCatching { AeginBridge.setStorageItem("app_language", lang.code) }
        }
        val setVoiceLanguagePref: (VoiceLanguagePreference) -> Unit = { pref ->
            voiceLanguagePref = pref
            runCatching { AeginBridge.setStorageItem("voice_language_pref", pref.code) }
        }

        CompositionLocalProvider(
            LocalAeginColors provides colors,
            LocalAeginTheme provides resolvedTheme,
            LocalAeginMascotController provides mascotController,
            LocalAeginWindowController provides windowController,
            LocalAeginWindowSizeClass provides windowSizeClass,
            LocalAppLanguage provides appLanguage,
            LocalAeginStrings provides strings
        ) {
            MaterialTheme(
                colorScheme = materialScheme,
                typography = materialTypography
            ) {
                // Prevent Material 3's 24.sp bodyLarge lineHeight from pushing smaller button/pill
                // labels toward the bottom of their containers when lineHeight isn't explicitly set.
                val defaultCenteredTextStyle = materialTypography.bodyLarge.copy(
                    lineHeight = TextUnit.Unspecified,
                    lineHeightStyle = LineHeightStyle(
                        alignment = LineHeightStyle.Alignment.Center,
                        trim = LineHeightStyle.Trim.Both
                    )
                )
                CompositionLocalProvider(LocalTextStyle provides defaultCenteredTextStyle) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.bg)
                ) {
                    if (windowSizeClass.hasPersistentNavChrome && currentRoute != AeginRoute.SETUP_WIZARD) {
                        AeginAdaptiveNavSidebar(
                            sizeClass = windowSizeClass,
                            currentRoute = currentRoute,
                            isDark = isDark,
                            activeSpaceId = activeSpaceId,
                            spaces = sidebarSpaces,
                            onSelectRoute = { route ->
                                if (route == AeginRoute.SECURITY_MODAL) {
                                    if (currentRoute != AeginRoute.SECURITY_MODAL) {
                                        previousRoute = currentRoute
                                    }
                                }
                                currentRoute = route
                            },
                            onSelectSpace = { sid, sname ->
                                activeSpaceId = sid
                                activeSpaceName = sname
                                currentRoute = AeginRoute.HOME
                            },
                            onToggleTheme = {
                                userChangedMode = true
                                isDark = !isDark
                            }
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(colors.border)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(colors.bg)
                    ) {
                        when (currentRoute) {
                            AeginRoute.SETUP_WIZARD -> FirstRunSetupWizardScreen(
                                appLanguage = appLanguage,
                                onSelectAppLanguage = setAppLanguage,
                                onComplete = {
                                    settingsOpenedFromWizard = false
                                    currentRoute = AeginRoute.HOME
                                },
                                onOpenFullSettings = {
                                    settingsOpenedFromWizard = true
                                    settingsActiveTab = "General"
                                    currentRoute = AeginRoute.SETTINGS
                                },
                                onSkipForNow = {
                                    settingsOpenedFromWizard = false
                                    currentRoute = AeginRoute.HOME
                                }
                            )
                            AeginRoute.HOME -> HomeScreen(
                                onNavigateToSettings = {
                                    settingsActiveTab = "General"
                                    currentRoute = AeginRoute.SETTINGS
                                },
                                onNavigateToSpaces = { currentRoute = AeginRoute.SPACES },
                                onNavigateToTasks = { draftPrompt ->
                                    pendingTaskDraftPrompt = draftPrompt
                                    currentRoute = AeginRoute.TASKS
                                },
                                onOpenSecurityPortal = {
                                    previousRoute = AeginRoute.HOME
                                    currentRoute = AeginRoute.SECURITY_MODAL
                                },
                                onToggleTheme = {
                                    userChangedMode = true
                                    isDark = !isDark
                                },
                                effectiveVoiceLanguage = effectiveVoiceLanguage,
                                onToggleAppLanguage = {
                                    val next = if (appLanguage == AppLanguage.ENGLISH) AppLanguage.CHINESE_SIMPLIFIED else AppLanguage.ENGLISH
                                    setAppLanguage(next)
                                },
                                activeSpaceId = activeSpaceId,
                                activeSpaceName = activeSpaceName,
                                onSelectSpace = { sid, sname ->
                                    activeSpaceId = sid
                                    activeSpaceName = sname
                                },
                                initialPrompt = pendingSpacePrompt,
                                onConsumedInitialPrompt = { pendingSpacePrompt = null },
                                sharedDraftText = sharedDraftText,
                                onConsumedSharedDraft = onConsumedSharedDraft
                            )
                            AeginRoute.SPACES -> SpacesScreen(
                                activeSpaceId = activeSpaceId,
                                onBack = { currentRoute = AeginRoute.HOME },
                                onLaunchSpaceInChat = { spaceId, spaceName, prompt ->
                                    activeSpaceId = spaceId
                                    activeSpaceName = spaceName
                                    pendingSpacePrompt = prompt
                                    currentRoute = AeginRoute.HOME
                                },
                                onClearedActiveSpace = { clearedId ->
                                    if (AeginBridge.normalizeSpaceId(clearedId) == AeginBridge.normalizeSpaceId(activeSpaceId)) {
                                        activeSpaceId = "main-space"
                                        activeSpaceName = "Assistant"
                                    }
                                }
                            )
                            AeginRoute.TASKS -> TasksScreen(
                                onBack = { currentRoute = AeginRoute.HOME },
                                onOpenSecurityPortal = {
                                    previousRoute = AeginRoute.TASKS
                                    currentRoute = AeginRoute.SECURITY_MODAL
                                },
                                initialDraftPrompt = pendingTaskDraftPrompt,
                                onConsumedInitialDraft = { pendingTaskDraftPrompt = null }
                            )
                            AeginRoute.SETTINGS -> SettingsScreen(
                                activeTab = settingsActiveTab,
                                onSelectTab = { settingsActiveTab = it },
                                onClose = {
                                    if (settingsOpenedFromWizard) {
                                        settingsOpenedFromWizard = false
                                        currentRoute = AeginRoute.SETUP_WIZARD
                                    } else {
                                        currentRoute = AeginRoute.HOME
                                    }
                                },
                                onOpenSecurityPortal = {
                                    previousRoute = AeginRoute.SETTINGS
                                    currentRoute = AeginRoute.SECURITY_MODAL
                                },
                                availableThemePresets = themeCatalog.presets,
                                selectedThemePresetId = resolvedTheme.presetId,
                                isDarkMode = isDark,
                                onSelectThemePreset = { presetId ->
                                    userChangedPreset = true
                                    selectedPresetId = presetId
                                },
                                onToggleDarkMode = { dark ->
                                    userChangedMode = true
                                    isDark = dark
                                },
                                appLanguage = appLanguage,
                                onSelectAppLanguage = setAppLanguage,
                                voiceLanguagePref = voiceLanguagePref,
                                onSelectVoiceLanguagePref = setVoiceLanguagePref
                            )
                            AeginRoute.SECURITY_MODAL -> SecurityPortalModal(
                                onDismiss = { currentRoute = previousRoute }
                            )
                        }
                    }
                }
                startupVaultNotice?.let { noticeText ->
                    AlertDialog(
                        onDismissRequest = { startupVaultNotice = null },
                        title = { Text(strings.vaultDialogTitle) },
                        text = { Text(noticeText, fontSize = 13.sp, lineHeight = 18.sp) },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    startupVaultNotice = null
                                    settingsActiveTab = "General"
                                    currentRoute = AeginRoute.SETTINGS
                                }
                            ) {
                                Text(strings.openSettings)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { startupVaultNotice = null }) {
                                Text(strings.ok)
                            }
                        }
                    )
                }
                if (isBiometricLocked) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.bg)
                            .clickable(enabled = false) {},
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier.padding(32.dp)
                        ) {
                            AeginVectorIcon(
                                type = AeginIconType.LOCK,
                                tint = colors.cyan,
                                size = 40.dp
                            )
                            Text(
                                text = strings.lockTitle,
                                color = colors.text,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = strings.lockSubtitle,
                                color = colors.subText,
                                fontSize = 13.sp
                            )
                            Button(
                                onClick = {
                                    appScope.launch {
                                        val ok = AeginBridge.authenticateBiometric()
                                        if (ok) isBiometricLocked = false
                                    }
                                }
                            ) {
                                Text(strings.lockUnlock)
                            }
                        }
                    }
                }
                } // end LocalTextStyle CompositionLocalProvider
            }
        }
    }
}

@Composable
private fun AeginAdaptiveNavSidebar(
    sizeClass: AeginWindowSizeClass,
    currentRoute: AeginRoute,
    isDark: Boolean,
    activeSpaceId: String,
    spaces: List<SpaceThreadSummary>,
    onSelectRoute: (AeginRoute) -> Unit,
    onSelectSpace: (spaceId: String, spaceName: String) -> Unit,
    onToggleTheme: () -> Unit
) {
    val theme = LocalAeginColors.current
    val strings = LocalAeginStrings.current
    val isExpanded = sizeClass.isExpanded
    val sidebarWidth = if (isExpanded) 232.dp else 76.dp
    val normalizedActiveSpace = remember(activeSpaceId) { AeginBridge.normalizeSpaceId(activeSpaceId) }

    val primaryDestinations = remember(strings) {
        listOf(
            Triple(AeginRoute.HOME, strings.navAssistant, AeginIconType.CHAT),
            Triple(AeginRoute.SPACES, strings.navSpaces, AeginIconType.SPACES),
            Triple(AeginRoute.TASKS, strings.navTasks, AeginIconType.BOLT),
            Triple(AeginRoute.SETTINGS, strings.navSettings, AeginIconType.SETTINGS)
        )
    }

    Column(
        modifier = Modifier
            .width(sidebarWidth)
            .fillMaxHeight()
            .background(theme.headerBg)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.Start))
            .padding(horizontal = if (isExpanded) 12.dp else 8.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Clean typographic Brand Header (avoids duplicating the Windows title-bar A+Key icon right below it)
        if (isExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Aegin",
                    color = theme.text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1
                )
                Text(
                    text = strings.navSovereignAi,
                    color = theme.subText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        } else {
            Text(
                text = "A",
                color = theme.cyan,
                fontSize = 18.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(vertical = 6.dp)
            )
        }

        Spacer(Modifier.height(6.dp))

        // Primary Navigation Destinations
        primaryDestinations.forEach { (route, label, icon) ->
            val selected = currentRoute == route
            if (isExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) theme.primary.copy(alpha = 0.16f) else Color.Transparent)
                        .border(
                            width = 1.dp,
                            color = if (selected) theme.primary.copy(alpha = 0.42f) else Color.Transparent,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectRoute(route) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AeginVectorIcon(
                        type = icon,
                        tint = if (selected) theme.primary else theme.subText,
                        size = 16.dp
                    )
                    Text(
                        text = label,
                        color = if (selected) theme.text else theme.subText,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) theme.primary.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable { onSelectRoute(route) }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AeginVectorIcon(
                        type = icon,
                        tint = if (selected) theme.primary else theme.subText,
                        size = 17.dp
                    )
                    Text(
                        text = label,
                        color = if (selected) theme.text else theme.subText,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Expanded Sidebar: Quick Spaces Switcher
        if (isExpanded) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(theme.border)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = strings.navSpaces,
                color = theme.subText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val mainSelected = currentRoute == AeginRoute.HOME && normalizedActiveSpace == "main-space"
                SidebarSpaceItem(
                    name = strings.navAssistant,
                    isSelected = mainSelected,
                    onClick = { onSelectSpace("main-space", "Assistant") }
                )
                spaces
                    .filter { AeginBridge.normalizeSpaceId(it.spaceId) != "main-space" }
                    .forEach { sp ->
                        val isSpSelected = currentRoute == AeginRoute.HOME &&
                            AeginBridge.normalizeSpaceId(sp.spaceId) == normalizedActiveSpace
                        val label = sp.spaceName.ifBlank { sp.spaceId }
                        SidebarSpaceItem(
                            name = label,
                            isSelected = isSpSelected,
                            onClick = { onSelectSpace(sp.spaceId, label) }
                        )
                    }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        // Bottom Utility Actions: Privacy & Safety + Theme Toggle
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(theme.border)
        )
        Spacer(Modifier.height(4.dp))

        if (isExpanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (currentRoute == AeginRoute.SECURITY_MODAL) theme.primary.copy(alpha = 0.16f)
                        else Color.Transparent
                    )
                    .clickable { onSelectRoute(AeginRoute.SECURITY_MODAL) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AeginVectorIcon(
                    type = AeginIconType.SHIELD,
                    tint = if (currentRoute == AeginRoute.SECURITY_MODAL) theme.primary else theme.subText,
                    size = 15.dp
                )
                Text(
                    text = strings.navPrivacyAndSafety,
                    color = if (currentRoute == AeginRoute.SECURITY_MODAL) theme.text else theme.subText,
                    fontSize = 12.sp,
                    fontWeight = if (currentRoute == AeginRoute.SECURITY_MODAL) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onToggleTheme() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AeginVectorIcon(
                    type = if (isDark) AeginIconType.SUN else AeginIconType.MOON,
                    tint = theme.subText,
                    size = 15.dp
                )
                Text(
                    text = if (isDark) strings.navLightMode else strings.navDarkMode,
                    color = theme.subText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable { onSelectRoute(AeginRoute.SECURITY_MODAL) },
                contentAlignment = Alignment.Center
            ) {
                AeginVectorIcon(
                    type = AeginIconType.SHIELD,
                    tint = if (currentRoute == AeginRoute.SECURITY_MODAL) theme.primary else theme.subText,
                    size = 16.dp
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable { onToggleTheme() },
                contentAlignment = Alignment.Center
            ) {
                AeginVectorIcon(
                    type = if (isDark) AeginIconType.SUN else AeginIconType.MOON,
                    tint = theme.subText,
                    size = 16.dp
                )
            }
        }
    }
}

@Composable
private fun SidebarSpaceItem(
    name: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val theme = LocalAeginColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) theme.card else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (isSelected) theme.glassBorder else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AeginVectorIcon(
            type = AeginIconType.THREAD,
            tint = if (isSelected) theme.cyan else theme.subText,
            size = 13.dp
        )
        Text(
            text = name,
            color = if (isSelected) theme.text else theme.subText,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
