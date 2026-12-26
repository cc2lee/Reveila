package com.reveila.aegin.ui.i18n

import androidx.compose.runtime.staticCompositionLocalOf
import com.reveila.voice.VoiceLanguage

/**
 * Supported UI languages for Aegin. Toggling updates [LocalAeginStrings] instantaneously
 * across all screens without restarting the app.
 */
enum class AppLanguage(
    val code: String,
    val nativeLabel: String,
    val shortLabel: String,
    val defaultVoiceLanguage: VoiceLanguage
) {
    ENGLISH(
        code = "en",
        nativeLabel = "English",
        shortLabel = "EN",
        defaultVoiceLanguage = VoiceLanguage.ENGLISH
    ),
    CHINESE_SIMPLIFIED(
        code = "zh-CN",
        nativeLabel = "简体中文",
        shortLabel = "中文",
        defaultVoiceLanguage = VoiceLanguage.MANDARIN
    );

    companion object {
        fun fromCode(raw: String?): AppLanguage = when (raw?.trim()?.lowercase()) {
            "zh", "zh-cn", "zh_cn", "zh-hans", "chinese", "mandarin" -> CHINESE_SIMPLIFIED
            else -> ENGLISH
        }
    }
}

/**
 * Voice input language setting. Defaults to [MATCH_APP] so switching UI language automatically
 * switches voice STT/TTS too, while still letting users override voice language independently.
 */
enum class VoiceLanguagePreference(val code: String) {
    MATCH_APP("match"),
    ENGLISH("en"),
    MANDARIN("zh-CN"),
    AUTO("auto");

    fun resolve(appLanguage: AppLanguage): VoiceLanguage = when (this) {
        MATCH_APP -> appLanguage.defaultVoiceLanguage
        ENGLISH -> VoiceLanguage.ENGLISH
        MANDARIN -> VoiceLanguage.MANDARIN
        AUTO -> VoiceLanguage.AUTO
    }

    companion object {
        fun fromCode(raw: String?): VoiceLanguagePreference = when (raw?.trim()?.lowercase()) {
            "en" -> ENGLISH
            "zh", "zh-cn", "zh_cn", "mandarin" -> MANDARIN
            "auto" -> AUTO
            else -> MATCH_APP
        }
    }
}

/**
 * Strongly-typed, offline-first UI string catalog for Aegin.
 * Brand identifiers ("Aegin", "Aegis", "Reveila") and slash commands remain consistent across locales.
 */
