package com.reveila.aegin.bridge

import com.reveila.aegin.cluster.DesktopClusterHttpServer
import com.reveila.aegin.updates.ClusterPatchRepository
import com.reveila.tools.browser.HeadlessChromiumDriver
import com.reveila.tools.browser.VirtualBrowser
import com.reveila.aegin.model.DesktopLlamaServerManager
import com.reveila.aegin.model.DesktopModelDownloadManager
import com.reveila.aegin.model.ResumableModelDownloader
import com.reveila.aegin.model.VaultDeltaScanner
import com.reveila.aegin.model.VaultIndexSink
import com.reveila.system.DefaultPlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Reveila
import com.reveila.system.RolePrincipal
import com.reveila.system.Subject
import com.reveila.util.json.JsonUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

actual object PlatformEngineBridge {
    private val engine = Reveila()
    private val isStarted = AtomicBoolean(false)
    private val isStarting = AtomicBoolean(false)
    private val desktopDownloadManager = DesktopModelDownloadManager()
    private val desktopLlamaServer = DesktopLlamaServerManager(host = "127.0.0.1", port = 8888)
    private val clusterHttpServer by lazy {
        DesktopClusterHttpServer(
            engine = engine,
            subject = uiSubject,
            patchRepository = ClusterPatchRepository(File(activeSystemHome, "updates"))
        )
    }
    private val llamaControlExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "aegin-desktop-llama-control").apply { isDaemon = true }
    }
    private val vaultDeltaScanner = VaultDeltaScanner()
    private val storageMap = ConcurrentHashMap<String, String>()
    private var activeSystemHome: File = resolveWritableSystemHome()
    private var storageFile: File = File(activeSystemHome, "data/aegin_prefs.properties")

    private val uiSubject = Subject().apply {
        principals.add(RolePrincipal("ui-client"))
        principals.add(RolePrincipal("system"))
        principals.add(RolePrincipal("admin"))
    }

    init {
        loadStorageFromDisk()
        // Use the OS-installed Chrome/Edge/Chromium via CDP with an isolated Aegin profile
        // (zero bundled Chromium, zero browser CVE patching burden, auto-updated by the OS).
        VirtualBrowser.defaultLiveDriverProvider = {
            HeadlessChromiumDriver.getOrCreateIfAvailable(
                userDataDirPath = File(activeSystemHome, "browser-runtime/cdp-profile").absolutePath
            )
        }
    }

    private fun resolveWritableSystemHome(): File {
        val explicitProp = System.getProperty("system.home")
        val targetDir = if (!explicitProp.isNullOrBlank()) {
            File(explicitProp)
        } else {
            File(System.getProperty("user.home"), ".reveila/aegin-home")
        }
        stageBundledResourcesIfNeeded(targetDir)
        return targetDir
    }

    private fun stageBundledResourcesIfNeeded(targetDir: File) {
        if (!targetDir.exists()) targetDir.mkdirs()
        val bundledFiles = listOf(
            "configs/reveila.properties",
            "configs/governance-policy.json",
            "configs/global-perimeter.json",
            "configs/logo.txt",
            "configs/shared/standard.json",
            "configs/java/java.json",
            "configs/android/android.json",
            "configs/settings/llm.json",
            "configs/settings/security.properties",
            "configs/settings/identity.properties",
            "configs/templates/intent_validation_prompt.md",
            "configs/templates/prompts/default.md",
            "configs/templates/prompts/conversational.md",
            "configs/templates/prompts/models/qwen2.5-0.5b-instruct.md",
            "configs/templates/prompts/models/gemma-2-2b-it.md",
            "configs/templates/prompts/families/qwen2.5.md",
            "configs/templates/prompts/families/gemma.md",
            "configs/templates/prompts/families/llama3.md",
            "models/manifest.json"
        )
        val loader = PlatformEngineBridge::class.java.classLoader
        for (rel in bundledFiles) {
            val dst = File(targetDir, rel)
            val alwaysRefresh = rel == "models/manifest.json"
            if (!dst.exists() || alwaysRefresh) {
                val stream = loader?.getResourceAsStream("reveila/$rel")
                if (stream != null) {
                    dst.parentFile?.mkdirs()
                    stream.use { input ->
                        dst.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
        }
        listOf("logs", "data", "temp", "plugins", "libs", "ReveilaVault", "AI-Generated", "models").forEach {
            File(targetDir, it).mkdirs()
        }
    }

    private fun loadStorageFromDisk() {
        try {
            if (storageFile.exists()) {
                val props = java.util.Properties()
                storageFile.inputStream().use { props.load(it) }
                for (name in props.stringPropertyNames()) {
                    storageMap[name] = props.getProperty(name)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveStorageToDisk() {
        try {
            storageFile.parentFile?.mkdirs()
            val props = java.util.Properties()
            for ((k, v) in storageMap) {
                props.setProperty(k, v)
            }
            storageFile.outputStream().use { props.store(it, "Aegin Desktop Preferences") }
        } catch (_: Exception) {
        }
    }

    actual suspend fun startService(systemHome: String?): Boolean = withContext(Dispatchers.IO) {
        if (engine.isRunning()) {
            isStarted.set(true)
            return@withContext true
        }
        if (!isStarting.compareAndSet(false, true)) {
            // Wait for the in-progress startup triggered by another caller (e.g. AeginApp vs HomeScreen)
            // instead of returning early while the engine is still initializing.
            val deadline = System.currentTimeMillis() + 30_000L
            while (isStarting.get() && !engine.isRunning() && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(50)
            }
            isStarted.set(engine.isRunning())
            return@withContext engine.isRunning()
        }
        try {
            if (!systemHome.isNullOrBlank()) {
                activeSystemHome = File(systemHome)
                stageBundledResourcesIfNeeded(activeSystemHome)
            }
            val props = Properties()
            props.setProperty("system.home", activeSystemHome.absolutePath)
            props.setProperty("platform", "java")
            props.setProperty("launch.strict.mode", "false")
            val configuredAiDocs = resolveAiDocsDirectory(getStorageItem("ai_generated_docs_path").orEmpty())
            props.setProperty("ai.generated.docs.dir", configuredAiDocs.absolutePath)

            val adapter = DefaultPlatformAdapter(props)
            engine.start(adapter)
            isStarted.set(engine.isRunning())

            // Sync decoupled AI Generated Docs root and active Knowledge Vault root with AgenticFabric
            syncStoragePathsToEngine(
                vaultResolvedPath = getVaultFolder().resolvedPath,
                aiDocsResolvedPath = configuredAiDocs.absolutePath
            )

            // Initial vault scan so vectors are ready immediately
            performLocalVaultScan(getVaultFolder().folder)
            startDesktopLocalLlmIfAvailableAsync()
            engine.isRunning()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            isStarting.set(false)
        }
    }

    actual suspend fun getEngineStatus(): EngineStatus = withContext(Dispatchers.IO) {
        if (!engine.isRunning() && !isStarting.get()) {
            startService(null)
        }
        val osName = System.getProperty("os.name") ?: "Desktop"
        EngineStatus(
            initialized = engine.isRunning(),
            status = if (engine.isRunning()) "ONLINE" else "INITIALIZING_CORE",
            platform = osName,
            storageMountPath = activeSystemHome.absolutePath
        )
    }

    actual suspend fun getDeviceCapabilities(): DeviceCapabilityReport = withContext(Dispatchers.IO) {
        val osBean = java.lang.management.ManagementFactory.getOperatingSystemMXBean()
        val sunBean = osBean as? com.sun.management.OperatingSystemMXBean
        val totalRamBytes = sunBean?.totalMemorySize ?: Runtime.getRuntime().maxMemory()
        val availRamBytes = sunBean?.freeMemorySize ?: Runtime.getRuntime().freeMemory()
        val totalRamGb = totalRamBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val availRamGb = availRamBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val cpuCores = Runtime.getRuntime().availableProcessors()

        val modelsDir = File(activeSystemHome, "models").apply { mkdirs() }
        val usableDiskBytes = modelsDir.usableSpace
        val freeDiskGb = usableDiskBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

        val arch = System.getProperty("os.arch") ?: "x86_64"
        val gpuInfo = com.reveila.aegin.model.DesktopHardwareProbe.detectGpu(totalRamGb)
        val manifest = readDesktopModelManifest()
        val desktopPolicy = AeginBridge.resolveHardwarePolicy(manifest, "desktop")
        val recommendation = ModelTierCatalog.recommendModel(
            EnvironmentProfile(
                target = "desktop",
                totalRamGb = totalRamGb,
                availableRamGb = availRamGb,
                freeDiskGb = freeDiskGb,
                gpuVramGb = gpuInfo.vramGb,
                hasDiscreteGpu = gpuInfo.hasDiscreteGpu,
                hasUnifiedMemoryGpu = gpuInfo.hasUnifiedMemoryGpu,
                cpuCores = cpuCores,
                isLowMemory = availRamGb < 1.0,
                diskBufferGb = desktopPolicy.minDiskBufferGb,
                hardwarePolicy = desktopPolicy,
                manifestModels = manifest.models
            )
        )
        val tier = recommendation.hardwareTier
        val recModel = recommendation.recommendedModel
        val recSizeMb = recommendation.recommendedModelSizeMb
        val hasEnoughDisk = recommendation.hasEnoughStorage

        val stagedFiles = modelsDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("gguf", ignoreCase = true) }
            ?.map { "${it.name} (${it.length() / (1024 * 1024)} MB)" }
            .orEmpty()

        val runtimeAvailable = desktopLlamaServer.isRuntimeAvailable(activeSystemHome)
        val canRunLocal = desktopPolicy.enabled && totalRamGb >= desktopPolicy.minUsableRamGb && hasEnoughDisk && runtimeAvailable
        val gpuLabel = when {
            gpuInfo.hasDiscreteGpu && gpuInfo.gpuName.isNotBlank() -> "GPU: ${gpuInfo.gpuName} (${gpuInfo.vramGb} GB VRAM)"
            gpuInfo.hasUnifiedMemoryGpu -> "GPU: ${gpuInfo.gpuName} (${gpuInfo.vramGb} GB Unified)"
            else -> "CPU-only ($cpuCores cores)"
        }
        val summary = when {
            !desktopPolicy.enabled -> desktopPolicy.unsupportedMessage.ifBlank {
                "On-device AI is disabled in models/manifest.json. Use a Self-Hosted or Cloud AI."
            }
            totalRamGb < desktopPolicy.minUsableRamGb -> desktopPolicy.unsupportedMessage.ifBlank {
                "Desktop ($arch) has < ${desktopPolicy.minPhysicalRamGb.toInt()} GB RAM ($tier). Use a Self-Hosted or Cloud AI."
            }
            !hasEnoughDisk -> "Insufficient disk space (${kotlin.math.round(freeDiskGb * 10.0) / 10.0} GB free) even for compact $recModel (~$recSizeMb MB + ${desktopPolicy.minDiskBufferGb} GB buffer)."
            !runtimeAvailable -> "Local GGUF runtime (llama-server) is not installed yet. Place llama-server in ~/.reveila/aegin-home/bin (or PATH) to run offline models, or use a Self-Hosted / Cloud AI."
            recommendation.downgradedReason.isNotBlank() -> "Desktop ($arch, $gpuLabel). Recommended: $recModel (~$recSizeMb MB). ${recommendation.downgradedReason}."
            else -> "Desktop ($arch, $gpuLabel) verified ($tier). Recommended model: $recModel (~$recSizeMb MB)."
        }

        DeviceCapabilityReport(
            totalRamGb = kotlin.math.round(totalRamGb * 10.0) / 10.0,
            availableRamGb = kotlin.math.round(availRamGb * 10.0) / 10.0,
            isLowMemory = availRamGb < 1.0,
            freeDiskGb = kotlin.math.round(freeDiskGb * 10.0) / 10.0,
            hasEnoughStorage = hasEnoughDisk,
            cpuAbi = arch,
            cpuCores = cpuCores,
            gpuName = gpuInfo.gpuName,
            gpuVramGb = gpuInfo.vramGb,
            hasDiscreteGpu = gpuInfo.hasDiscreteGpu,
            hasUnifiedMemoryGpu = gpuInfo.hasUnifiedMemoryGpu,
            supportsSimdDotProd = true,
            supportsFp16 = true,
            supportsVulkanCompute = gpuInfo.hasDiscreteGpu || gpuInfo.hasUnifiedMemoryGpu,
            hardwareTier = tier,
            recommendedModel = recModel,
            recommendedModelSizeMb = recSizeMb,
            downgradedReason = recommendation.downgradedReason,
            canRunLocalGguf = canRunLocal,
            modelsStagingPath = modelsDir.absolutePath,
            stagedModels = stagedFiles,
            statusSummary = summary
        )
    }

    actual suspend fun invoke(component: String, method: String, params: List<String>): String =
        withContext(Dispatchers.IO) {
            if (!engine.isRunning()) {
                startService(null)
            }
            if (component == "OrchestrationService" && method == "isRunning") {
                return@withContext engine.isRunning().toString()
            }

            val typedParams: Array<Any?> = params.map { param ->
                when {
                    param.equals("true", ignoreCase = true) -> true
                    param.equals("false", ignoreCase = true) -> false
                    else -> param
                }
            }.toTypedArray()

            val result = engine.invoke(component, method, typedParams, "127.0.0.1", uiSubject)

            // Only synthesize an offline RAG fallback when the request explicitly targeted the local on-device daemon
            // and llama-server is not running locally. Never swallow remote Cloud / Self-Hosted / Cluster errors or timeouts.
            if (component == "AgenticFabric" && (method == "askAgent" || method == "askAgentWithMode" || method == "askAgentInSpace") && result is Map<*, *>) {
                val answer = result["answer"]?.toString() ?: ""
                val errorCode = result["errorCode"]?.toString().orEmpty()
                val assistantModeParam = when (method) {
                    "askAgentInSpace" -> params.getOrNull(5).orEmpty()
                    "askAgentWithMode" -> params.getOrNull(3).orEmpty()
                    else -> ""
                }
                val isLocalTarget = assistantModeParam.equals("On-Device Model", ignoreCase = true) ||
                    assistantModeParam.equals("local", ignoreCase = true) ||
                    (assistantModeParam.isBlank() && getStorageItem("selected_llm_mode").equals("local", ignoreCase = true))
                val isLocalDaemonRefused = (answer.contains("127.0.0.1") || answer.contains("localhost")) &&
                    (answer.contains("Failed to get response from LLM") || answer.contains("LLM Invocation Failure"))
                if (isLocalTarget && isLocalDaemonRefused && errorCode != "AI_LOOP_TIMEOUT") {
                    val userPrompt = params.firstOrNull() ?: ""
                    val ragSnippets = try {
                        engine.invoke("KnowledgeVault", "search", arrayOf<Any?>(userPrompt, 3), "127.0.0.1", uiSubject)?.toString()
                    } catch (_: Exception) {
                        null
                    }
                    val synthesized = buildString {
                        appendLine("Sovereign On-Device RAG Response (Reference Documents Active):")
                        if (!ragSnippets.isNullOrBlank() && !ragSnippets.contains("No relevant internal documents")) {
                            appendLine(ragSnippets)
                        } else {
                            appendLine("Local AI model daemon is not running yet. Start the on-device model in Settings or switch to a Cloud/Cluster model and retry.")
                        }
                    }.trim()
                    val fallbackMap = mapOf(
                        "answer" to synthesized,
                        "sessionId" to (result["sessionId"]?.toString() ?: "local-session"),
                        "retryable" to true
                    )
                    return@withContext JsonUtil.toJsonString(fallbackMap)
                }
            }

            when (result) {
                null -> "null"
                is String -> result
                is Number, is Boolean -> result.toString()
                is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    JsonUtil.toJsonString(result as Map<String, Any?>)
                }
                else -> result.toString()
            }
        }

    actual suspend fun getBiometricSupportStatus(): BiometricSupportStatus =
        BiometricSupportStatus(isSupported = false, reason = "Not supported on Desktop.")

    actual suspend fun authenticateBiometric(): Boolean = false

    actual fun saveSensitiveData(data: String) {
        setStorageItem("sensitive_vault_secret", data)
    }

    actual suspend fun triggerEmergencyStop(): Boolean = withContext(Dispatchers.IO) {
        desktopLlamaServer.stop()
        if (engine.isRunning()) {
            engine.shutdown()
        }
        isStarted.set(false)
        true
    }

    private fun normalizeFolderDisplayCasing(rawPath: String): String {
        val trimmed = rawPath.trim().replace('\\', '/')
        return when {
            trimmed.equals("documents", ignoreCase = true) -> "Documents"
            trimmed.startsWith("documents/", ignoreCase = true) -> "Documents/" + trimmed.substringAfter('/')
            trimmed.equals("download", ignoreCase = true) || trimmed.equals("downloads", ignoreCase = true) -> "Downloads"
            trimmed.startsWith("download/", ignoreCase = true) || trimmed.startsWith("downloads/", ignoreCase = true) ->
                "Downloads/" + trimmed.substringAfter('/')
            trimmed.isBlank() -> "Documents/Reveila"
            else -> trimmed
        }
    }

    actual suspend fun setVaultFolder(folderPath: String, focusKeywords: String): VaultScanResult =
        withContext(Dispatchers.IO) {
            val canonical = normalizeFolderDisplayCasing(folderPath)
            setStorageItem("vault_folder_path", canonical)
            if (focusKeywords.isNotBlank()) {
                setStorageItem("vault_focus_keywords", focusKeywords)
            }
            val resolvedDir = resolveVaultDirectory(canonical)
            syncStoragePathsToEngine(vaultResolvedPath = resolvedDir.absolutePath)
            performLocalVaultScan(canonical)
        }

    actual suspend fun getVaultFolder(): VaultFolderConfig = withContext(Dispatchers.IO) {
        val rawFolder = getStorageItem("vault_folder_path") ?: "Documents/Reveila"
        val normalized = normalizeFolderDisplayCasing(rawFolder)
        val dir = resolveVaultDirectory(normalized)
        val writable = dir.exists() && dir.isDirectory && dir.canWrite()
        val keywords = getStorageItem("vault_focus_keywords") ?: "strategy, confidential, roadmap, architectural"
        VaultFolderConfig(
            folder = dir.absolutePath,
            focusKeywords = keywords,
            resolvedPath = dir.absolutePath,
            isWritable = writable,
            isAppPrivateStorage = false,
            statusNotice = if (!writable) "Folder '${dir.absolutePath}' is not writable. Please choose a writable directory." else ""
        )
    }

    private fun defaultAiDocsDirectory(): File {
        val publicDir = File(File(System.getProperty("user.home"), "Documents"), "Reveila-Memory")
        if ((publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
            return publicDir
        }
        val dir = File(activeSystemHome, "AI-Generated")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun defaultSpaceWorkingRootDir(): File {
        val publicDir = File(File(System.getProperty("user.home"), "Documents"), "Reveila-Working")
        if ((publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
            return publicDir
        }
        val dir = File(activeSystemHome, "Working")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun resolveAiDocsDirectory(rawPath: String): File {
        val trimmed = rawPath.trim()
        val dir = if (trimmed.isBlank()) {
            defaultAiDocsDirectory()
        } else {
            val normalized = trimmed.replace('\\', '/')
            val direct = File(trimmed)
            when {
                direct.isAbsolute -> direct
                normalized.startsWith("Download/", ignoreCase = true) ||
                    normalized.startsWith("Downloads/", ignoreCase = true) -> {
                    val sub = normalized.substringAfter('/', "Reveila-AI-Docs").ifBlank { "Reveila-AI-Docs" }
                    File(File(System.getProperty("user.home"), "Downloads"), sub)
                }
                normalized.startsWith("Documents/", ignoreCase = true) -> {
                    val sub = normalized.substringAfter('/', "Reveila-AI-Docs").ifBlank { "Reveila-AI-Docs" }
                    File(File(System.getProperty("user.home"), "Documents"), sub)
                }
                else -> File(activeSystemHome, normalized)
            }
        }
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private fun countFilesRecursively(dir: File): Int {
        if (!dir.exists() || !dir.isDirectory) return 0
        return dir.walkTopDown().count { it.isFile && !it.name.startsWith(".") }
    }

    private fun syncStoragePathsToEngine(
        vaultResolvedPath: String? = null,
        aiDocsResolvedPath: String? = null
    ) {
        if (!engine.isRunning()) return
        try {
            if (!vaultResolvedPath.isNullOrBlank()) {
                engine.invoke("AgenticFabric", "setActiveVaultRoot", arrayOf<Any?>(vaultResolvedPath), "127.0.0.1", uiSubject)
            }
            if (!aiDocsResolvedPath.isNullOrBlank()) {
                engine.invoke("AgenticFabric", "setAiDocsRoot", arrayOf<Any?>(aiDocsResolvedPath), "127.0.0.1", uiSubject)
            }
        } catch (_: Exception) {
        }
    }

    actual suspend fun getAiDocsFolder(): AiDocsFolderConfig = withContext(Dispatchers.IO) {
        val defaultDir = defaultAiDocsDirectory()
        val rawStored = getStorageItem("ai_generated_docs_path").orEmpty().trim()
        val dir = resolveAiDocsDirectory(rawStored)
        val writable = dir.exists() && dir.isDirectory && dir.canWrite()
        val isDefault = rawStored.isBlank() ||
            dir.absolutePath.equals(defaultDir.absolutePath, ignoreCase = true)
        AiDocsFolderConfig(
            folder = dir.absolutePath,
            resolvedPath = dir.absolutePath,
            defaultPath = defaultDir.absolutePath,
            isDefault = isDefault,
            isWritable = writable,
            fileCount = countFilesRecursively(dir),
            statusNotice = if (!writable) "Folder '${dir.absolutePath}' is not writable. Please choose a writable directory." else ""
        )
    }

    actual suspend fun setAiDocsFolder(folderPath: String): AiDocsFolderConfig = withContext(Dispatchers.IO) {
        val trimmed = folderPath.trim()
        val dir = resolveAiDocsDirectory(trimmed)
        if (trimmed.isBlank()) {
            storageMap.remove("ai_generated_docs_path")
            saveStorageToDisk()
        } else {
            setStorageItem("ai_generated_docs_path", dir.absolutePath)
        }
        syncStoragePathsToEngine(aiDocsResolvedPath = dir.absolutePath)
        getAiDocsFolder()
    }

    actual suspend fun resetAiDocsFolderToDefault(): AiDocsFolderConfig = withContext(Dispatchers.IO) {
        storageMap.remove("ai_generated_docs_path")
        saveStorageToDisk()
        val defaultDir = defaultAiDocsDirectory()
        syncStoragePathsToEngine(aiDocsResolvedPath = defaultDir.absolutePath)
        getAiDocsFolder()
    }

    actual suspend fun ensureVaultDirectory(folderPath: String): String = withContext(Dispatchers.IO) {
        val targetPath = normalizeFolderDisplayCasing(folderPath)
        resolveVaultDirectory(targetPath)
        targetPath
    }

    actual suspend fun listVaultDirectories(parentPath: String): List<String> = withContext(Dispatchers.IO) {
        val normalized = parentPath.trim().replace('\\', '/').trimEnd('/')
        val direct = File(parentPath)
        val userHome = System.getProperty("user.home")
        val baseDir = when {
            direct.isAbsolute -> direct
            normalized.equals("Download", ignoreCase = true) || normalized.equals("Downloads", ignoreCase = true) -> {
                File(userHome, "Downloads")
            }
            normalized.startsWith("Download/", ignoreCase = true) || normalized.startsWith("Downloads/", ignoreCase = true) -> {
                File(File(userHome, "Downloads"), normalized.substringAfter('/'))
            }
            normalized.equals("documents", ignoreCase = true) || normalized.isBlank() -> {
                val docs = File(userHome, "Documents")
                val defaultDir = File(docs, "Reveila")
                if (!defaultDir.exists()) {
                    defaultDir.mkdirs()
                }
                docs
            }
            normalized.startsWith("documents/", ignoreCase = true) -> {
                File(File(userHome, "Documents"), normalized.substringAfter('/'))
            }
            else -> {
                File(File(userHome, "Documents"), normalized)
            }
        }
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        baseDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.map { it.name }
            ?.sortedBy { it.lowercase() }
            ?: emptyList()
    }

    actual suspend fun createVaultDirectory(parentPath: String, newFolderName: String): String = withContext(Dispatchers.IO) {
        val cleanName = newFolderName.trim().replace('/', '_').replace('\\', '_').ifBlank { "Reveila" }
        val basePrefix = parentPath.trim().replace('\\', '/').trimEnd('/').ifBlank { "Documents" }
        val combinedPath = "$basePrefix/$cleanName"
        resolveVaultDirectory(combinedPath)
        combinedPath
    }

    actual suspend fun pickSystemFolder(): String? = withContext(Dispatchers.IO) {
        try {
            var chosen: String? = null
            javax.swing.SwingUtilities.invokeAndWait {
                // Disable Win32 COM ShellFolder enumeration in Swing JFileChooser so it never locks
                // or stalls Windows Explorer when browsing Downloads/Documents.
                javax.swing.UIManager.put("FileChooser.useShellFolder", java.lang.Boolean.FALSE)
                val chooser = javax.swing.JFileChooser().apply {
                    dialogTitle = "Select or Create Reference Documents Folder"
                    fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                    currentDirectory = File(System.getProperty("user.home"), "Documents").apply { mkdirs() }
                }
                val result = chooser.showOpenDialog(null)
                if (result == javax.swing.JFileChooser.APPROVE_OPTION && chooser.selectedFile != null) {
                    val selected = chooser.selectedFile
                    if (!selected.exists()) {
                        selected.mkdirs()
                    }
                    chosen = selected.absolutePath
                }
            }
            chosen
        } catch (_: Exception) {
            null
        }
    }

    actual suspend fun importFilesToVault(): VaultImportResult = withContext(Dispatchers.IO) {
        val chosenFiles = mutableListOf<File>()
        try {
            javax.swing.SwingUtilities.invokeAndWait {
                // Disable Win32 COM ShellFolder enumeration in Swing JFileChooser so it never locks
                // or stalls Windows Explorer when browsing Downloads/Documents.
                javax.swing.UIManager.put("FileChooser.useShellFolder", java.lang.Boolean.FALSE)
                val chooser = javax.swing.JFileChooser().apply {
                    dialogTitle = "Copy Documents into Knowledge Vault"
                    fileSelectionMode = javax.swing.JFileChooser.FILES_ONLY
                    isMultiSelectionEnabled = true
                    currentDirectory = File(System.getProperty("user.home"), "Documents").apply { mkdirs() }
                }
                if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                    val selected = chooser.selectedFiles
                    if (selected != null && selected.isNotEmpty()) {
                        chosenFiles.addAll(selected)
                    } else if (chooser.selectedFile != null) {
                        chosenFiles.add(chooser.selectedFile)
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (chosenFiles.isEmpty()) {
            return@withContext VaultImportResult(importedCount = 0, message = "No files selected.")
        }
        val vaultCfg = getVaultFolder()
        val targetDir = File(vaultCfg.resolvedPath.ifBlank { vaultCfg.folder })
        if (!targetDir.exists()) targetDir.mkdirs()

        var imported = 0
        var skipped = 0
        for (src in chosenFiles) {
            try {
                if (!src.isFile) {
                    skipped++
                    continue
                }
                val dest = File(targetDir, src.name)
                if (src.canonicalFile != dest.canonicalFile) {
                    src.copyTo(dest, overwrite = true)
                }
                imported++
            } catch (_: Exception) {
                skipped++
            }
        }
        val scanRes = if (imported > 0) {
            performLocalVaultScan(targetDir.absolutePath)
        } else {
            null
        }
        val msg = buildString {
            append("Copied $imported file(s) into ${targetDir.absolutePath}")
            if (skipped > 0) append(" ($skipped skipped)")
            append(".")
            val unextractable = scanRes?.unextractableFiles.orEmpty()
            if (unextractable.isNotEmpty()) {
                val sample = unextractable.take(3).joinToString(", ")
                val more = if (unextractable.size > 3) " (+${unextractable.size - 3} more)" else ""
                append("\n\n⚠️ ${unextractable.size} file(s) had no extractable text (likely scanned or image-only PDF) and could not be text-indexed: $sample$more.")
            }
        }
        VaultImportResult(
            importedCount = imported,
            skippedCount = skipped,
            targetPath = targetDir.absolutePath,
            message = msg
        )
    }

    actual suspend fun importFilesToSpaceWorkingDocs(spaceId: String): VaultImportResult = withContext(Dispatchers.IO) {
        val chosenFiles = mutableListOf<File>()
        try {
            javax.swing.SwingUtilities.invokeAndWait {
                javax.swing.UIManager.put("FileChooser.useShellFolder", java.lang.Boolean.FALSE)
                val chooser = javax.swing.JFileChooser().apply {
                    dialogTitle = "Add Working Docs to Space"
                    fileSelectionMode = javax.swing.JFileChooser.FILES_ONLY
                    isMultiSelectionEnabled = true
                    currentDirectory = File(System.getProperty("user.home"), "Documents").apply { mkdirs() }
                }
                if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                    val selected = chooser.selectedFiles
                    if (selected != null && selected.isNotEmpty()) {
                        chosenFiles.addAll(selected)
                    } else if (chooser.selectedFile != null) {
                        chosenFiles.add(chooser.selectedFile)
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (chosenFiles.isEmpty()) {
            return@withContext VaultImportResult(importedCount = 0, message = "No files selected.")
        }
        val targetDir = com.reveila.aegin.model.SpaceWorkingDocsManager.resolveSpaceDir(
            workingRootDir = defaultSpaceWorkingRootDir(),
            spaceId = spaceId,
            createIfMissing = true
        )
        var imported = 0
        var skipped = 0
        val importedNames = mutableListOf<String>()
        for (src in chosenFiles) {
            try {
                if (!src.isFile) {
                    skipped++
                    continue
                }
                val dest = File(targetDir, src.name)
                if (src.canonicalFile != dest.canonicalFile) {
                    src.copyTo(dest, overwrite = true)
                }
                imported++
                importedNames.add(src.name)
            } catch (_: Exception) {
                skipped++
            }
        }
        val msg = buildString {
            append("Added $imported working file(s) to Space folder (${targetDir.absolutePath})")
            if (skipped > 0) append(" ($skipped skipped)")
            append(".")
        }
        VaultImportResult(
            importedCount = imported,
            skippedCount = skipped,
            targetPath = targetDir.absolutePath,
            message = msg,
            importedFileNames = importedNames
        )
    }

    actual suspend fun buildSpaceWorkingDocsPromptContext(spaceId: String, maxTotalChars: Int): String =
        withContext(Dispatchers.IO) {
            com.reveila.aegin.model.SpaceWorkingDocsManager.buildPromptContext(
                workingRootDir = defaultSpaceWorkingRootDir(),
                spaceId = spaceId,
                maxTotalChars = maxTotalChars
            )
        }

    actual suspend fun scanVault(): VaultScanResult = withContext(Dispatchers.IO) {
        val folder = getVaultFolder().folder
        performLocalVaultScan(folder)
    }

    actual suspend fun getVaultStats(): VaultStats = withContext(Dispatchers.IO) {
        var docCount = 0
        var chunkCount = 0
        if (engine.isRunning()) {
            try {
                val d = engine.invoke("KnowledgeVault", "getDocumentCount", emptyArray(), "127.0.0.1", uiSubject)
                if (d is Number) docCount = d.toInt()
                val c = engine.invoke("KnowledgeVault", "getChunkCount", emptyArray(), "127.0.0.1", uiSubject)
                if (c is Number) chunkCount = c.toInt()
            } catch (_: Exception) {
            }
        }
        VaultStats(
            documentCount = docCount,
            chunkCount = chunkCount,
            folder = getVaultFolder().folder
        )
    }

    actual fun loadUserPreferences(): String {
        val file = File(activeSystemHome, "configs/settings/user-preferences.json")
        return if (file.exists()) runCatching { file.readText() }.getOrDefault("{}") else "{}"
    }

    actual fun saveUserPreferences(json: String) {
        runCatching {
            val file = File(activeSystemHome, "configs/settings/user-preferences.json")
            file.parentFile?.mkdirs()
            file.writeText(json)
        }
        setStorageItem("user_preferences_json", json)
    }

    actual fun isVoiceInputImeSupported(): Boolean = false
    actual fun isVoiceInputImeDefault(): Boolean = false
    actual fun listInputMethods(): List<InputMethodOption> = emptyList()
    actual fun currentInputMethodId(): String? = null
    actual fun showInputMethodPicker() {}
    actual fun openInputMethodSettings() {}

    actual fun getStorageItem(key: String): String? = storageMap[key]

    actual fun setStorageItem(key: String, value: String) {
        storageMap[key] = value
        saveStorageToDisk()
    }

    actual fun clearStorage() {
        storageMap.clear()
        vaultDeltaScanner.reset()
        saveStorageToDisk()
    }

    actual suspend fun factoryResetEnvironment(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            releaseLocalModel()
            if (engine.isRunning()) {
                try {
                    engine.invoke("OrchestrationService", "resetApplication", emptyArray(), "127.0.0.1", uiSubject)
                    engine.invoke("KnowledgeVault", "clear", emptyArray(), "127.0.0.1", uiSubject)
                    engine.shutdown()
                } catch (_: Exception) {
                }
            }
            clearStorage()
            val homeDir = resolveWritableSystemHome()
            val modelsDir = File(homeDir, "models")
            if (modelsDir.exists()) modelsDir.deleteRecursively()
            listOf("configs", "data", "logs", "temp").forEach { sub ->
                val target = File(homeDir, sub)
                if (target.exists()) target.deleteRecursively()
            }
            resolveWritableSystemHome()
            startService(null)
            true to "Factory reset complete. Local configs, data, logs, and downloaded models were wiped and restored to defaults."
        } catch (e: Exception) {
            false to "Factory reset encountered an error: ${e.message ?: "unknown error"}"
        }
    }

    private fun resolveVaultDirectory(folderPath: String): File {
        val normalized = folderPath.trim().replace('\\', '/')
        val direct = File(folderPath)
        val dir = when {
            direct.isAbsolute -> direct
            normalized.startsWith("Download/", ignoreCase = true) ||
                normalized.startsWith("Downloads/", ignoreCase = true) ||
                normalized.equals("Download", ignoreCase = true) ||
                normalized.equals("Downloads", ignoreCase = true) -> {
                val subPath = normalized.substringAfter('/', "Reveila").ifBlank { "Reveila" }
                val userDownloads = File(System.getProperty("user.home"), "Downloads")
                File(userDownloads, subPath)
            }
            normalized.startsWith("Documents/", ignoreCase = true) || normalized.equals("Documents", ignoreCase = true) -> {
                val subPath = normalized.substringAfter('/', "Reveila").ifBlank { "Reveila" }
                val userDocs = File(System.getProperty("user.home"), "Documents")
                File(userDocs, subPath)
            }
            else -> {
                val userDocs = File(System.getProperty("user.home"), "Documents")
                File(userDocs, normalized.ifBlank { "Reveila" })
            }
        }
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    private val engineVaultSink = object : VaultIndexSink {
        override val isReady: Boolean
            get() = engine.isRunning()

        override fun clear() {
            try {
                engine.invoke("KnowledgeVault", "clear", emptyArray(), "127.0.0.1", uiSubject)
            } catch (_: Exception) {
            }
        }

        override fun setFocusKeywords(keywordsCsv: String) {
            try {
                engine.invoke("KnowledgeVault", "setFocusKeywords", arrayOf<Any?>(keywordsCsv), "127.0.0.1", uiSubject)
            } catch (_: Exception) {
            }
        }

        override fun indexDocument(id: String, content: String, metadata: Map<String, Any?>) {
            try {
                engine.invoke(
                    "KnowledgeVault",
                    "indexDocument",
                    arrayOf<Any?>(id, content, metadata),
                    "127.0.0.1",
                    uiSubject
                )
            } catch (_: Exception) {
            }
        }

        override fun removeDocument(id: String) {
            try {
                engine.invoke("KnowledgeVault", "removeDocument", arrayOf<Any?>(id), "127.0.0.1", uiSubject)
            } catch (_: Exception) {
            }
        }

        override fun getDocumentCount(): Int {
            return try {
                (engine.invoke("KnowledgeVault", "getDocumentCount", emptyArray(), "127.0.0.1", uiSubject) as? Number)?.toInt() ?: 0
            } catch (_: Exception) {
                0
            }
        }

        override fun getChunkCount(): Int {
            return try {
                (engine.invoke("KnowledgeVault", "getChunkCount", emptyArray(), "127.0.0.1", uiSubject) as? Number)?.toInt() ?: 0
            } catch (_: Exception) {
                0
            }
        }
    }

    private fun performLocalVaultScan(folderPath: String): VaultScanResult {
        val dir = resolveVaultDirectory(folderPath)
        val keywordsCsv = getStorageItem("vault_focus_keywords") ?: "strategy, confidential, roadmap, architectural"
        val summary = vaultDeltaScanner.scan(
            rootDir = dir,
            keywordsCsv = keywordsCsv,
            sink = engineVaultSink
        )

        return VaultScanResult(
            folder = folderPath,
            filesScanned = summary.totalIndexedFiles,
            entitiesFound = summary.totalEntitiesFound,
            chunkCount = summary.chunkCount,
            status = "SUCCESS",
            unextractableFiles = summary.unextractableFiles
        )
    }

    actual suspend fun verifyModelPreflight(modelSizeBytes: Long): PreflightCheckResult =
        withContext(Dispatchers.IO) {
            val cap = getDeviceCapabilities()
            PreflightCheckResult(
                allowed = cap.canRunLocalGguf,
                tierLabel = cap.hardwareTier,
                recommendedProfile = cap.recommendedModel,
                reason = cap.statusSummary
            )
        }

    private fun readDesktopModelManifest(): LocalModelManifest {
        val downloadsOverride = File(activeSystemHome, "downloads/manifest.json")
        val file = File(activeSystemHome, "models/manifest.json")
        val raw = try {
            when {
                downloadsOverride.exists() && downloadsOverride.length() > 0L ->
                    downloadsOverride.readText(Charsets.UTF_8)
                file.exists() && file.length() > 0L ->
                    file.readText(Charsets.UTF_8)
                else ->
                    PlatformEngineBridge::class.java.classLoader
                        ?.getResourceAsStream("reveila/models/manifest.json")
                        ?.bufferedReader()
                        ?.use { it.readText() }
                        ?: "{}"
            }
        } catch (_: Exception) {
            "{}"
        }
        return AeginBridge.parseModelManifest(raw)
    }

    private fun readDesktopDownloadBaseUrl(): String {
        return try {
            val propFile = File(activeSystemHome, "configs/reveila.properties")
            if (propFile.exists()) {
                val p = java.util.Properties()
                propFile.inputStream().use { p.load(it) }
                p.getProperty("download.base.url")?.trim().orEmpty()
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    actual suspend fun getLocalModelCatalog(): List<LocalModelManifestEntry> =
        withContext(Dispatchers.IO) {
            AeginBridge.modelsForTarget(readDesktopModelManifest(), "desktop")
        }

    actual suspend fun checkLocalModelAvailability(modelName: String): LocalModelCheckResult =
        withContext(Dispatchers.IO) {
            val manifest = readDesktopModelManifest()
            val entry = AeginBridge.resolveManifestEntry(manifest, modelName)
            val effectiveName = modelName.trim().ifBlank {
                entry?.effectiveFilename() ?: ModelTierCatalog.MODEL_GEMMA_2B
            }
            val modelsDir = File(activeSystemHome, "models").apply { mkdirs() }
            val llmsSubPath = AeginBridge.resolveDownloadSubPath(manifest, "llms")
            val localDownloadsLlms = File(activeSystemHome, "downloads/$llmsSubPath")
            val candidateDirs = listOf(modelsDir, localDownloadsLlms)
            val matched = candidateDirs.asSequence().mapNotNull { dir ->
                if (!dir.exists() || !dir.isDirectory) return@mapNotNull null
                val exact = File(dir, effectiveName)
                if (ResumableModelDownloader.hasValidGgufHeader(exact)) exact
                else dir.listFiles { _, n -> n.equals(effectiveName, ignoreCase = true) }
                    ?.firstOrNull { ResumableModelDownloader.hasValidGgufHeader(it) }
            }.firstOrNull()
            val partFile = File(modelsDir, "$effectiveName.part")
            val partialBytes = if (partFile.exists()) partFile.length() else 0L
            val manifestUrl = entry?.let { AeginBridge.buildManifestDownloadUrl(manifest, it) }.orEmpty()
            val fallbackBase = readDesktopDownloadBaseUrl().trimEnd('/')
            val downloadUrl = manifestUrl.ifBlank {
                if (fallbackBase.isNotEmpty()) "$fallbackBase/llms/$effectiveName" else ""
            }
            val approxBytes = entry?.approxSizeBytes ?: when {
                effectiveName.contains("0.5b", ignoreCase = true) -> 491_400_000L
                effectiveName.contains("1.5b", ignoreCase = true) -> 1_100_000_000L
                effectiveName.contains("gemma-2-2b", ignoreCase = true) -> 1_708_582_752L
                else -> 1_500_000_000L
            }
            LocalModelCheckResult(
                modelName = effectiveName,
                existsLocally = matched != null && matched.exists(),
                localPath = matched?.absolutePath.orEmpty(),
                partialBytes = partialBytes,
                downloadUrl = downloadUrl,
                approxSizeBytes = approxBytes,
                availableStorageBytes = modelsDir.usableSpace,
                sha256 = entry?.sha256.orEmpty(),
                isWifiConnected = true,
                isMeteredNetwork = false,
                requiresAuthToken = entry?.requiresAuthToken ?: false
            )
        }

    actual suspend fun downloadLocalModel(modelName: String, deleteExistingModels: Boolean): Boolean {
        val check = checkLocalModelAvailability(modelName)
        val modelsDir = withContext(Dispatchers.IO) {
            File(activeSystemHome, "models").apply { mkdirs() }
        }
        ResumableModelDownloader.cleanupReplacedGgufFiles(
            directories = listOf(modelsDir),
            keepFilename = check.modelName,
            deleteOtherGgufs = false,
            deleteOtherParts = true
        )
        val manifest = readDesktopModelManifest()
        val llmsSubPath = AeginBridge.resolveDownloadSubPath(manifest, "llms")
        val targetFile = File(modelsDir, check.modelName)
        // Single-device local downloads folder check (<systemHome>/downloads/<subPath>) — zero network!
        val localDownloadFile = File(activeSystemHome, "downloads/$llmsSubPath/${check.modelName}")
        if (localDownloadFile.exists() && ResumableModelDownloader.hasValidGgufHeader(localDownloadFile)) {
            withContext(Dispatchers.IO) {
                if (!targetFile.exists()) {
                    localDownloadFile.copyTo(targetFile, overwrite = true)
                }
                if (desktopLlamaServer.isRuntimeAvailable(activeSystemHome)) {
                    desktopLlamaServer.startOrReload(activeSystemHome, targetFile, forceReload = true)
                }
            }
            return true
        }
        // Unified 3-tier resolution:
        // 1. Dedicated host: ${download.base.url}/<subPath>/<fileName> (precedence)
        // 2. Cluster Lead:   ${cluster.leader.url}/api/cluster/downloads/<subPath>/<fileName> (when non-lead member)
        // 3. Manifest entry: models/manifest.json upstream URL
        val candidateUrls = AeginBridge.resolveDownloadUrls(
            manifest = manifest,
            category = "llms",
            fileName = check.modelName,
            downloadBaseUrl = readDesktopDownloadBaseUrl(),
            clusterLeaderUrl = null,
            upstreamUrl = check.downloadUrl
        )

        val ok = desktopDownloadManager.downloadAndAwait(
            modelName = check.modelName,
            candidateUrls = candidateUrls,
            targetFile = targetFile,
            expectedSha256 = check.sha256,
            approxSizeBytes = check.approxSizeBytes
        )
        if (ok) {
            withContext(Dispatchers.IO) {
                if (deleteExistingModels) {
                    ResumableModelDownloader.cleanupReplacedGgufFiles(
                        directories = listOf(modelsDir),
                        keepFilename = check.modelName,
                        deleteOtherGgufs = true,
                        deleteOtherParts = true
                    )
                }
                if (desktopLlamaServer.isRuntimeAvailable(activeSystemHome)) {
                    desktopLlamaServer.startOrReload(activeSystemHome, targetFile, forceReload = true)
                }
            }
        }
        return ok
    }

    actual suspend fun downloadCustomLocalModel(urlOrRepoPath: String, deleteExistingModels: Boolean): Boolean {
        val spec = AeginBridge.parseCustomGgufUrl(urlOrRepoPath) ?: return false
        val modelsDir = withContext(Dispatchers.IO) {
            File(activeSystemHome, "models").apply { mkdirs() }
        }
        ResumableModelDownloader.cleanupReplacedGgufFiles(
            directories = listOf(modelsDir),
            keepFilename = spec.filename,
            deleteOtherGgufs = false,
            deleteOtherParts = true
        )
        val targetFile = File(modelsDir, spec.filename)
        val ok = desktopDownloadManager.downloadAndAwait(
            modelName = spec.filename,
            candidateUrls = listOf(spec.downloadUrl),
            targetFile = targetFile,
            expectedSha256 = "",
            approxSizeBytes = 0L
        )
        if (ok) {
            withContext(Dispatchers.IO) {
                if (deleteExistingModels) {
                    ResumableModelDownloader.cleanupReplacedGgufFiles(
                        directories = listOf(modelsDir),
                        keepFilename = spec.filename,
                        deleteOtherGgufs = true,
                        deleteOtherParts = true
                    )
                }
                if (desktopLlamaServer.isRuntimeAvailable(activeSystemHome)) {
                    desktopLlamaServer.startOrReload(activeSystemHome, targetFile, forceReload = true)
                }
            }
        }
        return ok
    }

    actual suspend fun pauseLocalModelDownload(modelName: String) {
        desktopDownloadManager.pauseActiveDownload(modelName)
    }

    actual suspend fun cancelLocalModelDownload(modelName: String) {
        val targetFile = if (modelName.isNotBlank()) {
            File(File(activeSystemHome, "models"), modelName)
        } else {
            null
        }
        desktopDownloadManager.cancelActiveDownload(modelName, targetFile)
    }

    actual fun observeLocalModelDownloadState(): StateFlow<LocalModelDownloadState> =
        desktopDownloadManager.state

    actual fun subscribeLiveAnswer(spaceId: String, onText: (String) -> Unit): () -> Unit {
        val listener = com.reveila.ai.LiveAnswerStreamHub.Listener { text -> onText(text) }
        com.reveila.ai.LiveAnswerStreamHub.register(spaceId, listener)
        return { com.reveila.ai.LiveAnswerStreamHub.unregister(spaceId, listener) }
    }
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
            ensureDesktopLocalLlmReady()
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
    }.flowOn(Dispatchers.IO)

    private fun resolvePreferredLocalModelFile(): File? {
        val modelsDir = File(activeSystemHome, "models")
        val preferredModel = try {
            val raw = engine.invoke("LlmProviderFactory", "getSettings", arrayOf<Any?>("llm.json"), "127.0.0.1", uiSubject)?.toString().orEmpty()
            val (providers, _, _) = AeginBridge.parseLlmSettingsJson(raw)
            providers.firstOrNull { it.name.equals("On-Device Model", ignoreCase = true) }?.model?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        return if (preferredModel.isNotEmpty()) {
            File(modelsDir, preferredModel).takeIf { ResumableModelDownloader.hasValidGgufHeader(it) }
        } else {
            null
        } ?: modelsDir.listFiles { f -> f.isFile && f.extension.equals("gguf", ignoreCase = true) }
            ?.firstOrNull { ResumableModelDownloader.hasValidGgufHeader(it) }
    }

    private fun ensureDesktopLocalLlmReady() {
        try {
            if (desktopLlamaServer.isServerHealthy(timeoutMs = 1000)) return
            if (!desktopLlamaServer.isRuntimeAvailable(activeSystemHome)) return
            val candidate = resolvePreferredLocalModelFile() ?: return
            desktopLlamaServer.startOrReload(activeSystemHome, candidate, forceReload = false)
        } catch (_: Exception) {
        }
    }

    private fun startDesktopLocalLlmIfAvailableAsync() {
        llamaControlExecutor.execute {
            ensureDesktopLocalLlmReady()
        }
    }

    actual suspend fun releaseLocalModel() = withContext(Dispatchers.IO) {
        desktopLlamaServer.stop()
    }

    private fun persistDesktopClusterProps(updates: Map<String, String>) {
        try {
            val propFile = File(activeSystemHome, "configs/reveila.properties")
            val props = java.util.Properties()
            if (propFile.exists()) {
                propFile.inputStream().use { props.load(it) }
            }
            updates.forEach { (k, v) -> props.setProperty(k, v) }
            propFile.parentFile?.mkdirs()
            propFile.outputStream().use { props.store(it, "Updated by Aegin Paired Cluster Mode") }
        } catch (_: Exception) {
        }
    }

    actual suspend fun getPairedClusterStatus(): PairedClusterStatus = withContext(Dispatchers.IO) {
        val mode = getStorageItem("paired_cluster_mode") ?: "STANDALONE"
        val port = getStorageItem("paired_cluster_port")?.toIntOrNull() ?: DesktopClusterHttpServer.DEFAULT_HTTP_PORT
        val remoteUrl = getStorageItem("paired_cluster_remote_url").orEmpty()
        val secret = getStorageItem("paired_cluster_secret").orEmpty()
        val lanUrls = clusterHttpServer.getLanUrls()
        val cluster = engine.getClusterService()
        val computePower = cluster?.computePower?.name ?: com.reveila.cluster.ComputePower.detect(
            com.reveila.system.platform.PlatformSystem.getAvailableProcessors(),
            com.reveila.system.platform.PlatformSystem.getTotalMemoryMb()
        ).name
        val leaderId = cluster?.nodeId?.takeIf { it.isNotBlank() } ?: "aegin-desktop"
        val descriptorMap = linkedMapOf<String, Any?>(
            "version" to 1,
            "leaderId" to leaderId,
            "lanUrls" to lanUrls,
            "remoteUrl" to remoteUrl,
            "port" to port,
            "clusterSecret" to secret,
            "computePower" to computePower
        )
        val connectedNodes = cluster?.getKnownNodes()?.count { it.status == com.reveila.cluster.NodeStatus.UP } ?: 0
        val isLead = mode == "DESKTOP_LEAD" && clusterHttpServer.isRunning()

        PairedClusterStatus(
            mode = if (isLead) "DESKTOP_LEAD" else "STANDALONE",
            isDesktopHost = true,
            isServerRunning = clusterHttpServer.isRunning(),
            leaderUrl = lanUrls.firstOrNull().orEmpty(),
            lanUrls = lanUrls,
            remoteUrl = remoteUrl,
            port = port,
            clusterSecret = secret,
            computePower = computePower,
            leaderReachable = isLead,
            connectedNodesCount = connectedNodes,
            pairingPayloadJson = if (isLead) JsonUtil.toJsonString(descriptorMap) else "",
            statusMessage = if (isLead) {
                "Cluster Lead active on port $port (${lanUrls.firstOrNull() ?: "localhost"}). $connectedNodes node(s) online."
            } else {
                "Running standalone. Host a Cluster Lead to let other nodes join and share AI compute & Knowledge Vault tasks."
            }
        )
    }

    actual suspend fun enableDesktopLeadMode(port: Int, remoteUrl: String): PairedClusterStatus = withContext(Dispatchers.IO) {
        startService(null)
        val safePort = port.coerceIn(1024, 65535)
        val secret = getStorageItem("paired_cluster_secret")?.takeIf { it.isNotBlank() }
            ?: com.reveila.util.Uuid.randomUuid().replace("-", "") + com.reveila.util.Uuid.randomUuid().replace("-", "")
        val trimmedRemote = remoteUrl.trim().trimEnd('/')

        clusterHttpServer.start(port = safePort, secret = secret)
        val primaryLan = clusterHttpServer.getLanUrls().firstOrNull() ?: "http://127.0.0.1:$safePort"

        setStorageItem("paired_cluster_mode", "DESKTOP_LEAD")
        setStorageItem("paired_cluster_port", safePort.toString())
        setStorageItem("paired_cluster_remote_url", trimmedRemote)
        setStorageItem("paired_cluster_secret", secret)

        persistDesktopClusterProps(
            mapOf(
                "system.standalone" to "false",
                "cluster.leader.url" to primaryLan,
                "cluster.node.url" to primaryLan,
                "cluster.node.port" to safePort.toString(),
                "cluster.secret" to secret
            )
        )

        getPairedClusterStatus()
    }

    actual suspend fun pairWithDesktop(pairingPayloadOrUrl: String, clusterSecret: String): PairedClusterStatus =
        getPairedClusterStatus()

    actual suspend fun disablePairedClusterMode(): PairedClusterStatus = withContext(Dispatchers.IO) {
        clusterHttpServer.stop()
        setStorageItem("paired_cluster_mode", "STANDALONE")
        persistDesktopClusterProps(
            mapOf("system.standalone" to "true")
        )
        getPairedClusterStatus()
    }

    actual suspend fun discoverLanDesktopLeads(): List<String> = withContext(Dispatchers.IO) {
        clusterHttpServer.getLanUrls()
    }

    actual suspend fun installLocalRuntime(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        desktopLlamaServer.installRuntime(activeSystemHome)
    }

    actual suspend fun detectLocalDesktopLlmApps(): List<DetectedLocalLlmApp> = withContext(Dispatchers.IO) {
        val detected = mutableListOf<DetectedLocalLlmApp>()

        // 1. Probe Ollama Desktop (default port 11434)
        probeLocalJson("http://127.0.0.1:11434/api/tags")?.let { body ->
            try {
                val root = JsonUtil.parseJsonStringToMap(body)
                val models = (root["models"] as? List<*>)
                    ?.mapNotNull { (it as? Map<*, *>)?.get("name")?.toString()?.trim()?.takeIf { n -> n.isNotEmpty() } }
                    .orEmpty()
                detected.add(
                    DetectedLocalLlmApp(
                        appName = "Ollama Desktop",
                        endpoint = "http://127.0.0.1:11434/v1/chat/completions",
                        models = models
                    )
                )
            } catch (_: Exception) {
            }
        }

        // 2. Probe LM Studio (default port 1234)
        probeLocalJson("http://127.0.0.1:1234/v1/models")?.let { body ->
            try {
                val root = JsonUtil.parseJsonStringToMap(body)
                val models = (root["data"] as? List<*>)
                    ?.mapNotNull { (it as? Map<*, *>)?.get("id")?.toString()?.trim()?.takeIf { n -> n.isNotEmpty() } }
                    .orEmpty()
                detected.add(
                    DetectedLocalLlmApp(
                        appName = "LM Studio",
                        endpoint = "http://127.0.0.1:1234/v1/chat/completions",
                        models = models
                    )
                )
            } catch (_: Exception) {
            }
        }

        detected
    }

    actual suspend fun checkForAppUpdate(): AppUpdateStatus = withContext(Dispatchers.IO) {
        val currentVer = runCatching { engine.getVersion() }.getOrDefault("1.0.0").ifBlank { "1.0.0" }
        val props = java.util.Properties()
        val propFile = File(activeSystemHome, "configs/reveila.properties")
        if (propFile.exists()) {
            runCatching { propFile.inputStream().use { props.load(it) } }
        }
        val baseUrl = props.getProperty("download.base.url")?.trim().orEmpty()
        val trustedKey = props.getProperty("updates.trusted.public.key")?.trim().orEmpty().ifBlank { null }
        val clusterLead = props.getProperty("cluster.leader.url")?.trim().orEmpty()
            .takeIf { !props.getProperty("system.standalone", "true").equals("true", ignoreCase = true) }
        val clusterSecret = props.getProperty("cluster.secret")?.trim().orEmpty().ifBlank { null }

        val res = com.reveila.aegin.updates.AeginUpdateClient.checkForUpdate(
            currentVersion = currentVer,
            downloadBaseUrl = baseUrl.ifBlank { null },
            clusterLeadUrl = clusterLead,
            clusterToken = clusterSecret,
            localDownloadsDir = File(activeSystemHome, "downloads"),
            trustedPublicKeyBase64 = trustedKey
        )
        val art = res.artifact
        AppUpdateStatus(
            updateAvailable = res.updateAvailable,
            currentVersion = currentVer,
            latestVersion = res.latestVersion,
            distributionChannel = "desktop",
            supportsInAppInstall = true,
            source = res.source,
            releaseNotes = res.releaseNotes,
            signatureVerified = res.signatureVerified,
            artifactFileName = art?.fileName.orEmpty(),
            artifactDownloadUrl = art?.downloadUrl.orEmpty(),
            artifactSha256 = art?.sha256.orEmpty(),
            artifactSizeBytes = art?.sizeBytes ?: 0L,
            error = res.error
        )
    }

    actual suspend fun downloadAndInstallAppUpdate(status: AppUpdateStatus): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            if (status.artifactFileName.isBlank()) {
                return@withContext false to "No installer artifact available in update manifest."
            }
            if (!com.reveila.aegin.updates.AeginUpdateVerifier.isSafeArtifactFileName(status.artifactFileName)) {
                return@withContext false to "Rejected invalid artifact name: ${status.artifactFileName}"
            }
            val destDir = File(activeSystemHome, "downloads/updates").apply { mkdirs() }
            val destFile = File(destDir, status.artifactFileName)
            try {
                val alreadyValid = destFile.exists() && destFile.isFile &&
                    (status.artifactSha256.isBlank() ||
                        com.reveila.aegin.updates.AeginUpdateVerifier.verifyArtifactChecksum(destFile, status.artifactSha256))
                if (!alreadyValid) {
                    if (status.artifactDownloadUrl.isBlank()) {
                        return@withContext false to "Update artifact download URL is missing."
                    }
                    val props = java.util.Properties()
                    val propFile = File(activeSystemHome, "configs/reveila.properties")
                    if (propFile.exists()) {
                        runCatching { propFile.inputStream().use { props.load(it) } }
                    }
                    val clusterSecret = props.getProperty("cluster.secret")?.trim().orEmpty().ifBlank { null }
                    val artifact = com.reveila.aegin.updates.AeginUpdateArtifact(
                        platform = com.reveila.aegin.updates.AeginUpdateVerifier.currentJvmPlatformKey(),
                        fileName = status.artifactFileName,
                        sha256 = status.artifactSha256,
                        sizeBytes = status.artifactSizeBytes,
                        downloadUrl = status.artifactDownloadUrl
                    )
                    com.reveila.aegin.updates.AeginUpdateClient.downloadAndVerifyArtifact(
                        artifact = artifact,
                        destinationFile = destFile,
                        clusterToken = clusterSecret
                    )
                }
                if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().open(destFile)
                    true to "Verified update downloaded and launched (${destFile.name})."
                } else {
                    true to "Verified update downloaded to ${destFile.absolutePath}."
                }
            } catch (e: Exception) {
                false to "Update failed: ${e.message ?: "unable to verify or launch installer"}"
            }
        }

    private fun probeLocalJson(url: String): String? {
        return try {
            val conn = java.net.URI.create(url).toURL().openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 400
            conn.readTimeout = 800
            val code = conn.responseCode
            val text = if (code in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
            conn.disconnect()
            text
        } catch (_: Exception) {
            null
        }
    }

    actual fun cancelActiveInference() {
        runCatching { com.reveila.ai.LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
        runCatching { com.reveila.tools.ToolActivityHub.clearInferenceStep() }
    }
}
