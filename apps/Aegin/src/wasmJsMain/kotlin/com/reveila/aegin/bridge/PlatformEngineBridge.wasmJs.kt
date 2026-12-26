package com.reveila.aegin.bridge

import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.js.JsString
import kotlin.js.Promise

private fun jsFetchGet(url: String): Promise<JsString> = js(
    """
    fetch(url, { method: 'GET', credentials: 'same-origin' })
      .then(function(res) {
        if (!res.ok) throw new Error('HTTP ' + res.status);
        return res.text();
      })
    """
)

private fun jsFetchPostJson(url: String, body: String): Promise<JsString> = js(
    """
    fetch(url, {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: body
    }).then(function(res) {
      if (!res.ok) {
        return res.text().then(function(t) { throw new Error('HTTP ' + res.status + ': ' + t); });
      }
      return res.text();
    })
    """
)

private fun jsLocalStorageGet(key: String): String? = js(
    """
    (function() {
      try { return window.localStorage.getItem(key); } catch (e) { return null; }
    })()
    """
)

private fun jsLocalStorageSet(key: String, value: String): Unit = js(
    """
    (function() {
      try { window.localStorage.setItem(key, value); } catch (e) {}
    })()
    """
)

private fun jsLocalStorageClear(): Unit = js(
    """
    (function() {
      try { window.localStorage.clear(); } catch (e) {}
    })()
    """
)

private fun jsEncodeUriComponent(value: String): String = js("encodeURIComponent(value)")

/**
 * WasmJS Web UI bridge connected directly to the hosting Reveila Spring Boot headless server
 * via same-origin `/api/components/{component}/invoke` and `/api/local-models/` endpoints.
 */