data class AeginStrings(
    // App shell & navigation
    val navAssistant: String,
    val navSpaces: String,
    val navTasks: String,
    val navSettings: String,
    val navPrivacyAndSafety: String,
    val navLightMode: String,
    val navDarkMode: String,
    val navSovereignAi: String,
    val lockTitle: String,
    val lockSubtitle: String,
    val lockUnlock: String,
    val vaultDialogTitle: String,
    val openSettings: String,
    val ok: String,
    val cancel: String,
    val dismiss: String,
    val minimizeApp: String,
    val overlayPermissionTitle: String,
    val overlayPermissionMessage: String,
    val overlayPermissionOpenSettings: String,

    // First-run setup wizard
    val wizardWelcomeTitle: String,
    val wizardWelcomeSubtitle: String,
    val wizardChecking: String,
    val wizardLanguageTitle: String,
    val wizardLanguageSubtitle: String,
    val wizardVaultTitle: String,
    val wizardReadyBadge: String,
    val wizardNeedsFolderBadge: String,
    val wizardRequiredBadge: String,
    val wizardChooseFolder: String,
    val wizardUpdating: String,
    val wizardVaultReadyPrivate: String,
    val wizardVaultReadyVerified: String,
    val wizardVaultChoosePrompt: String,
    val wizardModelTitle: String,
    val wizardManageModels: String,
    val wizardModelConnectHelp: String,
    val wizardPasteApiKey: String,
    val wizardOnDeviceOrOllama: String,
    val wizardTesting: String,
    val wizardSaveAndTest: String,
    val wizardSaveAndContinue: String,
    val wizardSkipForNow: String,

    // Home quick actions & composer
    val chipSummarize: String,
    val chipAnalyze: String,
    val chipActions: String,
    val chipMilestones: String,
    val chipPrivacy: String,
    val chipFolders: String,
    val composerSpeakOrType: String,
    val composerAskAuto: String,
    val composerAskOnDevice: String,
    val composerAskCluster: String,
    val composerConfigureModel: String,
    val composerTip: String,
    /** Accessible label for the composer's globe action that opens the system keyboard switcher. */
    val composerSwitchKeyboard: String,
    /** Tip shown while Aegin Voice Input is the OS default keyboard; [language] is the typing language. */
    val composerVoiceImeTipFormat: (language: String) -> String,
    /** Warning tip when the paired text keyboard does not cover [language]. */
    val composerVoiceImeMismatchTipFormat: (language: String) -> String,
    val attachDeviceFileTitle: String,
    val attachDeviceFileSubtitle: String,
    val attachVaultRefTitle: String,
    val attachVaultRefSubtitle: String,

    // Home menu & mode switcher
    val menuResetContextTitle: String,
    val menuResetContextSubtitle: String,
    val menuSpacesSubtitle: String,
    val menuTasksSubtitle: String,
    val menuSettingsSubtitle: String,
    val menuPrivacySubtitle: String,
    val menuLanguageTitle: String,
    val menuLanguageSubtitle: String,
    val modeAuto: String,
    val modeRecommended: String,
    val modeAutoSubtitleReady: String,
    val modeNoModelsYet: String,
    val modeOnDevice: String,
    val modeSelfHosted: String,
    val modeCloud: String,
    val modeCluster: String,
    val modeNoModel: String,
    val modeSmartAuto: String,
    val modeOnDeviceOffline: String,
    val modeSwitchedFormat: (mode: String) -> String,
    val resetContext: String,
    val poweredByReveila: String,
    val workingDots: String,
    // Appearance / App Themes card
    val appThemesTitle: String,
    val appThemesSubtitleFormat: (font: String) -> String,
    val themeDark: String,
    val themeLight: String,
    val themePresetDefaultName: String,
    val themePresetDefaultDesc: String,
    val themePresetCobaltName: String,
    val themePresetCobaltDesc: String,
    val themePresetEmeraldName: String,
    val themePresetEmeraldDesc: String,
    val themePresetSerifName: String,
    val themePresetSerifDesc: String,

    // Chat bubble & voice controls
    val copy: String,
    val copied: String,
    val listen: String,
    val pause: String,
    val resume: String,
    val speak: String,
    val clear: String,
    val stop: String,
    val chimesOn: String,
    val chimesOff: String,
    val autoSendOn: String,
    val autoSendOff: String,
    val voiceLockingIn: String,
    val voiceListening: String,
    val voiceInputKeyboardTitle: String,
    val voiceInputKeyboardSubtitle: String,
    val voiceInputKeyboardOpenSettings: String,
    val voiceInputKeyboardEnableHint: String,
    val voiceInputKeyboardOnDemandHint: String,
    val keyboardLanguageEnglish: String,
    val keyboardLanguageChinese: String,
    val settingsTypingKeyboardLabel: String,
    val settingsTypingKeyboardNone: String,
    val settingsTypingKeyboardChange: String,
    val settingsTypingKeyboardChoose: String,
    val settingsTypingKeyboardCurrent: String,
    val aiProvidersSelectPrompt: String,
    val emptyVaultBannerPrefix: String,
    val emptyVaultBannerSuffix: String,
    val emptyVaultReplyFormat: (vaultFolder: String, actionLabel: String) -> String,

    // Vault scope dialog
    val vaultEmptyTitle: String,
    val vaultEmptyHelp: (vaultFolder: String) -> String,
    val vaultOpenSettingsCta: String,
    val vaultRescan: String,
    val vaultScanning: String,
    val vaultSelectScopeHint: String,
    val vaultEntireVault: String,
    val vaultFoldersHeader: String,
    val vaultIndividualFilesHeader: String,
    val vaultNoFilesIndexed: String,

    // Settings header, tabs, language card, and Help voice card
    val settingsHeaderTitle: String,
    val settingsTabGeneral: String,
    val settingsTabPrivacy: String,
    val settingsTabDiagnostics: String,
    val settingsTabHelp: String,
    val languageCardTitle: String,
    val languageCardSubtitle: String,
    val appLanguageLabel: String,
    val voiceLanguageLabel: String,
    val voiceLangMatchApp: String,
    val voiceLangEnglish: String,
    val voiceLangMandarin: String,
    val voiceLangAuto: String,
    val voiceLanguageHint: String,
    val helpVoiceTitle: String,
    val helpVoiceIntro: String,
    val helpVoiceAudioModes: String,
    val helpVoiceWakeWords: String,
    val helpVoiceControls: String,
    val helpSupportTitle: String,
    val helpSupportSubtitle: String,
    val helpAttachLogsLabel: String,
    val helpAttachLogsHint: String,
    val helpEmailSupport: String,
    val helpPreparingLogs: String,
    val helpPreviewLogs: String,
    val helpLogsDialogTitle: String,
    val helpCopyLogs: String,
    val helpYourEmailLabel: String,
    val helpSubjectLabel: String,
    val helpMessageLabel: String,
    val helpSendingSupport: String
)

