package com.reveila.aegin.model

import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import com.reveila.util.json.JsonUtil

/**
 * Manages a local `llama-server` subprocess on Desktop (Windows, macOS, Linux) so downloaded
 * `.gguf` models run smoothly over loopback HTTP (`127.0.0.1:<port>`) with full GBNF grammar support.
 */
class DesktopLlamaServerManager(
    val host: String = "127.0.0.1",
    val port: Int = 8888
) {
    private val lock = Any()
    private val logExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aegin-desktop-llama-log").apply { isDaemon = true }
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var activeModelPath: String? = null

    init {
        try {
            Runtime.getRuntime().addShutdownHook(Thread {
                stop()
            })
        } catch (_: Exception) {
        }
    }

    val healthUrl: String
        get() = "http://$host:$port/health"

    val completionUrl: String
        get() = "http://$host:$port/completion"

    fun getLoadedModelPath(): String? = activeModelPath

    /**
     * Locates a `llama-server` executable in explicit overrides, `<systemHome>/bin`,
     * working directory, or system `PATH`.
     */
    fun findExecutable(systemHome: File): File? {
        val isWindows = (System.getProperty("os.name") ?: "").contains("win", ignoreCase = true)
        val names = if (isWindows) listOf("llama-server.exe", "llama-server") else listOf("llama-server")

        val explicit = (System.getProperty("reveila.llama.server.bin")
            ?: System.getenv("REVEILA_LLAMA_SERVER_BIN"))?.trim().orEmpty()
        if (explicit.isNotEmpty()) {
            val f = File(explicit)
            if (f.isFile && (isWindows || f.canExecute())) return f
        }

        val searchDirs = buildList {
            add(File(systemHome, "bin"))
            add(File(systemHome, "libs"))
            val cwd = File(System.getProperty("user.dir") ?: ".")
            add(File(cwd, "system-home/standard/bin"))
            add(File(cwd, "bin"))
            val envPath = System.getenv("PATH").orEmpty()
            val sep = File.pathSeparator
            envPath.split(sep).filter { it.isNotBlank() }.forEach { add(File(it)) }
        }

        for (dir in searchDirs) {
            for (name in names) {
                val candidate = File(dir, name)
                if (candidate.isFile && (isWindows || candidate.canExecute())) {
                    return candidate
                }
            }
        }
        return null
    }

    /**
     * Returns true if a local `llama-server` is already healthy on the loopback port
     * OR a `llama-server` executable is installed and ready to launch.
     */
    fun isRuntimeAvailable(systemHome: File): Boolean {
        return isServerHealthy() || findExecutable(systemHome) != null
    }

    fun isServerHealthy(timeoutMs: Int = 1500): Boolean {
        return try {
            val conn = (URI(healthUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
            }
            try {
                conn.responseCode in 200..299
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Starts or reloads `llama-server` with [modelFile] if a `llama-server` executable is available.
     * Returns `true` when the server responds healthy on [healthUrl].
     */
    fun startOrReload(
        systemHome: File,
        modelFile: File,
        contextSize: Int = 4096,
        startupTimeoutMs: Long = 60_000L,
        forceReload: Boolean = false
    ): Boolean {
        if (!modelFile.isFile || !ResumableModelDownloader.hasValidGgufHeader(modelFile)) {
            return false
        }
        synchronized(lock) {
            val currentProc = process
            if (!forceReload && currentProc != null && currentProc.isAlive &&
                activeModelPath.equals(modelFile.absolutePath, ignoreCase = true) &&
                isServerHealthy()
            ) {
                return true
            }
            if (!forceReload && currentProc == null && isServerHealthy()) {
                // Reuse an already-healthy llama-server on host:port instead of spawning a duplicate process
                activeModelPath = modelFile.absolutePath
                return true
            }

            val exe = findExecutable(systemHome)
            if (exe == null) {
                // External user-managed llama-server might already be running on host:port
                if (isServerHealthy()) {
                    activeModelPath = modelFile.absolutePath
                    return true
                }
                return false
            }

            stopLocked()

            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
            val isLargeModel = modelFile.length() > 15L * 1024L * 1024L * 1024L
            val effectiveTimeoutMs = if (isLargeModel) maxOf(startupTimeoutMs, 180_000L) else startupTimeoutMs
            val wantsLazyMode = modelFile.name.contains("qwen4", ignoreCase = true)

            val baseCmd = listOf(
                exe.absolutePath,
                "-m", modelFile.absolutePath,
                "--host", host,
                "--port", port.toString(),
                "-c", contextSize.toString(),
                "--parallel", "1",
                "-t", threads.toString()
            )

            fun launchAndAwait(cmd: List<String>, timeoutMs: Long): Boolean {
                return try {
                    val proc = ProcessBuilder(cmd)
                        .directory(exe.parentFile)
                        .redirectErrorStream(true)
                        .start()
                    process = proc
                    activeModelPath = modelFile.absolutePath

                    logExecutor.execute {
                        try {
                            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                                while (reader.readLine() != null) {
                                    // Drain stdout/stderr so subprocess never blocks on a full pipe
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }

                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        if (!proc.isAlive) {
                            activeModelPath = null
                            return false
                        }
                        if (isServerHealthy(timeoutMs = 1000)) {
                            return true
                        }
                        try {
                            Thread.sleep(300)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                    }
                    isServerHealthy()
                } catch (_: Exception) {
                    stopLocked()
                    false
                }
            }

            if (wantsLazyMode) {
                val startedWithLazy = launchAndAwait(baseCmd + listOf("--lazy-mode", "auto"), effectiveTimeoutMs)
                if (startedWithLazy) return true
                // Older llama-server builds may not recognize --lazy-mode; retry with standard flags.
                stopLocked()
            }
            return launchAndAwait(baseCmd, effectiveTimeoutMs)
        }
    }

    fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    /**
     * Downloads and extracts the official prebuilt `llama-server` binary (plus companion shared libraries)
     * from `ggml-org/llama.cpp` GitHub Releases into `<systemHome>/bin`.
     */
    fun installRuntime(systemHome: File, forceReinstall: Boolean = false): Pair<Boolean, String> {
        if (!forceReinstall && findExecutable(systemHome) != null) {
            return true to "Local AI runtime (llama-server) is already installed."
        }
        if (forceReinstall) {
            stop()
        }
        val osName = (System.getProperty("os.name") ?: "").lowercase()
        val arch = (System.getProperty("os.arch") ?: "").lowercase()
        val isWin = osName.contains("win")
        val isMac = osName.contains("mac")
        val isArm = arch.contains("aarch64") || arch.contains("arm64")

        val assetMatchers: List<List<String>> = when {
            isWin && isArm -> listOf(
                listOf("win", "cpu", "arm64", ".zip"),
                listOf("win", "arm64", ".zip")
            )
            isWin -> listOf(
                listOf("win", "cpu", "x64", ".zip"),
                listOf("win", "vulkan", "x64", ".zip"),
                listOf("win", "x64", ".zip")
            )
            isMac && isArm -> listOf(
                listOf("macos", "arm64", ".tar.gz"),
                listOf("macos", "arm64", ".zip")
            )
            isMac -> listOf(
                listOf("macos", "x64", ".tar.gz"),
                listOf("macos", "x64", ".zip")
            )
            isArm -> listOf(
                listOf("ubuntu", "arm64", ".tar.gz"),
                listOf("linux", "arm64", ".tar.gz"),
                listOf("ubuntu", "arm64", ".zip")
            )
            else -> listOf(
                listOf("ubuntu", "x64", ".tar.gz"),
                listOf("linux", "x64", ".tar.gz"),
                listOf("ubuntu", "x64", ".zip"),
                listOf("linux", "x64", ".zip")
            )
        }

        val binDir = File(systemHome, "bin").apply { mkdirs() }
        val platformKey = when {
            isWin && isArm -> "windows-arm64"
            isWin -> "windows-x64"
            isMac && isArm -> "macos-arm64"
            isMac -> "macos-x64"
            isArm -> "linux-arm64"
            else -> "linux-x64"
        }

        // 1. Read manifest (supports <systemHome>/downloads/manifest.json override -> <systemHome>/models/manifest.json)
        val manifestFile = File(systemHome, "downloads/manifest.json").takeIf { it.exists() }
            ?: File(systemHome, "models/manifest.json")
        val manifestRaw = try {
            if (manifestFile.exists()) manifestFile.readText(Charsets.UTF_8)
            else DesktopLlamaServerManager::class.java.classLoader
                ?.getResourceAsStream("reveila/models/manifest.json")
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
        } catch (_: Exception) {
            "{}"
        }
        val manifest = com.reveila.aegin.bridge.AeginBridge.parseModelManifest(manifestRaw)
        val runtimeCfg = com.reveila.aegin.bridge.AeginBridge.resolveRuntimeEntry(manifest, "llama-server")
        val runtimesSubPath = com.reveila.aegin.bridge.AeginBridge.resolveDownloadSubPath(manifest, "runtimes")

        // 2. Single-device local downloads folder check (<systemHome>/downloads/<runtimesSubPath>) — zero network!
        val localRuntimesDir = File(systemHome, "downloads/$runtimesSubPath")
        if (localRuntimesDir.exists() && localRuntimesDir.isDirectory) {
            val localArchive = localRuntimesDir.listFiles()?.firstOrNull { f ->
                f.isFile && assetMatchers.any { tokens -> tokens.all { tok -> f.name.lowercase().contains(tok) } }
            }
            if (localArchive != null) {
                return try {
                    val isTarGz = localArchive.name.lowercase().endsWith(".tar.gz") || localArchive.name.lowercase().endsWith(".tgz")
                    if (isTarGz) extractTarGz(localArchive, binDir) else extractZip(localArchive, binDir)
                    val exe = findExecutable(systemHome)
                        ?: return false to "Local runtime archive ${localArchive.name} did not contain llama-server."
                    exe.setExecutable(true, false)
                    true to "Installed local AI runtime from ${localArchive.name} into ${binDir.absolutePath}."
                } catch (e: Exception) {
                    false to "Failed to extract local runtime archive ${localArchive.name}: ${e.message}"
                }
            }
        }

        val configuredDirectUrl = runtimeCfg?.directUrls?.get(platformKey)?.trim().orEmpty()
        val configuredReleasesApi = runtimeCfg?.releasesApiUrl?.trim().orEmpty()

        var tempArchive: File? = null

        return try {
            var chosenUrl: String? = configuredDirectUrl.ifBlank { null }
            var chosenName = chosenUrl?.substringAfterLast('/')?.substringBefore('?').orEmpty()

            if (chosenUrl == null) {
                if (configuredReleasesApi.isBlank()) {
                    return false to "No llama-server download URL configured in models/manifest.json (runtimes.llama-server) and no local archive found in downloads/runtimes/."
                }
                val apiConn = URI.create(configuredReleasesApi)
                    .toURL().openConnection() as HttpURLConnection
                apiConn.requestMethod = "GET"
                apiConn.connectTimeout = 10_000
                apiConn.readTimeout = 20_000
                apiConn.setRequestProperty("Accept", "application/vnd.github+json")
                apiConn.setRequestProperty("User-Agent", "Aegin-Desktop")
                val apiCode = apiConn.responseCode
                if (apiCode !in 200..299) {
                    return false to "Could not reach configured runtime releases endpoint (HTTP $apiCode)."
                }
                val releasesJson = apiConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                apiConn.disconnect()

                val releases = JsonUtil.parseJsonStringToList(releasesJson)
                val excludedTokens = listOf(
                    "cudart", "cuda", "sycl", "hip", "rocm", "openvino", "opencl", "s390x", "zdnn", "snapdragon"
                )
                releaseLoop@ for (release in releases) {
                    if (release["draft"] == true) continue
                    val assets = (release["assets"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
                    if (assets.isEmpty()) continue
                    for (tokens in assetMatchers) {
                        val match = assets.firstOrNull { asset ->
                            val name = asset["name"]?.toString()?.lowercase().orEmpty()
                            tokens.all { tok -> name.contains(tok) } &&
                                excludedTokens.none { ex -> !tokens.contains(ex) && name.contains(ex) } &&
                                (tokens.contains("vulkan") || !name.contains("vulkan"))
                        }
                        val url = match?.get("browser_download_url")?.toString()?.trim()
                        if (!url.isNullOrBlank()) {
                            chosenUrl = url
                            chosenName = match["name"]?.toString().orEmpty()
                            break@releaseLoop
                        }
                    }
                }
            }
            if (chosenUrl == null) {
                return false to "No prebuilt llama-server archive found for this OS/architecture ($osName / $arch)."
            }

            val isTarGz = chosenName.lowercase().endsWith(".tar.gz") || chosenName.lowercase().endsWith(".tgz")
            tempArchive = File(
                systemHome,
                if (isTarGz) "temp/llama-server-download.tar.gz" else "temp/llama-server-download.zip"
            ).apply {
                parentFile?.mkdirs()
                if (exists()) delete()
            }

            val dlConn = URI.create(chosenUrl).toURL().openConnection() as HttpURLConnection
            dlConn.requestMethod = "GET"
            dlConn.instanceFollowRedirects = true
            dlConn.connectTimeout = 15_000
            dlConn.readTimeout = 120_000
            dlConn.setRequestProperty("User-Agent", "Aegin-Desktop")
            val dlCode = dlConn.responseCode
            if (dlCode !in 200..299) {
                dlConn.disconnect()
                return false to "Download failed for $chosenName (HTTP $dlCode)."
            }
            dlConn.inputStream.use { input ->
                FileOutputStream(tempArchive).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
            dlConn.disconnect()

            val extractedServer = if (isTarGz) {
                extractTarGz(tempArchive, binDir)
            } else {
                extractZip(tempArchive, binDir)
            }
            tempArchive.delete()

            if (!extractedServer || findExecutable(systemHome) == null) {
                return false to "Archive '$chosenName' did not contain a runnable llama-server binary."
            }
            true to "Installed local AI runtime ($chosenName) successfully. You can now download an offline model."
        } catch (e: Exception) {
            tempArchive?.delete()
            false to "Failed to install local AI runtime: ${e.message ?: "unknown error"}"
        }
    }

    private fun extractZip(archive: File, binDir: File): Boolean {
        var extractedServer = false
        ZipInputStream(archive.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val baseName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                    val lower = baseName.lowercase()
                    val isServerBin = lower == "llama-server.exe" || lower == "llama-server"
                    val isSharedLib = lower.endsWith(".dll") || lower.endsWith(".dylib") ||
                        lower.endsWith(".so") || lower.contains(".so.")
                    if (isServerBin || isSharedLib) {
                        val outFile = File(binDir, baseName)
                        FileOutputStream(outFile).use { fos ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val n = zis.read(buf)
                                if (n < 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                        if (isServerBin) {
                            outFile.setExecutable(true, false)
                            extractedServer = true
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        return extractedServer
    }

    private fun extractTarGz(archive: File, binDir: File): Boolean {
        var extractedServer = false
        GZIPInputStream(archive.inputStream().buffered()).use { gzis ->
            val header = ByteArray(512)
            val buf = ByteArray(16 * 1024)
            while (true) {
                if (!readFully(gzis, header, 512)) break
                if (header.all { it == 0.toByte() }) break

                val name = readNullTerminatedAscii(header, 0, 100)
                val sizeStr = readNullTerminatedAscii(header, 124, 12).trim()
                val size = sizeStr.toLongOrNull(8) ?: 0L
                val typeFlag = header[156].toInt().toChar()
                val isRegularFile = typeFlag == '0' || typeFlag == '\u0000'

                val baseName = name.substringAfterLast('/').substringAfterLast('\\')
                val lower = baseName.lowercase()
                val isServerBin = isRegularFile && (lower == "llama-server.exe" || lower == "llama-server")
                val isSharedLib = isRegularFile && (lower.endsWith(".dll") || lower.endsWith(".dylib") ||
                    lower.endsWith(".so") || lower.contains(".so."))

                if (isServerBin || isSharedLib) {
                    val outFile = File(binDir, baseName)
                    FileOutputStream(outFile).use { fos ->
                        var remaining = size
                        while (remaining > 0L) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = gzis.read(buf, 0, toRead)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    if (isServerBin) {
                        outFile.setExecutable(true, false)
                        extractedServer = true
                    }
                } else if (size > 0L) {
                    skipFully(gzis, size)
                }

                val padding = ((512L - (size % 512L)) % 512L)
                if (padding > 0L) {
                    skipFully(gzis, padding)
                }
            }
        }
        return extractedServer
    }

    private fun readFully(input: java.io.InputStream, dest: ByteArray, length: Int): Boolean {
        var offset = 0
        while (offset < length) {
            val n = input.read(dest, offset, length - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun skipFully(input: java.io.InputStream, bytes: Long) {
        var remaining = bytes
        val sink = ByteArray(8192)
        while (remaining > 0L) {
            val toRead = minOf(sink.size.toLong(), remaining).toInt()
            val n = input.read(sink, 0, toRead)
            if (n < 0) break
            remaining -= n
        }
    }

    private fun readNullTerminatedAscii(bytes: ByteArray, offset: Int, maxLen: Int): String {
        var end = offset
        val limit = minOf(bytes.size, offset + maxLen)
        while (end < limit && bytes[end] != 0.toByte()) {
            end++
        }
        return String(bytes, offset, end - offset, Charsets.UTF_8)
    }

    private fun stopLocked() {
        val p = process
        process = null
        activeModelPath = null
        if (p != null) {
            try {
                p.destroy()
                if (!p.waitFor(2, TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                }
            } catch (_: Exception) {
                try {
                    p.destroyForcibly()
                } catch (_: Exception) {
                }
            }
        }
    }
}
