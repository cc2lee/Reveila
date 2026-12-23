package com.reveila.aegin.cluster

import com.reveila.aegin.updates.AeginUpdateVerifier
import com.reveila.aegin.updates.ClusterPatchRepository
import com.reveila.system.Reveila
import com.reveila.system.Subject
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight embedded HTTP cluster server + UDP LAN discovery responder for Aegin Desktop
 * operating as a solo-user Cluster Lead Node.
 *
 * Uses JDK's built-in [HttpServer] (zero extra dependencies) to expose:
 * - `GET /health`
 * - `POST /api/components/{componentName}/invoke` (authenticated via `X-Reveila-Cluster-Token`)
 *
 * Also responds to UDP broadcast `AEGIN_DISCOVER_LEAD` on port [LAN_DISCOVERY_PORT] so
 * Aegin Mobile automatically finds Desktop's current DHCP LAN IP without a static IP.
 */
class DesktopClusterHttpServer(
    private val engine: Reveila,
    private val subject: Subject,
    val patchRepository: ClusterPatchRepository = ClusterPatchRepository(
        File(System.getProperty("user.home"), ".reveila/aegin-home/updates")
    )
) {
    companion object {
        const val DEFAULT_HTTP_PORT = 8080
        const val LAN_DISCOVERY_PORT = 41920
        const val DISCOVERY_REQUEST_MAGIC = "AEGIN_DISCOVER_LEAD"
    }

    private var server: HttpServer? = null
    private var httpExecutor: ExecutorService? = null
    private var udpSocket: DatagramSocket? = null
    private var udpThread: Thread? = null
    private val running = AtomicBoolean(false)

    @Volatile
    var listeningPort: Int = DEFAULT_HTTP_PORT
        private set

    @Volatile
    var clusterSecret: String = ""
        private set

    fun isRunning(): Boolean = running.get()

    @Synchronized
    fun start(port: Int = DEFAULT_HTTP_PORT, secret: String = "") {
        if (running.get()) {
            this.clusterSecret = secret
            return
        }
        this.listeningPort = port
        this.clusterSecret = secret

        val httpServer = HttpServer.create(InetSocketAddress("0.0.0.0", port), 0)
        val exec = Executors.newFixedThreadPool(4) { r ->
            Thread(r, "aegin-desktop-cluster-http").apply { isDaemon = true }
        }
        httpServer.executor = exec

        httpServer.createContext("/health") { exchange ->
            handleHealth(exchange)
        }
        httpServer.createContext("/api/components/") { exchange ->
            handleComponentInvoke(exchange)
        }
        httpServer.createContext("/api/cluster/instructions/sync") { exchange ->
            handleInstructionSync(exchange)
        }
        httpServer.createContext("/api/channels/") { exchange ->
            handleChannelWebhook(exchange)
        }
        httpServer.createContext("/api/cluster/updates/manifest") { exchange ->
            handleUpdateManifest(exchange)
        }
        httpServer.createContext("/api/cluster/updates/files/") { exchange ->
            handleUpdateArtifactDownload(exchange)
        }
        httpServer.createContext("/api/cluster/plugins/catalog") { exchange ->
            handlePluginCatalog(exchange)
        }
        httpServer.createContext("/api/cluster/plugins/files/") { exchange ->
            handlePluginArtifactDownload(exchange)
        }
        httpServer.createContext("/api/cluster/downloads/manifest") { exchange ->
            handleDownloadsManifest(exchange)
        }
        httpServer.createContext("/api/cluster/downloads/") { exchange ->
            handleDownloadsFileRequest(exchange)
        }
        httpServer.createContext("/") { exchange ->
            handleStaticWebUi(exchange)
        }

        patchRepository.ensureInitialized()
        patchRepository.onManifestStaged = { manifest ->
            publishUpdateNotification(
                category = "updates",
                version = manifest.version
            )
        }
        httpServer.start()
        this.server = httpServer
        this.httpExecutor = exec
        running.set(true)

        startLanDiscoveryResponder()
    }

    /**
     * Broadcasts a lightweight push notification (`ClusterPulse` on `reveila_component_updates`)
     * to connected cluster workers whenever the Lead stages a new plugin, library, manifest, or update.
     */
    fun publishUpdateNotification(
        category: String,
        version: String,
        manifestSha256: String = ""
    ): Boolean {
        return runCatching {
            engine.getClusterService()?.notifyUpdateAvailable(category, version, manifestSha256) == true
        }.getOrDefault(false)
    }

    @Synchronized
    fun stop() {
        running.set(false)
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        udpSocket = null
        udpThread?.interrupt()
        udpThread = null

        try {
            server?.stop(0)
        } catch (_: Exception) {
        }
        server = null

        try {
            httpExecutor?.shutdownNow()
        } catch (_: Exception) {
        }
        httpExecutor = null
    }

    fun getLanUrls(): List<String> {
        val ips = PlatformSystem.getLocalIpAddresses()
            .filter { ip ->
                ip.isNotBlank() &&
                    ip != "127.0.0.1" &&
                    ip != "localhost" &&
                    ip != "::1" &&
                    !ip.contains(":")
            }
        return if (ips.isNotEmpty()) {
            ips.map { "http://$it:$listeningPort" }
        } else {
            listOf("http://127.0.0.1:$listeningPort")
        }
    }

    private fun handleHealth(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            val cluster = engine.getClusterService()
            val stagedManifest = patchRepository.getStagedManifest()
            val payload = linkedMapOf<String, Any?>(
                "status" to "UP",
                "role" to (cluster?.role?.name ?: "LEAD"),
                "nodeId" to (cluster?.nodeId ?: "aegin-desktop"),
                "computePower" to (cluster?.computePower?.name ?: "HIGH"),
                "port" to listeningPort,
                "patchServer" to true,
                "stagedUpdateVersion" to (stagedManifest?.version ?: "")
            )
            sendJson(exchange, 200, JsonUtil.toJsonString(payload))
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Internal error"))))
        }
    }

    private fun handleComponentInvoke(exchange: HttpExchange) {
        try {
            if (!"POST".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }

            // Verify shared cluster token when configured
            val expectedSecret = clusterSecret.trim()
            if (expectedSecret.isNotEmpty()) {
                val provided = exchange.requestHeaders.getFirst("X-Reveila-Cluster-Token")?.trim().orEmpty()
                if (provided != expectedSecret) {
                    sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                    return
                }
            }

            // Path: /api/components/{componentName}/invoke
            val path = exchange.requestURI.path ?: ""
            val trimmed = path.removePrefix("/api/components/").removeSuffix("/invoke").trim('/')
            if (trimmed.isEmpty() || trimmed.contains("/")) {
                sendJson(exchange, 400, """{"error":"Invalid component invoke path"}""")
                return
            }

            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = JsonUtil.parseJsonStringToMap(body)
            val methodName = (parsed["methodName"] ?: parsed["method"])?.toString()?.trim().orEmpty()
            if (methodName.isEmpty()) {
                sendJson(exchange, 400, """{"error":"Missing methodName in request payload"}""")
                return
            }
            val rawArgs = parsed["args"] as? List<*> ?: emptyList<Any?>()
            val argsArray = rawArgs.toTypedArray()
            val remoteIp = exchange.remoteAddress?.address?.hostAddress ?: "127.0.0.1"

            val result = engine.invoke(trimmed, methodName, argsArray, remoteIp, subject)
            val responseJson = when (result) {
                null -> "null"
                is String -> JsonUtil.toJsonString(result)
                else -> JsonUtil.toJsonString(result)
            }
            sendJson(exchange, 200, responseJson)
        } catch (e: Exception) {
            val errJson = JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Invocation failed")))
            sendJson(exchange, 500, errJson)
        }
    }

    private fun handleInstructionSync(exchange: HttpExchange) {
        try {
            if (!"POST".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }

            val expectedSecret = clusterSecret.trim()
            if (expectedSecret.isNotEmpty()) {
                val provided = exchange.requestHeaders.getFirst("X-Reveila-Cluster-Token")?.trim().orEmpty()
                if (provided != expectedSecret) {
                    sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                    return
                }
            }

            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = if (body.isBlank()) emptyMap() else JsonUtil.parseJsonStringToMap(body)
            val remoteIp = exchange.remoteAddress?.address?.hostAddress ?: "127.0.0.1"

            val result = engine.invoke(
                "AgentInstructionStore",
                "handleSyncRequest",
                arrayOf<Any?>(parsed),
                remoteIp,
                subject
            )
            sendJson(exchange, 200, JsonUtil.toJsonString(result))
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "Instruction sync failed"))))
        }
    }

    private fun handleChannelWebhook(exchange: HttpExchange) {
        try {
            // Path: /api/channels/{channel}/webhook
            val path = exchange.requestURI.path ?: ""
            val channel = path.removePrefix("/api/channels/").removeSuffix("/webhook").trim('/')
            if (channel.isEmpty() || channel.contains("/")) {
                sendJson(exchange, 400, """{"error":"Invalid channel webhook path"}""")
                return
            }
            val remoteIp = exchange.remoteAddress?.address?.hostAddress ?: "127.0.0.1"
            val queryParams = (exchange.requestURI.rawQuery ?: "")
                .split('&')
                .filter { it.isNotBlank() }
                .associate { pair ->
                    val idx = pair.indexOf('=')
                    if (idx >= 0) {
                        java.net.URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                            java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    } else {
                        java.net.URLDecoder.decode(pair, "UTF-8") to ""
                    }
                }

            if ("GET".equals(exchange.requestMethod, ignoreCase = true)) {
                val res = engine.invoke(
                    "InboundChannelGateway",
                    "verifyWebhookChallenge",
                    arrayOf<Any?>(channel, queryParams["hub.verify_token"], queryParams["hub.challenge"]),
                    remoteIp,
                    subject
                )
                val map = res as? Map<*, *>
                val ok = map?.get("ok") == true
                if (!ok) {
                    sendJson(exchange, 403, JsonUtil.toJsonString(mapOf("error" to (map?.get("error") ?: "Forbidden"))))
                } else {
                    val challenge = map?.get("challenge")?.toString().orEmpty().toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                    exchange.sendResponseHeaders(200, challenge.size.toLong())
                    exchange.responseBody.use { it.write(challenge) }
                }
                return
            }

            if (!"POST".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }

            val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = if (body.isBlank()) emptyMap() else JsonUtil.parseJsonStringToMap(body)
            val autoReply = queryParams["autoReply"]?.equals("true", ignoreCase = true) == true

            val result = engine.invoke(
                "InboundChannelGateway",
                "handleInboundWebhook",
                arrayOf<Any?>(channel, parsed, autoReply),
                remoteIp,
                subject
            )
            sendJson(exchange, 200, JsonUtil.toJsonString(result))
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "Channel webhook failed"))))
        }
    }

    private fun verifyClusterToken(exchange: HttpExchange): Boolean {
        val expectedSecret = clusterSecret.trim()
        if (expectedSecret.isEmpty()) return true
        val provided = exchange.requestHeaders.getFirst("X-Reveila-Cluster-Token")?.trim().orEmpty()
        return provided == expectedSecret
    }

    private fun handleUpdateManifest(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            if (!verifyClusterToken(exchange)) {
                sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                return
            }
            val hostHeader = exchange.requestHeaders.getFirst("Host")?.trim().orEmpty()
            val leadBaseUrl = if (hostHeader.isNotBlank()) {
                "http://$hostHeader"
            } else {
                getLanUrls().firstOrNull() ?: "http://127.0.0.1:$listeningPort"
            }
            val manifest = patchRepository.getManifestForLanClients(leadBaseUrl)
            if (manifest == null) {
                sendJson(exchange, 404, """{"error":"No staged update manifest on this Cluster Lead."}""")
                return
            }
            exchange.responseHeaders.set("X-Reveila-Patch-Server", "cluster-lead")
            sendJson(exchange, 200, AeginUpdateVerifier.encodeManifest(manifest))
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Failed to read update manifest"))))
        }
    }

    private fun handleUpdateArtifactDownload(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            if (!verifyClusterToken(exchange)) {
                sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                return
            }
            val rawPath = exchange.requestURI.rawPath ?: exchange.requestURI.path ?: ""
            val fileName = rawPath.removePrefix("/api/cluster/updates/files/").trim()
            if (!AeginUpdateVerifier.isSafeArtifactFileName(fileName)) {
                sendJson(exchange, 400, """{"error":"Invalid artifact file name"}""")
                return
            }
            val file = patchRepository.resolveSafeArtifactFile(fileName)
            if (file == null || !file.exists() || !file.isFile) {
                sendJson(exchange, 404, """{"error":"Artifact not found"}""")
                return
            }
            val sha256 = AeginUpdateVerifier.computeFileSha256(file)
            exchange.responseHeaders.set("Content-Type", "application/octet-stream")
            exchange.responseHeaders.set("Content-Disposition", "attachment; filename=\"$fileName\"")
            exchange.responseHeaders.set("X-Reveila-SHA256", sha256)
            exchange.sendResponseHeaders(200, file.length())
            exchange.responseBody.use { out ->
                file.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Artifact download failed"))))
        }
    }

    /**
     * Serves `<systemHome>/models/manifest.json` so paired cluster edge nodes (tablets/phones)
     * resolve model/voice/runtime metadata directly from their own Cluster Lead Node instead
     * of external third-party hosts.
     */
    private fun handleDownloadsManifest(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            if (!verifyClusterToken(exchange)) {
                sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                return
            }
            val homeDir = resolveSystemHomeDir()
            val downloadsOverride = File(homeDir, "downloads/manifest.json")
            val manifestFile = if (downloadsOverride.exists() && downloadsOverride.isFile) {
                downloadsOverride
            } else {
                File(homeDir, "models/manifest.json")
            }
            if (!manifestFile.exists() || !manifestFile.isFile) {
                sendJson(exchange, 404, """{"error":"Model manifest not staged on Cluster Lead"}""")
                return
            }
            exchange.responseHeaders.set("X-Reveila-Download-Server", "cluster-lead")
            sendJson(exchange, 200, manifestFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Failed to read manifest"))))
        }
    }

    /**
     * Serves downloadable artifacts housed on the Cluster Lead Node under the unified path:
     *   GET /api/cluster/downloads/{subPath}/{fileName}
     * (Also accepts `/api/cluster/downloads/files/{subPath}/{fileName}` for compatibility.)
     * Supported subPaths: `llms`, `whisper`, `runtimes`, `plugins`, `libs` (plus any subPath mapped
     * in `<systemHome>/models/manifest.json#downloadPaths`).
     * Searches `<systemHome>/downloads/{subPath}` first, then canonical staging directories.
     */
    private fun handleDownloadsFileRequest(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            if (!verifyClusterToken(exchange)) {
                sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                return
            }
            val rawPath = exchange.requestURI.rawPath ?: exchange.requestURI.path ?: ""
            val rel = rawPath
                .removePrefix("/api/cluster/downloads/files/")
                .removePrefix("/api/cluster/downloads/")
                .trim()
                .trimStart('/')
            val slashIdx = rel.indexOf('/')
            if (slashIdx <= 0 || slashIdx == rel.lastIndex) {
                sendJson(exchange, 400, """{"error":"Expected /api/cluster/downloads/{subPath}/{fileName}"}""")
                return
            }
            val subPath = rel.substring(0, slashIdx).lowercase()
            val filePath = rel.substring(slashIdx + 1)
            if (subPath.contains("..") || subPath.contains('\\') || filePath.contains("..") || filePath.contains('\\')) {
                sendJson(exchange, 400, """{"error":"Invalid subPath or file path"}""")
                return
            }
            val fileName = filePath.substringAfterLast('/')
            if (!AeginUpdateVerifier.isSafeArtifactFileName(fileName)) {
                sendJson(exchange, 400, """{"error":"Invalid file name"}""")
                return
            }

            val homeDir = resolveSystemHomeDir()
            val manifestFile = File(homeDir, "downloads/manifest.json").takeIf { it.exists() }
                ?: File(homeDir, "models/manifest.json")
            val manifest = if (manifestFile.exists()) {
                runCatching { com.reveila.aegin.bridge.AeginBridge.parseModelManifest(manifestFile.readText(Charsets.UTF_8)) }.getOrNull()
            } else null
            val allowedSubPaths = buildSet {
                addAll(setOf("llms", "whisper", "runtimes", "plugins", "libs", "updates"))
                manifest?.downloadPaths?.values?.forEach { add(it.trim().trim('/').lowercase()) }
            }
            if (subPath !in allowedSubPaths) {
                sendJson(exchange, 400, """{"error":"Unsupported download subPath '$subPath'"}""")
                return
            }

            // Delegate /api/cluster/downloads/updates/manifest.json to handleUpdateManifest so artifact
            // downloadUrls are rewritten to this Cluster Lead's LAN address while preserving Ed25519 signatures.
            if (subPath == "updates" && filePath.equals("manifest.json", ignoreCase = true)) {
                handleUpdateManifest(exchange)
                return
            }

            // Dynamic plugin catalog synthesis if /api/cluster/downloads/plugins/catalog.json is requested
            // and no static file is staged yet.
            if (subPath == "plugins" && filePath.equals("catalog.json", ignoreCase = true)) {
                val stagedCatalog = File(homeDir, "downloads/plugins/catalog.json")
                if (!stagedCatalog.exists()) {
                    handlePluginCatalog(exchange)
                    return
                }
            }

            val searchDirs = buildList {
                add(File(homeDir, "downloads/$subPath"))
                if (subPath == "llms") add(File(homeDir, "models"))
                if (subPath == "whisper") add(File(homeDir, "models/whisper"))
                if (subPath == "runtimes") add(File(homeDir, "bin"))
                if (subPath == "plugins") add(File(homeDir, "plugins"))
                if (subPath == "libs") add(File(homeDir, "libs"))
                if (subPath == "updates") add(patchRepository.updatesDir)
            }
            val file = searchDirs.asSequence()
                .mapNotNull { dir ->
                    if (!dir.exists() || !dir.isDirectory) return@mapNotNull null
                    val canonDir = dir.canonicalFile
                    val cand = File(canonDir, filePath).canonicalFile
                    if (cand.path.startsWith(canonDir.path) && cand.exists() && cand.isFile) cand else null
                }
                .firstOrNull()

            if (file == null) {
                sendJson(exchange, 404, """{"error":"Downloadable '$subPath/$filePath' not found on Cluster Lead"}""")
                return
            }
            val sha256 = AeginUpdateVerifier.computeFileSha256(file)
            exchange.responseHeaders.set("Content-Type", "application/octet-stream")
            exchange.responseHeaders.set("Content-Disposition", "attachment; filename=\"$fileName\"")
            exchange.responseHeaders.set("X-Reveila-SHA256", sha256)
            exchange.responseHeaders.set("X-Reveila-Download-Server", "cluster-lead")
            exchange.sendResponseHeaders(200, file.length())
            exchange.responseBody.use { out ->
                file.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Download failed"))))
        }
    }

    private fun handleStaticWebUi(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            val webUiRoot = File(patchRepository.updatesDir.parentFile, "web-ui")
            if (!webUiRoot.exists() || !webUiRoot.isDirectory) {
                sendJson(
                    exchange,
                    200,
                    """{"service":"Aegin Cluster Lead","webUiStaged":false,"hint":"Place Aegin WasmJS build files in web-ui/ to serve the browser UI."}"""
                )
                return
            }
            val rawPath = (exchange.requestURI.path ?: "/").trimStart('/')
            val relPath = if (rawPath.isBlank()) "index.html" else rawPath
            if (relPath.contains("..") || relPath.contains('\\')) {
                sendJson(exchange, 400, """{"error":"Invalid path"}""")
                return
            }
            val rootCanonical = webUiRoot.canonicalFile
            var target = File(rootCanonical, relPath).canonicalFile
            if (!target.path.startsWith(rootCanonical.path)) {
                sendJson(exchange, 403, """{"error":"Forbidden"}""")
                return
            }
            if (!target.exists() || target.isDirectory) {
                target = File(rootCanonical, "index.html")
            }
            if (!target.exists() || !target.isFile) {
                sendJson(exchange, 404, """{"error":"Not found"}""")
                return
            }
            val contentType = when (target.extension.lowercase()) {
                "html" -> "text/html; charset=utf-8"
                "js", "mjs" -> "application/javascript; charset=utf-8"
                "wasm" -> "application/wasm"
                "css" -> "text/css; charset=utf-8"
                "json" -> "application/json; charset=utf-8"
                "png" -> "image/png"
                "svg" -> "image/svg+xml"
                "ico" -> "image/x-icon"
                else -> "application/octet-stream"
            }
            exchange.responseHeaders.set("Content-Type", contentType)
            exchange.sendResponseHeaders(200, target.length())
            exchange.responseBody.use { out ->
                target.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
            }
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Web UI error"))))
        }
    }

    private fun handlePluginCatalog(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            if (!verifyClusterToken(exchange)) {
                sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                return
            }
            val sysHome = resolveSystemHomeDir()
            val stagedCatalog = File(sysHome, "downloads/plugins/catalog.json")
            if (stagedCatalog.exists() && stagedCatalog.isFile) {
                sendJson(exchange, 200, stagedCatalog.readText(Charsets.UTF_8))
                return
            }
            val plugins = engine.listInstalledPlugins().map { rec ->
                linkedMapOf<String, Any?>(
                    "pluginId" to rec.pluginId,
                    "displayName" to rec.pluginId,
                    "version" to rec.version,
                    "sha256" to rec.sha256,
                    "jarName" to rec.jarName
                )
            }
            sendJson(exchange, 200, JsonUtil.toJsonString(mapOf("plugins" to plugins)))
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Plugin catalog error"))))
        }
    }

    private fun handlePluginArtifactDownload(exchange: HttpExchange) {
        try {
            if (!"GET".equals(exchange.requestMethod, ignoreCase = true)) {
                sendJson(exchange, 405, """{"error":"Method not allowed"}""")
                return
            }
            if (!verifyClusterToken(exchange)) {
                sendJson(exchange, 403, """{"error":"Forbidden: invalid cluster token"}""")
                return
            }
            val relPath = exchange.requestURI.path
                .removePrefix("/api/cluster/plugins/files/")
                .trimStart('/')
            val parts = relPath.split("/").filter { it.isNotBlank() }
            if (parts.size != 2 || parts.any { it == "." || it == ".." || it.contains("..") }) {
                sendJson(exchange, 400, """{"error":"Invalid plugin artifact path"}""")
                return
            }
            val (pluginId, fileName) = parts
            val sysHome = resolveSystemHomeDir()
            val candidates = listOf(
                File(sysHome, "downloads/plugins/$pluginId/$fileName"),
                File(sysHome, "plugins/$pluginId/$fileName"),
                File(sysHome, "configs/plugins/$fileName")
            )
            val target = candidates.firstOrNull { it.exists() && it.isFile }
            if (target == null) {
                sendJson(exchange, 404, """{"error":"Plugin artifact not found"}""")
                return
            }
            val contentType = if (fileName.endsWith(".json", ignoreCase = true)) {
                "application/json; charset=utf-8"
            } else {
                "application/java-archive"
            }
            exchange.responseHeaders.set("Content-Type", contentType)
            exchange.sendResponseHeaders(200, target.length())
            exchange.responseBody.use { out ->
                target.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
            }
        } catch (e: Exception) {
            sendJson(exchange, 500, JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Plugin artifact download error"))))
        }
    }

    private fun resolveSystemHomeDir(): File {
        val fromCtx = engine.systemContext?.properties?.getProperty("system.home")?.takeIf { it.isNotBlank() }
        return if (fromCtx != null) {
            File(fromCtx)
        } else {
            File(System.getProperty("user.home"), ".reveila/aegin-home")
        }
    }

    private fun startLanDiscoveryResponder() {
        val thread = Thread({
            try {
                val socket = DatagramSocket(LAN_DISCOVERY_PORT).apply {
                    broadcast = true
                    reuseAddress = true
                }
                udpSocket = socket
                val buf = ByteArray(1024)
                while (running.get() && !socket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        if (msg.startsWith(DISCOVERY_REQUEST_MAGIC)) {
                            val cluster = engine.getClusterService()
                            val replyMap = linkedMapOf(
                                "leaderId" to (cluster?.nodeId ?: "aegin-desktop"),
                                "lanUrls" to getLanUrls(),
                                "port" to listeningPort,
                                "computePower" to (cluster?.computePower?.name ?: "HIGH")
                            )
                            val replyBytes = JsonUtil.toJsonString(replyMap).toByteArray(Charsets.UTF_8)
                            val replyPacket = DatagramPacket(
                                replyBytes,
                                replyBytes.size,
                                packet.address,
                                packet.port
                            )
                            socket.send(replyPacket)
                        }
                    } catch (_: Exception) {
                        if (!running.get()) break
                    }
                }
            } catch (_: Exception) {
                // Port already in use or UDP unavailable; HTTP server continues functioning normally
            }
        }, "aegin-desktop-lan-discovery").apply { isDaemon = true }
        udpThread = thread
        thread.start()
    }

    private fun sendJson(exchange: HttpExchange, statusCode: Int, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