val EnglishStrings = AeginStrings(
    navAssistant = "Assistant",
    navSpaces = "Spaces",
    navTasks = "Tasks",
    navSettings = "Settings",
    navPrivacyAndSafety = "Privacy & Safety",
    navLightMode = "Light Mode",
    navDarkMode = "Dark Mode",
    navSovereignAi = "Sovereign AI",
    lockTitle = "Aegin is Locked",
    lockSubtitle = "Authenticate with biometrics to access your chats and Reference Library.",
    lockUnlock = "Unlock",
    vaultDialogTitle = "Knowledge Vault",
    openSettings = "Open Settings",
    ok = "OK",
    cancel = "Cancel",
    dismiss = "Dismiss",
    minimizeApp = "Minimize",
    overlayPermissionTitle = "Allow display over other apps",
    overlayPermissionMessage = "To minimize Aegin to the floating mascot dot, allow Aegin to display over other apps so the mascot stays visible while you use other apps.",
    overlayPermissionOpenSettings = "Open settings",

    wizardWelcomeTitle = "Welcome to Aegin",
    wizardWelcomeSubtitle = "Before we start, let's verify two essentials so everything works smoothly without surprise popups.",
    wizardChecking = "Checking vault and AI model readiness...",
    wizardLanguageTitle = "Language / 语言",
    wizardLanguageSubtitle = "Applies to both the interface and voice input (switch anytime in Settings).",
    wizardVaultTitle = "1. Private Knowledge Vault",
    wizardReadyBadge = "Ready ✓",
    wizardNeedsFolderBadge = "Needs Folder",
    wizardRequiredBadge = "Required",
    wizardChooseFolder = "Choose Folder",
    wizardUpdating = "Updating...",
    wizardVaultReadyPrivate = "Writable app-private vault is ready. You can import files anytime or choose another folder.",
    wizardVaultReadyVerified = "Verified writable vault folder for storing and indexing your local documents.",
    wizardVaultChoosePrompt = "Please choose a writable folder for your Knowledge Vault.",
    wizardModelTitle = "2. AI Model Connection",
    wizardManageModels = "Manage Models →",
    wizardModelConnectHelp = "Connect a Cloud AI key below for instant setup, or open Settings to download an offline On-Device model / connect Ollama.",
    wizardPasteApiKey = "Paste API key...",
    wizardOnDeviceOrOllama = "On-Device / Ollama →",
    wizardTesting = "Testing...",
    wizardSaveAndTest = "Save & Test",
    wizardSaveAndContinue = "Save and Continue",
    wizardSkipForNow = "Skip for now (configure later in Settings)",

    chipSummarize = "Summarize",
    chipAnalyze = "Analyze",
    chipActions = "Actions",
    chipMilestones = "Milestones",
    chipPrivacy = "Privacy",
    chipFolders = "Folders",
    composerSpeakOrType = "Speak or type your message…",
    composerAskAuto = "Ask Aegis (Auto)...",
    composerAskOnDevice = "Ask Aegis (On-Device)...",
    composerAskCluster = "Ask Aegis (Cluster)...",
    composerConfigureModel = "Configure AI Model in Studio...",
    composerTip = "Tip: Tap + to attach files • Type @ to pick Vault docs • Type /help for commands",
    composerSwitchKeyboard = "Switch keyboard",
    composerVoiceImeTipFormat = { language ->
        "Aegin Voice Input is your keyboard — tap the globe to type in $language"
    },
    composerVoiceImeMismatchTipFormat = { language ->
        "Paired keyboard may not support $language — tap the globe to switch keyboard"
    },
    attachDeviceFileTitle = "Attach File from Device",
    attachDeviceFileSubtitle = "Image, PDF, Audio, CSV, Docs…",
    attachVaultRefTitle = "Reference from Knowledge Vault",
    attachVaultRefSubtitle = "Pick existing Vault files or folders",

    menuResetContextTitle = "Reset AI Context",
    menuResetContextSubtitle = "Start fresh without deleting history",
    menuSpacesSubtitle = "All chat threads & templates",
    menuTasksSubtitle = "Scheduled automations & approvals",
    menuSettingsSubtitle = "AI models & Knowledge Vault",
    menuPrivacySubtitle = "On-device protection & activity",
    menuLanguageTitle = "Language: English",
    menuLanguageSubtitle = "Switch to 简体中文 (UI & voice)",
    modeAuto = "Auto",
    modeRecommended = "Recommended",
    modeAutoSubtitleReady = "Picks private on-device or cloud automatically",
    modeNoModelsYet = "No models configured yet",
    modeOnDevice = "On-Device",
    modeSelfHosted = "Self-Hosted",
    modeCloud = "Cloud",
    modeCluster = "Cluster",
    modeNoModel = "No AI Model",
    modeSmartAuto = "Smart Auto",
    modeOnDeviceOffline = "On-Device AI (Offline)",
    modeSwitchedFormat = { mode -> "Switched Assistant mode to $mode" },
    resetContext = "Reset Context",
    poweredByReveila = "Powered by Reveila",
    workingDots = "Working...",
    appThemesTitle = "App Themes",
    appThemesSubtitleFormat = { font -> "Configured via app_theme.json • Font: $font" },
    themeDark = "Dark",
    themeLight = "Light",
    themePresetDefaultName = "Aegin Default",
    themePresetDefaultDesc = "Signature Reveila obsidian & glacial teal palette",
    themePresetCobaltName = "Enterprise Cobalt",
    themePresetCobaltDesc = "Corporate navy & sapphire cobalt standard",
    themePresetEmeraldName = "Emerald Trust",
    themePresetEmeraldDesc = "High-trust fintech & healthcare emerald theme",
    themePresetSerifName = "Executive Serif",
    themePresetSerifDesc = "Editorial charcoal, ivory & gold corporate style",

    copy = "Copy",
    copied = "Copied",
    listen = "Listen",
    pause = "Pause",
    resume = "Resume",
    speak = "Speak",
    clear = "Clear",
    stop = "Stop",
    chimesOn = "Chimes: On",
    chimesOff = "Chimes: Off",
    autoSendOn = "Auto Send: On",
    autoSendOff = "Auto Send: Off",
    voiceLockingIn = "Locking in…",
    voiceListening = "Listening…",
    voiceInputKeyboardTitle = "Keyboard for Voice Input",
    voiceInputKeyboardSubtitle = "Aegin Voice Input is your default keyboard. Choose a text keyboard for typing inside Aegin — in other apps you can switch to Aegin Voice anytime.",
    voiceInputKeyboardOpenSettings = "Open keyboard settings",
    voiceInputKeyboardEnableHint = "No other keyboards are available. Open keyboard settings to enable one.",
    voiceInputKeyboardOnDemandHint = "Tip: keep your regular keyboard as the default and switch to Aegin Voice with the globe key whenever you want to dictate.",
    keyboardLanguageEnglish = "English",
    keyboardLanguageChinese = "中文",
    settingsTypingKeyboardLabel = "Typing Keyboard",
    settingsTypingKeyboardNone = "Not selected",
    settingsTypingKeyboardChange = "Change",
    settingsTypingKeyboardChoose = "Choose",
    settingsTypingKeyboardCurrent = "Current",
    aiProvidersSelectPrompt = "Select a model to view or edit its properties.",
    emptyVaultBannerPrefix = "Knowledge Vault is empty — add docs to",
    emptyVaultBannerSuffix = "or tap + to attach files.",
    emptyVaultReplyFormat = { vaultFolder, actionLabel ->
        "Your Knowledge Vault ($vaultFolder) is currently empty, so \"$actionLabel\" has no files to scan.\n\nAdd documents (.pdf, .docx, .txt, .md, .csv, .json) to that folder, choose a vault folder in Menu → Settings → Knowledge Vault, or tap + in the composer to attach files directly to this Space."
    },

    vaultEmptyTitle = "No files found in Knowledge Vault",
    vaultEmptyHelp = { vaultFolder ->
        "Add supported files (.pdf, .docx, .txt, .md, .log, .csv, .json, .xml, .yaml, .html) to '$vaultFolder' (or any subfolder inside it), then tap Re-scan or configure the folder in Settings."
    },
    vaultOpenSettingsCta = "Open Settings → Knowledge Vault",
    vaultRescan = "↻ Re-scan",
    vaultScanning = "Scanning...",
    vaultSelectScopeHint = "Select the entire folder or pick one or more subfolders / files:",
    vaultEntireVault = "Entire Knowledge Vault",
    vaultFoldersHeader = "Folders",
    vaultIndividualFilesHeader = "Individual Files",
    vaultNoFilesIndexed = "No files indexed",

    settingsHeaderTitle = "Design Your AI Studio",
    settingsTabGeneral = "Settings",
    settingsTabPrivacy = "Privacy",
    settingsTabDiagnostics = "Diagnostics",
    settingsTabHelp = "Help",
    languageCardTitle = "Language & Voice",
    languageCardSubtitle = "Switch interface language instantly and choose the speech recognition & reading language.",
    appLanguageLabel = "App Interface",
    voiceLanguageLabel = "Voice Input (Speech & Reading)",
    voiceLangMatchApp = "Match App",
    voiceLangEnglish = "English",
    voiceLangMandarin = "中文 (普通话)",
    voiceLangAuto = "Auto Bilingual",
    voiceLanguageHint = "TTS automatically switches between Mandarin and English per sentence when reading bilingual replies.",
    helpVoiceTitle = "Voice Input & Wake Commands",
    helpVoiceIntro = "Tap the Mic button in the composer to start or end voice input. Spoken text appears in the composer — edit it or attach files before sending.",
    helpVoiceAudioModes = "Audio Modes:\n" +
        "• Works on loudspeaker, wired headset, Bluetooth and car audio.\n" +
        "• In standby, Aegis listens only for the wake commands below — side conversations are ignored.",
    helpVoiceWakeWords = "Wake Commands (start with Reveila, Aegin or Aegis):\n" +
        "• \"… Listen\" — stop reading and start listening (also wakes Aegis from standby).\n" +
        "• \"… Stop\" — pause voice input.\n" +
        "• \"… Resume\" — continue from where it paused.",
    helpVoiceControls = "Buttons:\n" +
        "• Pause / Resume — pause or resume reading or listening.\n" +
        "• Speak — interrupt and talk right away.\n" +
        "• Clear / Send — discard or send your spoken text.\n" +
        "• Listen (on replies) — read a reply aloud with Pause / Resume / Stop.\n" +
        "• Calls — incoming calls pause voice input and read-aloud; tap Resume afterward.",
    helpSupportTitle = "Contact Support",
    helpSupportSubtitle = "Need assistance or have feedback? Contact our support team:",
    helpAttachLogsLabel = "Attach sanitized diagnostic logs",
    helpAttachLogsHint = "Includes the recent voice-session log, targeted app logs and device/audio-route info. Spoken words become length markers only; API keys, chat messages, Knowledge Vault, and AI Memory are never included.",
    helpEmailSupport = "Send to Support",
    helpPreparingLogs = "Preparing logs…",
    helpPreviewLogs = "Preview Logs",
    helpLogsDialogTitle = "Sanitized Diagnostic Logs",
    helpCopyLogs = "Copy Logs",
    helpYourEmailLabel = "Your email (optional, for reply)",
    helpSubjectLabel = "Subject",
    helpMessageLabel = "Describe the issue or feedback",
    helpSendingSupport = "Sending…"
)

