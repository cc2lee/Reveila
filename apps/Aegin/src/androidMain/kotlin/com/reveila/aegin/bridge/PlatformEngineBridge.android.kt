package com.reveila.aegin.bridge

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.reveila.aegin.AeginEngineService
import com.reveila.aegin.browser.AndroidLiveBrowserDriver
import com.reveila.aegin.model.AeginModelLoader
import com.reveila.aegin.model.ModelDownloadWorker
import com.reveila.aegin.model.ResumableModelDownloader
import com.reveila.aegin.model.VaultDeltaScanner
import com.reveila.aegin.model.VaultIndexSink
import com.reveila.system.DefaultPlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Reveila
import com.reveila.system.RolePrincipal
import com.reveila.system.Subject
import com.reveila.util.json.JsonUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

actual object PlatformEngineBridge {
    private const val TAG = "AeginEngineBridge"
    private val engine = Reveila()
    private val vaultDeltaScanner = VaultDeltaScanner()
    private val isStarting = AtomicBoolean(false)
    private val serviceStartDispatched = AtomicBoolean(false)
    private val engineStartLock = Any()
    private val llmStarting = AtomicBoolean(false)
    private val modelDownloadInProgress = AtomicBoolean(false)
    private val modelDownloadPauseRequested = AtomicBoolean(false)
    private val modelDownloadCancelRequested = AtomicBoolean(false)
    private val modelDownloadState = MutableStateFlow(LocalModelDownloadState())
    private val llmLock = Any()
    private val llmExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aegin-llama-control").apply { isDaemon = true }
    }
    private val llmLogExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aegin-llama-log").apply { isDaemon = true }
    }
    private val fallbackStorage = ConcurrentHashMap<String, String>()

    @Volatile
    private var llmProcess: Process? = null

    @Volatile
    private var appContext: Context? = null
    private var hostActivityRef: java.lang.ref.WeakReference<android.app.Activity>? = null

    fun attachHostActivity(activity: android.app.Activity) {
        hostActivityRef = java.lang.ref.WeakReference(activity)
    }

    @Volatile
    private var liveBrowserDriver: AndroidLiveBrowserDriver? = null

    @Volatile
    private var launchFolderPickerCallback: (() -> Unit)? = null

    @Volatile
    private var pendingFolderDeferred: CompletableDeferred<String?>? = null

    @Volatile
    private var launchFileImporterCallback: (() -> Unit)? = null

    @Volatile
    private var pendingFileImportDeferred: CompletableDeferred<List<Uri>>? = null

    @Volatile
    private var launchStoragePermissionCallback: (() -> Unit)? = null

    @Volatile
    private var pendingStoragePermissionDeferred: CompletableDeferred<Boolean>? = null

    private val uiSubject = Subject().apply {
        principals.add(RolePrincipal("ui-client"))
        principals.add(RolePrincipal("system"))
        principals.add(RolePrincipal("admin"))
    }

    fun attachContext(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (liveBrowserDriver == null) {
            liveBrowserDriver = AndroidLiveBrowserDriver(app)
        }
        com.reveila.tools.browser.VirtualBrowser.defaultLiveDriverProvider = { liveBrowserDriver }
        com.reveila.ai.LocalLlamaProvider.onDemandModelLoader = { ensureLocalModelLoadedBlocking() }
    }

    fun getLiveBrowserDriver(): AndroidLiveBrowserDriver? = liveBrowserDriver

    fun attachFolderPicker(launcher: () -> Unit) {
        launchFolderPickerCallback = launcher
    }

    fun attachFileImporter(launcher: () -> Unit) {
        launchFileImporterCallback = launcher
    }

    fun attachStoragePermissionRequester(launcher: () -> Unit) {
        launchStoragePermissionCallback = launcher
    }

    fun onStoragePermissionResult(granted: Boolean) {
        val deferred = pendingStoragePermissionDeferred
        pendingStoragePermissionDeferred = null
        deferred?.complete(granted)
    }

    fun onSystemFilesPicked(uris: List<Uri>) {
        val deferred = pendingFileImportDeferred
        pendingFileImportDeferred = null
        deferred?.complete(uris)
    }

    fun onSystemFolderPicked(uri: Uri?) {
        val deferred = pendingFolderDeferred
        pendingFolderDeferred = null
        if (uri == null) {
            deferred?.complete(null)
            return
        }
        try {
            appContext?.contentResolver?.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        val resolvedPath = try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            if (docId.startsWith("primary:", ignoreCase = true)) {
                val rel = docId.substringAfter(':')
                if (rel.startsWith("Documents/", ignoreCase = true)) {
                    "Documents/" + rel.substringAfter('/')
                } else {
                    rel.ifBlank { "Documents/Reveila" }
                }
            } else {
                uri.lastPathSegment?.substringAfter(':') ?: "Documents/Reveila"
            }
        } catch (_: Exception) {
            "Documents/Reveila"
        }
        try {
            resolveVaultDirectory(resolvedPath)
        } catch (_: Exception) {
        }
        deferred?.complete(resolvedPath)
    }

    private fun resolveSystemHomeDir(): File {
        val ctx = appContext
        val baseDir = ctx?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        val homeDir = File(baseDir, "reveila")
        if (!homeDir.exists()) {
            homeDir.mkdirs()
        }
        if (ctx != null && needsBundledAssetExtraction(ctx, homeDir)) {
            extractSlimAssets(ctx, "reveila", homeDir)
            writeBundledAssetStamp(ctx, homeDir)
        }
        listOf("logs", "data", "temp", "plugins", "libs", "ReveilaVault").forEach {
            File(homeDir, it).mkdirs()
        }
        resolveModelsStagingDir()
        return homeDir
    }

    private fun currentApkStamp(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val vCode = pkgInfo.longVersionCode
            "${vCode}:${pkgInfo.lastUpdateTime}"
        } catch (_: Exception) {
            ""
        }
    }

    private fun needsBundledAssetExtraction(context: Context, homeDir: File): Boolean {
        val standardCfg = File(homeDir, "configs/shared/standard.json")
        if (!standardCfg.exists()) return true
        val stamp = currentApkStamp(context)
        if (stamp.isBlank()) return true
        val stampFile = File(homeDir, ".slim_assets_stamp")
        val saved = try {
            if (stampFile.exists()) stampFile.readText(Charsets.UTF_8).trim() else ""
        } catch (_: Exception) {
            ""
        }
        return saved != stamp
    }

    private fun writeBundledAssetStamp(context: Context, homeDir: File) {
        val stamp = currentApkStamp(context)
        if (stamp.isBlank()) return
        try {
            File(homeDir, ".slim_assets_stamp").writeText(stamp, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    /**
     * Resolves the app-private no_backup staging directory for downloaded/on-demand .gguf weights:
     * /data/user/0/<pkg>/no_backup/reveila/models
     * Excluded from Android Auto Backup (25MB cloud limit), supports direct mmap() by llama.cpp,
     * and requires zero external storage permissions.
     */
    private fun resolveModelsStagingDir(): File {
        val ctx = appContext
        val base = ctx?.noBackupFilesDir ?: ctx?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        val modelsDir = File(base, "reveila/models")
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
        return modelsDir
    }

    private fun extractSlimAssets(context: Context, assetPath: String, targetDir: File) {
        try {
            val assets = context.assets.list(assetPath) ?: return
            if (assets.isEmpty()) {
                if (!targetDir.exists()) {
                    targetDir.parentFile?.mkdirs()
                    context.assets.open(assetPath).use { input ->
                        targetDir.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }
                return
            }
            if (!targetDir.exists()) targetDir.mkdirs()
            for (child in assets) {
                val childAssetPath = "$assetPath/$child"
                val childTarget = File(targetDir, child)
                val subList = context.assets.list(childAssetPath)
                if (subList != null && subList.isNotEmpty()) {
                    extractSlimAssets(context, childAssetPath, childTarget)
                } else {
                    // Component definitions are app-bundled and must track the installed build;
                    // user data (settings, properties, tasks) is only seeded when missing.
                    val isBundledDefinition = childAssetPath.startsWith("reveila/configs/shared/") ||
                        childAssetPath.startsWith("reveila/configs/android/") ||
                        childAssetPath.startsWith("reveila/configs/java/") ||
                        childAssetPath == "reveila/models/manifest.json"
                    if (!childTarget.exists() || isBundledDefinition) {
                        try {
                            context.assets.open(childAssetPath).use { input ->
                                childTarget.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                        } catch (_: Exception) {
                            childTarget.mkdirs()
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun ensureStartedBlocking(): Boolean {
        if (engine.isRunning()) return true
        synchronized(engineStartLock) {
            if (engine.isRunning()) return true
            isStarting.set(true)
            return try {
                val homeDir = resolveSystemHomeDir()
                val props = Properties()
                props.setProperty("system.home", homeDir.absolutePath)
                // Use "java" platform config so Reveila uses lightweight DefaultFlightRecorder & DefaultGuardedRuntime
                // directly from reveila-core-slim.jar without requiring heavy third-party Android libraries.
                props.setProperty("platform", "java")
                props.setProperty("launch.strict.mode", "false")
                val resolvedAiDocs = resolveAiDocsDirectoryWithStatus(getStorageItem("ai_generated_docs_path").orEmpty())
                props.setProperty("ai.generated.docs.dir", resolvedAiDocs.dir.absolutePath)

                val adapter = DefaultPlatformAdapter(props)
                engine.start(adapter)
                val running = engine.isRunning()
                if (running) {
                    val activeVault = resolveVaultDirectoryWithStatus(
                        normalizeFolderDisplayCasing(getStorageItem("vault_folder_path") ?: "Documents/Reveila")
                    ).dir.absolutePath
                    syncStoragePathsToEngine(
                        vaultResolvedPath = activeVault,
                        aiDocsResolvedPath = resolvedAiDocs.dir.absolutePath
                    )
                    llmExecutor.execute {
                        try {
                            performLocalVaultScan(getStorageItem("vault_folder_path") ?: "Documents/Reveila")
                        } catch (_: Exception) {
                        }
                    }
                    startLocalLlmServerAsync()
                }
                running
            } catch (e: Exception) {
                e.printStackTrace()
                false
            } finally {
                isStarting.set(false)
            }
        }
    }

    /**
     * Loads an already-opted-in, verified local GGUF model on eligible 12 GB+ devices.
     * On-device LLM inference is strictly opt-in on mobile/tablet: startup NEVER auto-downloads
     * model weights and mainstream (< 12 GB RAM) phones remain Cloud / Paired Cluster only.
     */
    fun startLocalLlmServerAsync() {
        if (!llmStarting.compareAndSet(false, true)) return
        llmExecutor.execute {
            try {
                val initialPreflight = verifyModelPreflightBlocking(0L)
                if (!initialPreflight.allowed) {
                    Log.i(TAG, "On-device GGUF disabled on this device: ${initialPreflight.reason}")
                    return@execute
                }

                if (isLlmServerHealthy("http://127.0.0.1:8080/health")) {
                    Log.i(TAG, "Local llama-server is already healthy on 127.0.0.1:8080.")
                    return@execute
                }

                val exeFile = findLlamaServerExecutable()
                val modelDir = resolveModelsStagingDir()
                val (_, targetModelName) = readLlmDownloadConfig()
                val modelFile = findModelFile(modelDir, targetModelName)

                if (modelFile == null || !modelFile.exists()) {
                    Log.i(TAG, "No opted-in local GGUF model staged yet; awaiting explicit user download in Setup/Settings.")
                    return@execute
                }

                val postDownloadPreflight = verifyModelPreflightBlocking(modelFile.length())
                if (!postDownloadPreflight.allowed) {
                    Log.w(TAG, "Local GGUF preflight blocked model load (${modelFile.name}): ${postDownloadPreflight.reason}")
                    return@execute
                }

                // Primary path: safe JNI mmap() gate via AeginModelLoader -> LlamaJniBridge
                val loadedViaJni = try {
                    AeginModelLoader(modelDir).loadVerifiedFileBlocking(
                        ggufFile = modelFile,
                        contextSize = recommendedAndroidContextSize()
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "AeginModelLoader skipped JNI mmap for ${modelFile.name}: ${e.message}")
                    false
                }
                if (loadedViaJni) {
                    Log.i(TAG, "Loaded verified local GGUF model via in-process JNI mmap: ${modelFile.name}")
                    return@execute
                }

                // Legacy subprocess fallback (isolated behind explicit opt-in property)
                val legacyServerEnabled = engine.systemContext?.properties
                    ?.getProperty("ai.llm.legacy.server.enabled")
                    ?.equals("true", ignoreCase = true) == true
                if (!legacyServerEnabled) {
                    Log.i(TAG, "Native JNI library unavailable and legacy server disabled; using sovereign on-device RAG fallback.")
                    return@execute
                }

                if (exeFile == null) {
                    Log.w(TAG, "GGUF model staged at ${modelFile.absolutePath}, but llama-server executable not found for this ABI.")
                    return@execute
                }

                synchronized(llmLock) {
                    if (isLlmServerHealthy("http://127.0.0.1:8080/health")) {
                        return@execute
                    }
                    stopLlmProcessLocked()

                    val cmd = listOf(
                        exeFile.absolutePath,
                        "-m", modelFile.absolutePath,
                        "--host", "127.0.0.1",
                        "--port", "8080",
                        "-c", "2048",
                        "--parallel", "1",
                        "-n", "256",
                        "-t", "4"
                    )
                    Log.i(TAG, "Launching native llama-server: ${cmd.joinToString(" ")}")
                    val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                    val proc = pb.start()
                    llmProcess = proc

                    llmLogExecutor.execute {
                        try {
                            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                                var line = reader.readLine()
                                while (line != null) {
                                    Log.d("LLAMA-SERVER", line)
                                    line = reader.readLine()
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }

                    var ready = false
                    for (i in 0 until 20) {
                        if (isLlmServerHealthy("http://127.0.0.1:8080/health")) {
                            ready = true
                            break
                        }
                        Thread.sleep(500)
                    }
                    if (ready) {
                        Log.i(TAG, "Native llama-server online on 127.0.0.1:8080 (${modelFile.name})")
                    } else {
                        Log.w(TAG, "Native llama-server process started; awaiting initial model load.")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Local LLM startup sequence failed: ${e.message}", e)
            } finally {
                llmStarting.set(false)
            }
        }
    }

    private fun readLlmDownloadConfig(): Pair<String?, String> {
        val sysProps = engine.systemContext?.properties
        var baseUrl = sysProps?.getProperty("download.base.url")
        var modelName = sysProps?.getProperty("ai.llm.model.name")

        if (baseUrl.isNullOrBlank() || modelName.isNullOrBlank()) {
            try {
                val propFile = File(resolveSystemHomeDir(), "configs/reveila.properties")
                if (propFile.exists()) {
                    val fileProps = java.util.Properties()
                    propFile.inputStream().use { fileProps.load(it) }
                    if (baseUrl.isNullOrBlank()) {
                        baseUrl = fileProps.getProperty("download.base.url")
                    }
                    if (modelName.isNullOrBlank()) {
                        modelName = fileProps.getProperty("ai.llm.model.name")
                    }
                }
            } catch (_: Exception) {
            }
        }
        val recommendedDefault = buildDeviceCapabilityReport().recommendedModel
            .takeIf { it.endsWith(".gguf", ignoreCase = true) }
            ?: ModelTierCatalog.MODEL_3B
        val resolvedModel = modelName?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("auto", ignoreCase = true) }
            ?: recommendedDefault
        return Pair(baseUrl?.trim(), resolvedModel)
    }

    private fun findLlamaServerExecutable(): File? {
        val ctx = appContext
        if (ctx != null) {
            val exe1 = File(ctx.applicationInfo.nativeLibraryDir, "libllama-server.so")
            if (exe1.exists()) {
                exe1.setReadable(true, false)
                exe1.setExecutable(true, false)
                if (exe1.canExecute()) {
                    Log.i(TAG, "Located llama-server at nativeLibraryDir: ${exe1.absolutePath}")
                    return exe1
                }
            }
        }

        val exe2 = File("/data/local/tmp/llama-server")
        if (exe2.exists()) {
            exe2.setReadable(true, false)
            exe2.setExecutable(true, false)
            if (exe2.canExecute()) {
                Log.i(TAG, "Located llama-server at /data/local/tmp: ${exe2.absolutePath}")
                return exe2
            }
        }

        val exe3 = File(resolveSystemHomeDir(), "bin/android/llama-server")
        if (exe3.exists()) {
            exe3.setReadable(true, false)
            exe3.setExecutable(true, false)
            if (exe3.canExecute()) {
                Log.i(TAG, "Located llama-server at systemHome: ${exe3.absolutePath}")
                return exe3
            }
        }
        return null
    }

    private fun findModelFile(modelDir: File, configuredModelName: String): File? {
        // 1. Check configured name in no_backup models staging dir
        val f1 = File(modelDir, configuredModelName)
        if (f1.exists() && f1.length() > 0) return f1

        // 2. Check sovereign local downloads directory (<systemHome>/downloads/<llmsSubPath>)
        val llmsSubPath = AeginBridge.resolveDownloadSubPath(readModelManifest(), "llms")
        val localDownloadsLlms = File(resolveSystemHomeDir(), "downloads/$llmsSubPath")
        val fLocal = File(localDownloadsLlms, configuredModelName)
        if (fLocal.exists() && fLocal.length() > 0) return fLocal

        // 3. Check legacy getExternalFilesDir("llms")
        val extLlms = appContext?.getExternalFilesDir("llms")
        if (extLlms != null) {
            val fExt = File(extLlms, configuredModelName)
            if (fExt.exists() && fExt.length() > 0) return fExt
            val anyExt = extLlms.listFiles { _, name -> name.endsWith(".gguf", ignoreCase = true) }?.firstOrNull()
            if (anyExt != null && anyExt.length() > 0) return anyExt
        }

        // 4. Check any .gguf in no_backup models staging dir or local downloads/llms
        val dirModels = modelDir.listFiles { _, name -> name.endsWith(".gguf", ignoreCase = true) }
        if (!dirModels.isNullOrEmpty()) return dirModels[0]
        val dlModels = localDownloadsLlms.listFiles { _, name -> name.endsWith(".gguf", ignoreCase = true) }
        if (!dlModels.isNullOrEmpty()) return dlModels[0]

        // 5. Check /data/local/tmp
        val f2 = File("/data/local/tmp", configuredModelName)
        if (f2.exists() && f2.length() > 0) return f2
        val tmpModels = File("/data/local/tmp").listFiles { _, name -> name.endsWith(".gguf", ignoreCase = true) }
        if (!tmpModels.isNullOrEmpty()) return tmpModels[0]

        return null
    }

    private fun readModelManifest(): LocalModelManifest {
        val homeDir = resolveSystemHomeDir()
        // Allow operator/owner overrides in <systemHome>/downloads/manifest.json or <systemHome>/models/manifest.json
        // before falling back to the app-bundled manifest.json.
        val downloadsOverride = File(homeDir, "downloads/manifest.json")
        val sysHomeFile = File(homeDir, "models/manifest.json")
        val rawJson = try {
            when {
                downloadsOverride.exists() && downloadsOverride.length() > 0L ->
                    downloadsOverride.readText(Charsets.UTF_8)
                sysHomeFile.exists() && sysHomeFile.length() > 0L ->
                    sysHomeFile.readText(Charsets.UTF_8)
                else ->
                    appContext?.assets?.open("reveila/models/manifest.json")?.bufferedReader()?.use { it.readText() } ?: "{}"
            }
        } catch (_: Exception) {
            "{}"
        }
        return AeginBridge.parseModelManifest(rawJson)
    }

    private fun resolveManifestCandidates(modelName: String): Pair<List<String>, String> {
        val manifest = readModelManifest()
        val entry = AeginBridge.resolveManifestEntry(manifest, modelName)
        val urls = buildList {
            if (entry != null) {
                val manifestUrl = AeginBridge.buildManifestDownloadUrl(manifest, entry)
                if (manifestUrl.isNotBlank()) add(manifestUrl)
            }
        }
        return Pair(urls, entry?.sha256.orEmpty().trim())
    }

    private fun isWifiOrUnmeteredConnected(): Boolean {
        val ctx = appContext ?: return true
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Exception) {
            true
        }
    }

    private fun isMeteredCellular(): Boolean {
        val ctx = appContext ?: return false
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Exception) {
            false
        }
    }

    private fun findExactModelFile(modelDir: File, requestedModelName: String): File? {
        val target = requestedModelName.trim()
        if (target.isEmpty()) return null
        val llmsSubPath = AeginBridge.resolveDownloadSubPath(readModelManifest(), "llms")
        val candidatesDirs = buildList {
            add(modelDir)
            add(File(resolveSystemHomeDir(), "downloads/$llmsSubPath"))
            appContext?.getExternalFilesDir("llms")?.let { add(it) }
            add(File("/data/local/tmp"))
        }
        for (dir in candidatesDirs) {
            val exact = File(dir, target)
            if (ResumableModelDownloader.hasValidGgufHeader(exact)) return exact
            val matched = dir.listFiles { _, name -> name.equals(target, ignoreCase = true) }?.firstOrNull()
            if (matched != null && ResumableModelDownloader.hasValidGgufHeader(matched)) return matched
        }
        return null
    }

    private fun ggufCleanupDirectories(): List<File> = buildList {
        add(resolveModelsStagingDir())
        appContext?.getExternalFilesDir("llms")?.let { add(it) }
    }

    private fun replaceAndLoadModel(
        modelDir: File,
        downloadTarget: File,
        keepModelName: String,
        expectedSha: String,
        deleteExistingModels: Boolean = true
    ): Pair<Boolean, List<String>> {
        releaseLocalModelBlocking()
        val removed = if (deleteExistingModels) {
            ResumableModelDownloader.cleanupReplacedGgufFiles(
                directories = ggufCleanupDirectories(),
                keepFilename = keepModelName
            )
        } else {
            emptyList()
        }
        if (removed.isNotEmpty()) {
            Log.i(TAG, "Replaced old offline GGUF model(s): ${removed.joinToString(", ")}")
        }
        val loaded = try {
            AeginModelLoader(modelDir).loadVerifiedFileBlocking(
                ggufFile = downloadTarget,
                expectedSha256 = expectedSha,
                contextSize = recommendedAndroidContextSize()
            )
        } catch (e: Exception) {
            Log.w(TAG, "AeginModelLoader gate blocked load after download: ${e.message}")
            false
        }
        return loaded to removed
    }

    actual suspend fun getLocalModelCatalog(): List<LocalModelManifestEntry> =
        withContext(Dispatchers.IO) {
            AeginBridge.modelsForTarget(readModelManifest(), "android")
        }

    actual suspend fun checkLocalModelAvailability(modelName: String): LocalModelCheckResult =
        withContext(Dispatchers.IO) {
            val manifest = readModelManifest()
            val entry = AeginBridge.resolveManifestEntry(manifest, modelName)
            val effectiveName = modelName.trim().ifBlank {
                entry?.effectiveFilename() ?: readLlmDownloadConfig().second
            }
            val modelDir = resolveModelsStagingDir()
            val existing = findExactModelFile(modelDir, effectiveName)
            val partFile = File(modelDir, "$effectiveName.part")
            val partialBytes = if (partFile.exists()) partFile.length() else 0L
            val manifestUrl = entry?.let { AeginBridge.buildManifestDownloadUrl(manifest, it) }.orEmpty()
            val fallbackBase = readLlmDownloadConfig().first?.trim()?.trimEnd('/').orEmpty()
            val downloadUrl = manifestUrl.ifBlank {
                if (fallbackBase.isNotEmpty()) "$fallbackBase/llms/$effectiveName" else ""
            }
            val approxBytes = entry?.approxSizeBytes ?: when {
                effectiveName.contains("0.5b", ignoreCase = true) -> 491_400_000L
                effectiveName.contains("1.5b", ignoreCase = true) -> 1_100_000_000L
                effectiveName.contains("gemma-2-2b", ignoreCase = true) -> 1_708_582_752L
                effectiveName.contains("3b", ignoreCase = true) -> 2_200_000_000L
                effectiveName.contains("7b", ignoreCase = true) -> 4_400_000_000L
                else -> 1_500_000_000L
            }
            val availStorageBytes = try {
                StatFs(modelDir.absolutePath).availableBytes
            } catch (_: Exception) {
                try {
                    StatFs(Environment.getDataDirectory().path).availableBytes
                } catch (_: Exception) {
                    -1L
                }
            }
            LocalModelCheckResult(
                modelName = effectiveName,
                existsLocally = existing != null && existing.exists(),
                localPath = existing?.absolutePath.orEmpty(),
                partialBytes = partialBytes,
                downloadUrl = downloadUrl,
                approxSizeBytes = approxBytes,
                availableStorageBytes = availStorageBytes,
                sha256 = entry?.sha256.orEmpty(),
                isWifiConnected = isWifiOrUnmeteredConnected(),
                isMeteredNetwork = isMeteredCellular(),
                requiresAuthToken = entry?.requiresAuthToken ?: false
            )
        }

    actual suspend fun downloadLocalModel(modelName: String, deleteExistingModels: Boolean): Boolean =
        downloadLocalModelInternal(modelName = modelName, deleteExistingModels = deleteExistingModels)

    actual suspend fun downloadCustomLocalModel(urlOrRepoPath: String, deleteExistingModels: Boolean): Boolean {
        val spec = AeginBridge.parseCustomGgufUrl(urlOrRepoPath) ?: run {
            modelDownloadState.value = LocalModelDownloadState(
                status = "FAILED",
                modelName = urlOrRepoPath.trim(),
                message = "Invalid custom GGUF URL. Provide a direct .gguf link or Hugging Face repo path."
            )
            return false
        }
        return downloadLocalModelInternal(
            modelName = spec.filename,
            deleteExistingModels = deleteExistingModels,
            overrideUrl = spec.downloadUrl,
            overrideApproxBytes = 0L
        )
    }

    private suspend fun downloadLocalModelInternal(
        modelName: String,
        deleteExistingModels: Boolean,
        overrideUrl: String? = null,
        overrideApproxBytes: Long? = null
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (!modelDownloadInProgress.compareAndSet(false, true)) {
                return@withContext false
            }
            modelDownloadPauseRequested.set(false)
            modelDownloadCancelRequested.set(false)
            try {
                val baseCheck = checkLocalModelAvailability(modelName)
                val check = if (overrideUrl != null) {
                    baseCheck.copy(
                        downloadUrl = overrideUrl,
                        approxSizeBytes = overrideApproxBytes ?: 0L,
                        sha256 = ""
                    )
                } else {
                    baseCheck
                }
                val modelDir = resolveModelsStagingDir()
                if (check.existsLocally) {
                    val existingFile = File(check.localPath)
                    val (loaded, removed) = replaceAndLoadModel(
                        modelDir = modelDir,
                        downloadTarget = existingFile,
                        keepModelName = check.modelName,
                        expectedSha = check.sha256,
                        deleteExistingModels = deleteExistingModels
                    )
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "COMPLETED",
                        modelName = check.modelName,
                        downloadedBytes = existingFile.length(),
                        totalBytes = existingFile.length(),
                        percent = 100,
                        sourceUrl = check.downloadUrl,
                        message = when {
                            removed.isNotEmpty() -> "Switched to ${check.modelName} and removed previous model."
                            loaded -> "Model already staged locally."
                            else -> "Model already staged locally."
                        }
                    )
                    return@withContext true
                }

                // Clear stale partial files belonging to previously selected GGUF models
                ResumableModelDownloader.cleanupReplacedGgufFiles(
                    directories = ggufCleanupDirectories(),
                    keepFilename = check.modelName,
                    deleteOtherGgufs = false,
                    deleteOtherParts = true
                )

                val downloadTarget = File(modelDir, check.modelName)
                val partFile = File(modelDir, "${check.modelName}.part")
                val existingPartial = if (partFile.exists()) partFile.length() else 0L
                val existingPct = if (check.approxSizeBytes > 0L && existingPartial > 0L) {
                    ((existingPartial * 100L) / check.approxSizeBytes).toInt().coerceIn(0, 99)
                } else {
                    0
                }
                val remainingBytes = (check.approxSizeBytes - existingPartial).coerceAtLeast(0L)
                if (remainingBytes > 0L && check.availableStorageBytes in 0 until remainingBytes) {
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "FAILED",
                        modelName = check.modelName,
                        downloadedBytes = existingPartial,
                        totalBytes = check.approxSizeBytes,
                        percent = existingPct,
                        sourceUrl = check.downloadUrl,
                        message = "Insufficient on-device storage: need ${AeginBridge.formatByteSize(remainingBytes)} more, only ${AeginBridge.formatByteSize(check.availableStorageBytes)} free."
                    )
                    return@withContext false
                }

                val preflight = verifyModelPreflightBlocking(check.approxSizeBytes)
                if (!preflight.allowed) {
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "FAILED",
                        modelName = check.modelName,
                        message = preflight.reason
                    )
                    return@withContext false
                }

                val manifest = readModelManifest()
                val llmsSubPath = AeginBridge.resolveDownloadSubPath(manifest, "llms")
                // Single-device local downloads folder check (<systemHome>/downloads/<subPath>) — zero network!
                val localMirror = File(resolveSystemHomeDir(), "downloads/$llmsSubPath/${check.modelName}")
                if (localMirror.exists() && ResumableModelDownloader.hasValidGgufHeader(localMirror)) {
                    val (loaded, _) = replaceAndLoadModel(
                        modelDir = modelDir,
                        downloadTarget = localMirror,
                        keepModelName = check.modelName,
                        expectedSha = "",
                        deleteExistingModels = deleteExistingModels
                    )
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "COMPLETED",
                        modelName = check.modelName,
                        downloadedBytes = localMirror.length(),
                        totalBytes = localMirror.length(),
                        percent = 100,
                        sourceUrl = localMirror.absolutePath,
                        message = if (loaded) "${check.modelName} loaded from local downloads folder." else "${check.modelName} staged locally."
                    )
                    return@withContext loaded
                }

                val (manifestUrls, manifestSha) = if (overrideUrl != null) {
                    listOf(overrideUrl) to ""
                } else {
                    resolveManifestCandidates(check.modelName)
                }
                val expectedSha = if (overrideUrl != null) "" else manifestSha
                val (baseUrl, _) = readLlmDownloadConfig()
                val pairedMode = getStorageItem("paired_cluster_mode")
                val clusterLead = if (pairedMode == "MOBILE_PAIRED") {
                    getStorageItem("paired_cluster_leader_url")?.trim().orEmpty()
                } else {
                    ""
                }
                // Unified 3-tier resolution:
                // 1. Dedicated host: ${download.base.url}/<subPath>/<fileName> (precedence)
                // 2. Cluster Lead:   ${cluster.leader.url}/api/cluster/downloads/<subPath>/<fileName>
                // 3. Manifest entry: models/manifest.json upstream URL
                val candidateUrls = if (overrideUrl != null) {
                    listOf(overrideUrl)
                } else {
                    AeginBridge.resolveDownloadUrls(
                        manifest = manifest,
                        category = "llms",
                        fileName = check.modelName,
                        downloadBaseUrl = baseUrl,
                        clusterLeaderUrl = clusterLead,
                        upstreamUrl = manifestUrls.firstOrNull()
                    )
                }

                if (candidateUrls.isEmpty()) {
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "FAILED",
                        modelName = check.modelName,
                        message = "No download URL configured for ${check.modelName} in models/manifest.json."
                    )
                    return@withContext false
                }

                modelDownloadState.value = LocalModelDownloadState(
                    status = "DOWNLOADING",
                    modelName = check.modelName,
                    downloadedBytes = existingPartial,
                    totalBytes = check.approxSizeBytes,
                    percent = existingPct,
                    sourceUrl = candidateUrls.first(),
                    message = if (existingPartial > 0L) {
                        "Resuming ${check.modelName} from ${AeginBridge.formatByteSize(existingPartial)}..."
                    } else {
                        "Connecting to ${candidateUrls.first()}..."
                    }
                )

                val ctx = appContext
                if (ctx != null) {
                    val primaryUrl = candidateUrls.first()
                    val fallbackList = candidateUrls.drop(1)
                    Log.i(TAG, "Enqueuing WorkManager resumable GGUF download [${check.modelName}] from: $primaryUrl")
                    val workId = ModelDownloadWorker.enqueue(
                        context = ctx,
                        modelId = check.modelName,
                        downloadUrl = primaryUrl,
                        expectedSha256 = expectedSha,
                        targetFile = downloadTarget,
                        fallbackUrls = fallbackList,
                        approxSizeBytes = check.approxSizeBytes
                    )

                    var finalSuccess = false
                    val uniqueName = ModelDownloadWorker.uniqueWorkName(check.modelName)
                    WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(uniqueName).first { infos ->
                        val info = infos.firstOrNull { it.id == workId } ?: return@first false
                        when (info.state) {
                            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                                val partialNow = if (partFile.exists()) partFile.length() else existingPartial
                                val pctNow = if (check.approxSizeBytes > 0L && partialNow > 0L) {
                                    ((partialNow * 100L) / check.approxSizeBytes).toInt().coerceIn(0, 99)
                                } else {
                                    0
                                }
                                modelDownloadState.value = LocalModelDownloadState(
                                    status = "DOWNLOADING",
                                    modelName = check.modelName,
                                    downloadedBytes = partialNow,
                                    totalBytes = check.approxSizeBytes,
                                    percent = pctNow,
                                    sourceUrl = primaryUrl,
                                    message = if (partialNow > 0L) {
                                        "Queued resume for ${check.modelName} (${AeginBridge.formatByteSize(partialNow)})..."
                                    } else {
                                        "Queued resumable download for ${check.modelName}..."
                                    }
                                )
                                false
                            }
                            WorkInfo.State.RUNNING -> {
                                val phase = info.progress.getString(ModelDownloadWorker.KEY_STATUS_PHASE) ?: "DOWNLOADING"
                                val rawDl = info.progress.getLong(ModelDownloadWorker.KEY_DOWNLOADED_BYTES, -1L)
                                val current = modelDownloadState.value
                                // Prefer fresher in-memory progress reported directly by ModelDownloadWorker
                                // so throttled Room snapshots never regress the UI bar.
                                if (current.status == phase &&
                                    current.modelName == check.modelName &&
                                    rawDl >= 0L &&
                                    current.downloadedBytes > rawDl
                                ) {
                                    return@first false
                                }
                                val dlBytes = if (rawDl >= 0L) {
                                    rawDl
                                } else if (partFile.exists()) {
                                    partFile.length()
                                } else {
                                    existingPartial
                                }
                                val totBytes = info.progress.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, check.approxSizeBytes)
                                val pct = if (rawDl >= 0L) {
                                    info.progress.getInt(ModelDownloadWorker.KEY_PROGRESS_PCT, existingPct)
                                } else if (totBytes > 0L && dlBytes > 0L) {
                                    ((dlBytes * 100L) / totBytes).toInt().coerceIn(0, 99)
                                } else {
                                    existingPct
                                }
                                val srcUrl = info.progress.getString(ModelDownloadWorker.KEY_SOURCE_URL) ?: primaryUrl
                                val msg = info.progress.getString(ModelDownloadWorker.KEY_STATUS_MSG)
                                    ?: if (dlBytes > 0L) {
                                        "Downloading ${check.modelName}"
                                    } else {
                                        "Connecting to $srcUrl..."
                                    }
                                modelDownloadState.value = LocalModelDownloadState(
                                    status = phase,
                                    modelName = check.modelName,
                                    downloadedBytes = dlBytes,
                                    totalBytes = totBytes,
                                    percent = pct,
                                    sourceUrl = srcUrl,
                                    message = msg
                                )
                                false
                            }
                            WorkInfo.State.SUCCEEDED -> {
                                val srcUrl = info.outputData.getString(ModelDownloadWorker.KEY_SOURCE_URL) ?: primaryUrl
                                val (loaded, removed) = replaceAndLoadModel(
                                    modelDir = modelDir,
                                    downloadTarget = downloadTarget,
                                    keepModelName = check.modelName,
                                    expectedSha = expectedSha,
                                    deleteExistingModels = deleteExistingModels
                                )
                                modelDownloadState.value = LocalModelDownloadState(
                                    status = "COMPLETED",
                                    modelName = check.modelName,
                                    downloadedBytes = downloadTarget.length(),
                                    totalBytes = downloadTarget.length(),
                                    percent = 100,
                                    sourceUrl = srcUrl,
                                    message = when {
                                        removed.isNotEmpty() && loaded -> "${check.modelName} downloaded, replaced old model, and loaded."
                                        removed.isNotEmpty() -> "${check.modelName} downloaded and replaced previous model."
                                        loaded -> "${check.modelName} downloaded, verified, and loaded via AeginModelLoader."
                                        else -> "${check.modelName} downloaded and verified at ${downloadTarget.absolutePath}."
                                    }
                                )
                                finalSuccess = true
                                true
                            }
                            WorkInfo.State.CANCELLED -> {
                                val partialNow = if (partFile.exists()) partFile.length() else 0L
                                val pctNow = if (check.approxSizeBytes > 0L && partialNow > 0L) {
                                    ((partialNow * 100L) / check.approxSizeBytes).toInt().coerceIn(0, 99)
                                } else {
                                    0
                                }
                                when {
                                    modelDownloadCancelRequested.get() -> {
                                        partFile.delete()
                                        modelDownloadState.value = LocalModelDownloadState(
                                            status = "CANCELLED",
                                            modelName = check.modelName,
                                            downloadedBytes = 0L,
                                            totalBytes = check.approxSizeBytes,
                                            percent = 0,
                                            sourceUrl = primaryUrl,
                                            message = "Download cancelled."
                                        )
                                    }
                                    modelDownloadPauseRequested.get() -> {
                                        modelDownloadState.value = LocalModelDownloadState(
                                            status = "PAUSED",
                                            modelName = check.modelName,
                                            downloadedBytes = partialNow,
                                            totalBytes = check.approxSizeBytes,
                                            percent = pctNow,
                                            sourceUrl = primaryUrl,
                                            message = if (partialNow > 0L) {
                                                "Paused at ${AeginBridge.formatByteSize(partialNow)} (.part kept for resume)."
                                            } else {
                                                "Download paused."
                                            }
                                        )
                                    }
                                    else -> {
                                        modelDownloadState.value = LocalModelDownloadState(
                                            status = "PAUSED",
                                            modelName = check.modelName,
                                            downloadedBytes = partialNow,
                                            totalBytes = check.approxSizeBytes,
                                            percent = pctNow,
                                            sourceUrl = primaryUrl,
                                            message = if (partialNow > 0L) {
                                                "Download interrupted at ${AeginBridge.formatByteSize(partialNow)} (.part kept for resume)."
                                            } else {
                                                "Download interrupted."
                                            }
                                        )
                                    }
                                }
                                finalSuccess = false
                                true
                            }
                            WorkInfo.State.FAILED -> {
                                val errMsg = info.outputData.getString(ModelDownloadWorker.KEY_ERROR_MSG)
                                    ?: "Resumable download failed."
                                val partialNow = if (partFile.exists()) partFile.length() else 0L
                                val pctNow = if (check.approxSizeBytes > 0L && partialNow > 0L) {
                                    ((partialNow * 100L) / check.approxSizeBytes).toInt().coerceIn(0, 99)
                                } else {
                                    0
                                }
                                modelDownloadState.value = LocalModelDownloadState(
                                    status = "FAILED",
                                    modelName = check.modelName,
                                    downloadedBytes = partialNow,
                                    totalBytes = check.approxSizeBytes,
                                    percent = pctNow,
                                    sourceUrl = primaryUrl,
                                    message = errMsg
                                )
                                finalSuccess = false
                                true
                            }
                        }
                    }
                    return@withContext finalSuccess
                }

                val fallbackOutcome = ResumableModelDownloader.downloadWithResume(
                    urls = candidateUrls,
                    targetFile = downloadTarget,
                    expectedSha256 = expectedSha,
                    approxSizeBytes = check.approxSizeBytes,
                    shouldStop = { modelDownloadPauseRequested.get() || modelDownloadCancelRequested.get() },
                    onProgress = { phase, dlBytes, totBytes, pct, activeUrl, msg ->
                        modelDownloadState.value = LocalModelDownloadState(
                            status = phase,
                            modelName = check.modelName,
                            downloadedBytes = dlBytes,
                            totalBytes = if (totBytes > 0L) totBytes else check.approxSizeBytes,
                            percent = pct.coerceAtLeast(0),
                            sourceUrl = activeUrl,
                            message = msg
                        )
                    }
                )
                if (fallbackOutcome.succeeded) {
                    val (loaded, removed) = replaceAndLoadModel(
                        modelDir = modelDir,
                        downloadTarget = downloadTarget,
                        keepModelName = check.modelName,
                        expectedSha = expectedSha,
                        deleteExistingModels = deleteExistingModels
                    )
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "COMPLETED",
                        modelName = check.modelName,
                        downloadedBytes = fallbackOutcome.bytesDownloaded,
                        totalBytes = fallbackOutcome.bytesDownloaded,
                        percent = 100,
                        sourceUrl = fallbackOutcome.usedUrl,
                        message = when {
                            removed.isNotEmpty() && loaded -> "${check.modelName} downloaded, replaced old model, and loaded."
                            removed.isNotEmpty() -> "${check.modelName} downloaded and replaced previous model."
                            loaded -> "${check.modelName} downloaded, verified, and loaded into JNI runtime."
                            else -> "${check.modelName} downloaded and verified at ${downloadTarget.absolutePath}."
                        }
                    )
                    return@withContext true
                }
                if (modelDownloadCancelRequested.get()) {
                    partFile.delete()
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "CANCELLED",
                        modelName = check.modelName,
                        sourceUrl = fallbackOutcome.usedUrl,
                        message = "Download cancelled."
                    )
                    return@withContext false
                }
                if (fallbackOutcome.stopped || modelDownloadPauseRequested.get()) {
                    val partialNow = if (partFile.exists()) partFile.length() else 0L
                    modelDownloadState.value = LocalModelDownloadState(
                        status = "PAUSED",
                        modelName = check.modelName,
                        downloadedBytes = partialNow,
                        totalBytes = check.approxSizeBytes,
                        percent = existingPct,
                        sourceUrl = fallbackOutcome.usedUrl,
                        message = if (partialNow > 0L) {
                            "Paused at ${AeginBridge.formatByteSize(partialNow)} (.part kept for resume)."
                        } else {
                            "Download paused."
                        }
                    )
                    return@withContext false
                }
                modelDownloadState.value = LocalModelDownloadState(
                    status = "FAILED",
                    modelName = check.modelName,
                    sourceUrl = fallbackOutcome.usedUrl,
                    message = fallbackOutcome.errorMessage ?: "Unable to download ${check.modelName}."
                )
                false
            } finally {
                modelDownloadInProgress.set(false)
            }
        }

    internal fun reportModelDownloadProgress(
        phase: String,
        modelName: String,
        downloadedBytes: Long,
        totalBytes: Long,
        percent: Int,
        sourceUrl: String,
        message: String
    ) {
        if (modelDownloadCancelRequested.get() || modelDownloadPauseRequested.get()) return
        modelDownloadState.value = LocalModelDownloadState(
            status = phase,
            modelName = modelName,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            percent = percent.coerceAtLeast(0),
            sourceUrl = sourceUrl,
            message = message
        )
    }

    internal fun reportModelDownloadCompleted(
        modelName: String,
        bytesDownloaded: Long,
        sourceUrl: String,
        message: String = "$modelName downloaded and verified."
    ) {
        modelDownloadState.value = LocalModelDownloadState(
            status = "COMPLETED",
            modelName = modelName,
            downloadedBytes = bytesDownloaded,
            totalBytes = bytesDownloaded,
            percent = 100,
            sourceUrl = sourceUrl,
            message = message
        )
    }

    internal fun reportModelDownloadFailed(
        modelName: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        sourceUrl: String,
        errorMessage: String
    ) {
        val pct = if (totalBytes > 0L && bytesDownloaded > 0L) {
            ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
        } else {
            0
        }
        modelDownloadState.value = LocalModelDownloadState(
            status = "FAILED",
            modelName = modelName,
            downloadedBytes = bytesDownloaded,
            totalBytes = totalBytes,
            percent = pct,
            sourceUrl = sourceUrl,
            message = errorMessage
        )
    }

    actual suspend fun pauseLocalModelDownload(modelName: String) {
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: return@withContext
            val targetName = modelName.ifBlank { modelDownloadState.value.modelName }
            if (targetName.isNotBlank()) {
                modelDownloadCancelRequested.set(false)
                modelDownloadPauseRequested.set(true)
                WorkManager.getInstance(ctx).cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(targetName))
                val modelDir = resolveModelsStagingDir()
                val partFile = File(modelDir, "$targetName.part")
                val partial = if (partFile.exists()) partFile.length() else 0L
                val tot = modelDownloadState.value.totalBytes
                val pct = if (tot > 0L && partial > 0L) ((partial * 100L) / tot).toInt().coerceIn(0, 99) else modelDownloadState.value.percent
                modelDownloadState.value = LocalModelDownloadState(
                    status = "PAUSED",
                    modelName = targetName,
                    downloadedBytes = partial,
                    totalBytes = tot,
                    percent = pct,
                    sourceUrl = modelDownloadState.value.sourceUrl,
                    message = if (partial > 0L) {
                        "Paused at ${AeginBridge.formatByteSize(partial)} (.part kept for resume)."
                    } else {
                        "Download paused."
                    }
                )
            }
        }
    }

    actual suspend fun cancelLocalModelDownload(modelName: String) {
        withContext(Dispatchers.IO) {
            val ctx = appContext
            val targetName = modelName.ifBlank { modelDownloadState.value.modelName }
            if (targetName.isNotBlank()) {
                modelDownloadPauseRequested.set(false)
                modelDownloadCancelRequested.set(true)
                if (ctx != null) {
                    WorkManager.getInstance(ctx).cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(targetName))
                }
                val modelDir = resolveModelsStagingDir()
                val partFile = File(modelDir, "$targetName.part")
                if (partFile.exists()) {
                    partFile.delete()
                }
                modelDownloadState.value = LocalModelDownloadState(
                    status = "CANCELLED",
                    modelName = targetName,
                    downloadedBytes = 0L,
                    totalBytes = modelDownloadState.value.totalBytes,
                    percent = 0,
                    sourceUrl = modelDownloadState.value.sourceUrl,
                    message = "Download cancelled and partial file removed."
                )
            }
        }
    }

    actual fun observeLocalModelDownloadState(): StateFlow<LocalModelDownloadState> =
        modelDownloadState.asStateFlow()

    private fun isEndpointReachableQuick(urlString: String, timeoutMs: Int = 800): Boolean {
        return try {
            val uri = URI(urlString)
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
            val port = if (uri.port > 0) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(host, port), timeoutMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isLlmServerHealthy(healthUrl: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val url = URI(healthUrl).toURL()
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1000
                readTimeout = 1000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            code in 200..399
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    actual suspend fun startService(systemHome: String?): Boolean = withContext(Dispatchers.IO) {
        if (serviceStartDispatched.compareAndSet(false, true)) {
            val ctx = appContext
            if (ctx != null) {
                try {
                    val intent = Intent(ctx, AeginEngineService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ctx.startForegroundService(intent)
                    } else {
                        ctx.startService(intent)
                    }
                } catch (_: Exception) {
                    serviceStartDispatched.set(false)
                }
            } else {
                serviceStartDispatched.set(false)
            }
        }
        ensureStartedBlocking()
    }

    actual suspend fun getEngineStatus(): EngineStatus = withContext(Dispatchers.IO) {
        if (!engine.isRunning() && !isStarting.get()) {
            ensureStartedBlocking()
        }
        val homeDir = resolveSystemHomeDir()
        EngineStatus(
            initialized = engine.isRunning(),
            status = if (engine.isRunning()) "ONLINE" else "INITIALIZING_CORE",
            platform = "Android ${Build.VERSION.RELEASE ?: ""}".trim(),
            storageMountPath = homeDir.absolutePath
        )
    }

    actual suspend fun getDeviceCapabilities(): DeviceCapabilityReport = withContext(Dispatchers.IO) {
        buildDeviceCapabilityReport()
    }

    private fun buildDeviceCapabilityReport(): DeviceCapabilityReport {
        val ctx = appContext
        var totalRamGb = 4.0
        var availRamGb = 2.0
        var isLowMem = false

        if (ctx != null) {
            try {
                val actManager = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (actManager != null) {
                    val memInfo = ActivityManager.MemoryInfo()
                    actManager.getMemoryInfo(memInfo)
                    totalRamGb = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
                    availRamGb = memInfo.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
                    isLowMem = memInfo.lowMemory
                }
            } catch (_: Exception) {
            }
        }

        val cpuAbi = Build.SUPPORTED_64_BIT_ABIS?.firstOrNull()
            ?: Build.SUPPORTED_ABIS?.firstOrNull()
            ?: "unknown"

        val cpuInfoText = try {
            File("/proc/cpuinfo").readText().lowercase()
        } catch (_: Exception) {
            ""
        }
        val isX86_64 = cpuAbi.contains("x86_64")
        val supportsDotProd = cpuInfoText.contains("asimddp") ||
            cpuInfoText.contains("dotprod") ||
            (isX86_64 && (cpuInfoText.contains("avx2") || cpuInfoText.contains("vnni") || cpuInfoText.contains("sse4_2")))
        val supportsFp16 = cpuInfoText.contains("fphp") ||
            cpuInfoText.contains("asimdhp") ||
            cpuInfoText.contains("fp16") ||
            (isX86_64 && cpuInfoText.contains("f16c"))

        val supportsVulkan = try {
            if (ctx != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x401000)
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }

        val modelsDir = resolveModelsStagingDir()
        val statFs = try {
            StatFs(modelsDir.absolutePath)
        } catch (_: Exception) {
            try {
                StatFs(Environment.getDataDirectory().path)
            } catch (_: Exception) {
                null
            }
        }
        val availableDiskBytes = statFs?.availableBytes ?: 0L
        val freeDiskGb = availableDiskBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val cpuCores = Runtime.getRuntime().availableProcessors()

        // Externalized hardware gating policy from <systemHome>/models/manifest.json (hardwareRequirements.mobile)
        val manifest = readModelManifest()
        val mobilePolicy = AeginBridge.resolveHardwarePolicy(manifest, "android")

        // Environment-validated Hardware Tiering Matrix with automatic disk & available-RAM step-down
        val recommendation = ModelTierCatalog.recommendModel(
            EnvironmentProfile(
                target = "android",
                totalRamGb = totalRamGb,
                availableRamGb = availRamGb,
                freeDiskGb = freeDiskGb,
                cpuCores = cpuCores,
                isLowMemory = isLowMem,
                diskBufferGb = mobilePolicy.minDiskBufferGb,
                hardwarePolicy = mobilePolicy,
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

        val is64Bit = Build.SUPPORTED_64_BIT_ABIS?.isNotEmpty() == true
        val isArm64 = cpuAbi.contains("arm64", ignoreCase = true)
        val hasRequiredSimd = !isArm64 || (
            (!mobilePolicy.requireArm64DotProd || supportsDotProd) &&
                (!mobilePolicy.requireArm64Fp16 || supportsFp16)
            )
        val meetsMobileRamFloor = totalRamGb >= mobilePolicy.minUsableRamGb
        val canRunLocal = mobilePolicy.enabled && is64Bit && meetsMobileRamFloor && !isLowMem && hasEnoughDisk && hasRequiredSimd

        val minPhysicalLabel = mobilePolicy.minPhysicalRamGb.toInt().coerceAtLeast(1)
        val configuredUnsupported = mobilePolicy.unsupportedMessage.trim()
        val summary = when {
            !mobilePolicy.enabled -> configuredUnsupported.ifBlank {
                "On-device AI is disabled in models/manifest.json. Connect a Cloud AI or pair with Aegin Desktop on your LAN."
            }
            !is64Bit -> "32-bit ABI detected ($cpuAbi). 64-bit ARM64/x86_64 required for local GGUF."
            !hasRequiredSimd -> "ARM64 CPU lacks required SIMD instructions (dotprod/fp16) configured in models/manifest.json."
            !meetsMobileRamFloor || isLowMem -> configuredUnsupported.ifBlank {
                "On-device AI requires a ${minPhysicalLabel} GB+ high-memory device (detected ${String.format("%.1f", totalRamGb)} GB usable RAM). Connect a Cloud AI or pair with Aegin Desktop on your LAN."
            }
            !hasEnoughDisk -> "Insufficient free storage (${String.format("%.1f", freeDiskGb)} GB free). Need ${recSizeMb} MB + ${mobilePolicy.minDiskBufferGb} GB cache buffer."
            recommendation.downgradedReason.isNotBlank() -> "Opt-in compatible ($tier). Recommended: $recModel (~$recSizeMb MB). ${recommendation.downgradedReason}."
            else -> "Opt-in compatible ($tier). Recommended quantized profile: $recModel (~$recSizeMb MB)."
        }

        return DeviceCapabilityReport(
            totalRamGb = kotlin.math.round(totalRamGb * 10.0) / 10.0,
            availableRamGb = kotlin.math.round(availRamGb * 10.0) / 10.0,
            isLowMemory = isLowMem,
            freeDiskGb = kotlin.math.round(freeDiskGb * 10.0) / 10.0,
            hasEnoughStorage = hasEnoughDisk,
            cpuAbi = cpuAbi,
            cpuCores = cpuCores,
            supportsSimdDotProd = supportsDotProd,
            supportsFp16 = supportsFp16,
            supportsVulkanCompute = supportsVulkan,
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

    private fun verifyModelPreflightBlocking(modelSizeBytes: Long): PreflightCheckResult {
        val manifest = readModelManifest()
        val mobilePolicy = AeginBridge.resolveHardwarePolicy(manifest, "android")
        val report = buildDeviceCapabilityReport()
        val modelsDir = resolveModelsStagingDir()
        val availBytes = try {
            StatFs(modelsDir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
        val effectiveModelBytes = if (modelSizeBytes > 0L) {
            modelSizeBytes
        } else {
            report.recommendedModelSizeMb.toLong() * 1024L * 1024L
        }
        val bufferBytes = (mobilePolicy.minDiskBufferGb * 1024.0 * 1024.0 * 1024.0).toLong()
        val diskOk = availBytes > (effectiveModelBytes + bufferBytes)
        val allowed = report.canRunLocalGguf && diskOk
        val reason = when {
            !report.canRunLocalGguf -> report.statusSummary
            !diskOk -> "Insufficient storage on ${modelsDir.absolutePath}: need ${effectiveModelBytes / (1024 * 1024)} MB + ${mobilePolicy.minDiskBufferGb} GB buffer."
            else -> "Preflight passed (${report.hardwareTier})."
        }
        return PreflightCheckResult(
            allowed = allowed,
            tierLabel = report.hardwareTier,
            recommendedProfile = report.recommendedModel,
            reason = reason
        )
    }

    actual suspend fun verifyModelPreflight(modelSizeBytes: Long): PreflightCheckResult =
        withContext(Dispatchers.IO) {
            verifyModelPreflightBlocking(modelSizeBytes)
        }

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
        val effectiveMode = assistantMode?.trim()?.takeIf { it.isNotEmpty() } ?: when (getStorageItem("selected_llm_mode")) {
            "auto" -> "Auto"
            "local" -> "On-Device Model"
            else -> getStorageItem("selected_llm_provider")?.takeIf { it.isNotBlank() } ?: "On-Device Model"
        }
        val canTryLocalStream = effectiveMode == "On-Device Model" || effectiveMode.equals("Auto", ignoreCase = true)
        if (canTryLocalStream && !LlamaJniBridge.isModelLoaded()) {
            // Lazily reload the on-device GGUF model if it was previously freed on background/trim/kill.
            ensureLocalModelLoadedBlocking()
        }
        if (canTryLocalStream && LlamaJniBridge.isModelLoaded()) {
            if (!engine.isRunning()) {
                ensureStartedBlocking()
            }
            val prep = try {
                if (!spaceId.isNullOrBlank()) {
                    engine.invoke(
                        "AgenticFabric",
                        "prepareStreamingTurnInSpace",
                        arrayOf<Any?>(prompt, spaceId, spaceName ?: "", sessionId ?: "", prevSummary ?: "", effectiveMode),
                        "127.0.0.1",
                        uiSubject
                    ) as? Map<*, *>
                } else {
                    engine.invoke(
                        "AgenticFabric",
                        "prepareStreamingTurnWithMode",
                        arrayOf<Any?>(prompt, sessionId ?: "", prevSummary ?: "", effectiveMode),
                        "127.0.0.1",
                        uiSubject
                    ) as? Map<*, *>
                }
            } catch (_: Exception) {
                null
            }

            val prepError = prep?.get("error")?.toString()
            if (!prepError.isNullOrBlank()) {
                emit(prepError)
                return@flow
            }
            val routeToCloud = prep?.get("routeToCloud")?.toString()?.equals("true", ignoreCase = true) == true
            val routeToAgenticLoop = prep?.get("routeToAgenticLoop")?.toString()?.equals("true", ignoreCase = true) == true
            if (routeToCloud || routeToAgenticLoop) {
                val raw = if (!spaceId.isNullOrBlank()) {
                    invoke("AgenticFabric", "askAgentInSpace", listOf(prompt, spaceId, spaceName ?: "", sessionId ?: "", prevSummary ?: "", effectiveMode))
                } else {
                    invoke("AgenticFabric", "askAgentWithMode", listOf(prompt, sessionId ?: "", prevSummary ?: "", effectiveMode))
                }
                emit(raw)
                return@flow
            }

            val actualSessionId = prep?.get("sessionId")?.toString()?.takeIf { it.isNotBlank() }
                ?: sessionId
                ?: "android-session"
            val formattedPrompt = prep?.get("formattedPrompt")?.toString()?.takeIf { it.isNotBlank() }
                ?: prompt
            val stopToken = prep?.get("stopToken")?.toString().orEmpty()

            emit("""{"__session_meta__":true,"sessionId":"$actualSessionId"}""")

            val answerBuilder = StringBuilder()
            com.reveila.ai.LocalInferencePriorityGate.beginInteractive()
            try {
                LlamaJniBridge.generateStream(formattedPrompt, stopToken, 256).collect { token ->
                    if (token.isNotEmpty()) {
                        answerBuilder.append(token)
                        emit(token)
                    }
                }
            } finally {
                com.reveila.ai.LocalInferencePriorityGate.endInteractive()
            }

            val finalAnswer = answerBuilder.toString().trim()
            if (finalAnswer.isNotEmpty()) {
                try {
                    engine.invoke(
                        "AgenticFabric",
                        "commitStreamingTurn",
                        arrayOf<Any?>(actualSessionId, prompt, finalAnswer, spaceId ?: "", spaceName ?: ""),
                        "127.0.0.1",
                        uiSubject
                    )
                } catch (_: Exception) {
                }
            }
        } else {
            val raw = if (!spaceId.isNullOrBlank()) {
                invoke("AgenticFabric", "askAgentInSpace", listOf(prompt, spaceId, spaceName ?: "", sessionId ?: "", prevSummary ?: "", effectiveMode))
            } else {
                invoke("AgenticFabric", "askAgentWithMode", listOf(prompt, sessionId ?: "", prevSummary ?: "", effectiveMode))
            }
            emit(raw)
        }
    }.flowOn(Dispatchers.IO)

    actual suspend fun invoke(component: String, method: String, params: List<String>): String =
        withContext(Dispatchers.IO) {
            if (!engine.isRunning()) {
                ensureStartedBlocking()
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
                        "sessionId" to (result["sessionId"]?.toString() ?: "android-session"),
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

    actual suspend fun getBiometricSupportStatus(): BiometricSupportStatus = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext BiometricSupportStatus(
            isSupported = false,
            reason = "Biometric service is not ready."
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext BiometricSupportStatus(
                isSupported = false,
                reason = "Requires Android 10 or newer."
            )
        }
        try {
            val bm = ctx.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
                ?: return@withContext BiometricSupportStatus(
                    isSupported = false,
                    reason = "Biometric hardware is not available on this device."
                )
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bm.canAuthenticate(
                    android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
            } else {
                @Suppress("DEPRECATION")
                bm.canAuthenticate()
            }
            when (result) {
                android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS ->
                    BiometricSupportStatus(isSupported = true, reason = "")
                android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                    BiometricSupportStatus(
                        isSupported = false,
                        reason = "No fingerprint or face enrolled on this device."
                    )
                android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                    BiometricSupportStatus(
                        isSupported = false,
                        reason = "Biometric hardware is not available on this device."
                    )
                android.hardware.biometrics.BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE ->
                    BiometricSupportStatus(
                        isSupported = false,
                        reason = "Biometric hardware is currently unavailable."
                    )
                else ->
                    BiometricSupportStatus(
                        isSupported = false,
                        reason = "Biometric authentication is unavailable on this device."
                    )
            }
        } catch (_: Exception) {
            BiometricSupportStatus(
                isSupported = false,
                reason = "Biometric authentication is unavailable on this device."
            )
        }
    }

    actual suspend fun authenticateBiometric(): Boolean {
        val status = getBiometricSupportStatus()
        if (!status.isSupported) return false
        val promptCtx: Context = hostActivityRef?.get() ?: appContext ?: return false
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(promptCtx)
            val cancelSignal = android.os.CancellationSignal()
            cont.invokeOnCancellation {
                runCatching { cancelSignal.cancel() }
            }
            mainExecutor.execute {
                try {
                    val builder = android.hardware.biometrics.BiometricPrompt.Builder(promptCtx)
                        .setTitle("Unlock Aegin")
                        .setSubtitle("Verify your identity to continue")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        builder.setAllowedAuthenticators(
                            android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                                android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                        )
                    } else {
                        builder.setNegativeButton("Cancel", mainExecutor) { _, _ ->
                            if (cont.isActive) cont.resumeWith(Result.success(false))
                        }
                    }
                    val prompt = builder.build()
                    prompt.authenticate(
                        cancelSignal,
                        mainExecutor,
                        object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                                if (cont.isActive) cont.resumeWith(Result.success(true))
                            }

                            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                                if (cont.isActive) cont.resumeWith(Result.success(false))
                            }

                            override fun onAuthenticationFailed() {
                                // Keep prompt open so the user can retry their fingerprint/face
                            }
                        }
                    )
                } catch (_: Exception) {
                    if (cont.isActive) cont.resumeWith(Result.success(false))
                }
            }
        }
    }

    actual fun saveSensitiveData(data: String) {
        setStorageItem("sensitive_vault_secret", data)
    }

    private fun stopLlmProcessLocked() {
        llmProcess?.let { proc ->
            try {
                proc.destroy()
                if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                }
            } catch (_: Exception) {
            }
            llmProcess = null
        }
    }

    private fun recommendedAndroidContextSize(): Int {
        val manifest = readModelManifest()
        val mobilePolicy = AeginBridge.resolveHardwarePolicy(manifest, "android")
        val totalRamGb = buildDeviceCapabilityReport().totalRamGb
        return mobilePolicy.resolveContextSize(totalRamGb, fallback = 2048)
    }

    /**
     * Ensures the verified on-device GGUF model is loaded in native memory before local inference.
     * Supports transparent lazy reload after background memory trims or task kills.
     */
    fun ensureLocalModelLoadedBlocking(): Boolean {
        if (LlamaJniBridge.isModelLoaded()) return true
        val deviceGate = verifyModelPreflightBlocking(0L)
        if (!deviceGate.allowed) return false
        synchronized(llmLock) {
            if (LlamaJniBridge.isModelLoaded()) return true
            if (LlamaJniBridge.reloadLastModelBlocking()) {
                Log.i(TAG, "Lazily reloaded local GGUF model: ${LlamaJniBridge.getLoadedModelPath()}")
                return true
            }
            val modelDir = resolveModelsStagingDir()
            val (_, targetModelName) = readLlmDownloadConfig()
            val modelFile = findModelFile(modelDir, targetModelName) ?: return false
            if (!modelFile.exists()) return false
            val preflight = verifyModelPreflightBlocking(modelFile.length())
            if (!preflight.allowed) {
                Log.w(TAG, "Lazy local GGUF reload blocked by preflight: ${preflight.reason}")
                return false
            }
            return try {
                AeginModelLoader(modelDir).loadVerifiedFileBlocking(
                    ggufFile = modelFile,
                    contextSize = recommendedAndroidContextSize()
                )
            } catch (e: Exception) {
                Log.w(TAG, "Lazy local GGUF reload failed for ${modelFile.name}: ${e.message}")
                false
            }
        }
    }

    /**
     * Releases heavy native memory (llama.cpp model + KV context, legacy llama-server, whisper.cpp)
     * when the app moves to background or Android reports memory pressure.
     *
     * @param aggressive when true (OS low-memory / critical trim / task kill), immediately aborts
     *   in-flight local decode and frees native weights; when false (UI hidden / app switched),
     *   frees native weights if no local generation is actively running.
     */
    fun releaseLocalMemoryOnBackground(aggressive: Boolean) {
        if (aggressive) {
            LlamaJniBridge.scheduleRelease()
            synchronized(llmLock) {
                stopLlmProcessLocked()
            }
        } else {
            LlamaJniBridge.scheduleReleaseIfIdle()
        }
        runCatching { com.reveila.aegin.voice.WhisperJniBridge.release() }
    }

    fun releaseLocalModelBlocking() {
        LlamaJniBridge.scheduleRelease()
        synchronized(llmLock) {
            stopLlmProcessLocked()
        }
        runCatching { com.reveila.aegin.voice.WhisperJniBridge.release() }
    }

    actual suspend fun releaseLocalModel(): Unit = withContext(Dispatchers.IO) {
        LlamaJniBridge.release()
        synchronized(llmLock) {
            stopLlmProcessLocked()
        }
        runCatching { com.reveila.aegin.voice.WhisperJniBridge.release() }
        Unit
    }

    actual suspend fun triggerEmergencyStop(): Boolean = withContext(Dispatchers.IO) {
        releaseLocalModelBlocking()
        if (engine.isRunning()) {
            engine.shutdown()
        }
        true
    }

    private fun normalizeFolderDisplayCasing(rawPath: String): String {
        val trimmed = rawPath.trim().replace('\\', '/')
        return when {
            trimmed.equals("documents", ignoreCase = true) -> "Documents"
            trimmed.startsWith("documents/", ignoreCase = true) -> "Documents/" + trimmed.substringAfter('/')
            trimmed.equals("download", ignoreCase = true) -> "Download"
            trimmed.startsWith("download/", ignoreCase = true) -> "Download/" + trimmed.substringAfter('/')
            trimmed.isBlank() -> "Documents/Reveila"
            else -> trimmed
        }
    }

    actual suspend fun setVaultFolder(folderPath: String, focusKeywords: String): VaultScanResult =
        withContext(Dispatchers.IO) {
            val canonical = normalizeFolderDisplayCasing(folderPath)
            requestStoragePermissionIfNeeded(canonical)
            val resolved = resolveVaultDirectoryWithStatus(canonical)
            val effectiveFolder = resolved.dir.absolutePath
            setStorageItem("vault_folder_path", effectiveFolder)
            if (focusKeywords.isNotBlank()) {
                setStorageItem("vault_focus_keywords", focusKeywords)
            }
            syncStoragePathsToEngine(vaultResolvedPath = effectiveFolder)
            performLocalVaultScan(effectiveFolder)
        }

    actual suspend fun getVaultFolder(): VaultFolderConfig = withContext(Dispatchers.IO) {
        val rawFolder = getStorageItem("vault_folder_path") ?: "Documents/Reveila"
        val normalized = normalizeFolderDisplayCasing(rawFolder)
        val resolved = resolveVaultDirectoryWithStatus(normalized)
        val effectivePath = resolved.dir.absolutePath
        // Persist the verified writable path so subsequent launches and UI always agree
        if (resolved.fellBackFrom != null && getStorageItem("vault_folder_path") != effectivePath) {
            setStorageItem("vault_folder_path", effectivePath)
        }
        val keywords = getStorageItem("vault_focus_keywords") ?: "strategy, confidential, roadmap, architectural"
        val notice = when {
            resolved.fellBackFrom != null ->
                "Configured folder '${resolved.fellBackFrom}' is not writable under Android storage permissions. Defaulted to Aegin's writable app-private vault below. Use 'Import Files' to copy documents into it."
            !resolved.isWritable ->
                "Folder '$effectivePath' is not writable. Choose another folder or use the app-private vault."
            resolved.isAppPrivateStorage ->
                "Using Aegin's app-private vault (not directly visible in the system Files app). Use 'Import Files' to copy documents into this folder."
            else -> ""
        }
        VaultFolderConfig(
            folder = effectivePath,
            focusKeywords = keywords,
            resolvedPath = effectivePath,
            isWritable = resolved.isWritable,
            isAppPrivateStorage = resolved.isAppPrivateStorage,
            statusNotice = notice
        )
    }

    private data class ResolvedAiDocsDir(
        val dir: File,
        val isWritable: Boolean,
        val fellBackFrom: String? = null
    )

    private fun defaultAiDocsDirectory(): File {
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            "Reveila-Memory"
        )
        if (canWriteOrCreateDirectory(publicDir)) {
            return publicDir
        }
        val dir = File(resolveSystemHomeDir(), "AI-Generated")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun defaultSpaceWorkingRootDir(): File {
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            "Reveila-Working"
        )
        if (canWriteOrCreateDirectory(publicDir)) {
            return publicDir
        }
        val dir = File(resolveSystemHomeDir(), "Working")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun resolveAiDocsDirectoryWithStatus(rawPath: String): ResolvedAiDocsDir {
        val defaultDir = defaultAiDocsDirectory()
        val trimmed = rawPath.trim()
        if (trimmed.isBlank()) {
            return ResolvedAiDocsDir(dir = defaultDir, isWritable = canWriteOrCreateDirectory(defaultDir))
        }
        val normalized = trimmed.replace('\\', '/')
        val candidate = when {
            normalized.startsWith("/") -> File(normalized)
            normalized.startsWith("Download/", ignoreCase = true) ||
                normalized.startsWith("Downloads/", ignoreCase = true) -> {
                val sub = normalized.substringAfter('/', "Reveila-AI-Docs").ifBlank { "Reveila-AI-Docs" }
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), sub)
            }
            normalized.startsWith("Documents/", ignoreCase = true) -> {
                val sub = normalized.substringAfter('/', "Reveila-AI-Docs").ifBlank { "Reveila-AI-Docs" }
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), sub)
            }
            else -> File(resolveSystemHomeDir(), normalized)
        }
        return if (canWriteOrCreateDirectory(candidate)) {
            ResolvedAiDocsDir(dir = candidate, isWritable = true)
        } else {
            ResolvedAiDocsDir(
                dir = defaultDir,
                isWritable = canWriteOrCreateDirectory(defaultDir),
                fellBackFrom = candidate.absolutePath
            )
        }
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

    private fun countFilesRecursively(dir: File): Int {
        if (!dir.exists() || !dir.isDirectory) return 0
        return dir.walkTopDown().count { it.isFile && !it.name.startsWith(".") }
    }

    actual suspend fun getAiDocsFolder(): AiDocsFolderConfig = withContext(Dispatchers.IO) {
        val defaultDir = defaultAiDocsDirectory()
        val rawStored = getStorageItem("ai_generated_docs_path").orEmpty().trim()
        val resolved = resolveAiDocsDirectoryWithStatus(rawStored)
        val effectivePath = resolved.dir.absolutePath
        val isDefault = rawStored.isBlank() || effectivePath == defaultDir.absolutePath
        val notice = when {
            resolved.fellBackFrom != null ->
                "Configured AI Generated Docs folder '${resolved.fellBackFrom}' is not writable under Android storage permissions. Using Aegin's persistent app-private AI-Generated folder."
            !resolved.isWritable ->
                "Folder '$effectivePath' is not writable. Choose another folder or reset to default."
            else -> ""
        }
        AiDocsFolderConfig(
            folder = effectivePath,
            resolvedPath = effectivePath,
            defaultPath = defaultDir.absolutePath,
            isDefault = isDefault,
            isWritable = resolved.isWritable,
            fileCount = countFilesRecursively(resolved.dir),
            statusNotice = notice
        )
    }

    actual suspend fun setAiDocsFolder(folderPath: String): AiDocsFolderConfig = withContext(Dispatchers.IO) {
        val trimmed = folderPath.trim()
        if (trimmed.isNotBlank()) {
            requestStoragePermissionIfNeeded(trimmed)
        }
        val resolved = resolveAiDocsDirectoryWithStatus(trimmed)
        val effectivePath = resolved.dir.absolutePath
        if (trimmed.isBlank()) {
            setStorageItem("ai_generated_docs_path", "")
        } else {
            setStorageItem("ai_generated_docs_path", effectivePath)
        }
        syncStoragePathsToEngine(aiDocsResolvedPath = effectivePath)
        getAiDocsFolder()
    }

    actual suspend fun resetAiDocsFolderToDefault(): AiDocsFolderConfig = withContext(Dispatchers.IO) {
        setStorageItem("ai_generated_docs_path", "")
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
        val appPrivateVault = File(resolveSystemHomeDir(), "ReveilaVault").apply { if (!exists()) mkdirs() }
        val baseDir = when {
            normalized.startsWith("/") -> File(normalized)
            normalized.equals("Download", ignoreCase = true) || normalized.equals("Downloads", ignoreCase = true) -> {
                val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (canWriteOrCreateDirectory(pub)) pub else appPrivateVault
            }
            normalized.startsWith("Download/", ignoreCase = true) || normalized.startsWith("Downloads/", ignoreCase = true) -> {
                val sub = normalized.substringAfter('/')
                val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), sub)
                if (canWriteOrCreateDirectory(pub)) pub else File(appPrivateVault, sub)
            }
            normalized.equals("documents", ignoreCase = true) || normalized.isBlank() -> {
                val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                if (canWriteOrCreateDirectory(docs)) {
                    val defaultDir = File(docs, "Reveila")
                    if (!defaultDir.exists()) defaultDir.mkdirs()
                    docs
                } else {
                    appPrivateVault
                }
            }
            normalized.startsWith("documents/", ignoreCase = true) -> {
                val sub = normalized.substringAfter('/')
                val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), sub)
                if (canWriteOrCreateDirectory(pub)) pub else File(appPrivateVault, sub)
            }
            else -> {
                val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), normalized)
                if (canWriteOrCreateDirectory(pub)) pub else File(appPrivateVault, normalized)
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
        val cleanName = newFolderName.trim().replace('/', '_').replace('\\', '_')
        val basePrefix = parentPath.trim().replace('\\', '/').trimEnd('/').ifBlank { "Documents" }
        val parentDir = if (basePrefix.startsWith("/")) {
            File(basePrefix).let { candidate ->
                if (canWriteOrCreateDirectory(candidate)) candidate else File(resolveSystemHomeDir(), "ReveilaVault")
            }
        } else {
            val resolvedParent = resolveVaultDirectoryWithStatus(basePrefix)
            resolvedParent.dir
        }
        if (cleanName.isEmpty()) {
            return@withContext parentDir.absolutePath
        }
        val targetDir = File(parentDir, cleanName)
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        targetDir.absolutePath
    }

    actual suspend fun pickSystemFolder(): String? {
        val launcher = launchFolderPickerCallback ?: return null
        val deferred = CompletableDeferred<String?>()
        pendingFolderDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                launcher.invoke()
            } catch (_: Exception) {
                pendingFolderDeferred = null
                deferred.complete(null)
            }
        }
        return deferred.await()
    }

    actual suspend fun importFilesToVault(): VaultImportResult {
        val launcher = launchFileImporterCallback
            ?: return VaultImportResult(
                importedCount = 0,
                message = "File importer is not available on this screen."
            )
        val ctx = appContext
            ?: return VaultImportResult(
                importedCount = 0,
                message = "Android context is not ready."
            )
        val deferred = CompletableDeferred<List<Uri>>()
        pendingFileImportDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                launcher.invoke()
            } catch (_: Exception) {
                pendingFileImportDeferred = null
                deferred.complete(emptyList())
            }
        }
        val uris = deferred.await()
        if (uris.isEmpty()) {
            return VaultImportResult(importedCount = 0, message = "No files selected.")
        }

        return withContext(Dispatchers.IO) {
            val vaultCfg = getVaultFolder()
            val targetDir = File(vaultCfg.resolvedPath.ifBlank { vaultCfg.folder })
            if (!targetDir.exists()) targetDir.mkdirs()

            var imported = 0
            var skipped = 0
            for (uri in uris) {
                try {
                    var displayName: String? = null
                    ctx.contentResolver.query(
                        uri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) displayName = cursor.getString(idx)
                        }
                    }
                    val rawName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "imported_${System.currentTimeMillis()}.txt"
                    val safeName = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val destFile = File(targetDir, safeName)
                    val inputStream = ctx.contentResolver.openInputStream(uri)
                    if (inputStream == null) {
                        skipped++
                        continue
                    }
                    inputStream.use { input ->
                        destFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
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
    }

    actual suspend fun importFilesToSpaceWorkingDocs(spaceId: String): VaultImportResult {
        val ctx = appContext ?: return VaultImportResult(message = "Android context is unavailable.")
        val launcher = launchFileImporterCallback
            ?: return VaultImportResult(
                message = "File picker is unavailable. Place working files in Documents/Reveila-Working/."
            )
        val deferred = CompletableDeferred<List<Uri>>()
        pendingFileImportDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                launcher.invoke()
            } catch (_: Exception) {
                pendingFileImportDeferred = null
                deferred.complete(emptyList())
            }
        }
        val uris = deferred.await()
        if (uris.isEmpty()) {
            return VaultImportResult(importedCount = 0, message = "No files selected.")
        }

        return withContext(Dispatchers.IO) {
            val targetDir = com.reveila.aegin.model.SpaceWorkingDocsManager.resolveSpaceDir(
                workingRootDir = defaultSpaceWorkingRootDir(),
                spaceId = spaceId,
                createIfMissing = true
            )
            var imported = 0
            var skipped = 0
            val importedNames = mutableListOf<String>()
            for (uri in uris) {
                try {
                    var displayName: String? = null
                    ctx.contentResolver.query(
                        uri,
                        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) displayName = cursor.getString(idx)
                        }
                    }
                    val rawName = displayName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "working_${System.currentTimeMillis()}.txt"
                    val safeName = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val destFile = File(targetDir, safeName)
                    val inputStream = ctx.contentResolver.openInputStream(uri)
                    if (inputStream == null) {
                        skipped++
                        continue
                    }
                    inputStream.use { input ->
                        destFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    imported++
                    importedNames.add(safeName)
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
    }

    actual suspend fun buildSpaceWorkingDocsPromptContext(spaceId: String, maxTotalChars: Int): String =
        withContext(Dispatchers.IO) {
            com.reveila.aegin.model.SpaceWorkingDocsManager.buildPromptContext(
                workingRootDir = defaultSpaceWorkingRootDir(),
                spaceId = spaceId,
                maxTotalChars = maxTotalChars
            )
        }

    @Volatile
    private var lastBackgroundDeltaScanMs: Long = 0L

    /**
     * Triggers a debounced, non-blocking delta scan on Dispatchers.IO when the app returns to foreground
     * so files added or removed externally (e.g. via file manager) are picked up automatically.
     */
    fun triggerBackgroundDeltaScan() {
        if (!engine.isRunning()) return
        val now = System.currentTimeMillis()
        if (now - lastBackgroundDeltaScanMs < 3_000L) return
        lastBackgroundDeltaScanMs = now
        kotlin.concurrent.thread(name = "aegin-vault-delta-sync", isDaemon = true) {
            try {
                val folder = getStorageItem("vault_folder_path") ?: "Documents/Reveila"
                performLocalVaultScan(folder)
            } catch (_: Exception) {
            }
        }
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
        val file = androidUserPreferencesFile()
        return if (file.exists()) runCatching { file.readText() }.getOrDefault("{}") else "{}"
    }

    actual fun saveUserPreferences(json: String) {
        runCatching {
            val file = androidUserPreferencesFile()
            file.parentFile?.mkdirs()
            file.writeText(json)
        }
        setStorageItem("user_preferences_json", json)
    }

    private fun androidUserPreferencesFile(): File {
        val ctx = appContext
        val baseDir = ctx?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        return File(File(File(baseDir, "reveila"), "configs"), "settings/user-preferences.json")
    }

    actual fun isVoiceInputImeSupported(): Boolean = appContext != null

    /** True when [candidate] names the Aegin Voice Input IME component ("pkg/cls" or "pkg/.short"). */
    private fun isAeginVoiceImeId(ctx: Context, candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        return try {
            val voiceIme = android.content.ComponentName(
                ctx,
                com.reveila.aegin.ime.AeginVoiceInputService::class.java
            )
            candidate.equals(voiceIme.flattenToString(), ignoreCase = true) ||
                candidate.equals(voiceIme.flattenToShortString(), ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * True while "Aegin Voice Input" is the OS default keyboard. In that state a text field (e.g. the
     * app composer used to edit a transcript) cannot bring up a typing keyboard, because our IME
     * cannot open itself — the user must pair a different installed keyboard for typed input.
     */
    actual fun isVoiceInputImeDefault(): Boolean {
        val ctx = appContext ?: return false
        return isAeginVoiceImeId(ctx, currentInputMethodId())
    }

    /**
     * Enabled keyboards, excluding Aegin Voice Input itself: it is the transcription IME and can
     * never be its own pairing target for typed input. Each option carries the BCP-47 language tags
     * of its enabled subtypes so the chooser can show which languages that keyboard can type in.
     */
    @Suppress("DEPRECATION")
    actual fun listInputMethods(): List<InputMethodOption> {
        val ctx = appContext ?: return emptyList()
        return try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.enabledInputMethodList
                .filterNot { info -> isAeginVoiceImeId(ctx, info.id) }
                .map { info ->
                    val label = info.loadLabel(ctx.packageManager)?.toString().orEmpty().ifBlank { info.id }
                    InputMethodOption(info.id, label, keyboardLanguageTags(imm, info))
                }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** BCP-47 language tags of [info]'s enabled subtypes (e.g. "en-US", "zh-CN"). */
    @Suppress("DEPRECATION")
    private fun keyboardLanguageTags(
        imm: android.view.inputmethod.InputMethodManager,
        info: android.view.inputmethod.InputMethodInfo
    ): List<String> {
        return try {
            imm.getEnabledInputMethodSubtypeList(info, true)
                .mapNotNull { subtype ->
                    val tag = subtype.languageTag?.takeIf { it.isNotBlank() }
                        ?: subtype.locale?.takeIf { it.isNotBlank() }
                    tag?.replace('_', '-')
                }
                .distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    actual fun currentInputMethodId(): String? {
        val ctx = appContext ?: return null
        return try {
            android.provider.Settings.Secure.getString(
                ctx.contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD
            )
        } catch (_: Exception) {
            null
        }
    }

    actual fun showInputMethodPicker() {
        val ctx = appContext ?: return
        try {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showInputMethodPicker()
        } catch (_: Exception) {
        }
    }

    actual fun openInputMethodSettings() {
        val ctx = appContext ?: return
        try {
            val intent = android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    actual fun getStorageItem(key: String): String? {
        val ctx = appContext ?: return fallbackStorage[key]
        return ctx.getSharedPreferences("aegin_prefs", Context.MODE_PRIVATE).getString(key, null)
    }

    actual fun setStorageItem(key: String, value: String) {
        fallbackStorage[key] = value
        appContext?.getSharedPreferences("aegin_prefs", Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(key, value)
            ?.apply()
    }

    actual fun clearStorage() {
        fallbackStorage.clear()
        vaultDeltaScanner.reset()
        appContext?.getSharedPreferences("aegin_prefs", Context.MODE_PRIVATE)
            ?.edit()
            ?.clear()
            ?.apply()
    }

    actual suspend fun factoryResetEnvironment(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            // 1. Stop active model inference & any queued WorkManager downloads
            releaseLocalModelBlocking()
            appContext?.let { ctx ->
                try {
                    WorkManager.getInstance(ctx).cancelAllWork()
                } catch (_: Exception) {
                }
            }
            if (engine.isRunning()) {
                try {
                    engine.invoke("OrchestrationService", "resetApplication", emptyArray(), "127.0.0.1", uiSubject)
                    engine.invoke("KnowledgeVault", "clear", emptyArray(), "127.0.0.1", uiSubject)
                    engine.shutdown()
                } catch (_: Exception) {
                }
            }

            // 2. Clear preferences and scanner state
            clearStorage()

            // 3. Wipe app-private reveila home and downloaded models directory
            val ctx = appContext
            val baseDir = ctx?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
            val homeDir = File(baseDir, "reveila")
            val modelsDir = resolveModelsStagingDir()
            if (modelsDir.exists()) {
                modelsDir.deleteRecursively()
            }
            if (homeDir.exists()) {
                homeDir.deleteRecursively()
            }

            // 4. Re-extract clean default configs & restart fresh engine
            resolveSystemHomeDir()
            ensureStartedBlocking()
            true to "Factory reset complete. All configs, logs, downloaded GGUF models, and app-private vault data were wiped and reset to defaults."
        } catch (e: Exception) {
            false to "Factory reset encountered an error: ${e.message ?: "unknown error"}"
        }
    }

    private data class ResolvedVaultDir(
        val dir: File,
        val isWritable: Boolean,
        val isAppPrivateStorage: Boolean,
        val fellBackFrom: String? = null
    )

    private fun isAppPrivatePath(dir: File): Boolean {
        val abs = dir.absolutePath.replace('\\', '/')
        val homeAbs = resolveSystemHomeDir().absolutePath.replace('\\', '/')
        val extBase = appContext?.getExternalFilesDir(null)?.absolutePath?.replace('\\', '/')
        return abs.startsWith(homeAbs) ||
            (extBase != null && abs.startsWith(extBase)) ||
            abs.startsWith("/data/user/") ||
            abs.startsWith("/data/data/")
    }

    private fun resolveRequestedVaultDir(folderPath: String): File {
        val normalized = folderPath.trim().replace('\\', '/')
        return when {
            normalized.startsWith("/") -> File(normalized)
            normalized.startsWith("Download/", ignoreCase = true) ||
                normalized.startsWith("Downloads/", ignoreCase = true) ||
                normalized.equals("Download", ignoreCase = true) ||
                normalized.equals("Downloads", ignoreCase = true) -> {
                val subPath = normalized.substringAfter('/', "Reveila").ifBlank { "Reveila" }
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subPath)
            }
            normalized.startsWith("Documents/", ignoreCase = true) || normalized.equals("Documents", ignoreCase = true) -> {
                val subPath = normalized.substringAfter('/', "Reveila").ifBlank { "Reveila" }
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), subPath)
            }
            else -> {
                val subPath = normalized.ifBlank { "Reveila" }
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), subPath)
            }
        }
    }

    private suspend fun requestStoragePermissionIfNeeded(folderPath: String): Boolean {
        val requestedDir = resolveRequestedVaultDir(folderPath)
        if (isAppPrivatePath(requestedDir)) return true

        val hasAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val ctx = appContext ?: return false
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
        if (hasAccess) return true

        val launcher = launchStoragePermissionCallback ?: return false
        val deferred = CompletableDeferred<Boolean>()
        pendingStoragePermissionDeferred = deferred
        withContext(Dispatchers.Main) {
            try {
                launcher.invoke()
            } catch (_: Exception) {
                pendingStoragePermissionDeferred = null
                deferred.complete(false)
            }
        }
        return deferred.await()
    }

    /**
     * Resolves and verifies the actual writable vault directory on Android.
     * Whatever directory is returned here is the exact path displayed in the UI and scanned.
     * If a public shared path (like Documents/Reveila) is not genuinely writable under Android
     * Scoped Storage, falls back cleanly to the app-private writable ReveilaVault directory
     * and reports the fallback so the user is informed and can use "Import Files".
     */
    private fun resolveVaultDirectoryWithStatus(folderPath: String): ResolvedVaultDir {
        val homeDir = resolveSystemHomeDir()
        val appPrivateVault = File(homeDir, "ReveilaVault").apply { if (!exists()) mkdirs() }
        val normalized = folderPath.trim().replace('\\', '/')
        val requestedDir: File = resolveRequestedVaultDir(normalized)

        if (canWriteOrCreateDirectory(requestedDir)) {
            return ResolvedVaultDir(
                dir = requestedDir,
                isWritable = true,
                isAppPrivateStorage = isAppPrivatePath(requestedDir),
                fellBackFrom = null
            )
        }

        // Requested path is not writable (e.g. Android Scoped Storage without All Files Access).
        // Preserve any custom subfolder name (e.g. "Documents/Test Aegin" -> "<appPrivateVault>/Test Aegin")
        // so user-created folders live cleanly inside the writable app-private vault.
        val fallbackSubPath = when {
            normalized.startsWith("Documents/", ignoreCase = true) -> normalized.substringAfter('/').trim('/')
            normalized.startsWith("Download/", ignoreCase = true) -> normalized.substringAfter('/').trim('/')
            normalized.startsWith("Downloads/", ignoreCase = true) -> normalized.substringAfter('/').trim('/')
            else -> ""
        }
        val fallbackDir = if (fallbackSubPath.isNotEmpty() &&
            !fallbackSubPath.equals("Reveila", ignoreCase = true) &&
            !fallbackSubPath.equals("ReveilaVault", ignoreCase = true)
        ) {
            File(appPrivateVault, fallbackSubPath).apply { if (!exists()) mkdirs() }
        } else {
            appPrivateVault
        }
        val privateWritable = canWriteOrCreateDirectory(fallbackDir)
        return ResolvedVaultDir(
            dir = fallbackDir,
            isWritable = privateWritable,
            isAppPrivateStorage = true,
            fellBackFrom = normalized.ifBlank { "Documents/Reveila" }
        )
    }

    private fun resolveVaultDirectory(folderPath: String): File =
        resolveVaultDirectoryWithStatus(folderPath).dir

    private fun canWriteOrCreateDirectory(dir: File): Boolean {
        return try {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            if (!dir.exists() || !dir.isDirectory || !dir.canWrite() || dir.listFiles() == null) {
                return false
            }
            // Probe an actual create+delete because Android Scoped Storage can report canWrite()==true
            // on public directories even when file creation/listing of user files is restricted.
            val probe = File(dir, ".aegin_write_probe")
            val created = probe.createNewFile() || probe.exists()
            if (created) {
                probe.delete()
            }
            // Also require MANAGE_EXTERNAL_STORAGE (All Files Access) on Android 11+ for public
            // shared directories; otherwise files copied by the user via Files app are invisible.
            if (!isAppPrivatePath(dir) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (!Environment.isExternalStorageManager()) {
                    return false
                }
            }
            created
        } catch (_: Exception) {
            false
        }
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
        val resolved = resolveVaultDirectoryWithStatus(folderPath)
        val dir = resolved.dir
        val keywordsCsv = getStorageItem("vault_focus_keywords") ?: "strategy, confidential, roadmap, architectural"

        val summary = vaultDeltaScanner.scan(
            rootDir = dir,
            keywordsCsv = keywordsCsv,
            sink = engineVaultSink,
            fallbackDir = null
        )

        return VaultScanResult(
            folder = dir.absolutePath,
            filesScanned = summary.totalIndexedFiles,
            entitiesFound = summary.totalEntitiesFound,
            chunkCount = summary.chunkCount,
            status = "SUCCESS",
            unextractableFiles = summary.unextractableFiles
        )
    }

    private fun persistAndroidClusterProps(updates: Map<String, String>) {
        try {
            val propFile = File(resolveSystemHomeDir(), "configs/reveila.properties")
            val props = java.util.Properties()
            if (propFile.exists()) {
                propFile.inputStream().use { props.load(it) }
            }
            updates.forEach { (k, v) -> props.setProperty(k, v) }
            propFile.parentFile?.mkdirs()
            propFile.outputStream().use { props.store(it, "Updated by Aegin Mobile Paired Cluster") }
        } catch (_: Exception) {
        }
    }

    actual suspend fun getPairedClusterStatus(): PairedClusterStatus = withContext(Dispatchers.IO) {
        val mode = getStorageItem("paired_cluster_mode") ?: "STANDALONE"
        val leaderUrl = getStorageItem("paired_cluster_leader_url").orEmpty()
        val remoteUrl = getStorageItem("paired_cluster_remote_url").orEmpty()
        val secret = getStorageItem("paired_cluster_secret").orEmpty()
        val cluster = engine.getClusterService()
        val reachable = cluster?.leaderReachable == true
        val isPaired = mode == "MOBILE_PAIRED" && (leaderUrl.isNotBlank() || remoteUrl.isNotBlank())

        PairedClusterStatus(
            mode = if (isPaired) "MOBILE_PAIRED" else "STANDALONE",
            isDesktopHost = false,
            isServerRunning = false,
            leaderUrl = leaderUrl,
            lanUrls = if (leaderUrl.isNotBlank()) listOf(leaderUrl) else emptyList(),
            remoteUrl = remoteUrl,
            port = 8080,
            clusterSecret = secret,
            computePower = "LOW",
            leaderReachable = reachable,
            connectedNodesCount = cluster?.getKnownNodes()?.count { it.status == com.reveila.cluster.NodeStatus.UP } ?: 0,
            pairingPayloadJson = "",
            statusMessage = when {
                !isPaired -> "Running standalone. Connect to a Cluster Lead node to share AI compute and Knowledge Vault tasks."
                reachable -> "Connected to Cluster Lead ($leaderUrl) as a cluster node."
                else -> "Paired with Cluster Lead ($leaderUrl) — currently offline, using local/cloud fallback."
            }
        )
    }

    actual suspend fun enableDesktopLeadMode(port: Int, remoteUrl: String): PairedClusterStatus =
        getPairedClusterStatus()

    actual suspend fun pairWithDesktop(
        pairingPayloadOrUrl: String,
        clusterSecret: String
    ): PairedClusterStatus = withContext(Dispatchers.IO) {
        ensureStartedBlocking()
        val trimmed = pairingPayloadOrUrl.trim()
        val parsedLanUrls = mutableListOf<String>()
        var parsedRemoteUrl = ""
        var parsedSecret = clusterSecret.trim()

        if (trimmed.startsWith("{")) {
            try {
                val map = JsonUtil.parseJsonStringToMap(trimmed)
                val lanRaw = map["lanUrls"] as? List<*>
                lanRaw?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    ?.forEach { parsedLanUrls.add(it.trimEnd('/')) }
                parsedRemoteUrl = map["remoteUrl"]?.toString()?.trim()?.trimEnd('/').orEmpty()
                val s = map["clusterSecret"]?.toString()?.trim().orEmpty()
                if (s.isNotEmpty()) parsedSecret = s
            } catch (_: Exception) {
                if (trimmed.startsWith("http")) parsedLanUrls.add(trimmed.trimEnd('/'))
            }
        } else if (trimmed.isNotBlank()) {
            parsedLanUrls.add(trimmed.trimEnd('/'))
        }

        // Try live LAN UDP discovery first so dynamic DHCP IP changes resolve automatically
        val discoveredLan = com.reveila.aegin.cluster.AndroidLanDiscoveryClient.discoverDesktopLeadUrls(1200)
        val orderedCandidates = LinkedHashSet<String>()
        discoveredLan.forEach { orderedCandidates.add(it.trimEnd('/')) }
        parsedLanUrls.forEach { orderedCandidates.add(it) }
        parsedRemoteUrl.takeIf { it.isNotBlank() }?.let { orderedCandidates.add(it) }

        val primaryUrl = orderedCandidates.firstOrNull().orEmpty()
        val fallbacks = orderedCandidates.drop(1)

        setStorageItem("paired_cluster_mode", "MOBILE_PAIRED")
        setStorageItem("paired_cluster_leader_url", primaryUrl)
        setStorageItem("paired_cluster_remote_url", parsedRemoteUrl)
        setStorageItem("paired_cluster_secret", parsedSecret)

        persistAndroidClusterProps(
            mapOf(
                "system.standalone" to "false",
                "cluster.leader.url" to primaryUrl,
                "cluster.leader.fallback.urls" to fallbacks.joinToString(","),
                "cluster.role" to "EDGE_CLIENT",
                "cluster.can.elect.leader" to "false",
                "cluster.node.compute.power" to "LOW",
                "cluster.secret" to parsedSecret
            )
        )

        // Attempt live join immediately via ClusterService + RemoteService
        val cluster = engine.getClusterService()
        var joined = false
        if (cluster != null) {
            for (candidateUrl in orderedCandidates) {
                if (cluster.joinLeader(candidateUrl)) {
                    setStorageItem("paired_cluster_leader_url", candidateUrl)
                    joined = true
                    break
                }
            }
        }

        getPairedClusterStatus().copy(
            leaderReachable = joined,
            statusMessage = if (joined) {
                "Connected to Cluster Lead ($primaryUrl)."
            } else {
                "Cluster Lead saved ($primaryUrl). Not reachable right now — will auto-connect when online."
            }
        )
    }

    actual suspend fun disablePairedClusterMode(): PairedClusterStatus = withContext(Dispatchers.IO) {
        setStorageItem("paired_cluster_mode", "STANDALONE")
        setStorageItem("paired_cluster_leader_url", "")
        setStorageItem("paired_cluster_remote_url", "")
        setStorageItem("paired_cluster_secret", "")
        persistAndroidClusterProps(
            mapOf(
                "system.standalone" to "true",
                "cluster.leader.url" to "",
                "cluster.leader.fallback.urls" to ""
            )
        )
        getPairedClusterStatus()
    }

    actual suspend fun discoverLanDesktopLeads(): List<String> = withContext(Dispatchers.IO) {
        com.reveila.aegin.cluster.AndroidLanDiscoveryClient.discoverDesktopLeadUrls(1500)
    }

    actual suspend fun installLocalRuntime(): Pair<Boolean, String> =
        true to "Built-in on-device AI runtime is already included on Android."

    actual suspend fun detectLocalDesktopLlmApps(): List<DetectedLocalLlmApp> = emptyList()

    private fun readUpdatePublicKey(): String? {
        val sysProps = engine.systemContext?.properties
        val fromCtx = sysProps?.getProperty("updates.trusted.public.key")?.trim()?.takeIf { it.isNotEmpty() }
        if (fromCtx != null) return fromCtx
        return try {
            val propFile = File(resolveSystemHomeDir(), "configs/reveila.properties")
            if (propFile.exists()) {
                val p = java.util.Properties()
                propFile.inputStream().use { p.load(it) }
                p.getProperty("updates.trusted.public.key")?.trim()?.takeIf { it.isNotEmpty() }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun currentAndroidVersionName(): String {
        val ctx = appContext ?: return "1.0.0"
        return try {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName?.trim()?.ifBlank { "1.0.0" } ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    private fun currentAndroidPlatformKey(): String {
        val abi = Build.SUPPORTED_64_BIT_ABIS?.firstOrNull()
            ?: Build.SUPPORTED_ABIS?.firstOrNull()
            ?: "arm64-v8a"
        return when {
            abi.contains("arm64", ignoreCase = true) -> "android-arm64"
            abi.contains("x86_64", ignoreCase = true) -> "android-x86_64"
            else -> "android-$abi"
        }
    }

    actual suspend fun checkForAppUpdate(): AppUpdateStatus = withContext(Dispatchers.IO) {
        val currentVer = currentAndroidVersionName()
        val channel = com.reveila.aegin.BuildConfig.DISTRIBUTION_CHANNEL
        val allowSelfUpdate = com.reveila.aegin.BuildConfig.ALLOW_IN_APP_APK_UPDATE
        val (baseUrl, _) = readLlmDownloadConfig()
        val pairedMode = getStorageItem("paired_cluster_mode")
        val clusterLead = if (pairedMode == "MOBILE_PAIRED") {
            getStorageItem("paired_cluster_leader_url")?.trim().orEmpty()
        } else {
            ""
        }
        val clusterSecret = getStorageItem("paired_cluster_secret")?.trim().orEmpty().ifBlank { null }
        val localDownloadsDir = File(resolveSystemHomeDir(), "downloads")
        val trustedKey = readUpdatePublicKey()

        val result = com.reveila.aegin.updates.AeginUpdateClient.checkForUpdate(
            currentVersion = currentVer,
            platformKey = currentAndroidPlatformKey(),
            downloadBaseUrl = baseUrl,
            clusterLeadUrl = clusterLead.ifBlank { null },
            clusterToken = clusterSecret,
            localDownloadsDir = localDownloadsDir,
            trustedPublicKeyBase64 = trustedKey
        )
        val art = result.artifact
        AppUpdateStatus(
            updateAvailable = result.updateAvailable,
            currentVersion = currentVer,
            latestVersion = result.latestVersion,
            distributionChannel = channel,
            supportsInAppInstall = allowSelfUpdate,
            source = result.source,
            releaseNotes = result.releaseNotes,
            signatureVerified = result.signatureVerified,
            artifactFileName = art?.fileName.orEmpty(),
            artifactDownloadUrl = art?.downloadUrl.orEmpty(),
            artifactSha256 = art?.sha256.orEmpty(),
            artifactSizeBytes = art?.sizeBytes ?: 0L,
            error = result.error
        )
    }

    actual suspend fun downloadAndInstallAppUpdate(status: AppUpdateStatus): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: return@withContext false to "Application context unavailable."

            // Play Store builds never sideload APKs (Google Play Policy compliance); open Play Store listing instead.
            if (!com.reveila.aegin.BuildConfig.ALLOW_IN_APP_APK_UPDATE) {
                val basePkg = ctx.packageName.removeSuffix(".debug")
                val launched = runCatching {
                    val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$basePkg"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(marketIntent)
                    true
                }.getOrElse {
                    runCatching {
                        val webIntent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://play.google.com/store/apps/details?id=$basePkg")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(webIntent)
                        true
                    }.getOrDefault(false)
                }
                return@withContext if (launched) {
                    true to "Opened Google Play Store to update Aegin."
                } else {
                    false to "Unable to open Google Play Store on this device."
                }
            }

            // Direct / Sideload flavor: verify SHA-256 + launch Android package installer via FileProvider.
            if (status.artifactFileName.isBlank()) {
                return@withContext false to "No APK artifact available in update manifest."
            }
            if (!com.reveila.aegin.updates.AeginUpdateVerifier.isSafeArtifactFileName(status.artifactFileName) ||
                !status.artifactFileName.endsWith(".apk", ignoreCase = true)
            ) {
                return@withContext false to "Rejected invalid update artifact name: ${status.artifactFileName}"
            }

            val cacheUpdatesDir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val destApk = File(cacheUpdatesDir, status.artifactFileName)

            try {
                // 1. Check local single-device downloads/updates folder first (zero network)
                val localApk = File(resolveSystemHomeDir(), "downloads/updates/${status.artifactFileName}")
                if (localApk.exists() && localApk.isFile &&
                    (status.artifactSha256.isBlank() ||
                        com.reveila.aegin.updates.AeginUpdateVerifier.verifyArtifactChecksum(localApk, status.artifactSha256))
                ) {
                    localApk.copyTo(destApk, overwrite = true)
                } else {
                    if (status.artifactDownloadUrl.isBlank()) {
                        return@withContext false to "Update artifact download URL is missing."
                    }
                    val clusterSecret = getStorageItem("paired_cluster_secret")?.trim().orEmpty().ifBlank { null }
                    val artifact = com.reveila.aegin.updates.AeginUpdateArtifact(
                        platform = currentAndroidPlatformKey(),
                        fileName = status.artifactFileName,
                        sha256 = status.artifactSha256,
                        sizeBytes = status.artifactSizeBytes,
                        downloadUrl = status.artifactDownloadUrl
                    )
                    com.reveila.aegin.updates.AeginUpdateClient.downloadAndVerifyArtifact(
                        artifact = artifact,
                        destinationFile = destApk,
                        clusterToken = clusterSecret
                    )
                }

                // 2. On Android 8+, ensure "Install unknown apps" permission is granted for this direct build
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
                    val settingsIntent = Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${ctx.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(settingsIntent)
                    return@withContext false to "Verified update downloaded. Enable 'Allow from this source' in Android Settings, then tap Install Update again."
                }

                // 3. Hand verified APK to Android's native Package Installer via FileProvider
                val apkUri = androidx.core.content.FileProvider.getUriForFile(
                    ctx,
                    "${ctx.packageName}.fileprovider",
                    destApk
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(installIntent)
                true to "Launched Android installer for Aegin ${status.latestVersion}."
            } catch (e: Exception) {
                destApk.delete()
                false to "Update failed: ${e.message ?: "unable to verify or install APK"}"
            }
        }

    actual fun cancelActiveInference() {
        runCatching { LlamaJniBridge.cancelGeneration() }
        runCatching { com.reveila.ai.LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
        runCatching { com.reveila.tools.ToolActivityHub.clearInferenceStep() }
    }
}
