package com.reveila.aegin.bridge

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

@Serializable
data class ChatToolAttachment(
    val tool: String = "",
    val url: String = "",
    val title: String = "",
    val statusCode: Int = 200,
    val lastAction: String = "",
    val contentPreview: String = "",
    val rawHtml: String = ""
) {
    fun toBrowserLiveState(): BrowserLiveState = BrowserLiveState(
        isVisible = url.isNotBlank() || rawHtml.isNotBlank(),
        url = url,
        title = title,
        statusCode = statusCode,
        lastAction = lastAction,
        contentPreview = contentPreview,
        rawHtml = rawHtml,
        controlOwner = "AGENT",
        waitingForUser = false
    )
}

data class ParsedAgentReply(
    val text: String,
    val sessionId: String? = null,
    val attachment: ChatToolAttachment? = null,
    val retryable: Boolean = false,
    val errorCode: String? = null
)

data class BrowserSearchPreset(
    val id: String,
    val label: String,
    val url: String
)

data class BrowserSearchConfig(
    val defaultSearchUrl: String = DEFAULT_DUCKDUCKGO_URL,
    val presets: List<BrowserSearchPreset> = defaultPresets()
) {
    companion object {
        const val DEFAULT_DUCKDUCKGO_URL = "https://html.duckduckgo.com/html/?q={query}"

        fun defaultPresets(): List<BrowserSearchPreset> = listOf(
            BrowserSearchPreset("google", "Google", "https://www.google.com/search?q={query}"),
            BrowserSearchPreset("bing", "Bing", "https://www.bing.com/search?q={query}"),
            BrowserSearchPreset("brave", "Brave", "https://search.brave.com/search?q={query}"),
            BrowserSearchPreset("duckduckgo", "DuckDuckGo", DEFAULT_DUCKDUCKGO_URL),
            BrowserSearchPreset("custom", "User Defined", "")
        )
    }
}

@Serializable
data class TaskItem(
    val taskId: String,
    val title: String = "",
    val intent: String = "auto",
    val prompt: String = "",
    val sourceUrl: String = "",
    val frequency: String = "daily",
    val scheduleTime: String = "08:00",
    val executionTarget: String = "auto",
    val enabled: Boolean = true,
    val status: String = "ACTIVE",
    val requiresApproval: Boolean = false,
    val approvalReason: String = "",
    val sandboxId: String = "",
    val currentStep: String = "",
    val fileName: String = "",
    val routeTarget: String = "LOCAL",
    val taskCategory: String = "LOCAL_TEXT_TRANSFORM",
    val routingReason: String = "",
    val lastRunAt: Long = 0L,
    val lastResult: String = ""
)

@Serializable
data class TaskNotificationItem(
    val eventId: String,
    val taskId: String,
    val title: String = "",
    val status: String = "",
    val summary: String = "",
    val timestamp: Long = 0L,
    val toolAttachment: ChatToolAttachment? = null
)

@Serializable
data class AuditLogItem(
    val action: String,
    val details: String = "",
    val timestamp: Long = 0L,
    val pluginName: String = "AutonomousAgent"
)

@Serializable
data class ActiveSessionItem(
    val id: String,
    val title: String = "Active Session",
    val messageCount: Int = 0
)

@Serializable
data class TasksDashboardState(
    val tasksDir: String = "",
    val killSwitchEngaged: Boolean = false,
    val tasks: List<TaskItem> = emptyList(),
    val notifications: List<TaskNotificationItem> = emptyList(),
    val activeSessions: List<ActiveSessionItem> = emptyList(),
    val auditLogs: List<AuditLogItem> = emptyList(),
    val error: String = ""
)

@Serializable
data class EngineStatus(
    val initialized: Boolean,
    val status: String,
    val platform: String = "UNKNOWN",
    val storageMountPath: String = "/data/user/0/com.reveila.aegin/files"
)

@Serializable
data class VaultStats(
    val documentCount: Int = 0,
    val chunkCount: Int = 0,
    val folder: String = "Documents/Reveila"
)

@Serializable
data class VaultScanResult(
    val folder: String,
    val filesScanned: Int,
    val entitiesFound: Int,
    val chunkCount: Int = 0,
    val status: String = "SUCCESS",
    val unextractableFiles: List<String> = emptyList()
)

@Serializable
data class VaultFolderConfig(
    val folder: String = "Documents/Reveila",
    val focusKeywords: String = "strategy, confidential, roadmap, architectural",
    val resolvedPath: String = "",
    val isWritable: Boolean = true,
    val isAppPrivateStorage: Boolean = false,
    val statusNotice: String = ""
)

@Serializable
data class AiDocsFolderConfig(
    val folder: String = "",
    val resolvedPath: String = "",
    val defaultPath: String = "",
    val isDefault: Boolean = true,
    val isWritable: Boolean = true,
    val fileCount: Int = 0,
    val statusNotice: String = ""
)

@Serializable
data class BiometricSupportStatus(
    val isSupported: Boolean = false,
    val reason: String = ""
)

@Serializable
data class VaultImportResult(
    val importedCount: Int = 0,
    val skippedCount: Int = 0,
    val targetPath: String = "",
    val message: String = "",
    val importedFileNames: List<String> = emptyList()
)

@Serializable
data class KnowledgeFileItem(
    val id: String,
    val title: String = "",
    val relativePath: String = "",
    val folderPath: String = "",
    val chunkCount: Int = 0,
    val length: Int = 0
)

data class KnowledgeFolderSummary(
    val scopeKey: String,
    val displayName: String,
    val fileCount: Int
)

@Serializable
data class LlmProviderConfig(
    val name: String,
    val type: String = "Cloud",
    val provider: String = "",
    val endpoint: String = "",
    val model: String = "",
    val modelOptions: List<String> = emptyList(),
    val temperature: Double = 0.7,
    val apiKey: String = "",
    val intentOptions: List<String> = emptyList(),
    val tested: Boolean = false,
    val testedFingerprint: String = "",
    val costTier: String = "",
    val costPer1MTokens: Double? = null,
    val modelPricing: Map<String, Double> = emptyMap(),
    val performanceTier: String = ""
)

@Serializable
data class ConnectionTestResult(
    val ok: Boolean,
    val message: String,
    val fingerprint: String = ""
)

@Serializable
data class PromptCapabilityAssessment(
    val isCapable: Boolean = true,
    val requiredCapability: String = "",
    val isCustomCapability: Boolean = false,
    val selectedProvider: String = "Auto",
    val reason: String = "",
    val capableProviders: List<String> = emptyList()
)

@Serializable
data class ChatConnectorField(
    val name: String,
    val label: String,
    val type: String = "text",
    val required: Boolean = false,
    val secret: Boolean = false,
    val placeholder: String = "",
    val defaultValue: String = ""
)

@Serializable
data class ChatConnectorPluginConfig(
    val pluginId: String,
    val displayName: String,
    val version: String = "1.0.0",
    val description: String = "",
    val author: String = "Reveila",
    val enabled: Boolean = false,
    val isBuiltInDefault: Boolean = false,
    val configFields: List<ChatConnectorField> = emptyList(),
    val values: Map<String, String> = emptyMap()
) {
    fun isConfigured(): Boolean {
        val reqFields = configFields.filter { it.required }
        if (reqFields.isEmpty()) return values.values.any { it.isNotBlank() }
        return reqFields.all { !values[it.name].isNullOrBlank() }
    }
}

@Serializable
data class AlertChannelConfig(
    val id: String,
    val type: String, // "SLACK" | "MICROSOFT_TEAMS" | "EMAIL"
    val enabled: Boolean = false,
    val endpoint: String = "",
    val apiKey: String = "",
    val channel: String = "",
    val from: String = "",
    val to: List<String> = emptyList(),
    val minSeverity: String = "SUCCESS"
) {
    fun displayName(): String = when (type.uppercase()) {
        "SLACK" -> "Slack"
        "MICROSOFT_TEAMS" -> "Microsoft Teams"
        "WHATSAPP" -> "WhatsApp"
        "EMAIL" -> "Email"
        "CUSTOM_WEBHOOK" -> "Custom ($id)"
        else -> id
    }

    fun isCustomChannel(): Boolean = type.equals("CUSTOM_WEBHOOK", ignoreCase = true)

    fun hasCredentialsConfigured(): Boolean = when (type.uppercase()) {
        "SLACK" -> endpoint.isNotBlank() || apiKey.isNotBlank()
        "MICROSOFT_TEAMS" -> endpoint.isNotBlank()
        "WHATSAPP" -> endpoint.isNotBlank() && !endpoint.contains("<PHONE_NUMBER_ID>") && apiKey.isNotBlank()
        "EMAIL" -> endpoint.isNotBlank() && to.isNotEmpty()
        "CUSTOM_WEBHOOK" -> endpoint.isNotBlank()
        else -> endpoint.isNotBlank()
    }
}

@Serializable
data class GovernancePolicyConfig(
    val policyName: String = "SOVEREIGN_ACCESS_CONTROL_v2",
    val version: String = "2.0.0",
    val restrictedKeywords: List<String> = emptyList(),
    val alertThreshold: Double = 0.75,
    val hitlApprovalThreshold: Double = 0.80,
    val blockThreshold: Double = 0.95,
    val auditLogRetentionDays: Int = 365,
    val promptInjectionPatternCount: Int = 0,
    val prohibitedCommandCount: Int = 0,
    val sensitiveDataPatternCount: Int = 0,
    val toolApprovalLevel: String = "STRICT"
) {
    fun detectedPreset(): String = when {
        hitlApprovalThreshold <= 0.68 -> "STRICT"
        hitlApprovalThreshold >= 0.88 -> "RELAXED"
        else -> "BALANCED"
    }
}

@Serializable
data class ChatMessage(
    val role: String,
    val content: String
)

@Serializable
data class SpaceThreadSummary(
    val spaceId: String,
    val spaceName: String,
    val latestSessionId: String = "",
    val summary: String = "",
    val messageCount: Int = 0,
    val lastMessagePreview: String = "",
    val updatedAt: Long = 0L
)

@Serializable
data class SpaceMessageEntry(
    val role: String,
    val content: String,
    val spaceId: String = "main-space",
    val timestamp: Long = 0L
)

@Serializable
data class DeviceCapabilityReport(
    val totalRamGb: Double = 8.0,
    val availableRamGb: Double = 4.0,
    val isLowMemory: Boolean = false,
    val freeDiskGb: Double = 10.0,
    val hasEnoughStorage: Boolean = true,
    val cpuAbi: String = "arm64-v8a",
    val cpuCores: Int = 0,
    val gpuName: String = "",
    val gpuVramGb: Double = 0.0,
    val hasDiscreteGpu: Boolean = false,
    val hasUnifiedMemoryGpu: Boolean = false,
    val supportsSimdDotProd: Boolean = true,
    val supportsFp16: Boolean = true,
    val supportsVulkanCompute: Boolean = false,
    val hardwareTier: String = "STANDARD (8-12 GB)",
    val recommendedModel: String = "qwen2.5-3b-instruct-q4_k_m.gguf",
    val recommendedModelSizeMb: Int = 2200,
    val downgradedReason: String = "",
    val canRunLocalGguf: Boolean = true,
    val modelsStagingPath: String = "",
    val stagedModels: List<String> = emptyList(),
    val statusSummary: String = "Hardware verified for local GGUF inference."
)

@Serializable
data class LocalModelManifestEntry(
    val modelId: String = "",
    val displayName: String = "",
    val filename: String = "",
    val format: String = "gguf",
    val role: String = "",
    val targets: List<String> = emptyList(),
    val isDefaultFor: List<String> = emptyList(),
    val minRamGb: Double = 0.0,
    val recommendedRamGb: Double = 0.0,
    val capabilityTier: String = "standard",
    val safetyReviewCapable: Boolean = false,
    val cautionMessage: String = "",
    val repoPath: String = "",
    val approxSizeBytes: Long = 0L,
    val sha256: String = "",
    val requiresAuthToken: Boolean = false
) {
    fun effectiveFilename(): String {
        val fromPath = repoPath.substringAfterLast('/').substringBefore('?')
        return filename.ifBlank { fromPath.ifBlank { if (modelId.endsWith(".gguf", ignoreCase = true)) modelId else "$modelId.gguf" } }
    }

    fun supportsTarget(target: String): Boolean {
        if (targets.isEmpty()) return true
        return targets.any { it.equals(target, ignoreCase = true) || it.equals("all", ignoreCase = true) }
    }

    fun isDefaultForTarget(target: String): Boolean =
        isDefaultFor.any { it.equals(target, ignoreCase = true) }

    fun isCompatibleWithRam(totalRamGb: Double): Boolean =
        minRamGb <= 0.0 || totalRamGb >= (minRamGb - 0.5)

    fun isTiny(): Boolean = capabilityTier.equals("tiny", ignoreCase = true)

    fun resolvedCautionMessage(): String =
        cautionMessage.ifBlank { ModelTierCatalog.cautionMessageForModel(effectiveFilename()) }
}

@Serializable
data class VoiceModelManifestEntry(
    val modelId: String = "",
    val displayName: String = "",
    val filename: String = "",
    val language: String = "en",
    val multilingual: Boolean = false,
    val repoPath: String = "",
    val approxSizeBytes: Long = 0L,
    val sha256: String = ""
)

@Serializable
data class RuntimeManifestEntry(
    val runtimeId: String = "",
    val displayName: String = "",
    val localSubdir: String = "runtimes",
    val releasesApiUrl: String = "",
    val directUrls: Map<String, String> = emptyMap()
)

@Serializable
data class LocalModelManifest(
    val schemaVersion: Int = 1,
    val downloadBaseUrl: String = "https://huggingface.co",
    val downloadPaths: Map<String, String> = mapOf(
        "llms" to "llms",
        "whisper" to "whisper",
        "runtimes" to "runtimes",
        "plugins" to "plugins",
        "libs" to "libs",
        "updates" to "updates"
    ),
    val hardwareRequirements: HardwareRequirementsConfig = HardwareRequirementsConfig(),
    val models: List<LocalModelManifestEntry> = emptyList(),
    val voiceModels: List<VoiceModelManifestEntry> = emptyList(),
    val runtimes: List<RuntimeManifestEntry> = emptyList()
)

data class CustomGgufSpec(
    val filename: String,
    val downloadUrl: String,
    val displayName: String
)

@Serializable
data class LocalModelCheckResult(
    val modelName: String = "",
    val existsLocally: Boolean = false,
    val localPath: String = "",
    val partialBytes: Long = 0L,
    val downloadUrl: String = "",
    val approxSizeBytes: Long = 0L,
    val availableStorageBytes: Long = -1L,
    val sha256: String = "",
    val isWifiConnected: Boolean = true,
    val isMeteredNetwork: Boolean = false,
    val requiresAuthToken: Boolean = false
)

@Serializable
data class LocalModelDownloadState(
    val status: String = "IDLE",
    val modelName: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val percent: Int = 0,
    val sourceUrl: String = "",
    val message: String = ""
)

@Serializable
data class BrowserElementItem(
    val index: Int,
    val tagName: String,
    val type: String = "",
    val name: String = "",
    val elementId: String = "",
    val text: String = "",
    val placeholder: String = "",
    val value: String = "",
    val href: String = "",
    val isClickable: Boolean = false,
    val isInputField: Boolean = false,
    val isSecret: Boolean = false,
    val formId: String = ""
)