actual object PlatformEngineBridge {
    private const val API_VERSION = "1.0.0"

    private val modelDownloadState = MutableStateFlow(LocalModelDownloadState())
    private val memoryStorage = mutableMapOf<String, String>()

    private suspend fun httpGet(path: String): String =
        jsFetchGet(path).await<JsString>().toString()

    private suspend fun httpPostJson(path: String, jsonBody: String): String =
        jsFetchPostJson(path, jsonBody).await<JsString>().toString()

    actual suspend fun startService(systemHome: String?): Boolean {
        return try {
            val status = getEngineStatus()
            status.initialized
        } catch (_: Exception) {
            true
        }
    }

    actual suspend fun getEngineStatus(): EngineStatus {
        return try {
            val raw = httpGet("/api/local-models/status")
            AeginBridge.json.decodeFromString(EngineStatus.serializer(), raw)
        } catch (_: Exception) {
            EngineStatus(
                initialized = true,
                status = "ONLINE",
                platform = "Headless Server (Web)",
                storageMountPath = ""
            )
        }
    }

    actual suspend fun getDeviceCapabilities(): DeviceCapabilityReport {
        return try {
            val raw = httpGet("/api/local-models/capabilities")
            AeginBridge.json.decodeFromString(DeviceCapabilityReport.serializer(), raw)
        } catch (e: Exception) {
            DeviceCapabilityReport(
                hardwareTier = "HEADLESS SERVER",
                recommendedModel = ModelTierCatalog.MODEL_7B,
                canRunLocalGguf = false,
                statusSummary = "Unable to query server capabilities (${e.message ?: "offline"})."
            )
        }
    }

    actual suspend fun invoke(component: String, method: String, params: List<String>): String {
        val payload = buildJsonObject {
            put("version", API_VERSION)
            put("methodName", method)
            put("args", JsonArray(params.map { JsonPrimitive(it) }))
        }.toString()
        return try {
            httpPostJson("/api/components/${jsEncodeUriComponent(component)}/invoke", payload)
        } catch (e: Exception) {
            ""
        }
    }

    actual suspend fun getBiometricSupportStatus(): BiometricSupportStatus =
        BiometricSupportStatus(isSupported = false, reason = "Biometric unlock is not available in browser mode.")

    actual suspend fun authenticateBiometric(): Boolean = false

    actual fun saveSensitiveData(data: String) {
        setStorageItem("sensitive_vault_secret", data)
    }

    actual suspend fun triggerEmergencyStop(): Boolean {
        return try {
            invoke("OrchestrationService", "toggleSuspend", listOf("true"))
            true
        } catch (_: Exception) {
            false
        }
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

    actual suspend fun getAiDocsFolder(): AiDocsFolderConfig {
        val defaultPath = "AI-Generated"
        val configured = getStorageItem("ai_generated_docs_path").orEmpty().trim()
        val effective = configured.ifBlank { defaultPath }
        return AiDocsFolderConfig(
            folder = effective,
            resolvedPath = effective,
            defaultPath = defaultPath,
            isDefault = configured.isBlank() || effective == defaultPath,
            isWritable = true
        )
    }

    actual suspend fun setAiDocsFolder(folderPath: String): AiDocsFolderConfig {
        setStorageItem("ai_generated_docs_path", folderPath.trim())
        return getAiDocsFolder()
    }

    actual suspend fun resetAiDocsFolderToDefault(): AiDocsFolderConfig {
        setStorageItem("ai_generated_docs_path", "")
        return getAiDocsFolder()
    }

    actual suspend fun ensureVaultDirectory(folderPath: String): String =
        folderPath.ifBlank { "Documents/Reveila" }

    actual suspend fun listVaultDirectories(parentPath: String): List<String> = emptyList()

    actual suspend fun createVaultDirectory(parentPath: String, newFolderName: String): String {
        val cleanName = newFolderName.trim().ifBlank { "Reveila" }
        val basePrefix = parentPath.trim().trimEnd('/').ifBlank { "Documents" }
        return "$basePrefix/$cleanName"
    }

    actual suspend fun pickSystemFolder(): String? = null

    actual suspend fun importFilesToVault(): VaultImportResult =
        VaultImportResult(importedCount = 0, message = "Place files in the server's ReveilaVault folder to index them.")

    actual suspend fun importFilesToSpaceWorkingDocs(spaceId: String): VaultImportResult =
        VaultImportResult(importedCount = 0, message = "Space working docs import is not available in browser mode.")

    actual suspend fun buildSpaceWorkingDocsPromptContext(spaceId: String, maxTotalChars: Int): String = ""

    actual suspend fun scanVault(): VaultScanResult {
        return try {
            invoke("OrchestrationService", "triggerVaultScan", emptyList())
            val stats = getVaultStats()
            VaultScanResult(
                folder = stats.folder,
                filesScanned = stats.documentCount,
                entitiesFound = 0,
                chunkCount = stats.chunkCount,
                status = "SUCCESS"
            )
        } catch (_: Exception) {
            VaultScanResult(folder = getVaultFolder().folder, filesScanned = 0, entitiesFound = 0, status = "ERROR")
        }
    }

    actual suspend fun getVaultStats(): VaultStats {
        return try {
            val raw = invoke("KnowledgeVault", "getStats", emptyList())
            val obj = AeginBridge.json.parseToJsonElement(raw).jsonObject
            VaultStats(
                documentCount = obj["documentCount"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                chunkCount = obj["chunkCount"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
                folder = getVaultFolder().folder
            )
        } catch (_: Exception) {
            VaultStats(folder = getVaultFolder().folder)
        }
    }

    actual fun loadUserPreferences(): String = getStorageItem("user_preferences_json") ?: "{}"
    actual fun saveUserPreferences(json: String) { setStorageItem("user_preferences_json", json) }
    actual fun isVoiceInputImeSupported(): Boolean = false
    actual fun isVoiceInputImeDefault(): Boolean = false
    actual fun listInputMethods(): List<InputMethodOption> = emptyList()
    actual fun currentInputMethodId(): String? = null
    actual fun showInputMethodPicker() {}
    actual fun openInputMethodSettings() {}

    actual fun getStorageItem(key: String): String? =
        jsLocalStorageGet(key) ?: memoryStorage[key]

    actual fun setStorageItem(key: String, value: String) {
        memoryStorage[key] = value
        jsLocalStorageSet(key, value)
    }

    actual fun clearStorage() {
        memoryStorage.clear()
        jsLocalStorageClear()
    }

    actual suspend fun factoryResetEnvironment(): Pair<Boolean, String> {
        clearStorage()
        return true to "Browser session preferences cleared."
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

    actual suspend fun getLocalModelCatalog(): List<LocalModelManifestEntry> {
        return try {
            val raw = httpGet("/api/local-models/catalog")
            AeginBridge.json.decodeFromString(ListSerializer(LocalModelManifestEntry.serializer()), raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    actual suspend fun checkLocalModelAvailability(modelName: String): LocalModelCheckResult {
        return try {
            val q = if (modelName.isNotBlank()) "?model=${jsEncodeUriComponent(modelName)}" else ""
            val raw = httpGet("/api/local-models/check$q")
            AeginBridge.json.decodeFromString(LocalModelCheckResult.serializer(), raw)
        } catch (_: Exception) {
            LocalModelCheckResult(modelName = modelName.ifBlank { ModelTierCatalog.MODEL_7B })
        }
    }

    actual suspend fun downloadLocalModel(modelName: String, deleteExistingModels: Boolean): Boolean {
        return try {
            val body = buildJsonObject {
                put("modelName", modelName)
                put("deleteExistingModels", deleteExistingModels)
            }.toString()
            val startRaw = httpPostJson("/api/local-models/download", body)
            val started = AeginBridge.json.parseToJsonElement(startRaw).jsonObject["started"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!started) {
                refreshDownloadStateOnce()
                return false
            }
            pollDownloadUntilTerminal()
        } catch (e: Exception) {
            modelDownloadState.value = LocalModelDownloadState(
                status = "FAILED",
                modelName = modelName,
                message = e.message ?: "Failed to start server model download."
            )
            false
        }
    }

    actual suspend fun downloadCustomLocalModel(urlOrRepoPath: String, deleteExistingModels: Boolean): Boolean {
        val spec = AeginBridge.parseCustomGgufUrl(urlOrRepoPath) ?: return false
        return try {
            val body = buildJsonObject {
                put("url", spec.downloadUrl)
                put("filename", spec.filename)
                put("deleteExistingModels", deleteExistingModels)
            }.toString()
            val startRaw = httpPostJson("/api/local-models/download-custom", body)
            val started = AeginBridge.json.parseToJsonElement(startRaw).jsonObject["started"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!started) {
                refreshDownloadStateOnce()
                return false
            }
            pollDownloadUntilTerminal()
        } catch (e: Exception) {
            modelDownloadState.value = LocalModelDownloadState(
                status = "FAILED",
                modelName = spec.filename,
                message = e.message ?: "Failed to start custom GGUF download."
            )
            false
        }
    }

    private suspend fun refreshDownloadStateOnce(): LocalModelDownloadState {
        return try {
            val raw = httpGet("/api/local-models/download-state")
            val state = AeginBridge.json.decodeFromString(LocalModelDownloadState.serializer(), raw)
            modelDownloadState.value = state
            state
        } catch (_: Exception) {
            modelDownloadState.value
        }
    }

    private suspend fun pollDownloadUntilTerminal(): Boolean {
        while (true) {
            val state = refreshDownloadStateOnce()
            when (state.status) {
                "COMPLETED" -> return true
                "FAILED", "CANCELLED", "PAUSED" -> return false
                else -> delay(600)
            }
        }
    }

    actual suspend fun pauseLocalModelDownload(modelName: String) {
        try {
            httpPostJson("/api/local-models/pause", "{}")
            refreshDownloadStateOnce()
        } catch (_: Exception) {
        }
    }

    actual suspend fun cancelLocalModelDownload(modelName: String) {
        try {
            val body = buildJsonObject { put("modelName", modelName) }.toString()
            httpPostJson("/api/local-models/cancel", body)
            refreshDownloadStateOnce()
        } catch (_: Exception) {
        }
    }

    actual fun observeLocalModelDownloadState(): StateFlow<LocalModelDownloadState> =
        modelDownloadState.asStateFlow()

    actual fun subscribeLiveAnswer(spaceId: String, onText: (String) -> Unit): () -> Unit = {}
    actual fun streamAgent(
        prompt: String,
        sessionId: String?,
        prevSummary: String?,
        assistantMode: String?,
        spaceId: String?,
        spaceName: String?
    ): Flow<String> = flow {
        val wantsLocal = assistantMode.equals("local", ignoreCase = true) ||
            assistantMode.equals("On-Device Model", ignoreCase = true) ||
            (assistantMode.isNullOrBlank() && getStorageItem("selected_llm_mode").equals("local", ignoreCase = true))
        if (wantsLocal) {
            try {
                httpPostJson("/api/local-models/ensure-ready", "{}")
            } catch (_: Exception) {
            }
        }
        val raw = if (!spaceId.isNullOrBlank()) {
            invoke(
                "AgenticFabric",
                "askAgentInSpace",
                listOf(prompt, spaceId, spaceName ?: "", sessionId ?: "", prevSummary ?: "", assistantMode ?: "")
            )
        } else if (!assistantMode.isNullOrBlank()) {
            invoke("AgenticFabric", "askAgentWithMode", listOf(prompt, sessionId ?: "", prevSummary ?: "", assistantMode))
        } else {
            invoke("AgenticFabric", "askAgent", listOf(prompt, sessionId ?: "", prevSummary ?: ""))
        }
        emit(raw)
    }

    actual suspend fun releaseLocalModel() {
    }

    actual suspend fun getPairedClusterStatus(): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun enableDesktopLeadMode(port: Int, remoteUrl: String): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun pairWithDesktop(pairingPayloadOrUrl: String, clusterSecret: String): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun disablePairedClusterMode(): PairedClusterStatus = PairedClusterStatus()
    actual suspend fun discoverLanDesktopLeads(): List<String> = emptyList()

    actual suspend fun installLocalRuntime(): Pair<Boolean, String> {
        return try {
            val raw = httpPostJson("/api/local-models/install-runtime", "{}")
            val obj = AeginBridge.json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: ""
            ok to msg
        } catch (e: Exception) {
            false to (e.message ?: "Failed to install llama-server on host.")
        }
    }

    actual suspend fun detectLocalDesktopLlmApps(): List<DetectedLocalLlmApp> {
        return try {
            val raw = httpGet("/api/local-models/detected-apps")
            AeginBridge.json.decodeFromString(ListSerializer(DetectedLocalLlmApp.serializer()), raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    actual suspend fun checkForAppUpdate(): AppUpdateStatus = AppUpdateStatus(
        distributionChannel = "web",
        supportsInAppInstall = false,
        error = "Web UI updates automatically when you refresh the page."
    )
    actual suspend fun downloadAndInstallAppUpdate(status: AppUpdateStatus): Pair<Boolean, String> =
        false to "Refresh the browser tab to load the latest web version."
    actual fun cancelActiveInference() {}
}