val SimplifiedChineseStrings = AeginStrings(
    navAssistant = "助手",
    navSpaces = "空间",
    navTasks = "任务",
    navSettings = "设置",
    navPrivacyAndSafety = "隐私与安全",
    navLightMode = "浅色模式",
    navDarkMode = "深色模式",
    navSovereignAi = "自主私密 AI",
    lockTitle = "Aegin 已锁定",
    lockSubtitle = "请通过生物识别验证以访问您的对话与知识库。",
    lockUnlock = "解锁",
    vaultDialogTitle = "知识库",
    openSettings = "打开设置",
    ok = "确定",
    cancel = "取消",
    dismiss = "关闭",
    minimizeApp = "最小化",
    overlayPermissionTitle = "允许显示在其他应用上层",
    overlayPermissionMessage = "若要使用最小化为浮动吉祥物圆点的功能，请允许 Aegin 显示在其他应用上层，以便在使用其他应用时保持吉祥物可见。",
    overlayPermissionOpenSettings = "打开设置",

    wizardWelcomeTitle = "欢迎使用 Aegin",
    wizardWelcomeSubtitle = "开始前，请先确认以下两项基础配置，以确保本地知识库与 AI 模型流畅运行。",
    wizardChecking = "正在检查知识库与 AI 模型状态…",
    wizardLanguageTitle = "语言 / Language",
    wizardLanguageSubtitle = "同时应用于界面与语音输入（可随时在设置中切换）。",
    wizardVaultTitle = "1. 私密知识库",
    wizardReadyBadge = "已就绪 ✓",
    wizardNeedsFolderBadge = "需选择目录",
    wizardRequiredBadge = "必填",
    wizardChooseFolder = "选择目录",
    wizardUpdating = "正在更新…",
    wizardVaultReadyPrivate = "应用私密知识库目录已就绪。您可以随时导入文档或切换其他目录。",
    wizardVaultReadyVerified = "已验证可写知识库目录，用于存储并索引您的本地文档。",
    wizardVaultChoosePrompt = "请为您的知识库选择一个可写目录。",
    wizardModelTitle = "2. 连接 AI 模型",
    wizardManageModels = "管理模型 →",
    wizardModelConnectHelp = "在下方填入云端 API 密钥即可快速开始，或打开设置下载离线本地模型 / 连接 Ollama。",
    wizardPasteApiKey = "粘贴 API 密钥…",
    wizardOnDeviceOrOllama = "本地模型 / Ollama →",
    wizardTesting = "测试中…",
    wizardSaveAndTest = "保存并测试",
    wizardSaveAndContinue = "保存并继续",
    wizardSkipForNow = "暂时跳过（稍后在设置中配置）",

    chipSummarize = "总结",
    chipAnalyze = "分析",
    chipActions = "待办",
    chipMilestones = "里程碑",
    chipPrivacy = "隐私",
    chipFolders = "文件夹",
    composerSpeakOrType = "说话或输入消息…",
    composerAskAuto = "问 Aegis（自动）…",
    composerAskOnDevice = "问 Aegis（本地）…",
    composerAskCluster = "问 Aegis（集群）…",
    composerConfigureModel = "请在设置中配置 AI 模型…",
    composerTip = "提示：点击 + 附加文件 • 输入 @ 引用知识库文档 • 输入 /help 查看命令",
    composerSwitchKeyboard = "切换输入法键盘",
    composerVoiceImeTipFormat = { language ->
        "「Aegin 语音输入」是当前键盘 — 点击地球按钮以 $language 输入"
    },
    composerVoiceImeMismatchTipFormat = { language ->
        "已配对的键盘可能不支持 $language — 点击地球按钮切换键盘"
    },
    attachDeviceFileTitle = "从设备附加文件",
    attachDeviceFileSubtitle = "图片、PDF、音频、CSV、文档…",
    attachVaultRefTitle = "引用知识库文档",
    attachVaultRefSubtitle = "选择知识库中的文件或文件夹",

    menuResetContextTitle = "重置 AI 上下文",
    menuResetContextSubtitle = "清空当前对话记忆，保留历史记录",
    menuSpacesSubtitle = "所有对话空间与模板",
    menuTasksSubtitle = "定时自动化与审批队列",
    menuSettingsSubtitle = "AI 模型、语言与知识库设置",
    menuPrivacySubtitle = "本地隐私保护与活动记录",
    menuLanguageTitle = "语言：简体中文",
    menuLanguageSubtitle = "切换为 English（界面与语音）",
    modeAuto = "自动",
    modeRecommended = "推荐",
    modeAutoSubtitleReady = "自动选择私密本地模型或云端模型",
    modeNoModelsYet = "尚未配置任何模型",
    modeOnDevice = "本地",
    modeSelfHosted = "自托管",
    modeCloud = "云端",
    modeCluster = "集群",
    modeNoModel = "未配置模型",
    modeSmartAuto = "智能自动",
    modeOnDeviceOffline = "本地 AI（离线）",
    modeSwitchedFormat = { mode -> "已切换助手模式为 $mode" },
    resetContext = "重置上下文",
    poweredByReveila = "由 Reveila 提供支持",
    workingDots = "处理中…",
    appThemesTitle = "应用主题",
    appThemesSubtitleFormat = { font -> "通过 app_theme.json 配置 • 字体：$font" },
    themeDark = "深色",
    themeLight = "浅色",
    themePresetDefaultName = "Aegin 默认",
    themePresetDefaultDesc = "Reveila 标志性黑曜石与冰川青配色",
    themePresetCobaltName = "企业钴蓝",
    themePresetCobaltDesc = "企业海军蓝与蓝宝石钴蓝标准配色",
    themePresetEmeraldName = "信任翡翠",
    themePresetEmeraldDesc = "适用于高信任金融与医疗的翡翠主题",
    themePresetSerifName = "高管衬线",
    themePresetSerifDesc = "编辑风炭灰、象牙白与金色商务风格",

    copy = "复制",
    copied = "已复制",
    listen = "朗读",
    pause = "暂停",
    resume = "继续",
    speak = "说话",
    clear = "清空",
    stop = "停止",
    chimesOn = "提示音：开",
    chimesOff = "提示音：关",
    autoSendOn = "自动发送：开",
    autoSendOff = "自动发送：关",
    voiceLockingIn = "即将发送…",
    voiceListening = "聆听中…",
    voiceInputKeyboardTitle = "语音输入的键盘",
    voiceInputKeyboardSubtitle = "「Aegin 语音输入」是当前默认键盘。请选择一个文本键盘用于在 Aegin 内打字 — 在其他应用中可随时切换到 Aegin 语音输入。",
    voiceInputKeyboardOpenSettings = "打开键盘设置",
    voiceInputKeyboardEnableHint = "没有其他可用的键盘。请打开键盘设置以启用一个。",
    voiceInputKeyboardOnDemandHint = "提示：保持常用键盘为默认键盘，需要语音输入时再通过地球键切换到「Aegin 语音输入」。",
    keyboardLanguageEnglish = "English",
    keyboardLanguageChinese = "中文",
    settingsTypingKeyboardLabel = "打字键盘",
    settingsTypingKeyboardNone = "未选择",
    settingsTypingKeyboardChange = "更改",
    settingsTypingKeyboardChoose = "选择",
    settingsTypingKeyboardCurrent = "当前",
    aiProvidersSelectPrompt = "请选择一个模型以查看或编辑其属性。",
    emptyVaultBannerPrefix = "知识库为空 — 请添加文档到",
    emptyVaultBannerSuffix = "或点击 + 直接附加文件。",
    emptyVaultReplyFormat = { vaultFolder, actionLabel ->
        "您的知识库（$vaultFolder）目前为空，因此「$actionLabel」没有可扫描的文件。\n\n请将文档（.pdf、.docx、.txt、.md、.csv、.json）添加到该目录，或在「菜单 → 设置 → 知识库」中选择目录，或直接点击输入框中的 + 附加文件到当前空间。"
    },

    vaultEmptyTitle = "知识库中暂无文件",
    vaultEmptyHelp = { vaultFolder ->
        "请将支持的文档（.pdf、.docx、.txt、.md、.log、.csv、.json、.xml、.yaml、.html）添加到「$vaultFolder」（或其子文件夹），然后点击「重新扫描」或在设置中更改目录。"
    },
    vaultOpenSettingsCta = "打开设置 → 知识库",
    vaultRescan = "↻ 重新扫描",
    vaultScanning = "扫描中…",
    vaultSelectScopeHint = "选择整个知识库，或勾选一个或多个文件夹 / 文件：",
    vaultEntireVault = "整个知识库",
    vaultFoldersHeader = "文件夹",
    vaultIndividualFilesHeader = "单个文件",
    vaultNoFilesIndexed = "暂无索引文件",

    settingsHeaderTitle = "定制您的 AI 工作室",
    settingsTabGeneral = "常规设置",
    settingsTabPrivacy = "隐私安全",
    settingsTabDiagnostics = "诊断日志",
    settingsTabHelp = "帮助指南",
    languageCardTitle = "语言与语音",
    languageCardSubtitle = "即时切换界面语言，并独立或同步设置语音识别与朗读语言。",
    appLanguageLabel = "界面语言",
    voiceLanguageLabel = "语音输入（识别与朗读）",
    voiceLangMatchApp = "跟随界面",
    voiceLangEnglish = "English",
    voiceLangMandarin = "中文 (普通话)",
    voiceLangAuto = "中英双语自动",
    voiceLanguageHint = "朗读中英双语回复时，系统会按句子自动切换普通话与英语发音。",
    helpVoiceTitle = "语音输入与语音命令",
    helpVoiceIntro = "点击输入框中的麦克风按钮即可开始或结束语音输入。语音转写的文字会显示在输入框中，可编辑或附加文件后再发送。",
    helpVoiceAudioModes = "音频模式：\n" +
        "• 支持扬声器、有线耳机、蓝牙耳机与车载音频。\n" +
        "• 待机时只监听以下语音命令，闲聊会被忽略。",
    helpVoiceWakeWords = "语音命令（以 Reveila、Aegin 或 Aegis 开头）：\n" +
        "• 「… Listen」— 停止朗读并开始聆听（待机时用于唤醒）。\n" +
        "• 「… Stop」— 暂停语音输入。\n" +
        "• 「… Resume」— 从暂停处继续。",
    helpVoiceControls = "按钮说明：\n" +
        "• 暂停 / 继续 — 暂停或恢复朗读、聆听。\n" +
        "• 说话 — 立即打断并开口。\n" +
        "• 清空 / 发送 — 丢弃或发送语音文字。\n" +
        "• 朗读（回复气泡）— 朗读回复，支持暂停 / 继续 / 停止。\n" +
        "• 来电 — 来电时自动暂停语音输入与朗读，挂断后点击「继续」。",
    helpSupportTitle = "联系支持",
    helpSupportSubtitle = "需要协助或有反馈建议？请联系我们的支持团队：",
    helpAttachLogsLabel = "附带脱敏诊断日志",
    helpAttachLogsHint = "包含近期语音会话日志、定向应用日志与设备/音频通路信息；说话内容仅保留长度标记，绝不包含 API 密钥、聊天记录、知识库或 AI 记忆。",
    helpEmailSupport = "发送支持消息",
    helpPreparingLogs = "正在准备日志…",
    helpPreviewLogs = "预览日志",
    helpLogsDialogTitle = "脱敏诊断日志",
    helpCopyLogs = "复制日志",
    helpYourEmailLabel = "您的邮箱（选填，用于回复）",
    helpSubjectLabel = "主题",
    helpMessageLabel = "请描述问题或反馈建议",
    helpSendingSupport = "正在发送…"
)

fun stringsFor(language: AppLanguage): AeginStrings = when (language) {
    AppLanguage.ENGLISH -> EnglishStrings
    AppLanguage.CHINESE_SIMPLIFIED -> SimplifiedChineseStrings
}

val LocalAppLanguage = staticCompositionLocalOf { AppLanguage.ENGLISH }
val LocalAeginStrings = staticCompositionLocalOf { EnglishStrings }