@Serializable
data class BrowserLiveState(
    val isVisible: Boolean = false,
    val url: String = "",
    val title: String = "",
    val statusCode: Int = 0,
    val lastAction: String = "",
    val contentPreview: String = "",
    val rawHtml: String = "",
    val elements: List<BrowserElementItem> = emptyList(),
    val controlOwner: String = "AGENT",
    val waitingForUser: Boolean = false,
    val takeoverReason: String = "",
    val takeoverMessage: String = "",
    val updatedAtMs: Long = 0L
)

@Serializable
data class TerminalLiveState(
    val isVisible: Boolean = false,
    val executionId: String = "default",
    val shellName: String = "",
    val workingDir: String = "",
    val currentScript: String = "",
    val outputText: String = "",
    val exitCode: Int? = null,
    val status: String = "IDLE",
    val controlOwner: String = "AGENT",
    val waitingForUser: Boolean = false,
    val updatedAtMs: Long = 0L
)

@Serializable
data class DownloadTaskSummary(
    val downloadId: String,
    val fileName: String,
    val url: String = "",
    val destinationPath: String = "",
    val status: String = "IDLE",
    val percentage: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val message: String = "",
    val updatedAtMs: Long = 0L
)

@Serializable
data class DownloadLiveState(
    val isVisible: Boolean = false,
    val controlOwner: String = "AGENT",
    val availableStorageBytes: Long = -1L,
    val items: List<DownloadTaskSummary> = emptyList(),
    val updatedAtMs: Long = 0L
)

@Serializable
data class PendingToolAuthState(
    val requestId: String,
    val traceId: String = "",
    val sessionId: String = "",
    val spaceId: String = "main-space",
    val toolName: String,
    val action: String = "",
    val scope: String = "*",
    val title: String = "",
    val reason: String = "",
    val commandPreview: String = "",
    val riskLevel: String = "MEDIUM",
    val requiresCredentials: Boolean = false,
    val credentialType: String = "NONE",
    val credentialDomain: String = "",
    val credentialKey: String = "",
    val createdAtMs: Long = 0L
)

@Serializable
data class InferenceStepState(
    val active: Boolean = false,
    val turnIndex: Int = 0,
    val maxTurns: Int = 0,
    val phase: String = "",
    val label: String = "",
    val updatedAtMs: Long = 0L
)

@Serializable
data class WorkflowStepState(
    val id: String = "",
    val title: String = "",
    val status: String = "PENDING",
    val notes: String = ""
)

@Serializable
data class WorkflowLiveState(
    val isVisible: Boolean = false,
    val runId: String = "",
    val goal: String = "",
    val status: String = "IDLE",
    val currentStepIndex: Int = 0,
    val summary: String = "",
    val steps: List<WorkflowStepState> = emptyList(),
    val updatedAtMs: Long = 0L
)

@Serializable
data class ToolHubSnapshot(
    val browser: BrowserLiveState = BrowserLiveState(),
    val terminal: TerminalLiveState = TerminalLiveState(),
    val downloads: DownloadLiveState = DownloadLiveState(),
    val pendingAuthorization: PendingToolAuthState? = null,
    val waitingForUserInput: Boolean = false,
    val inference: InferenceStepState = InferenceStepState(),
    val workflow: WorkflowLiveState = WorkflowLiveState()
)

data class ToolAuthResolutionResult(
    val answer: String,
    val status: String,
    val waitingForUser: Boolean = false,
    val sessionId: String? = null
)

@Serializable
data class DetectedLocalLlmApp(
    val appName: String,
    val endpoint: String,
    val models: List<String> = emptyList()
)

@Serializable
data class AeginPairingPayload(
    val version: Int = 1,
    val leaderId: String = "",
    val lanUrls: List<String> = emptyList(),
    val remoteUrl: String = "",
    val port: Int = 8080,
    val clusterSecret: String = "",
    val computePower: String = "HIGH"
)

@Serializable
data class AppUpdateStatus(
    val updateAvailable: Boolean = false,
    val currentVersion: String = "1.0.0",
    val latestVersion: String = "",
    val distributionChannel: String = "direct",
    val supportsInAppInstall: Boolean = false,
    val source: String = "",
    val releaseNotes: String = "",
    val signatureVerified: Boolean = false,
    val artifactFileName: String = "",
    val artifactDownloadUrl: String = "",
    val artifactSha256: String = "",
    val artifactSizeBytes: Long = 0L,
    val error: String = ""
)

@Serializable
data class PairedClusterStatus(
    val mode: String = "STANDALONE", // "STANDALONE" | "DESKTOP_LEAD" | "MOBILE_PAIRED"
    val isDesktopHost: Boolean = false,
    val isServerRunning: Boolean = false,
    val leaderUrl: String = "",
    val lanUrls: List<String> = emptyList(),
    val remoteUrl: String = "",
    val port: Int = 8080,
    val clusterSecret: String = "",
    val computePower: String = "LOW",
    val leaderReachable: Boolean = false,
    val connectedNodesCount: Int = 0,
    val pairingPayloadJson: String = "",
    val statusMessage: String = "Running in standalone mode."
)

/**
 * Multiplatform expect declaration for connecting the Compose UI to the underlying
 * Reveila Sovereign Engine (JVM Desktop, Android Service, iOS Native, or Web Wasm).
 */
expect object PlatformEngineBridge {
    suspend fun startService(systemHome: String? = null): Boolean
    suspend fun getEngineStatus(): EngineStatus
    suspend fun getDeviceCapabilities(): DeviceCapabilityReport
    suspend fun verifyModelPreflight(modelSizeBytes: Long): PreflightCheckResult
    suspend fun getLocalModelCatalog(): List<LocalModelManifestEntry>
    suspend fun checkLocalModelAvailability(modelName: String): LocalModelCheckResult
    suspend fun downloadLocalModel(modelName: String, deleteExistingModels: Boolean = true): Boolean
    suspend fun downloadCustomLocalModel(urlOrRepoPath: String, deleteExistingModels: Boolean = false): Boolean
    suspend fun pauseLocalModelDownload(modelName: String = "")
    suspend fun cancelLocalModelDownload(modelName: String = "")
    fun observeLocalModelDownloadState(): StateFlow<LocalModelDownloadState>
    suspend fun invoke(component: String, method: String, params: List<String> = emptyList()): String
    fun streamAgent(
        prompt: String,
        sessionId: String? = null,
        prevSummary: String? = null,
        assistantMode: String? = null,
        spaceId: String? = null,
        spaceName: String? = null
    ): Flow<String>

    /**
     * Subscribes to the governance-checked final-answer text of the agent turn running in [spaceId] while it is
     * being generated (cloud SSE streaming). [onText] receives the full safe text so far, possibly from a
     * background thread. Returns an unsubscribe handle. Platforms without live streaming return a no-op.
     */
    fun subscribeLiveAnswer(spaceId: String, onText: (String) -> Unit): () -> Unit
    suspend fun releaseLocalModel()
    suspend fun getBiometricSupportStatus(): BiometricSupportStatus
    suspend fun authenticateBiometric(): Boolean
    fun saveSensitiveData(data: String)
    suspend fun triggerEmergencyStop(): Boolean
    suspend fun setVaultFolder(folderPath: String, focusKeywords: String = ""): VaultScanResult
    suspend fun getVaultFolder(): VaultFolderConfig
    suspend fun getAiDocsFolder(): AiDocsFolderConfig
    suspend fun setAiDocsFolder(folderPath: String): AiDocsFolderConfig
    suspend fun resetAiDocsFolderToDefault(): AiDocsFolderConfig
    suspend fun ensureVaultDirectory(folderPath: String): String
    suspend fun listVaultDirectories(parentPath: String): List<String>
    suspend fun createVaultDirectory(parentPath: String, newFolderName: String): String
    suspend fun pickSystemFolder(): String?
    suspend fun importFilesToVault(): VaultImportResult
    suspend fun importFilesToSpaceWorkingDocs(spaceId: String): VaultImportResult
    suspend fun buildSpaceWorkingDocsPromptContext(spaceId: String, maxTotalChars: Int = 20_000): String
    suspend fun scanVault(): VaultScanResult
    suspend fun getVaultStats(): VaultStats
    fun getStorageItem(key: String): String?
    fun setStorageItem(key: String, value: String)
    fun clearStorage()
    suspend fun factoryResetEnvironment(): Pair<Boolean, String>
    suspend fun getPairedClusterStatus(): PairedClusterStatus
    suspend fun enableDesktopLeadMode(port: Int = 8080, remoteUrl: String = ""): PairedClusterStatus
    suspend fun pairWithDesktop(pairingPayloadOrUrl: String, clusterSecret: String = ""): PairedClusterStatus
    suspend fun disablePairedClusterMode(): PairedClusterStatus
    suspend fun discoverLanDesktopLeads(): List<String>
    suspend fun installLocalRuntime(): Pair<Boolean, String>
    suspend fun detectLocalDesktopLlmApps(): List<DetectedLocalLlmApp>
    suspend fun checkForAppUpdate(): AppUpdateStatus
    suspend fun downloadAndInstallAppUpdate(status: AppUpdateStatus): Pair<Boolean, String>
    fun cancelActiveInference()

    // User preferences persisted in <system.home>/configs/settings/user-preferences.json.
    fun loadUserPreferences(): String
    fun saveUserPreferences(json: String)

    // Voice Input keyboard / IME selection hooks (Android only; other targets return safe defaults).
    fun isVoiceInputImeSupported(): Boolean

    /**
     * True while the Aegin Voice Input IME is the OS default (current) keyboard. Only in that state
     * does the user need to pair a separate text-input keyboard: a keyboard cannot open itself when
     * a text field asks for typed input.
     */
    fun isVoiceInputImeDefault(): Boolean

    /** Enabled keyboards that can pair with Aegin Voice Input (never includes the Aegin IME itself). */
    fun listInputMethods(): List<InputMethodOption>
    fun currentInputMethodId(): String?
    fun showInputMethodPicker()
    fun openInputMethodSettings()
}

/**
 * AeginBridge: The Universal Multiplatform Runtime Interface (Kotlin equivalent of ReveilaBridge.js).
 */
object AeginBridge {
    val PREDEFINED_TASK_INTENTS: List<String> = listOf(
        "LOCAL_TEXT_TRANSFORM",
        "LOCAL_STRUCTURED_EXTRACT",
        "LOCAL_DEVICE_ACTION",
        "CLOUD_LIVE_RETRIEVAL",
        "CLOUD_DEEP_REASONING",
        "CLOUD_MULTI_STEP_AGENT"
    )

    val DEFAULT_LOCAL_INTENTS: List<String> = listOf(
        "LOCAL_TEXT_TRANSFORM",
        "LOCAL_STRUCTURED_EXTRACT",
        "LOCAL_DEVICE_ACTION"
    )

    val DEFAULT_CLOUD_INTENTS: List<String> = listOf(
        "LOCAL_TEXT_TRANSFORM",
        "LOCAL_STRUCTURED_EXTRACT",
        "LOCAL_DEVICE_ACTION",
        "CLOUD_LIVE_RETRIEVAL",
        "CLOUD_DEEP_REASONING",
        "CLOUD_MULTI_STEP_AGENT"
    )

    private val LEGACY_CLOUD_ONLY_INTENTS: Set<String> = setOf(
        "CLOUD_LIVE_RETRIEVAL",
        "CLOUD_DEEP_REASONING",
        "CLOUD_MULTI_STEP_AGENT"
    )

    private fun isLegacyCloudOnlyIntents(intents: List<String>): Boolean {
        if (intents.size != LEGACY_CLOUD_ONLY_INTENTS.size) return false
        return intents.map { it.trim().uppercase() }.toSet() == LEGACY_CLOUD_ONLY_INTENTS
    }

