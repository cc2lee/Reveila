package com.reveila.aegin.bridge

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

actual object PlatformEngineBridge {
    private val modelDownloadState = MutableStateFlow(LocalModelDownloadState())
    private val memoryStorage = mutableMapOf<String, String>()
    private var initialized = false
    private var suspended = false
    private var docCount = 1
    private var chunkCount = 3
    private var llmSettingsJson = """
        {
          "ai.worker.llm": "On-Device Model",
          "ai.governance.llm": "On-Device Model"
        }
    """.trimIndent()

    actual suspend fun startService(systemHome: String?): Boolean {
        initialized = true
        return true
    }

    actual suspend fun getEngineStatus(): EngineStatus {
        initialized = true
        return EngineStatus(
            initialized = true,
            status = "ONLINE",
            platform = "Web (WasmJS)",
            storageMountPath = "indexeddb://reveila-aegin/vault"
        )
    }

    actual suspend fun getDeviceCapabilities(): DeviceCapabilityReport {
        return DeviceCapabilityReport(
            totalRamGb = 4.0,
            availableRamGb = 2.0,
            isLowMemory = false,
            freeDiskGb = 4.0,
            hasEnoughStorage = true,
            cpuAbi = "wasm32",
            supportsSimdDotProd = true,
            supportsFp16 = false,
            supportsVulkanCompute = false,
            hardwareTier = "ENTRY TIER (WebGPU / Wasm)",
            recommendedModel = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            recommendedModelSizeMb = 491,
            canRunLocalGguf = true,
            modelsStagingPath = "indexeddb://reveila-aegin/models",
            stagedModels = emptyList(),
            statusSummary = "Browser sandbox detected. Cloud or lightweight 0.5B/1.5B WebGPU model recommended."
        )
    }

    actual suspend fun invoke(component: String, method: String, params: List<String>): String {
        return when (component) {
            "OrchestrationService" -> when (method) {
                "isRunning" -> initialized.toString()
                "isSuspended" -> suspended.toString()
                "toggleSuspend" -> {
                    suspended = params.firstOrNull()?.toBoolean() ?: false
                    suspended.toString()
                }
                "triggerVaultScan" -> "true"
                "resetApplication" -> {
                    clearStorage()
                    "true"
                }
                else -> "true"
            }
            "LlmProviderFactory" -> when (method) {
                "getSettings" -> llmSettingsJson
                "setSettings", "saveSettings" -> {
                    if (params.size > 1) llmSettingsJson = params[1]
                    "true"
                }
                "testProviderConfigJson" -> """{"ok":true,"message":"Verified (simulated Web bridge).","fingerprint":"web-verified"}"""
                else -> "{}"
            }
            "AgenticFabric" -> {
                val prompt = params.firstOrNull() ?: ""
                val sessionId = params.getOrNull(1)?.ifBlank { null } ?: "web-session-1"
                """{"answer":"Sovereign Web Agent Response: Processed \"$prompt\" against local Reference Documents ($chunkCount vector chunks).","sessionId":"$sessionId"}"""
            }
            else -> "{}"
        }
    }

    actual suspend fun getBiometricSupportStatus(): BiometricSupportStatus =
        BiometricSupportStatus(isSupported = false, reason = "Not supported in browser mode.")

    actual suspend fun authenticateBiometric(): Boolean = false

    actual fun saveSensitiveData(data: String) {
        setStorageItem("sensitive_vault_secret", data)
    }

    actual suspend fun triggerEmergencyStop(): Boolean {
        initialized = false
        return true
    }

    actual suspend fun setVaultFolder(folderPath: String, focusKeywords: String): VaultScanResult {
        setStorageItem("vault_folder_path", folderPath)
        if (focusKeywords.isNotBlank()) setStorageItem("vault_focus_keywords", focusKeywords)
        return scanVault()
    }

    actual suspend fun getVaultFolder(): VaultFolderConfig {
        return VaultFolderConfig(
            folder = getStorageItem("vault_folder_path") ?: "Documents/Reveila",
            focusKeywords = getStorageItem("vault_focus_keywords") ?: "strategy, confidential, roadmap, architectural"
        )
    }

    actual suspend fun ensureVaultDirectory(folderPath: String): String {
        return folderPath.ifBlank { "Documents/Reveila" }
    }

    actual suspend fun listVaultDirectories(parentPath: String): List<String> {
        return listOf("Reveila", "Notes", "Research")
    }

    actual suspend fun createVaultDirectory(parentPath: String, newFolderName: String): String {
        val cleanName = newFolderName.trim().ifBlank { "Reveila" }
        val basePrefix = parentPath.trim().trimEnd('/').ifBlank { "Documents" }
        return "$basePrefix/$cleanName"
    }

    actual suspend fun pickSystemFolder(): String? = null

    actual suspend fun importFilesToVault(): VaultImportResult =
        VaultImportResult(importedCount = 0, message = "File import is not supported in browser mode.")

    actual suspend fun scanVault(): VaultScanResult {
        docCount = 1
        chunkCount = 3
        return VaultScanResult(
            folder = getVaultFolder().folder,
            filesScanned = docCount,
            entitiesFound = 4,
            chunkCount = chunkCount,
            status = "SUCCESS"
        )
    }

    actual suspend fun getVaultStats(): VaultStats {
        return VaultStats(
            documentCount = docCount,
            chunkCount = chunkCount,
            folder = getVaultFolder().folder
        )
    }

    actual fun getStorageItem(key: String): String? = memoryStorage[key]

    actual fun setStorageItem(key: String, value: String) {
        memoryStorage[key] = value
    }

    actual fun clearStorage() {
        memoryStorage.clear()
    }

    actual suspend fun factoryResetEnvironment(): Pair<Boolean, String> {
        clearStorage()
        return true to "Browser session and storage cleared."
    }

    actual suspend fun verifyModelPreflight(modelSizeBytes: Long): PreflightCheckResult {
        val cap = getDeviceCapabilities()
        return PreflightCheckResult(
            allowed = cap.canRunLocalGguf,
            tierLabel = cap.hardwareTier,
            recommendedProfile = cap.recommendedModel,
            reason = cap.statusSummary
        )
    }

    actual suspend fun getLocalModelCatalog(): List<LocalModelManifestEntry> = emptyList()

    actual suspend fun checkLocalModelAvailability(modelName: String): LocalModelCheckResult {
        val target = modelName.ifBlank { ModelTierCatalog.MODEL_0_5B }
        return LocalModelCheckResult(
            modelName = target,
            existsLocally = false,
            downloadUrl = ""
        )
    }

    actual suspend fun downloadLocalModel(modelName: String, deleteExistingModels: Boolean): Boolean = false

    actual suspend fun downloadCustomLocalModel(urlOrRepoPath: String, deleteExistingModels: Boolean): Boolean = false

    actual suspend fun pauseLocalModelDownload(modelName: String) {
    }

    actual suspend fun cancelLocalModelDownload(modelName: String) {
    }

    actual fun observeLocalModelDownloadState(): StateFlow<LocalModelDownloadState> =
        modelDownloadState.asStateFlow()

    actual fun streamAgent(
        prompt: String,
        sessionId: String?,
        prevSummary: String?,
        assistantMode: String?,
        spaceId: String?,
        spaceName: String?
    ): Flow<String> = flow {
        if (!spaceId.isNullOrBlank()) {
            emit(invoke("AgenticFabric", "askAgentInSpace", listOf(prompt, spaceId, spaceName ?: "", sessionId ?: "", prevSummary ?: "", assistantMode ?: "")))
        } else {
            emit(invoke("AgenticFabric", "askAgent", listOf(prompt, sessionId ?: "", prevSummary ?: "")))
        }
    }

    actual suspend fun releaseLocalModel() {
    }

    actual suspend fun getPairedClusterStatus(): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun enableDesktopLeadMode(port: Int, remoteUrl: String): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun pairWithDesktop(pairingPayloadOrUrl: String, clusterSecret: String): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun disablePairedClusterMode(): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun discoverLanDesktopLeads(): List<String> = emptyList()
    actual suspend fun installLocalRuntime(): Pair<Boolean, String> = false to "Local runtime is not supported in Web."
    actual suspend fun detectLocalDesktopLlmApps(): List<DetectedLocalLlmApp> = emptyList()
    actual fun cancelActiveInference() {}
}