    fun formatIntentLabel(intentKey: String): String =
        AeginDisplayMapper.taskCategory(intentKey)

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = false
    }

    suspend fun startService(systemHome: String? = null): Boolean {
        return PlatformEngineBridge.startService(systemHome)
    }

    suspend fun getEngineStatus(): EngineStatus {
        return PlatformEngineBridge.getEngineStatus()
    }

    suspend fun getDeviceCapabilities(): DeviceCapabilityReport {
        return PlatformEngineBridge.getDeviceCapabilities()
    }

    suspend fun verifyModelPreflight(modelSizeBytes: Long): PreflightCheckResult {
        return PlatformEngineBridge.verifyModelPreflight(modelSizeBytes)
    }

    suspend fun getLocalModelCatalog(): List<LocalModelManifestEntry> {
        return PlatformEngineBridge.getLocalModelCatalog()
    }

    suspend fun checkLocalModelAvailability(modelName: String): LocalModelCheckResult {
        return PlatformEngineBridge.checkLocalModelAvailability(modelName)
    }

    suspend fun downloadLocalModel(modelName: String, deleteExistingModels: Boolean = true): Boolean {
        return PlatformEngineBridge.downloadLocalModel(modelName, deleteExistingModels)
    }

    suspend fun downloadCustomLocalModel(urlOrRepoPath: String, deleteExistingModels: Boolean = false): Boolean {
        return PlatformEngineBridge.downloadCustomLocalModel(urlOrRepoPath, deleteExistingModels)
    }

    /**
     * Parses and normalizes a user-supplied custom GGUF download URL or Hugging Face shorthand.
     * Supports:
     * - Direct HTTPS/HTTP `.gguf` URLs
     * - Hugging Face `/blob/` or `/resolve/` URLs (normalizing `/blob/` -> `/resolve/` and adding `?download=true`)
     * - Hugging Face shorthand: `owner/repo/resolve/main/model.gguf` or `owner/repo/model.gguf`
     */
    fun parseCustomGgufUrl(rawInput: String): CustomGgufSpec? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null

        val normalizedUrl = when {
            trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true) -> {
                var url = trimmed
                if (url.contains("huggingface.co/", ignoreCase = true)) {
                    url = url.replace("/blob/", "/resolve/")
                    if (!url.contains("download=")) {
                        url = if (url.contains('?')) "$url&download=true" else "$url?download=true"
                    }
                }
                url
            }
            // Reject other schemes like file://, javascript:, ftp://
            trimmed.contains("://") -> return null
            else -> {
                val cleaned = trimmed.trimStart('/')
                val segments = cleaned.split('/').filter { it.isNotEmpty() }
                if (segments.size < 3) return null
                val path = if (segments.size >= 5 && (segments[2].equals("resolve", ignoreCase = true) || segments[2].equals("blob", ignoreCase = true))) {
                    val rebuilt = segments.toMutableList()
                    rebuilt[2] = "resolve"
                    rebuilt.joinToString("/")
                } else {
                    "${segments[0]}/${segments[1]}/resolve/main/${segments.drop(2).joinToString("/")}"
                }
                val base = "https://huggingface.co/$path"
                if (base.contains("download=")) base else if (base.contains('?')) "$base&download=true" else "$base?download=true"
            }
        }

        val urlWithoutQuery = normalizedUrl.substringBefore('?').substringBefore('#')
        if (urlWithoutQuery.contains("..")) return null
        val rawFileSegment = urlWithoutQuery.substringAfterLast('/').trim()
        if (!rawFileSegment.endsWith(".gguf", ignoreCase = true)) return null
        if (rawFileSegment.length <= 5) return null

        val safeFilename = rawFileSegment.replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!safeFilename.endsWith(".gguf", ignoreCase = true) || safeFilename.startsWith(".")) return null

        val displayName = safeFilename.removeSuffix(".gguf").removeSuffix(".GGUF")
        return CustomGgufSpec(
            filename = safeFilename,
            downloadUrl = normalizedUrl,
            displayName = displayName
        )
    }

    suspend fun pauseLocalModelDownload(modelName: String = "") {
        PlatformEngineBridge.pauseLocalModelDownload(modelName)
    }

    suspend fun cancelLocalModelDownload(modelName: String = "") {
        PlatformEngineBridge.cancelLocalModelDownload(modelName)
    }

    fun observeLocalModelDownloadState(): StateFlow<LocalModelDownloadState> {
        return PlatformEngineBridge.observeLocalModelDownloadState()
    }

    fun parseModelManifest(rawJson: String): LocalModelManifest {
        return try {
            json.decodeFromString<LocalModelManifest>(rawJson)
        } catch (_: Exception) {
            LocalModelManifest()
        }
    }

    fun resolveManifestEntry(manifest: LocalModelManifest, modelNameOrId: String): LocalModelManifestEntry? {
        val target = modelNameOrId.trim()
        if (target.isEmpty()) return null
        val targetNoExt = target.removeSuffix(".gguf").removeSuffix(".GGUF")
        return manifest.models.firstOrNull { entry ->
            val fname = entry.effectiveFilename()
            fname.equals(target, ignoreCase = true) ||
                entry.modelId.equals(target, ignoreCase = true) ||
                entry.modelId.equals(targetNoExt, ignoreCase = true) ||
                fname.removeSuffix(".gguf").equals(targetNoExt, ignoreCase = true)
        }
    }

    fun modelsForTarget(manifest: LocalModelManifest, target: String): List<LocalModelManifestEntry> {
        return manifest.models.filter { it.supportsTarget(target) }
    }

    fun recommendedEntryForHardware(
        manifest: LocalModelManifest,
        target: String,
        totalRamGb: Double
    ): LocalModelManifestEntry? {
        val eligible = modelsForTarget(manifest, target)
            .filter { it.isCompatibleWithRam(totalRamGb) }
        if (eligible.isEmpty()) return null
        return eligible.firstOrNull { it.isDefaultForTarget(target) }
            ?: eligible.maxByOrNull { it.recommendedRamGb }
    }

    fun resolveVoiceModelEntry(manifest: LocalModelManifest, multilingual: Boolean): VoiceModelManifestEntry? {
        return manifest.voiceModels.firstOrNull { it.multilingual == multilingual }
            ?: manifest.voiceModels.firstOrNull()
    }

    fun buildVoiceModelDownloadUrl(manifest: LocalModelManifest, entry: VoiceModelManifestEntry): String {
        val repoPath = entry.repoPath.trim()
        val rawUrl = if (repoPath.startsWith("http://", ignoreCase = true) || repoPath.startsWith("https://", ignoreCase = true)) {
            repoPath
        } else {
            val base = manifest.downloadBaseUrl.trim().trimEnd('/')
            val path = repoPath.trimStart('/')
            if (base.isNotEmpty() && path.isNotEmpty()) "$base/$path" else ""
        }
        return rawUrl
    }

    fun resolveHardwarePolicy(manifest: LocalModelManifest, target: String): TargetHardwarePolicy {
        return manifest.hardwareRequirements.forTarget(target)
    }

    /**
     * Resolves the canonical sub-folder / URL sub-path for a downloadable category
     * (e.g., `llms`, `whisper`, `runtimes`, `plugins`, `libs`) from `models/manifest.json`.
     */
    fun resolveDownloadSubPath(manifest: LocalModelManifest, category: String): String {
        val norm = category.trim().lowercase()
        val mapped = manifest.downloadPaths[norm]?.trim()?.trim('/')
        return mapped?.takeIf { it.isNotEmpty() && !it.contains("..") && !it.contains('\\') } ?: norm
    }

    /**
     * Unified 3-tier remote download URL resolver (after checking local `${system.home}/downloads/<subPath>/<fileName>`):
     * 1. Dedicated host: `${download.base.url}/<subPath>/<fileName>` (takes precedence when configured)
     * 2. Cluster Lead:   `${cluster.leader.url}/api/cluster/downloads/<subPath>/<fileName>`
     * 3. Upstream entry: `upstreamUrl` from `models/manifest.json` (when standalone with no dedicated host)
     */
    fun resolveDownloadUrls(
        manifest: LocalModelManifest,
        category: String,
        fileName: String,
        downloadBaseUrl: String? = null,
        clusterLeaderUrl: String? = null,
        upstreamUrl: String? = null
    ): List<String> {
        val cleanFile = fileName.trim().trimStart('/')
        if (cleanFile.isEmpty()) return emptyList()
        val subPath = resolveDownloadSubPath(manifest, category)
        return buildList {
            val dedicated = downloadBaseUrl?.trim()?.trimEnd('/').orEmpty()
            if (dedicated.isNotEmpty()) {
                add("$dedicated/$subPath/$cleanFile")
            }
            val leader = clusterLeaderUrl?.trim()?.trimEnd('/').orEmpty()
            if (leader.isNotEmpty()) {
                add("$leader/api/cluster/downloads/$subPath/$cleanFile")
            }
            val upstream = upstreamUrl?.trim().orEmpty()
            if (upstream.isNotEmpty()) {
                add(upstream)
            }
        }.distinct()
    }

    fun resolveRuntimeEntry(manifest: LocalModelManifest, runtimeId: String): RuntimeManifestEntry? {
        return manifest.runtimes.firstOrNull { it.runtimeId.equals(runtimeId, ignoreCase = true) }
    }

    fun buildManifestDownloadUrl(manifest: LocalModelManifest, entry: LocalModelManifestEntry): String {
        val repoPath = entry.repoPath.trim()
        val rawUrl = if (repoPath.startsWith("http://", ignoreCase = true) || repoPath.startsWith("https://", ignoreCase = true)) {
            repoPath
        } else {
            val base = manifest.downloadBaseUrl.trim().trimEnd('/')
            val path = repoPath.trimStart('/')
            if (base.isNotEmpty() && path.isNotEmpty()) "$base/$path" else ""
        }
        if (rawUrl.isEmpty()) return ""
        return if (rawUrl.contains("huggingface.co", ignoreCase = true) && !rawUrl.contains("download=")) {
            if (rawUrl.contains('?')) "$rawUrl&download=true" else "$rawUrl?download=true"
        } else {
            rawUrl
        }
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes <= 0L) return "Unknown size"
        val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) {
            val tenths = ((gb * 10.0) + 0.5).toLong()
            return "${tenths / 10}.${tenths % 10} GB"
        }
        val mb = (bytes + (512L * 1024L)) / (1024L * 1024L)
        return "$mb MB"
    }

    suspend fun releaseLocalModel() {
        PlatformEngineBridge.releaseLocalModel()
    }

    suspend fun checkForAppUpdate(): AppUpdateStatus {
        return PlatformEngineBridge.checkForAppUpdate()
    }

    suspend fun downloadAndInstallAppUpdate(status: AppUpdateStatus): Pair<Boolean, String> {
        return PlatformEngineBridge.downloadAndInstallAppUpdate(status)
    }

    suspend fun invoke(component: String, method: String, params: List<String> = emptyList()): String {
        return PlatformEngineBridge.invoke(component, method, params)
    }

    fun normalizeSpaceId(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return "main-space"
        val unprefixed = when {
            trimmed.startsWith("space:", ignoreCase = true) -> trimmed.substring(6).trim()
            trimmed.startsWith("space-", ignoreCase = true) && trimmed.length > 6 -> trimmed.substring(6).trim()
            else -> trimmed
        }
        val slug = buildString {
            var prevDash = false
            for (ch in unprefixed.lowercase()) {
                if (ch in 'a'..'z' || ch in '0'..'9') {
                    append(ch)
                    prevDash = false
                } else if (!prevDash && isNotEmpty()) {
                    append('-')
                    prevDash = true
                }
            }
        }.trim('-')
        if (slug.isEmpty()) return "main-space"
        if (slug.startsWith("task-")) return "tasks"
        return slug
    }

    suspend fun getSpaceHistory(spaceId: String, limit: Int = 100): List<SpaceMessageEntry> {
        return try {
            val raw = invoke(
                "OrchestrationService",
                "getSpaceHistoryJson",
                listOf(spaceId, limit.toString())
            )
            if (raw.isBlank() || raw == "null") return emptyList()
            val arr = json.parseToJsonElement(raw).jsonArray
            val parsed = arr.mapNotNull { elem ->
                try {
                    val obj = elem.jsonObject
                    val role = obj["role"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val content = obj["content"]?.jsonPrimitive?.contentOrNull ?: ""
                    val msgSpace = obj["spaceId"]?.jsonPrimitive?.contentOrNull ?: normalizeSpaceId(spaceId)
                    val ts = obj["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L
                    SpaceMessageEntry(role = role, content = content, spaceId = msgSpace, timestamp = ts)
                } catch (_: Exception) {
                    null
                }
            }
            trimSpaceHistoryToLastSummary(parsed)
        } catch (_: Exception) {
            emptyList()
        }
    }

    const val CONVERSATION_SUMMARY_PREFIX: String = "Earlier conversation summary:"
    const val CONTEXT_RESET_MARKER_PREFIX: String = "[[AEGIN_CONTEXT_RESET]]"

    fun isConversationSummaryEntry(entry: SpaceMessageEntry): Boolean =
        entry.role.equals("SYSTEM", ignoreCase = true) &&
            entry.content.trim().startsWith(CONVERSATION_SUMMARY_PREFIX, ignoreCase = true)

    fun isContextResetEntry(entry: SpaceMessageEntry): Boolean =
        entry.role.equals("SYSTEM", ignoreCase = true) &&
            entry.content.trim().startsWith(CONTEXT_RESET_MARKER_PREFIX, ignoreCase = true)

    fun extractConversationSummaryText(rawContent: String): String {
        val trimmed = rawContent.trim()
        val body = if (trimmed.startsWith(CONVERSATION_SUMMARY_PREFIX, ignoreCase = true)) {
            trimmed.substring(CONVERSATION_SUMMARY_PREFIX.length).trim()
        } else {
            trimmed
        }
        return formatSummaryBody(body)
    }

    private fun formatSummaryBody(body: String): String {
        val cleaned = body.trim()
            .removePrefix("```json").removePrefix("```markdown").removePrefix("```")
            .removeSuffix("```").trim()
        if (cleaned.isBlank()) return ""

        // Unwrap a top-level JSON summary envelope (e.g. {"status":"COMPLETED","result":"..."} or {"summary":"..."})
        if (cleaned.startsWith("{")) {
            val unwrapped = unwrapJsonTextField(cleaned)
            if (!unwrapped.isNullOrBlank()) return unwrapped
        }

        // Clean legacy pipe-delimited extractive summaries that may embed raw assistant JSON
        if (cleaned.contains(" | ") && (cleaned.contains("Assistant: {") || cleaned.contains("User: "))) {
            val formattedBullets = cleaned.split(" | ").mapNotNull { segment ->
                val seg = segment.trim()
                when {
                    seg.startsWith("User:", ignoreCase = true) -> {
                        val content = seg.substringAfter(":").trim()
                        if (content.startsWith("The AI has requested to call tools") ||
                            content.startsWith("Authorized tool execution finished")
                        ) null else "- **User:** $content"
                    }
                    seg.startsWith("Assistant:", ignoreCase = true) -> {
                        val rawAns = seg.substringAfter(":").trim()
                        val unwrapped = unwrapJsonTextField(rawAns) ?: rawAns
                        if (unwrapped.isBlank() || unwrapped.startsWith("{")) null
                        else "- **Aegin:** $unwrapped"
                    }
                    seg.isNotBlank() -> "- $seg"
                    else -> null
                }
            }
            if (formattedBullets.isNotEmpty()) {
                return formattedBullets.joinToString("\n")
            }
        }
        return cleaned
    }

    private fun unwrapJsonTextField(raw: String): String? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val obj = parsePossiblyNestedObject(json.parseToJsonElement(trimmed))
            obj["summary"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                ?: obj["answer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                ?: obj["result"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                ?: obj["reasoning"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
        } catch (_: Exception) {
            // Handle truncated JSON from legacy 120-char extractive clipping
            val fieldRegex = Regex("\"(?:summary|answer|result|reasoning)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)")
            fieldRegex.find(trimmed)?.groupValues?.get(1)
                ?.replace("\\n", "\n")
                ?.replace("\\\"", "\"")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        }
    }

    /**
     * Limits space history for UI display so it starts at the most recent persisted
     * conversation summary (if any) and includes all turns after it, excluding any older
     * pre-summary messages and unrelated system messages.
     */
    fun trimSpaceHistoryToLastSummary(history: List<SpaceMessageEntry>): List<SpaceMessageEntry> {
        if (history.isEmpty()) return emptyList()
        val lastSummaryIdx = history.indexOfLast { isConversationSummaryEntry(it) }
        val scoped = if (lastSummaryIdx >= 0) history.drop(lastSummaryIdx) else history
        return scoped.filter { entry ->
            isConversationSummaryEntry(entry) ||
                isContextResetEntry(entry) ||
                entry.role.equals("USER", ignoreCase = true) ||
                entry.role.equals("ASSISTANT", ignoreCase = true)
        }
    }

    suspend fun listSpaces(): List<SpaceThreadSummary> {
        return try {
            val raw = invoke("OrchestrationService", "listSpacesJson", emptyList())
            if (raw.isBlank() || raw == "null") return emptyList()
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { elem ->
                try {
                    val obj = elem.jsonObject
                    val sid = obj["spaceId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    SpaceThreadSummary(
                        spaceId = sid,
                        spaceName = obj["spaceName"]?.jsonPrimitive?.contentOrNull ?: sid,
                        latestSessionId = obj["latestSessionId"]?.jsonPrimitive?.contentOrNull ?: "",
                        summary = obj["summary"]?.jsonPrimitive?.contentOrNull ?: "",
                        messageCount = obj["messageCount"]?.jsonPrimitive?.intOrNull ?: 0,
                        lastMessagePreview = obj["lastMessagePreview"]?.jsonPrimitive?.contentOrNull ?: "",
                        updatedAt = obj["updatedAt"]?.jsonPrimitive?.longOrNull ?: 0L
                    )
                } catch (_: Exception) {
                    null
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun selectRecentSpacesForStrip(
        persistedSpaces: List<SpaceThreadSummary>,
        activeSpaceId: String,
        activeSpaceName: String,
        maxCount: Int = 3
    ): List<SpaceThreadSummary> {
        if (maxCount <= 0) return emptyList()
        val normalizedActiveId = normalizeSpaceId(activeSpaceId)
        val sortedUnique = linkedMapOf<String, SpaceThreadSummary>()

        for (space in persistedSpaces.sortedByDescending { it.updatedAt }) {
            val key = normalizeSpaceId(space.spaceId)
            if (!sortedUnique.containsKey(key)) {
                val displayName = if (key == "main-space") "Assistant" else space.spaceName
                sortedUnique[key] = space.copy(spaceId = key, spaceName = displayName)
            }
        }

        val mainEntry = (sortedUnique["main-space"] ?: SpaceThreadSummary(
            spaceId = "main-space",
            spaceName = "Assistant"
        )).copy(spaceId = "main-space", spaceName = "Assistant")

        val others = sortedUnique.values.filter { it.spaceId != "main-space" }
        val result = mutableListOf(mainEntry)
        result.addAll(others.take((maxCount - 1).coerceAtLeast(0)))

        if (normalizedActiveId != "main-space" && maxCount > 1 && result.none { it.spaceId == normalizedActiveId }) {
            val activeEntry = sortedUnique[normalizedActiveId] ?: SpaceThreadSummary(
                spaceId = normalizedActiveId,
                spaceName = activeSpaceName.ifBlank { normalizedActiveId }
            )
            if (result.size >= maxCount) {
                result[result.lastIndex] = activeEntry
            } else {
                result.add(activeEntry)
            }
        }
        return result
    }

    suspend fun getSpaceSummary(spaceId: String): String {
        return try {
            val raw = invoke("AgentSessionManager", "getSpaceSummary", listOf(spaceId))
            if (raw == "null") "" else raw
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun clearSpace(spaceId: String) {
        try {
            invoke("OrchestrationService", "clearSpace", listOf(spaceId))
        } catch (_: Exception) {
        }
    }

    /**
     * Marks all prior messages in [spaceId] as excluded from future LLM prompts ("Do Not Include In Context")
     * without deleting visible chat history or immutable audit logs.
     */
    suspend fun resetSpaceContext(spaceId: String, spaceName: String? = null): Boolean {
        return try {
            val raw = invoke("AgenticFabric", "resetSpaceContext", listOf(spaceId, spaceName ?: ""))
            raw.trim().equals("true", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    fun streamPrompt(
        prompt: String,
        sessionId: String?,
        prevSummary: String?,
        assistantMode: String? = null,
        spaceId: String? = null,
        spaceName: String? = null,
        onSessionId: (String) -> Unit = {}
    ): Flow<String> = flow {
        var emitted = false
        PlatformEngineBridge.streamAgent(prompt, sessionId, prevSummary, assistantMode, spaceId, spaceName).collect { chunk ->
            val trimmed = chunk.trimStart()
            if (trimmed.startsWith("{") && trimmed.contains("\"__session_meta__\"")) {
                val (_, newSessionId) = parseAgentResponse(chunk, sessionId)
                if (!newSessionId.isNullOrBlank()) {
                    onSessionId(newSessionId)
                }
            } else if (trimmed.startsWith("{") && (trimmed.contains("\"answer\"") || trimmed.contains("\"result\""))) {
                emitted = true
                val (answer, newSessionId) = parseAgentResponse(chunk, sessionId)
                if (!newSessionId.isNullOrBlank()) {
                    onSessionId(newSessionId)
                }
                emit(answer)
            } else {
                emitted = true
                emit(chunk)
            }
        }
        if (!emitted) {
            val (answer, newSessionId) = if (!spaceId.isNullOrBlank()) {
                askAgentInSpace(prompt, spaceId, spaceName, sessionId, prevSummary, assistantMode)
            } else {
                askAgent(prompt, sessionId, prevSummary, assistantMode)
            }
            if (!newSessionId.isNullOrBlank()) {
                onSessionId(newSessionId)
            }
            emit(answer)
        }
    }

    suspend fun askAgentInSpace(
        prompt: String,
        spaceId: String,
        spaceName: String? = null,
        sessionId: String? = null,
        prevSummary: String? = null,
        assistantMode: String? = null
    ): Pair<String, String?> {
        val parsed = askAgentInSpaceDetailed(prompt, spaceId, spaceName, sessionId, prevSummary, assistantMode)
        return Pair(parsed.text, parsed.sessionId)
    }

    suspend fun askAgentInSpaceDetailed(
        prompt: String,
        spaceId: String,
        spaceName: String? = null,
        sessionId: String? = null,
        prevSummary: String? = null,
        assistantMode: String? = null
    ): ParsedAgentReply {
        val raw = invoke(
            "AgenticFabric",
            "askAgentInSpace",
            listOf(
                prompt,
                spaceId,
                spaceName ?: "",
                sessionId ?: "",
                prevSummary ?: "",
                assistantMode ?: ""
            )
        )
        return parseAgentReplyWithAttachment(raw, sessionId)
    }

    /**
     * Same as [askAgentInSpaceDetailed], additionally delivering the governance-checked answer text live as it
     * streams from cloud models via [onLiveText] (full text so far). The returned reply is always authoritative.
     */
    suspend fun askAgentInSpaceStreaming(
        prompt: String,
        spaceId: String,
        spaceName: String? = null,
        sessionId: String? = null,
        prevSummary: String? = null,
        assistantMode: String? = null,
        onLiveText: (String) -> Unit
    ): ParsedAgentReply {
        val unsubscribe = PlatformEngineBridge.subscribeLiveAnswer(spaceId, onLiveText)
        try {
            return askAgentInSpaceDetailed(prompt, spaceId, spaceName, sessionId, prevSummary, assistantMode)
        } finally {
            unsubscribe()
        }
    }

    suspend fun askAgent(
        prompt: String,
        sessionId: String?,
        prevSummary: String?,
        assistantMode: String? = null
    ): Pair<String, String?> {
        val raw = if (!assistantMode.isNullOrBlank()) {
            invoke(
                "AgenticFabric",
                "askAgentWithMode",
                listOf(prompt, sessionId ?: "", prevSummary ?: "", assistantMode)
            )
        } else {
            invoke(
                "AgenticFabric",
                "askAgent",
                listOf(prompt, sessionId ?: "", prevSummary ?: "")
            )
        }
        return parseAgentResponse(raw, sessionId)
    }

    fun parseAgentReplyText(raw: String): Pair<String, String?> = parseAgentResponse(raw, null)

    fun parseAgentReplyWithAttachment(raw: String, fallbackSessionId: String? = null): ParsedAgentReply {
        val candidate = stripJsonCodeFence(raw)
        return try {
            val element = json.parseToJsonElement(candidate)
            val obj = parsePossiblyNestedObject(element)
            val rawAnswer = obj["answer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                ?: obj["result"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                ?: obj["reasoning"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                ?: raw
            val answer = unwrapNestedProtocolEnvelope(rawAnswer)
            val newSessionId = obj["sessionId"]?.jsonPrimitive?.contentOrNull ?: fallbackSessionId
            val attachment = parseToolAttachment(obj["toolAttachment"])
            val errorCode = obj["errorCode"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            val statusStr = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val retryableFlag = obj["retryable"]?.jsonPrimitive?.booleanOrNull == true ||
                errorCode == "AI_LOOP_TIMEOUT" ||
                errorCode == "CONNECTIVITY_ERROR" ||
                (statusStr.equals("FAILED", ignoreCase = true) && looksLikeConnectivityError(answer))
            ParsedAgentReply(
                text = answer,
                sessionId = newSessionId,
                attachment = attachment,
                retryable = retryableFlag,
                errorCode = errorCode
            )
        } catch (_: Exception) {
            val unwrapped = unwrapNestedProtocolEnvelope(raw)
            ParsedAgentReply(
                text = unwrapped,
                sessionId = fallbackSessionId,
                attachment = null,
                retryable = looksLikeConnectivityError(unwrapped),
                errorCode = null
            )
        }
    }

    fun looksLikeConnectivityError(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("check your internet") ||
            lower.contains("connectivity and retry") ||
            lower.contains("timed out") ||
            lower.contains("unknownhostexception") ||
            lower.contains("sockettimeoutexception") ||
            lower.contains("connectexception") ||
            lower.contains("unreachable") ||
            lower.contains("llm invocation failure") ||
            lower.contains("failed to get response from llm")
    }

    private fun stripJsonCodeFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        if (firstNewline < 0) return trimmed
        val body = trimmed.substring(firstNewline + 1)
        val closing = body.lastIndexOf("```")
        return (if (closing >= 0) body.substring(0, closing) else body).trim()
    }

    private fun unwrapNestedProtocolEnvelope(text: String): String {
        var current = text
        repeat(2) {
            val unfenced = stripJsonCodeFence(current)
            if (!unfenced.startsWith("{")) return current
            val parsed = if (unfenced.endsWith("}")) {
                try {
                    val obj = parsePossiblyNestedObject(json.parseToJsonElement(unfenced))
                    val hasProtocolKey = obj.containsKey("status") || obj.containsKey("confidence-score") || obj.containsKey("reasoning")
                    if (hasProtocolKey) {
                        obj["result"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                            ?: obj["answer"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            } ?: extractMalformedProtocolEnvelopeResult(unfenced)

            if (parsed != null) {
                current = parsed
            } else {
                return current
            }
        }
        return current
    }

    /**
     * Resilient fallback extractor when an LLM emits an internal Reveila protocol JSON envelope
     * containing unescaped quotes (e.g. `"school assembly headlines"` inside `"result"`) or truncation
     * that causes strict JSON parsing to fail.
     */
    internal fun extractMalformedProtocolEnvelopeResult(raw: String): String? {
        val clean = raw.trim()
        if (!clean.startsWith("{")) return null
        val hasStatus = Regex("\"status\"\\s*:\\s*\"(?:COMPLETED|TOOL[ _]CALL|ESCALATE|FAILED|INSUFFICIENT[ _]CONTEXT)\"", RegexOption.IGNORE_CASE)
            .containsMatchIn(clean)
        val hasMeta = Regex("\"(?:reasoning|confidence[-_]score|tool[_-]calls?)\"\\s*:", RegexOption.IGNORE_CASE)
            .containsMatchIn(clean)
        if (!hasStatus || !hasMeta) return null

        val startMatch = Regex("\"(?:result|answer)\"\\s*:\\s*\"", RegexOption.IGNORE_CASE).find(clean)
            ?: Regex("\"reasoning\"\\s*:\\s*\"", RegexOption.IGNORE_CASE).find(clean)
            ?: return null
        val contentStart = startMatch.range.last + 1
        if (contentStart >= clean.length) return null

        val tail = clean.substring(contentStart)
        val nextKeyMatch = Regex(
            "\"\\s*,\\s*\"(?:confidence[-_]score|reasoning|status|tool[_-]calls?|toolAttachment|sessionId|errorCode|retryable)\"\\s*:",
            RegexOption.IGNORE_CASE
        ).find(tail)
        val rawValue = when {
            nextKeyMatch != null -> tail.substring(0, nextKeyMatch.range.first)
            else -> {
                val endMatch = Regex("\"\\s*\\}\\s*$").find(tail)
                if (endMatch != null) tail.substring(0, endMatch.range.first) else tail.trimEnd('"', '}', ' ', '\n', '\r')
            }
        }
        return unescapeJsonFragment(rawValue).trim().takeIf { it.isNotBlank() && it != "null" }
    }

    private fun unescapeJsonFragment(fragment: String): String {
        val sb = StringBuilder(fragment.length)
        var i = 0
        while (i < fragment.length) {
            val ch = fragment[i]
            if (ch == '\\' && i + 1 < fragment.length) {
                when (val next = fragment[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    else -> { sb.append(ch); sb.append(next); i += 2 }
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun parseToolAttachment(element: JsonElement?): ChatToolAttachment? {
        if (element == null) return null
        return try {
            val obj = parsePossiblyNestedObject(element)
            val tool = obj["tool"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val rawHtml = obj["rawHtml"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (tool.isBlank() && url.isBlank() && rawHtml.isBlank()) return null
            ChatToolAttachment(
                tool = tool.ifBlank { "virtual_browser" },
                url = url,
                title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                statusCode = obj["statusCode"]?.jsonPrimitive?.intOrNull ?: 200,
                lastAction = obj["lastAction"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                contentPreview = obj["contentPreview"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                rawHtml = rawHtml
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseAgentResponse(raw: String, fallbackSessionId: String?): Pair<String, String?> {
        val parsed = parseAgentReplyWithAttachment(raw, fallbackSessionId)
        return Pair(parsed.text, parsed.sessionId)
    }

    private fun parsePossiblyNestedObject(element: JsonElement): JsonObject {
        val obj = element.jsonObject
        val nvp = obj["nameValuePairs"]
        if (nvp is JsonObject) {
            return nvp
        }
        return obj
    }

    suspend fun getBiometricSupportStatus(): BiometricSupportStatus =
        PlatformEngineBridge.getBiometricSupportStatus()

    suspend fun authenticateBiometric(): Boolean = PlatformEngineBridge.authenticateBiometric()

    fun saveSensitiveData(data: String) = PlatformEngineBridge.saveSensitiveData(data)

    suspend fun triggerEmergencyStop(): Boolean = PlatformEngineBridge.triggerEmergencyStop()

    suspend fun setVaultFolder(folderPath: String, focusKeywords: String = ""): VaultScanResult {
        return PlatformEngineBridge.setVaultFolder(folderPath, focusKeywords)
    }

    suspend fun getVaultFolder(): VaultFolderConfig {
        return PlatformEngineBridge.getVaultFolder()
    }

    suspend fun getAiDocsFolder(): AiDocsFolderConfig {
        return PlatformEngineBridge.getAiDocsFolder()
    }

    suspend fun setAiDocsFolder(folderPath: String): AiDocsFolderConfig {
        return PlatformEngineBridge.setAiDocsFolder(folderPath)
    }

    suspend fun resetAiDocsFolderToDefault(): AiDocsFolderConfig {
        return PlatformEngineBridge.resetAiDocsFolderToDefault()
    }

    suspend fun ensureVaultDirectory(folderPath: String): String {
        return PlatformEngineBridge.ensureVaultDirectory(folderPath)
    }

    suspend fun listVaultDirectories(parentPath: String): List<String> {
        return PlatformEngineBridge.listVaultDirectories(parentPath)
    }

    suspend fun createVaultDirectory(parentPath: String, newFolderName: String): String {
        return PlatformEngineBridge.createVaultDirectory(parentPath, newFolderName)
    }

    suspend fun pickSystemFolder(): String? {
        return PlatformEngineBridge.pickSystemFolder()
    }

    suspend fun importFilesToVault(): VaultImportResult {
        return PlatformEngineBridge.importFilesToVault()
    }

    suspend fun importFilesToSpaceWorkingDocs(spaceId: String): VaultImportResult {
        return PlatformEngineBridge.importFilesToSpaceWorkingDocs(spaceId)
    }

    suspend fun buildSpaceWorkingDocsPromptContext(spaceId: String, maxTotalChars: Int = 20_000): String {
        return PlatformEngineBridge.buildSpaceWorkingDocsPromptContext(spaceId, maxTotalChars)
    }

    suspend fun scanVault(): VaultScanResult {
        return PlatformEngineBridge.scanVault()
    }

    suspend fun getVaultStats(): VaultStats {
        return PlatformEngineBridge.getVaultStats()
    }

    fun parseKnowledgeDocumentsJson(rawJson: String): List<KnowledgeFileItem> {
        if (rawJson.isBlank() || rawJson == "null") return emptyList()
        return try {
            val arr = json.parseToJsonElement(rawJson).jsonArray
            arr.mapNotNull { el ->
                try {
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val rel = (obj["relativePath"]?.jsonPrimitive?.contentOrNull ?: id)
                        .replace('\\', '/')
                        .trimStart('/')
                    if (rel.isEmpty()) return@mapNotNull null
                    val folder = if ('/' in rel) rel.substringBeforeLast('/') else ""
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: rel.substringAfterLast('/')
                    KnowledgeFileItem(
                        id = id.ifEmpty { rel },
                        title = title,
                        relativePath = rel,
                        folderPath = folder,
                        chunkCount = obj["chunkCount"]?.jsonPrimitive?.intOrNull ?: 0,
                        length = obj["length"]?.jsonPrimitive?.intOrNull ?: 0
                    )
                } catch (_: Exception) {
                    null
                }
            }.sortedBy { it.relativePath.lowercase() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun buildKnowledgeFolderSummaries(files: List<KnowledgeFileItem>): List<KnowledgeFolderSummary> {
        if (files.isEmpty()) return emptyList()
        val countsByScope = linkedMapOf<String, Int>()
        val rootCount = files.count { !it.relativePath.contains('/') }
        if (rootCount > 0) {
            countsByScope["__ROOT__"] = rootCount
        }
        val allDirs = mutableSetOf<String>()
        for (file in files) {
            val rel = file.relativePath
            var idx = rel.indexOf('/')
            while (idx > 0) {
                allDirs.add(rel.substring(0, idx))
                idx = rel.indexOf('/', idx + 1)
            }
        }
        for (dir in allDirs.sortedBy { it.lowercase() }) {
            val prefix = "$dir/"
            countsByScope[prefix] = files.count { it.relativePath.startsWith(prefix, ignoreCase = true) }
        }
        return countsByScope.map { (scopeKey, count) ->
            val label = if (scopeKey == "__ROOT__") "(Root Files)" else scopeKey.trimEnd('/')
            KnowledgeFolderSummary(
                scopeKey = scopeKey,
                displayName = label,
                fileCount = count
            )
        }
    }

    suspend fun listKnowledgeFiles(): List<KnowledgeFileItem> {
        return try {
            val raw = invoke("KnowledgeVault", "getDocumentsJson", emptyList())
            parseKnowledgeDocumentsJson(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun setVaultSearchScope(scopePaths: List<String>) {
        try {
            val csv = scopePaths.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            invoke("KnowledgeVault", "setSearchScope", listOf(csv))
        } catch (_: Exception) {
        }
    }

    fun getStorageItem(key: String): String? = PlatformEngineBridge.getStorageItem(key)

    fun setStorageItem(key: String, value: String) = PlatformEngineBridge.setStorageItem(key, value)

    fun clearStorage() = PlatformEngineBridge.clearStorage()

    suspend fun factoryResetEnvironment(): Pair<Boolean, String> =
        PlatformEngineBridge.factoryResetEnvironment()

    suspend fun getConfiguredCloudProvider(): String? {
        try {
            val configured = invoke("LlmProviderFactory", "getConfiguredCloudProvider", emptyList())
            if (configured.isNotBlank() && configured != "null") {
                return configured.trim()
            }
        } catch (_: Exception) {
        }

        val geminiKey = getStorageItem("gemini_api_key")
        if (!geminiKey.isNullOrBlank()) return "Google Gemini"
        val openaiKey = getStorageItem("openai_api_key")
        if (!openaiKey.isNullOrBlank()) return "OpenAI"
        val deepseekKey = getStorageItem("deepseek_api_key")
        if (!deepseekKey.isNullOrBlank()) return "DeepSeek"
        val qwenKey = getStorageItem("qwen_api_key")
        if (!qwenKey.isNullOrBlank()) return "Qwen"

        try {
            val rawLlm = invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
            val (providers, _, _) = parseLlmSettingsJson(rawLlm)
            for (p in providers) {
                if (p.name == "On-Device Model" || p.type.equals("Local", ignoreCase = true) || p.name == "Disable" || p.name == "Custom") continue
                if (p.apiKey.isNotBlank() && !p.apiKey.startsWith("REF:")) {
                    return p.name
                }
            }
        } catch (_: Exception) {
        }

        return null
    }

    suspend fun isCloudConfigured(): Boolean {
        return getConfiguredCloudProvider() != null
    }

    fun parseLlmSettingsJson(
        rawJson: String,
        capabilities: DeviceCapabilityReport? = null
    ): Triple<List<LlmProviderConfig>, String, String> {
        val defaultLocalModel = capabilities?.recommendedModel
            ?.takeIf { capabilities.canRunLocalGguf && it.endsWith(".gguf", ignoreCase = true) }
            ?: ModelTierCatalog.MODEL_3B
        val defaultStandard = listOf(
            LlmProviderConfig(
                name = "On-Device Model",
                type = "Local",
                provider = "",
                endpoint = "local://on-device",
                model = defaultLocalModel,
                modelOptions = ModelTierCatalog.standardProfiles,
                temperature = 0.7,
                apiKey = "",
                intentOptions = DEFAULT_LOCAL_INTENTS
            ),
            LlmProviderConfig(
                name = "Google Gemini",
                type = "Cloud",
                provider = "Gemini",
                endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                model = "gemini-1.5-flash",
                modelOptions = listOf("gemini-1.5-flash", "gemini-2.0-flash", "gemini-3-flash"),
                temperature = 0.1,
                apiKey = "",
                intentOptions = DEFAULT_CLOUD_INTENTS
            ),
            LlmProviderConfig(
                name = "OpenAI",
                type = "Cloud",
                provider = "OpenAI",
                endpoint = "https://api.openai.com/v1/chat/completions",
                model = "gpt-4o-mini",
                modelOptions = listOf("gpt-4o-mini", "gpt-4o"),
                temperature = 0.7,
                apiKey = "",
                intentOptions = DEFAULT_CLOUD_INTENTS
            ),
            LlmProviderConfig(
                name = "DeepSeek",
                type = "Cloud",
                provider = "DeepSeek",
                endpoint = "https://api.deepseek.com/chat/completions",
                model = "deepseek-chat",
                modelOptions = listOf("deepseek-chat", "deepseek-reasoner"),
                temperature = 0.7,
                apiKey = "",
                intentOptions = DEFAULT_CLOUD_INTENTS
            ),
            LlmProviderConfig(
                name = "Qwen",
                type = "Cloud",
                provider = "Qwen",
                endpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                model = "qwen-plus",
                modelOptions = listOf("qwen-plus", "qwen-turbo", "qwen-max"),
                temperature = 0.7,
                apiKey = "",
                intentOptions = DEFAULT_CLOUD_INTENTS
            )
        )

        return try {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val onboardedArr = (root["onboarded.providers"] ?: root["onboarded_providers"])?.jsonArray
            val parsedList = mutableListOf<LlmProviderConfig>()

            if (onboardedArr != null) {
                for (item in onboardedArr) {
                    val p = item.jsonObject
                    val name = (p["Name"] ?: p["name"])?.jsonPrimitive?.contentOrNull ?: continue
                    val rawType = (p["Type"] ?: p["type"])?.jsonPrimitive?.contentOrNull ?: ""
                    var providerField = (p["Provider"] ?: p["provider"])?.jsonPrimitive?.contentOrNull ?: ""
                    val isSelfHosted = rawType.equals("self-hosted", ignoreCase = true) ||
                        rawType.equals("selfhosted", ignoreCase = true)
                    val isLocal = !isSelfHosted && (
                        rawType.equals("local", ignoreCase = true) ||
                            rawType.contains("llama", ignoreCase = true) ||
                            rawType.contains("ondevice", ignoreCase = true) ||
                            name == "On-Device Model"
                        )
                    val type = when {
                        isLocal -> "Local"
                        isSelfHosted -> "Self-Hosted"
                        else -> "Cloud"
                    }
                    if (providerField.isBlank() && !isLocal) {
                        providerField = when {
                            isSelfHosted -> "OpenAI"
                            rawType.contains("gemini", ignoreCase = true) || name.contains("gemini", ignoreCase = true) -> "Gemini"
                            rawType.contains("deepseek", ignoreCase = true) || name.contains("deepseek", ignoreCase = true) -> "DeepSeek"
                            rawType.contains("qwen", ignoreCase = true) || name.contains("qwen", ignoreCase = true) -> "Qwen"
                            rawType.contains("openai", ignoreCase = true) || name.contains("openai", ignoreCase = true) -> "OpenAI"
                            else -> name
                        }
                    }
                    val endpoint = (p["Endpoint"] ?: p["endpoint"])?.jsonPrimitive?.contentOrNull ?: ""
                    val model = (p["Model"] ?: p["model"])?.jsonPrimitive?.contentOrNull ?: ""
                    val optionsArr = (p["Model.Options"] ?: p["model.options"] ?: p["model_options"])?.jsonArray
                    val options = optionsArr?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
                    val temp = (p["Temperature"] ?: p["temperature"])?.jsonPrimitive?.doubleOrNull ?: 0.7
                    val apiKey = (p["Api.Key"] ?: p["api.key"] ?: p["API.Key"] ?: p["apiKey"])?.jsonPrimitive?.contentOrNull ?: ""
                    val intentArr = (p["Intent.Options"] ?: p["intent.options"] ?: p["intent_options"])?.jsonArray
                    val parsedIntents = intentArr
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()
                    val effectiveIntents = if (parsedIntents.isNotEmpty()) {
                        if (!isLocal && !isSelfHosted && isLegacyCloudOnlyIntents(parsedIntents)) {
                            DEFAULT_CLOUD_INTENTS
                        } else {
                            parsedIntents
                        }
                    } else if (isLocal || isSelfHosted) {
                        DEFAULT_LOCAL_INTENTS
                    } else {
                        DEFAULT_CLOUD_INTENTS
                    }
                    val tested = (p["Tested"] ?: p["tested"])?.jsonPrimitive?.booleanOrNull ?: false
                    val testedFp = (p["Tested.Fingerprint"] ?: p["tested.fingerprint"])?.jsonPrimitive?.contentOrNull ?: ""
                    val costTier = (p["Cost.Tier"] ?: p["cost.tier"] ?: p["costTier"])?.jsonPrimitive?.contentOrNull?.trim() ?: ""
                    val costPer1M = (p["Cost.Per1MTokens"] ?: p["cost.per1m.tokens"] ?: p["costPer1MTokens"])?.jsonPrimitive?.doubleOrNull
                    val modelPricingObj = (p["Model.Pricing"] ?: p["model.pricing"] ?: p["modelPricing"] ?: p["Cost.Per1MTokens.ByModel"]) as? kotlinx.serialization.json.JsonObject
                    val modelPricing: Map<String, Double> = modelPricingObj?.entries?.mapNotNull { (k, v) ->
                        val price = (v as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull?.takeIf { it >= 0.0 } ?: return@mapNotNull null
                        k.trim() to price
                    }?.toMap().orEmpty()
                    val perfTier = (p["Performance.Tier"] ?: p["performance.tier"] ?: p["performanceTier"])?.jsonPrimitive?.contentOrNull?.trim() ?: ""
                    parsedList.add(
                        LlmProviderConfig(
                            name = name,
                            type = type,
                            provider = if (isLocal) "" else providerField,
                            endpoint = endpoint,
                            model = model,
                            modelOptions = options,
                            temperature = temp,
                            apiKey = if (isLocal) "" else apiKey,
                            intentOptions = effectiveIntents,
                            tested = tested,
                            testedFingerprint = testedFp,
                            costTier = costTier,
                            costPer1MTokens = costPer1M,
                            modelPricing = modelPricing,
                            performanceTier = perfTier
                        )
                    )
                }
            }

            if (onboardedArr == null) {
                for (def in defaultStandard) {
                    if (parsedList.none { it.name.equals(def.name, ignoreCase = true) }) {
                        parsedList.add(def)
                    }
                }
            } else if (parsedList.none { it.name.equals("On-Device Model", ignoreCase = true) }) {
                parsedList.add(0, defaultStandard.first())
            }

            val legacyWorkerMap = mapOf(
                "OpenAiProvider" to "OpenAI",
                "AnthropicProvider" to "Anthropic",
                "GeminiProvider" to "Google Gemini",
                "OnDeviceProvider" to "On-Device Model"
            )
            val legacyGovMap = legacyWorkerMap + ("" to "Disable")

            var worker = root["ai.worker.llm"]?.jsonPrimitive?.contentOrNull ?: "On-Device Model"
            worker = legacyWorkerMap[worker] ?: worker.ifBlank { "On-Device Model" }

            var gov = root["ai.governance.llm"]?.jsonPrimitive?.contentOrNull ?: "Disable"
            gov = legacyGovMap[gov] ?: gov.ifBlank { "Disable" }

            Triple(parsedList, worker, gov)
        } catch (_: Exception) {
            Triple(defaultStandard, "On-Device Model", "Disable")
        }
    }

    fun extractAssistantLlm(rawJson: String): String {
        return try {
            val root = json.parseToJsonElement(rawJson).jsonObject
            root["ai.assistant.llm"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun providerToConfigJson(
        p: LlmProviderConfig,
        localModelReadyHint: Boolean? = null
    ): String {
        val isLocal = p.type.equals("Local", ignoreCase = true) || p.name == "On-Device Model"
        val isSelfHosted = p.type.equals("Self-Hosted", ignoreCase = true)
        val typeVal = when {
            isLocal -> "Local"
            isSelfHosted -> "Self-Hosted"
            else -> "Cloud"
        }
        val opts = p.modelOptions.joinToString(",") { "\"${escapeJson(it)}\"" }
        val intentList = p.intentOptions.ifEmpty {
            if (isLocal || isSelfHosted) DEFAULT_LOCAL_INTENTS else DEFAULT_CLOUD_INTENTS
        }
        val intentOpts = intentList.joinToString(",") { "\"${escapeJson(it)}\"" }
        val providerLine = if (!isLocal && p.provider.isNotBlank()) {
            "\n              \"Provider\": \"${escapeJson(p.provider)}\","
        } else ""
        val apiKeyLine = if (!isLocal) {
            ",\n              \"Api.Key\": \"${escapeJson(p.apiKey)}\""
        } else ""
        val localReadyLine = if (localModelReadyHint != null) {
            ",\n              \"localModelReady\": $localModelReadyHint"
        } else ""
        val costTierLine = if (p.costTier.isNotBlank()) {
            ",\n              \"Cost.Tier\": \"${escapeJson(p.costTier)}\""
        } else ""
        val costPer1MLine = if (p.costPer1MTokens != null && p.costPer1MTokens >= 0.0) {
            ",\n              \"Cost.Per1MTokens\": ${p.costPer1MTokens}"
        } else ""
        val modelPricingLine = if (p.modelPricing.isNotEmpty()) {
            val entries = p.modelPricing.entries.joinToString(", ") { (m, price) ->
                "\"${escapeJson(m)}\": $price"
            }
            ",\n              \"Model.Pricing\": {$entries}"
        } else ""
        val perfTierLine = if (p.performanceTier.isNotBlank()) {
            ",\n              \"Performance.Tier\": \"${escapeJson(p.performanceTier)}\""
        } else ""

        return """
            {
              "Name": "${escapeJson(p.name)}",
              "Type": "$typeVal",$providerLine
              "Endpoint": "${escapeJson(p.endpoint)}",
              "Model": "${escapeJson(p.model)}",
              "Model.Options": [$opts],
              "Temperature": ${p.temperature}$apiKeyLine,
              "Tested": ${p.tested},
              "Tested.Fingerprint": "${escapeJson(p.testedFingerprint)}",
              "Intent.Options": [$intentOpts]$costTierLine$costPer1MLine$modelPricingLine$perfTierLine$localReadyLine
            }
        """.trimIndent()
    }

    suspend fun testProviderConnection(config: LlmProviderConfig): ConnectionTestResult {
        val isLocal = config.type.equals("Local", ignoreCase = true) || config.name == "On-Device Model"
        val localCheck = if (isLocal) checkLocalModelAvailability(config.model) else null
        val payloadJson = providerToConfigJson(
            p = config,
            localModelReadyHint = localCheck?.existsLocally
        )
        return try {
            val raw = invoke("LlmProviderFactory", "testProviderConfigJson", listOf(payloadJson))
            val obj = json.parseToJsonElement(raw).jsonObject
            ConnectionTestResult(
                ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false,
                message = obj["message"]?.jsonPrimitive?.contentOrNull ?: raw,
                fingerprint = obj["fingerprint"]?.jsonPrimitive?.contentOrNull ?: ""
            )
        } catch (e: Exception) {
            ConnectionTestResult(
                ok = false,
                message = e.message ?: "Unable to verify model service."
            )
        }
    }

    fun cancelActiveInference() {
        PlatformEngineBridge.cancelActiveInference()
    }

    suspend fun getGovernanceAction(): String {
        return try {
            val raw = invoke("LlmProviderFactory", "getSettings", listOf("llm.json"))
            val root = json.parseToJsonElement(raw).jsonObject
            val action = root["ai.governance.action"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (action.equals("CONFIRM", ignoreCase = true)) "CONFIRM" else "BLOCK"
        } catch (_: Exception) {
            "BLOCK"
        }
    }

    fun buildLlmSettingsJson(
        providers: List<LlmProviderConfig>,
        workerProvider: String,
        governanceProvider: String,
        assistantProvider: String? = null,
        governanceAction: String? = null
    ): String {
        val providersJson = providers.filter { it.name != "Custom" }.joinToString(",\n") { p ->
            providerToConfigJson(p)
        }
        val govVal = if (governanceProvider == "Disable") "" else governanceProvider
        val assistantLine = if (!assistantProvider.isNullOrBlank()) {
            "\n          \"ai.assistant.llm\": \"${escapeJson(assistantProvider)}\","
        } else ""
        val govActionVal = if (governanceAction.equals("CONFIRM", ignoreCase = true)) "CONFIRM" else "BLOCK"
        val govActionLine = if (governanceAction != null) {
            "\n          \"ai.governance.action\": \"$govActionVal\","
        } else ""
        return """
        {
          "ai.worker.llm": "${escapeJson(workerProvider)}",
          "ai.governance.llm": "${escapeJson(govVal)}",$govActionLine$assistantLine
          "onboarded.providers": [
            $providersJson
          ]
        }
        """.trimIndent()
    }

    fun escapeJson(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
    }

    suspend fun getTasksDashboard(): TasksDashboardState {
        return try {
            val raw = invoke("AutonomousAgent", "getDashboardStateJson", emptyList())
            val root = json.parseToJsonElement(raw).jsonObject
            val tasksDir = root["tasksDir"]?.jsonPrimitive?.contentOrNull ?: ""
            val killSwitchEngaged = root["killSwitchEngaged"]?.jsonPrimitive?.booleanOrNull ?: false

            val tasksArr = root["tasks"]?.jsonArray
            val tasks = tasksArr?.mapNotNull { el ->
                try {
                    val obj = el.jsonObject
                    val taskId = obj["taskId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    TaskItem(
                        taskId = taskId,
                        title = obj["title"]?.jsonPrimitive?.contentOrNull ?: taskId,
                        intent = obj["intent"]?.jsonPrimitive?.contentOrNull ?: "auto",
                        prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull ?: "",
                        sourceUrl = obj["sourceUrl"]?.jsonPrimitive?.contentOrNull ?: "",
                        frequency = obj["frequency"]?.jsonPrimitive?.contentOrNull ?: "daily",
                        scheduleTime = obj["scheduleTime"]?.jsonPrimitive?.contentOrNull ?: "08:00",
                        executionTarget = obj["executionTarget"]?.jsonPrimitive?.contentOrNull ?: "auto",
                        enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                        status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "ACTIVE",
                        requiresApproval = obj["requiresApproval"]?.jsonPrimitive?.booleanOrNull ?: false,
                        approvalReason = obj["approvalReason"]?.jsonPrimitive?.contentOrNull ?: "",
                        sandboxId = obj["sandboxId"]?.jsonPrimitive?.contentOrNull ?: "",
                        currentStep = obj["currentStep"]?.jsonPrimitive?.contentOrNull ?: "",
                        fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull ?: "$taskId.json",
                        routeTarget = obj["routeTarget"]?.jsonPrimitive?.contentOrNull ?: "LOCAL",
                        taskCategory = obj["taskCategory"]?.jsonPrimitive?.contentOrNull ?: "LOCAL_TEXT_TRANSFORM",
                        routingReason = obj["routingReason"]?.jsonPrimitive?.contentOrNull ?: "",
                        lastRunAt = obj["lastRunAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                        lastResult = obj["lastResult"]?.jsonPrimitive?.contentOrNull ?: ""
                    )
                } catch (_: Exception) {
                    null
                }
            } ?: emptyList()

            val notificationsArr = root["notifications"]?.jsonArray
            val notifications = notificationsArr?.mapNotNull { el ->
                try {
                    val obj = el.jsonObject
                    val eventId = obj["eventId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    TaskNotificationItem(
                        eventId = eventId,
                        taskId = obj["taskId"]?.jsonPrimitive?.contentOrNull ?: "",
                        title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "",
                        status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "",
                        summary = obj["summary"]?.jsonPrimitive?.contentOrNull ?: "",
                        timestamp = obj["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L,
                        toolAttachment = parseToolAttachment(obj["toolAttachment"])
                    )
                } catch (_: Exception) {
                    null
                }
            } ?: emptyList()

            val sessionsArr = root["activeSessions"]?.jsonArray
            val sessions = sessionsArr?.mapNotNull { el ->
                try {
                    val obj = el.jsonObject
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    ActiveSessionItem(
                        id = id,
                        title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Session",
                        messageCount = obj["messageCount"]?.jsonPrimitive?.intOrNull ?: 0
                    )
                } catch (_: Exception) {
                    null
                }
            } ?: emptyList()

            val logsArr = root["auditLogs"]?.jsonArray
            val logs = logsArr?.mapNotNull { el ->
                try {
                    val obj = el.jsonObject
                    AuditLogItem(
                        action = obj["action"]?.jsonPrimitive?.contentOrNull ?: "EVENT",
                        details = obj["details"]?.jsonPrimitive?.contentOrNull ?: "",
                        timestamp = obj["timestamp"]?.jsonPrimitive?.longOrNull ?: 0L,
                        pluginName = obj["pluginName"]?.jsonPrimitive?.contentOrNull ?: "AutonomousAgent"
                    )
                } catch (_: Exception) {
                    null
                }
            } ?: emptyList()

            TasksDashboardState(
                tasksDir = tasksDir,
                killSwitchEngaged = killSwitchEngaged,
                tasks = tasks,
                notifications = notifications,
                activeSessions = sessions,
                auditLogs = logs
            )
        } catch (e: Exception) {
            TasksDashboardState(error = "${e::class.simpleName}: ${e.message}")
        }
    }

    suspend fun createTask(
        title: String,
        prompt: String,
        frequency: String,
        scheduleTime: String,
        requiresApproval: Boolean,
        intent: String = "auto",
        executionTarget: String = "auto",
        sourceUrl: String = ""
    ): String {
        return invoke(
            "AutonomousAgent",
            "createTaskWithIntent",
            listOf(title, intent, prompt, frequency, scheduleTime, requiresApproval.toString(), executionTarget, "", sourceUrl.trim())
        )
    }

    suspend fun updateTask(
        taskId: String,
        title: String,
        prompt: String,
        frequency: String,
        scheduleTime: String,
        enabled: Boolean,
        intent: String = "",
        requiresApproval: Boolean = false,
        executionTarget: String = "auto",
        sourceUrl: String = ""
    ): String {
        return invoke(
            "AutonomousAgent",
            "updateTaskWithIntent",
            listOf(
                taskId,
                title,
                intent,
                prompt,
                frequency,
                scheduleTime,
                enabled.toString(),
                requiresApproval.toString(),
                executionTarget,
                sourceUrl.trim()
            )
        )
    }

    suspend fun updateTaskSourceUrl(taskId: String, sourceUrl: String): String {
        return invoke("AutonomousAgent", "updateTaskSourceUrl", listOf(taskId, sourceUrl.trim()))
    }

    suspend fun runTaskNow(taskId: String): String {
        return invoke("AutonomousAgent", "runTaskNow", listOf(taskId))
    }

    private val backgroundTriggerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Promotes an inline chat prompt into a durable Tier 2 background task and triggers immediate execution.
     * Returns the created `taskId` if successful, or null on failure.
     *
     * IMPORTANT: Immediate execution (`runTaskNow`) is dispatched asynchronously so promoting an
     * active LOCAL_GGUF turn never deadlocks waiting for the lane that the caller is about to cancel,
     * and the UI transitions to "Moved to Background Task" immediately.
     */
    suspend fun promotePromptToBackgroundTask(
        prompt: String,
        assistantMode: String = "Auto"
    ): String? {
        val cleaned = prompt.trim()
        if (cleaned.isEmpty()) return null
        val title = cleaned
            .replace(Regex("\\s+"), " ")
            .take(56)
            .let { if (cleaned.length > 56) "$it…" else it }
        val executionTarget = when {
            assistantMode.equals("On-Device Model", ignoreCase = true) -> "local"
            assistantMode.equals("Auto", ignoreCase = true) -> "auto"
            else -> "cloud"
        }
        val raw = try {
            createTask(
                title = title,
                prompt = cleaned,
                frequency = "once",
                scheduleTime = "00:00",
                requiresApproval = false,
                intent = "auto",
                executionTarget = executionTarget
            )
        } catch (_: Exception) {
            return null
        }
        val taskId = extractTaskIdFromResponse(raw) ?: return null
        backgroundTriggerScope.launch {
            try {
                if (executionTarget == "local") {
                    // Allow the active inline turn cancellation to release the LOCAL_GGUF lane first.
                    delay(150L)
                    InferenceLaneScheduler.Default.withLane(
                        lane = InferenceLane.LOCAL_GGUF,
                        priority = InferenceLaneScheduler.PRIORITY_BACKGROUND_TASK
                    ) {
                        runTaskNow(taskId)
                    }
                } else {
                    runTaskNow(taskId)
                }
            } catch (_: Exception) {
                // Task was created even if immediate trigger failed; caller can still inspect it in TasksScreen.
            }
        }
        return taskId
    }

    internal fun extractTaskIdFromResponse(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        try {
            val el = json.parseToJsonElement(trimmed)
            if (el is JsonObject) {
                el["taskId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
                el["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
                el["task"]?.jsonObject?.get("taskId")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
            }
        } catch (_: Exception) {
        }
        val regexMatch = Regex("\"taskId\"\\s*:\\s*\"([^\"]+)\"").find(trimmed)
        return regexMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    suspend fun approveTask(taskId: String): String {
        return invoke("AutonomousAgent", "approveTask", listOf(taskId))
    }

    suspend fun rejectTask(taskId: String): String {
        return invoke("AutonomousAgent", "rejectTask", listOf(taskId))
    }

    suspend fun killTask(taskId: String): String {
        return invoke("AutonomousAgent", "killTask", listOf(taskId))
    }

    suspend fun pauseTask(taskId: String): String {
        return invoke("AutonomousAgent", "pauseTask", listOf(taskId))
    }

    suspend fun resumeTask(taskId: String): String {
        return invoke("AutonomousAgent", "resumeTask", listOf(taskId))
    }

    suspend fun deleteTask(taskId: String): String {
        return invoke("AutonomousAgent", "deleteTask", listOf(taskId))
    }

    suspend fun setGlobalKillSwitch(engage: Boolean): String {
        return invoke("AutonomousAgent", "setGlobalKillSwitch", listOf(engage.toString()))
    }

    // =========================================================================
    // Live Interactive Tool Windows, Takeover & Authorization Bridge
    // =========================================================================

    fun parseToolHubSnapshot(rawJson: String): ToolHubSnapshot {
        if (rawJson.isBlank() || rawJson == "null") return ToolHubSnapshot()
        return try {
            json.decodeFromString(ToolHubSnapshot.serializer(), rawJson)
        } catch (_: Exception) {
            ToolHubSnapshot()
        }
    }

    suspend fun getToolActivitySnapshot(): ToolHubSnapshot {
        return try {
            val raw = invoke("AgenticFabric", "getToolActivitySnapshotJson", emptyList())
            parseToolHubSnapshot(raw)
        } catch (_: Exception) {
            ToolHubSnapshot()
        }
    }

    suspend fun getBrowserConfig(): BrowserSearchConfig {
        return try {
            val raw = invoke("AgenticFabric", "getBrowserConfigJson", emptyList())
            parseBrowserSearchConfig(raw)
        } catch (_: Exception) {
            BrowserSearchConfig()
        }
    }

    suspend fun saveBrowserConfig(defaultSearchUrl: String): BrowserSearchConfig {
        return try {
            val raw = invoke("AgenticFabric", "saveBrowserConfigJson", listOf(defaultSearchUrl.trim()))
            parseBrowserSearchConfig(raw)
        } catch (_: Exception) {
            BrowserSearchConfig(defaultSearchUrl = defaultSearchUrl.trim())
        }
    }

    private fun parseBrowserSearchConfig(rawJson: String): BrowserSearchConfig {
        if (rawJson.isBlank() || rawJson == "null") return BrowserSearchConfig()
        return try {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val defaultUrl = obj["defaultSearchUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val presetsArr = obj["presets"]?.jsonArray
            val presets = presetsArr?.mapNotNull { el ->
                val pObj = el.jsonObject
                val id = pObj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val label = pObj["label"]?.jsonPrimitive?.contentOrNull ?: id
                val url = pObj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                BrowserSearchPreset(id, label, url)
            }.orEmpty().ifEmpty { BrowserSearchConfig.defaultPresets() }
            BrowserSearchConfig(defaultSearchUrl = defaultUrl, presets = presets)
        } catch (_: Exception) {
            BrowserSearchConfig()
        }
    }

    suspend fun resolvePendingToolAuthorization(
        requestId: String,
        decision: String,
        username: String = "",
        password: String = "",
        secretKey: String = "",
        secretValue: String = "",
        editedScript: String = ""
    ): ToolAuthResolutionResult {
        return try {
            val raw = invoke(
                "AgenticFabric",
                "resolvePendingToolAuthorizationJson",
                listOf(requestId, decision, username, password, secretKey, secretValue, editedScript)
            )
            val obj = json.parseToJsonElement(raw).jsonObject
            ToolAuthResolutionResult(
                answer = obj["answer"]?.jsonPrimitive?.contentOrNull ?: raw,
                status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "COMPLETED",
                waitingForUser = obj["waitingForUser"]?.jsonPrimitive?.booleanOrNull ?: false,
                sessionId = obj["sessionId"]?.jsonPrimitive?.contentOrNull
            )
        } catch (e: Exception) {
            ToolAuthResolutionResult(
                answer = e.message ?: "Failed to process authorization.",
                status = "FAILED"
            )
        }
    }

    suspend fun resumeAfterBrowserTakeover(userNote: String = ""): ToolAuthResolutionResult? {
        return try {
            val raw = invoke(
                "AgenticFabric",
                "resumeAfterBrowserTakeoverJson",
                listOf(userNote)
            )
            val obj = json.parseToJsonElement(raw).jsonObject
            val resumed = obj["resumed"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!resumed) return null
            ToolAuthResolutionResult(
                answer = obj["answer"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "COMPLETED",
                waitingForUser = obj["waitingForUser"]?.jsonPrimitive?.booleanOrNull ?: false,
                sessionId = obj["sessionId"]?.jsonPrimitive?.contentOrNull
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun cancelActiveWorkflow(spaceId: String = "", sessionId: String = ""): ToolHubSnapshot {
        return try {
            val raw = invoke(
                "AgenticFabric",
                "cancelActiveWorkflowJson",
                listOf(spaceId, sessionId)
            )
            parseToolHubSnapshot(raw)
        } catch (_: Exception) {
            getToolActivitySnapshot()
        }
    }

    suspend fun browserUserAction(
        action: String,
        url: String = "",
        target: String = "",
        text: String = "",
        form: String = "",
        cookieHeader: String = "",
        rawHtml: String = ""
    ): ToolHubSnapshot {
        return try {
            val raw = invoke(
                "AgenticFabric",
                "browserUserActionJson",
                listOf(action, url, target, text, form, cookieHeader, rawHtml)
            )
            parseToolHubSnapshot(raw)
        } catch (_: Exception) {
            getToolActivitySnapshot()
        }
    }

    suspend fun terminalUserAction(
        action: String,
        script: String = "",
        workingDir: String = ""
    ): ToolHubSnapshot {
        return try {
            val raw = invoke(
                "AgenticFabric",
                "terminalUserActionJson",
                listOf(action, script, workingDir)
            )
            parseToolHubSnapshot(raw)
        } catch (_: Exception) {
            getToolActivitySnapshot()
        }
    }

    suspend fun downloadUserAction(
        action: String,
        downloadId: String = ""
    ): ToolHubSnapshot {
        return try {
            val raw = invoke(
                "AgenticFabric",
                "downloadUserActionJson",
                listOf(action, downloadId)
            )
            parseToolHubSnapshot(raw)
        } catch (_: Exception) {
            getToolActivitySnapshot()
        }
    }

    suspend fun secretVaultAction(
        action: String,
        key: String = "",
        value: String = "",
        category: String = "GENERAL",
        domain: String = "",
        username: String = ""
    ): String {
        return try {
            invoke(
                "AgenticFabric",
                "secretVaultUserActionJson",
                listOf(action, key, value, category, domain, username)
            )
        } catch (e: Exception) {
            """{"error":"${escapeJson(e.message ?: "Vault unavailable")}"}"""
        }
    }

    data class SavedCredentialReceipt(
        val ok: Boolean,
        val secretKey: String = "",
        val secretRef: String = "",
        val domain: String = "",
        val type: String = "",
        val message: String = ""
    )

    /**
     * Securely stores a URL/URI-linked username+password or API key into Reveila's encrypted
     * PasswordManager & SecretManager without ever placing plaintext secrets in chat history.
     */
    suspend fun saveUrlCredentialToVault(
        urlOrUri: String,
        credentialType: String, // "WEBSITE_LOGIN" | "API_KEY"
        username: String = "",
        secretValue: String = "",
        secretKeyName: String = ""
    ): SavedCredentialReceipt {
        val raw = secretVaultAction(
            action = "store_credential",
            key = secretKeyName.trim(),
            value = secretValue,
            category = credentialType.trim().uppercase().ifBlank { "WEBSITE_LOGIN" },
            domain = urlOrUri.trim(),
            username = username.trim()
        )
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
            val err = obj["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            SavedCredentialReceipt(
                ok = ok,
                secretKey = obj["secretKey"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                secretRef = obj["secretRef"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                domain = obj["domain"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                message = if (ok) msg.ifBlank { "Saved to Password Vault." } else err.ifBlank { "Failed to save credential." }
            )
        } catch (e: Exception) {
            SavedCredentialReceipt(ok = false, message = e.message ?: "Failed to parse vault response.")
        }
    }

    suspend fun getPairedClusterStatus(): PairedClusterStatus =
        PlatformEngineBridge.getPairedClusterStatus()

    suspend fun enableDesktopLeadMode(port: Int = 8080, remoteUrl: String = ""): PairedClusterStatus =
        PlatformEngineBridge.enableDesktopLeadMode(port, remoteUrl)

    suspend fun pairWithDesktop(pairingPayloadOrUrl: String, clusterSecret: String = ""): PairedClusterStatus =
        PlatformEngineBridge.pairWithDesktop(pairingPayloadOrUrl, clusterSecret)

    suspend fun disablePairedClusterMode(): PairedClusterStatus =
        PlatformEngineBridge.disablePairedClusterMode()

    suspend fun discoverLanDesktopLeads(): List<String> =
        PlatformEngineBridge.discoverLanDesktopLeads()

    suspend fun installLocalRuntime(): Pair<Boolean, String> =
        PlatformEngineBridge.installLocalRuntime()

    suspend fun detectLocalDesktopLlmApps(): List<DetectedLocalLlmApp> =
        PlatformEngineBridge.detectLocalDesktopLlmApps()

    // =========================================================================
    // Proactive Alert Channels (Slack / Microsoft Teams / Email)
    // =========================================================================

    fun defaultAlertChannels(): List<AlertChannelConfig> = listOf(
        AlertChannelConfig(
            id = "email-digest",
            type = "EMAIL",
            enabled = false,
            endpoint = "https://api.resend.com/emails",
            apiKey = "",
            from = "",
            to = emptyList(),
            minSeverity = "WARNING"
        )
    )

    fun parseChannelsSettingsJson(rawJson: String): List<AlertChannelConfig> {
        if (rawJson.isBlank()) return defaultAlertChannels()
        return try {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val arr = (root["channels"] ?: root["Channels"])?.jsonArray ?: return defaultAlertChannels()
            val parsed = arr.mapNotNull { elem ->
                val obj = elem as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = (obj["Id"] ?: obj["id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val type = (obj["Type"] ?: obj["type"])?.jsonPrimitive?.contentOrNull?.trim()?.uppercase().orEmpty()
                if (id.isBlank() || type.isBlank()) return@mapNotNull null
                val enabled = (obj["Enabled"] ?: obj["enabled"])?.jsonPrimitive?.booleanOrNull ?: false
                val endpoint = (obj["Endpoint"] ?: obj["endpoint"] ?: obj["Webhook.Url"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val apiKey = (obj["Api.Key"] ?: obj["Secret.Ref"] ?: obj["secretRef"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val channel = (obj["Channel"] ?: obj["channel"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val from = (obj["From"] ?: obj["from"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val toElem = obj["To"] ?: obj["to"] ?: obj["Recipients"]
                val toList = when (toElem) {
                    is kotlinx.serialization.json.JsonArray -> toElem.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    is kotlinx.serialization.json.JsonPrimitive -> toElem.contentOrNull.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    else -> emptyList()
                }
                val minSev = (obj["Min.Severity"] ?: obj["minSeverity"])?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()?.ifBlank { "SUCCESS" } ?: "SUCCESS"
                AlertChannelConfig(
                    id = id,
                    type = type,
                    enabled = enabled,
                    endpoint = endpoint,
                    apiKey = apiKey,
                    channel = channel,
                    from = from,
                    to = toList,
                    minSeverity = minSev
                )
            }
            if (parsed.isEmpty()) defaultAlertChannels() else parsed
        } catch (_: Exception) {
            defaultAlertChannels()
        }
    }

    fun buildChannelsSettingsJson(channels: List<AlertChannelConfig>): String {
        val entries = channels.joinToString(",\n") { ch ->
            val toJson = ch.to.joinToString(", ") { "\"${escapeJson(it)}\"" }
            val parts = mutableListOf(
                "\"Id\": \"${escapeJson(ch.id)}\"",
                "\"Type\": \"${escapeJson(ch.type.uppercase())}\"",
                "\"Enabled\": ${ch.enabled}",
                "\"Endpoint\": \"${escapeJson(ch.endpoint)}\""
            )
            if (ch.apiKey.isNotBlank()) parts.add("\"Api.Key\": \"${escapeJson(ch.apiKey)}\"")
            if (ch.channel.isNotBlank()) parts.add("\"Channel\": \"${escapeJson(ch.channel)}\"")
            if (ch.from.isNotBlank()) parts.add("\"From\": \"${escapeJson(ch.from)}\"")
            if (ch.type.equals("EMAIL", ignoreCase = true) || ch.to.isNotEmpty()) {
                parts.add("\"To\": [$toJson]")
            }
            parts.add("\"Min.Severity\": \"${escapeJson(ch.minSeverity.uppercase())}\"")
            "        {\n            ${parts.joinToString(",\n            ")}\n        }"
        }
        return "{\n    \"channels\": [\n$entries\n    ]\n}"
    }

    suspend fun assessPromptCapability(prompt: String, selectedProviderName: String): PromptCapabilityAssessment {
        return try {
            val raw = invoke("LlmProviderFactory", "assessPromptForProviderJson", listOf(prompt, selectedProviderName))
            if (raw.isBlank() || raw == "null") return PromptCapabilityAssessment(isCapable = true)
            val obj = json.parseToJsonElement(raw).jsonObject
            PromptCapabilityAssessment(
                isCapable = obj["isCapable"]?.jsonPrimitive?.booleanOrNull ?: true,
                requiredCapability = obj["requiredCapability"]?.jsonPrimitive?.contentOrNull ?: "",
                isCustomCapability = obj["isCustomCapability"]?.jsonPrimitive?.booleanOrNull ?: false,
                selectedProvider = obj["selectedProvider"]?.jsonPrimitive?.contentOrNull ?: selectedProviderName,
                reason = obj["reason"]?.jsonPrimitive?.contentOrNull ?: "",
                capableProviders = obj["capableProviders"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .orEmpty()
            )
        } catch (_: Exception) {
            PromptCapabilityAssessment(isCapable = true)
        }
    }

    suspend fun getAppEdition(): String {
        return try {
            val raw = invoke("AutonomousAgent", "getAppEdition", emptyList()).trim().lowercase()
            if (raw == "enterprise") "enterprise" else "individual"
        } catch (_: Exception) {
            "individual"
        }
    }

    suspend fun getBuildVersion(): String {
        return try {
            val raw = invoke("AutonomousAgent", "getBuildVersion", emptyList()).trim()
            if (raw.isNotBlank() && !raw.equals("null", ignoreCase = true)) raw else "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    suspend fun getAlertChannels(): List<AlertChannelConfig> {
        return try {
            val raw = invoke("AutonomousAgent", "getChannelsConfigJson", emptyList())
            parseChannelsSettingsJson(raw)
        } catch (_: Exception) {
            defaultAlertChannels()
        }
    }

    suspend fun saveAlertChannels(channels: List<AlertChannelConfig>): Pair<Boolean, String> {
        return try {
            val payload = buildChannelsSettingsJson(channels)
            val res = invoke("AutonomousAgent", "saveChannelsConfigJson", listOf(payload))
            val ok = res.trim().equals("OK", ignoreCase = true)
            ok to if (ok) "Alert channels saved securely." else res
        } catch (e: Exception) {
            false to (e.message ?: "Failed to save alert channels.")
        }
    }

    suspend fun sendTestChannelAlert(channelId: String): Pair<Boolean, String> {
        return try {
            val raw = invoke("AutonomousAgent", "sendTestChannelAlert", listOf(channelId))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: raw
            ok to msg
        } catch (e: Exception) {
            false to (e.message ?: "Failed to send test alert.")
        }
    }

    // =========================================================================
    // Plugin-Driven Chat Connectors (type = "chat-connector")
    // =========================================================================

    fun defaultChatConnectors(): List<ChatConnectorPluginConfig> = listOf(
        ChatConnectorPluginConfig(
            pluginId = "EmailConnector",
            displayName = "Email (SMTP / IMAP)",
            version = "1.0.0",
            description = "Default reference two-way chat & alert connector using SMTP (outgoing) and IMAP (incoming polling).",
            author = "Reveila",
            enabled = false,
            isBuiltInDefault = true,
            configFields = listOf(
                ChatConnectorField("smtpHost", "SMTP Server (host:port)", "text", true, false, "smtp.gmail.com:587"),
                ChatConnectorField("imapHost", "IMAP Server (host:port — optional two-way chat)", "text", false, false, "imap.gmail.com:993"),
                ChatConnectorField("username", "Username / Email Address", "text", true, false, "you@gmail.com"),
                ChatConnectorField("password", "Password / App Password", "password", true, true, "Paste email password or 16-char App Password"),
                ChatConnectorField("allowedSender", "Allowed Sender / Recipient Email(s)", "text", true, false, "you@gmail.com (comma-separated allowlist)"),
                ChatConnectorField("filterSubject", "Filter Subject Prefix (blank for dedicated inbox)", "text", false, false, "Aegin Prompt:", "Aegin Prompt:")
            )
        )
    )

    suspend fun listChatConnectors(): List<ChatConnectorPluginConfig> {
        return try {
            val raw = invoke("AutonomousAgent", "listChatConnectorsJson", emptyList())
            if (raw.isBlank() || raw == "null") return defaultChatConnectors()
            val root = json.parseToJsonElement(raw).jsonObject
            val arr = root["connectors"]?.jsonArray ?: return defaultChatConnectors()
            val parsed = arr.mapNotNull { el ->
                try {
                    val obj = el.jsonObject
                    val pluginId = obj["pluginId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val fields = obj["configFields"]?.jsonArray?.mapNotNull { fe ->
                        val fo = fe.jsonObject
                        val fname = fo["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        ChatConnectorField(
                            name = fname,
                            label = fo["label"]?.jsonPrimitive?.contentOrNull ?: fname,
                            type = fo["type"]?.jsonPrimitive?.contentOrNull ?: "text",
                            required = fo["required"]?.jsonPrimitive?.booleanOrNull ?: false,
                            secret = fo["secret"]?.jsonPrimitive?.booleanOrNull ?: false,
                            placeholder = fo["placeholder"]?.jsonPrimitive?.contentOrNull ?: "",
                            defaultValue = fo["defaultValue"]?.jsonPrimitive?.contentOrNull ?: ""
                        )
                    }.orEmpty()
                    val vals = obj["values"]?.jsonObject?.entries?.associate { (k, v) ->
                        k to (v.jsonPrimitive.contentOrNull ?: "")
                    }.orEmpty()
                    ChatConnectorPluginConfig(
                        pluginId = pluginId,
                        displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull ?: pluginId,
                        version = obj["version"]?.jsonPrimitive?.contentOrNull ?: "1.0.0",
                        description = obj["description"]?.jsonPrimitive?.contentOrNull ?: "",
                        author = obj["author"]?.jsonPrimitive?.contentOrNull ?: "Community",
                        enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                        isBuiltInDefault = obj["isBuiltInDefault"]?.jsonPrimitive?.booleanOrNull ?: false,
                        configFields = fields,
                        values = vals
                    )
                } catch (_: Exception) {
                    null
                }
            }
            parsed.ifEmpty { defaultChatConnectors() }
        } catch (_: Exception) {
            defaultChatConnectors()
        }
    }

    suspend fun saveChatConnectorConfig(
        pluginId: String,
        enabled: Boolean,
        values: Map<String, String>
    ): Pair<Boolean, String> {
        return try {
            val valuesJson = values.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
                "\"${escapeJson(k)}\":\"${escapeJson(v)}\""
            }
            val raw = invoke("AutonomousAgent", "saveChatConnectorConfigJson", listOf(pluginId, enabled.toString(), valuesJson))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: raw
            ok to msg
        } catch (e: Exception) {
            false to (e.message ?: "Failed to save connector configuration.")
        }
    }

    suspend fun testChatConnector(pluginId: String): Pair<Boolean, String> {
        return try {
            val raw = invoke("AutonomousAgent", "testChatConnectorJson", listOf(pluginId))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: raw
            ok to msg
        } catch (e: Exception) {
            false to (e.message ?: "Failed to test connector.")
        }
    }

    // =========================================================================
    // Governance Policy (Editable in Individual Edition, Read-Only in Enterprise)
    // =========================================================================

    fun parseGovernancePolicyJson(rawJson: String): GovernancePolicyConfig {
        if (rawJson.isBlank()) return GovernancePolicyConfig()
        return try {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val policyName = root["policyName"]?.jsonPrimitive?.contentOrNull ?: "SOVEREIGN_ACCESS_CONTROL_v2"
            val version = root["version"]?.jsonPrimitive?.contentOrNull ?: "2.0.0"
            val keywords = root["restrictedKeywords"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val thresholds = root["thresholds"] as? kotlinx.serialization.json.JsonObject
            val alert = (thresholds?.get("alertThreshold") ?: root["alertThreshold"])?.jsonPrimitive?.doubleOrNull ?: 0.75
            val hitl = thresholds?.get("hitlApprovalThreshold")?.jsonPrimitive?.doubleOrNull ?: 0.80
            val block = thresholds?.get("blockThreshold")?.jsonPrimitive?.doubleOrNull ?: 0.95
            val retention = (root["dataRetention"] as? kotlinx.serialization.json.JsonObject)
                ?.get("auditLogRetentionDays")?.jsonPrimitive?.intOrNull ?: 365
            val injectionCount = root["promptInjectionPatterns"]?.jsonArray?.size ?: 0
            val cmdCount = root["prohibitedSystemCommands"]?.jsonArray?.size ?: 0
            val sensitiveCount = root["sensitiveDataPatterns"]?.jsonArray?.size ?: 0
            val toolApprovalLevel = (root["toolApprovalLevel"] ?: thresholds?.get("toolApprovalLevel"))
                ?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: "STRICT"
            GovernancePolicyConfig(
                policyName = policyName,
                version = version,
                restrictedKeywords = keywords,
                alertThreshold = alert,
                hitlApprovalThreshold = hitl,
                blockThreshold = block,
                auditLogRetentionDays = retention,
                promptInjectionPatternCount = injectionCount,
                prohibitedCommandCount = cmdCount,
                sensitiveDataPatternCount = sensitiveCount,
                toolApprovalLevel = toolApprovalLevel
            )
        } catch (_: Exception) {
            GovernancePolicyConfig()
        }
    }

    fun buildGovernancePolicyUpdateJson(config: GovernancePolicyConfig): String {
        val kwJson = config.restrictedKeywords.joinToString(", ") { "\"${escapeJson(it)}\"" }
        return """
            {
              "toolApprovalLevel": "${escapeJson(config.toolApprovalLevel)}",
              "restrictedKeywords": [$kwJson],
              "thresholds": {
                "alertThreshold": ${config.alertThreshold},
                "hitlApprovalThreshold": ${config.hitlApprovalThreshold},
                "blockThreshold": ${config.blockThreshold}
              },
              "dataRetention": {
                "auditLogRetentionDays": ${config.auditLogRetentionDays}
              }
            }
        """.trimIndent()
    }

    suspend fun hasAudioInputSpecialist(): Boolean {
        return try {
            val raw = invoke("AgenticFabric", "getMultimodalSpecialistsJson", emptyList())
            val root = json.parseToJsonElement(raw).jsonObject
            val specialists = root["specialists"]?.jsonObject ?: return false
            val providerName = specialists["AUDIO_INPUT"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            providerName.isNotEmpty() && !providerName.equals("Not configured", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun transcribeVoiceFile(filePath: String): Pair<Boolean, String> {
        return try {
            val raw = invoke("AgenticFabric", "transcribeAudioFileJson", listOf(filePath))
            val root = json.parseToJsonElement(raw).jsonObject
            val ok = root["ok"]?.jsonPrimitive?.booleanOrNull == true
            val text = root["transcript"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val err = root["error"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (ok && text.isNotBlank()) true to text else false to err.ifBlank { "Audio transcription returned empty result." }
        } catch (e: Exception) {
            false to (e.message ?: "Audio transcription failed.")
        }
    }

    suspend fun getGovernancePolicy(): GovernancePolicyConfig {
        return try {
            val raw = invoke("AutonomousAgent", "getGovernancePolicyJson", emptyList())
            parseGovernancePolicyJson(raw)
        } catch (_: Exception) {
            GovernancePolicyConfig()
        }
    }

    suspend fun saveGovernancePolicy(config: GovernancePolicyConfig): Pair<Boolean, String> {
        return try {
            val payload = buildGovernancePolicyUpdateJson(config)
            val res = invoke("AutonomousAgent", "saveGovernancePolicyJson", listOf(payload))
            val ok = res.trim().equals("OK", ignoreCase = true)
            ok to if (ok) "Governance policy saved and reloaded." else res
        } catch (e: Exception) {
            false to (e.message ?: "Failed to save governance policy.")
        }
    }

    suspend fun resetGovernancePolicy(): Pair<Boolean, String> {
        return try {
            val res = invoke("AutonomousAgent", "resetGovernancePolicyToDefaults", emptyList())
            val ok = res.trim().equals("OK", ignoreCase = true)
            ok to if (ok) "Governance policy reset to safe defaults." else res
        } catch (e: Exception) {
            false to (e.message ?: "Failed to reset governance policy.")
        }
    }

    // =========================================================================
    // Self-Improving Plugin Forge (AI Self-Programming)
    // =========================================================================

    data class PluginForgeStatus(
        val enabled: Boolean = false,
        val mode: String = "USER_APPROVAL",
        val autonomousNeedEnabled: Boolean = false,
        val compilerSupported: Boolean = false,
        val standaloneMobileBlocked: Boolean = false,
        val blockedReason: String = "",
        val pendingCount: Int = 0,
        val activeCount: Int = 0
    )

    data class ForgedPluginItem(
        val pluginId: String,
        val displayName: String,
        val description: String,
        val status: String,
        val sha256: String = "",
        val smokeTestOutput: String = "",
        val sourceCode: String = ""
    )

    fun parsePluginForgeStatusJson(raw: String): PluginForgeStatus {
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            PluginForgeStatus(
                enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                mode = obj["mode"]?.jsonPrimitive?.contentOrNull ?: "USER_APPROVAL",
                autonomousNeedEnabled = obj["autonomousNeedEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                compilerSupported = obj["compilerSupported"]?.jsonPrimitive?.booleanOrNull ?: false,
                standaloneMobileBlocked = obj["standaloneMobileBlocked"]?.jsonPrimitive?.booleanOrNull ?: false,
                blockedReason = obj["blockedReason"]?.jsonPrimitive?.contentOrNull ?: "",
                pendingCount = obj["pendingCount"]?.jsonPrimitive?.intOrNull ?: 0,
                activeCount = obj["activeCount"]?.jsonPrimitive?.intOrNull ?: 0
            )
        } catch (_: Exception) {
            PluginForgeStatus()
        }
    }

    fun parseForgedPluginsJson(raw: String): List<ForgedPluginItem> {
        return try {
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { elem ->
                val obj = elem as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = obj["pluginId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ForgedPluginItem(
                    pluginId = id,
                    displayName = obj["displayName"]?.jsonPrimitive?.contentOrNull ?: id,
                    description = obj["description"]?.jsonPrimitive?.contentOrNull ?: "",
                    status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "UNKNOWN",
                    sha256 = obj["sha256"]?.jsonPrimitive?.contentOrNull ?: "",
                    smokeTestOutput = obj["smokeTestOutput"]?.jsonPrimitive?.contentOrNull ?: "",
                    sourceCode = obj["sourceCode"]?.jsonPrimitive?.contentOrNull ?: ""
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getPluginForgeStatus(): PluginForgeStatus {
        return try {
            val raw = invoke("PluginForgeService", "getStatus", emptyList())
            parsePluginForgeStatusJson(raw)
        } catch (_: Exception) {
            PluginForgeStatus()
        }
    }

    suspend fun updatePluginForgeSettings(
        enabled: Boolean,
        mode: String,
        autonomousNeedEnabled: Boolean
    ): PluginForgeStatus {
        return try {
            val raw = invoke("PluginForgeService", "updateSettings", listOf(enabled.toString(), mode, autonomousNeedEnabled.toString()))
            parsePluginForgeStatusJson(raw)
        } catch (_: Exception) {
            PluginForgeStatus(enabled = enabled, mode = mode, autonomousNeedEnabled = autonomousNeedEnabled)
        }
    }

    suspend fun listPendingForgedPlugins(): List<ForgedPluginItem> {
        return try {
            val raw = invoke("PluginForgeService", "listPendingApprovals", emptyList())
            parseForgedPluginsJson(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun listForgedPlugins(): List<ForgedPluginItem> {
        return try {
            val raw = invoke("PluginForgeService", "listForgedPlugins", emptyList())
            parseForgedPluginsJson(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun approveForgedPlugin(pluginId: String): Pair<Boolean, String> {
        return try {
            val raw = invoke("PluginForgeService", "approvePlugin", listOf(pluginId))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: raw
            ok to msg
        } catch (e: Exception) {
            false to (e.message ?: "Failed to approve forged plugin.")
        }
    }

    suspend fun rejectForgedPlugin(pluginId: String, reason: String = "Rejected by user"): Pair<Boolean, String> {
        return try {
            val raw = invoke("PluginForgeService", "rejectPlugin", listOf(pluginId, reason))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            ok to if (ok) "Rejected plugin '$pluginId'." else raw
        } catch (e: Exception) {
            false to (e.message ?: "Failed to reject forged plugin.")
        }
    }

    suspend fun uninstallForgedPlugin(pluginId: String): Pair<Boolean, String> {
        return try {
            val raw = invoke("PluginForgeService", "uninstallForgedPlugin", listOf(pluginId))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            ok to if (ok) "Uninstalled forged plugin '$pluginId'." else raw
        } catch (e: Exception) {
            false to (e.message ?: "Failed to uninstall forged plugin.")
        }
    }

    // =========================================================================
    // Self-Healing Runtime (AI Log Watcher & Hot-Patch Approval)
    // =========================================================================

    data class SelfHealStatus(
        val enabled: Boolean = false,
        val mode: String = "USER_APPROVAL",
        val detectedCount: Int = 0,
        val patchReadyCount: Int = 0,
        val healedCount: Int = 0
    )

    data class HealIncidentItem(
        val incidentId: String,
        val targetType: String,
        val targetId: String,
        val errorMessage: String,
        val status: String,
        val rootCauseDiagnosis: String = "",
        val proposedPatchSummary: String = "",
        val verificationOutput: String = "",
        val proposedJavaSource: String = ""
    )

    fun parseSelfHealStatusJson(raw: String): SelfHealStatus {
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            SelfHealStatus(
                enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                mode = obj["mode"]?.jsonPrimitive?.contentOrNull ?: "USER_APPROVAL",
                detectedCount = obj["detectedCount"]?.jsonPrimitive?.intOrNull ?: 0,
                patchReadyCount = obj["patchReadyCount"]?.jsonPrimitive?.intOrNull ?: 0,
                healedCount = obj["healedCount"]?.jsonPrimitive?.intOrNull ?: 0
            )
        } catch (_: Exception) {
            SelfHealStatus()
        }
    }

    fun parseHealIncidentsJson(raw: String): List<HealIncidentItem> {
        return try {
            val arr = json.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { elem ->
                val obj = elem as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = obj["incidentId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                HealIncidentItem(
                    incidentId = id,
                    targetType = obj["targetType"]?.jsonPrimitive?.contentOrNull ?: "",
                    targetId = obj["targetId"]?.jsonPrimitive?.contentOrNull ?: "",
                    errorMessage = obj["errorMessage"]?.jsonPrimitive?.contentOrNull ?: "",
                    status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "DETECTED",
                    rootCauseDiagnosis = obj["rootCauseDiagnosis"]?.jsonPrimitive?.contentOrNull ?: "",
                    proposedPatchSummary = obj["proposedPatchSummary"]?.jsonPrimitive?.contentOrNull ?: "",
                    verificationOutput = obj["verificationOutput"]?.jsonPrimitive?.contentOrNull ?: "",
                    proposedJavaSource = obj["proposedJavaSource"]?.jsonPrimitive?.contentOrNull ?: ""
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getSelfHealStatus(): SelfHealStatus {
        return try {
            parseSelfHealStatusJson(invoke("SelfHealingService", "getStatus", emptyList()))
        } catch (_: Exception) {
            SelfHealStatus()
        }
    }

    suspend fun updateSelfHealSettings(enabled: Boolean, mode: String): SelfHealStatus {
        return try {
            parseSelfHealStatusJson(invoke("SelfHealingService", "updateSettings", listOf(enabled.toString(), mode)))
        } catch (_: Exception) {
            SelfHealStatus(enabled = enabled, mode = mode)
        }
    }

    suspend fun listPendingHeals(): List<HealIncidentItem> {
        return try {
            parseHealIncidentsJson(invoke("SelfHealingService", "listPendingHeals", emptyList()))
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun approveHeal(incidentId: String): Pair<Boolean, String> {
        return try {
            val raw = invoke("SelfHealingService", "approveHeal", listOf(incidentId))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: raw
            ok to msg
        } catch (e: Exception) {
            false to (e.message ?: "Failed to apply hot-patch.")
        }
    }

    suspend fun rejectHeal(incidentId: String, reason: String = "Rejected by user"): Pair<Boolean, String> {
        return try {
            val raw = invoke("SelfHealingService", "rejectHeal", listOf(incidentId, reason))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            ok to if (ok) "Rejected patch for incident '$incidentId'." else raw
        } catch (e: Exception) {
            false to (e.message ?: "Failed to reject patch.")
        }
    }
}
