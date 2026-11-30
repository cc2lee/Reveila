package com.reveila.tools.browser

import com.reveila.util.json.JsonUtil
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM headless Chromium driver speaking Chrome DevTools Protocol (CDP) over
 * Java's built-in [HttpClient] + [WebSocket] — zero external browser-driver SDKs required.
 *
 * Ideal for:
 * 1. Headless Reveila servers (Linux/Docker/macOS/Windows without a GUI display server).
 * 2. Instant zero-wait live JS fallback on Desktop while KCEF finishes its first-launch download.
 */
class HeadlessChromiumDriver(
    private val executablePath: String,
    private val userDataDir: File? = null
) : LiveBrowserDriver, AutoCloseable {

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    private val msgIdGen = AtomicInteger(0)
    private val pendingResponses = ConcurrentHashMap<Int, CompletableFuture<Map<String, Any?>>>()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var debugPort: Int = -1

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var lastSnapshot: LiveBrowserDomSnapshot? = null

    @Volatile
    var lastScreenshotPng: ByteArray? = null
        private set

    @Volatile
    var onScreenshotUpdated: ((ByteArray) -> Unit)? = null

    private val visibleTakeoverActive = AtomicBoolean(false)
    private val intentionalCloseForReturn = AtomicBoolean(false)

    @Volatile
    private var closed = false

    private val textBuffer = StringBuilder()

    override fun isAvailable(): Boolean = !closed && File(executablePath).exists()

    fun isVisibleTakeoverActive(): Boolean = visibleTakeoverActive.get() && process?.isAlive == true

    fun browserDisplayName(): String {
        val lower = executablePath.lowercase()
        return when {
            lower.contains("msedge") || lower.contains("microsoft edge") -> "Microsoft Edge"
            lower.contains("chrome") && !lower.contains("chromium") -> "Google Chrome"
            else -> "Chromium"
        }
    }

    @Synchronized
    private fun stopCurrentBrowserGracefully() {
        val ws = webSocket
        val proc = process
        if (ws != null) {
            runCatching {
                val id = msgIdGen.incrementAndGet()
                ws.sendText("""{"id":$id,"method":"Browser.close","params":{}}""", true).get(1, TimeUnit.SECONDS)
            }
            runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "handoff") }
        }
        webSocket = null
        if (proc != null && proc.isAlive) {
            runCatching { proc.waitFor(2500, TimeUnit.MILLISECONDS) }
            if (proc.isAlive) {
                runCatching { proc.destroyForcibly() }
                runCatching { proc.waitFor(1000, TimeUnit.MILLISECONDS) }
            }
        }
        process = null
        debugPort = -1
        failAllPending(IllegalStateException("Browser process handed off"))
    }

    /**
     * Hands off from headless mode to a real, visible Chrome/Edge window sharing the exact same
     * `--user-data-dir` profile. When the user closes the browser window, [onUserClosedWindow]
     * fires automatically so Aegin can return control to the AI with all updated cookies/sessions.
     */
    @Synchronized
    fun openVisibleForUserTakeover(
        url: String,
        onUserClosedWindow: (lastUrl: String, lastCookies: String, lastHtml: String) -> Unit
    ): Boolean {
        if (!isAvailable()) return false
        val targetUrl = url.trim().ifBlank { lastSnapshot?.url.orEmpty().ifBlank { "about:blank" } }

        // If already open in visible mode, just navigate/focus the existing visible window
        if (visibleTakeoverActive.get() && process?.isAlive == true) {
            if (targetUrl.startsWith("http", ignoreCase = true)) {
                runCatching { sendCdp("Page.navigate", mapOf("url" to targetUrl), timeoutMs = 8_000L) }
                runCatching { sendCdp("Page.bringToFront", emptyMap(), timeoutMs = 3_000L) }
            }
            return true
        }

        // Flush cookies and release profile lock from headless instance before launching visible window
        stopCurrentBrowserGracefully()
        intentionalCloseForReturn.set(false)

        val port = findFreePort()
        val args = mutableListOf(
            executablePath,
            "--remote-debugging-port=$port",
            "--remote-allow-origins=*",
            "--no-first-run",
            "--no-default-browser-check",
            "--window-size=1220,860",
            targetUrl
        )
        if (userDataDir != null) {
            userDataDir.mkdirs()
            args.add("--user-data-dir=${userDataDir.absolutePath}")
        }

        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        process = proc
        debugPort = port
        visibleTakeoverActive.set(true)

        Thread({
            runCatching { proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { } } }
        }, "reveila-visible-chromium-io").apply { isDaemon = true }.start()

        // Connect CDP to the visible window so we can read live URL/cookies/HTML if user clicks Return Control
        Thread({
            runCatching {
                val wsUrl = waitForPageWebSocketUrl(port)
                if (wsUrl != null && proc.isAlive) {
                    connectWebSocketTo(wsUrl)
                }
            }
        }, "reveila-visible-chromium-cdp").apply { isDaemon = true }.start()

        // Watch for user closing the browser window -> automatically return control to AI!
        Thread({
            runCatching { proc.waitFor() }
            val wasIntentional = intentionalCloseForReturn.getAndSet(false)
            visibleTakeoverActive.set(false)
            synchronized(this@HeadlessChromiumDriver) {
                if (process === proc) {
                    webSocket = null
                    process = null
                    debugPort = -1
                }
            }
            if (!wasIntentional && !closed) {
                val snap = lastSnapshot
                runCatching {
                    onUserClosedWindow(
                        snap?.url.orEmpty().ifBlank { targetUrl },
                        snap?.cookieHeader.orEmpty(),
                        snap?.rawHtml.orEmpty()
                    )
                }
            }
        }, "reveila-visible-chromium-watcher").apply { isDaemon = true }.start()

        return true
    }

    /**
     * Captures the live URL, cookies, and DOM HTML from the currently open visible (or headless)
     * Chrome/Edge window, closes the visible window cleanly so cookies flush to `--user-data-dir`,
     * and returns control to AI.
     */
    @Synchronized
    fun returnFromVisibleTakeover(): Triple<String, String, String> {
        val snap = runCatching {
            if (webSocket != null && process?.isAlive == true) {
                extractSnapshot(lastSnapshot?.url.orEmpty(), timeoutMs = 4_000L)
            } else {
                lastSnapshot
            }
        }.getOrNull() ?: lastSnapshot

        if (visibleTakeoverActive.get()) {
            intentionalCloseForReturn.set(true)
            visibleTakeoverActive.set(false)
            stopCurrentBrowserGracefully()
        }
        return Triple(
            snap?.url.orEmpty(),
            snap?.cookieHeader.orEmpty(),
            snap?.rawHtml.orEmpty()
        )
    }

    fun captureScreenshotPng(): ByteArray? {
        if (webSocket == null || process?.isAlive != true) return lastScreenshotPng
        return runCatching {
            val resp = sendCdp(
                method = "Page.captureScreenshot",
                params = mapOf("format" to "png"),
                timeoutMs = 5_000L
            )
            @Suppress("UNCHECKED_CAST")
            val resultObj = resp["result"] as? Map<String, Any?> ?: return@runCatching null
            val b64 = resultObj["data"] as? String ?: return@runCatching null
            if (b64.isBlank()) return@runCatching null
            val bytes = Base64.getDecoder().decode(b64)
            lastScreenshotPng = bytes
            onScreenshotUpdated?.invoke(bytes)
            bytes
        }.getOrNull()
    }

    @Synchronized
    private fun ensureConnected(): WebSocket {
        val existing = webSocket
        if (existing != null && process?.isAlive == true) return existing

        val port = findFreePort()
        val args = mutableListOf(
            executablePath,
            "--headless=new",
            "--remote-debugging-port=$port",
            "--remote-allow-origins=*",
            "--no-first-run",
            "--no-default-browser-check",
            "--disable-gpu",
            "--disable-dev-shm-usage",
            "--window-size=1280,900",
            "about:blank"
        )
        if (userDataDir != null) {
            userDataDir.mkdirs()
            args.add("--user-data-dir=${userDataDir.absolutePath}")
        }

        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        process = proc
        debugPort = port

        // Drain stdout/stderr on a daemon thread so the process never blocks on full pipe buffers
        Thread({
            runCatching { proc.inputStream.bufferedReader().useLines { lines -> lines.forEach { } } }
        }, "reveila-headless-chromium-io").apply { isDaemon = true }.start()

        val wsUrl = waitForPageWebSocketUrl(port)
            ?: throw IllegalStateException("Headless Chromium started on port $port but exposed no CDP page target.")

        return connectWebSocketTo(wsUrl)
    }

    private fun connectWebSocketTo(wsUrl: String): WebSocket {
        val ws = httpClient.newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .buildAsync(URI.create(wsUrl), object : WebSocket.Listener {
                override fun onText(wsRef: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    synchronized(textBuffer) {
                        textBuffer.append(data)
                        if (last) {
                            val full = textBuffer.toString()
                            textBuffer.setLength(0)
                            handleCdpMessage(full)
                        }
                    }
                    wsRef.request(1)
                    return null
                }

                override fun onError(wsRef: WebSocket, error: Throwable) {
                    failAllPending(error)
                }

                override fun onClose(wsRef: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                    failAllPending(IllegalStateException("CDP WebSocket closed ($statusCode): $reason"))
                    return null
                }
            })
            .get(10, TimeUnit.SECONDS)

        webSocket = ws
        sendCdp("Page.enable", emptyMap())
        sendCdp("Runtime.enable", emptyMap())
        return ws
    }

    private fun waitForPageWebSocketUrl(port: Int): String? {
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            try {
                val req = java.net.http.HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:$port/json/list"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build()
                val resp = httpClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString())
                if (resp.statusCode() == 200 && resp.body().isNotBlank()) {
                    val targets = JsonUtil.parseJsonStringToList(resp.body())
                    for (item in targets) {
                        @Suppress("UNCHECKED_CAST")
                        val map = item as? Map<String, Any?> ?: continue
                        val type = map["type"] as? String
                        val wsUrl = map["webSocketDebuggerUrl"] as? String
                        if (type == "page" && !wsUrl.isNullOrBlank()) {
                            return wsUrl
                        }
                    }
                }
            } catch (_: Exception) {
            }
            Thread.sleep(200)
        }
        return null
    }

    private fun handleCdpMessage(raw: String) {
        val map = runCatching {
            @Suppress("UNCHECKED_CAST")
            JsonUtil.parseJsonStringToMap(raw) as Map<String, Any?>
        }.getOrNull() ?: return
        val id = (map["id"] as? Number)?.toInt() ?: return
        pendingResponses.remove(id)?.complete(map)
    }

    private fun failAllPending(error: Throwable) {
        for (entry in pendingResponses.entries) {
            if (pendingResponses.remove(entry.key, entry.value)) {
                entry.value.completeExceptionally(error)
            }
        }
    }

    private fun sendCdp(method: String, params: Map<String, Any?>, timeoutMs: Long = 12_000L): Map<String, Any?> {
        val ws = ensureConnected()
        val id = msgIdGen.incrementAndGet()
        val future = CompletableFuture<Map<String, Any?>>()
        pendingResponses[id] = future

        val payload = JsonUtil.toJsonString(
            mapOf(
                "id" to id,
                "method" to method,
                "params" to params
            )
        )
        ws.sendText(payload, true).get(5, TimeUnit.SECONDS)
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            pendingResponses.remove(id)
            emptyMap()
        }
    }

    private fun evaluateJs(expression: String, timeoutMs: Long = 10_000L): String {
        val resp = sendCdp(
            method = "Runtime.evaluate",
            params = mapOf(
                "expression" to expression,
                "returnByValue" to true,
                "awaitPromise" to false
            ),
            timeoutMs = timeoutMs
        )
        @Suppress("UNCHECKED_CAST")
        val resultObj = resp["result"] as? Map<String, Any?> ?: return "{}"
        @Suppress("UNCHECKED_CAST")
        val inner = resultObj["result"] as? Map<String, Any?> ?: return "{}"
        val value = inner["value"] ?: return "{}"
        return when (value) {
            is String -> value
            else -> JsonUtil.toJsonString(value)
        }
    }

    override fun navigate(url: String, timeoutMs: Long): LiveBrowserDomSnapshot {
        sendCdp("Page.navigate", mapOf("url" to url), timeoutMs = timeoutMs)
        waitForDocumentReady(maxWaitMs = timeoutMs.coerceAtMost(10_000L))
        return extractSnapshotWithHydrationWait(url)
    }

    override fun snapshot(timeoutMs: Long): LiveBrowserDomSnapshot {
        if (webSocket == null) return lastSnapshot ?: LiveBrowserDomSnapshot()
        return extractSnapshot(lastSnapshot?.url.orEmpty(), timeoutMs)
    }

    override fun click(target: String, timeoutMs: Long): LiveBrowserDomSnapshot {
        evaluateJs(LiveBrowserJsScripts.buildClickScript(target), timeoutMs)
        Thread.sleep(700)
        waitForDocumentReady(maxWaitMs = 4_000L)
        return extractSnapshotWithHydrationWait(lastSnapshot?.url.orEmpty())
    }

    override fun type(target: String, text: String, isSecret: Boolean, timeoutMs: Long): LiveBrowserDomSnapshot {
        evaluateJs(LiveBrowserJsScripts.buildTypeScript(target, text), timeoutMs)
        Thread.sleep(300)
        return extractSnapshot(lastSnapshot?.url.orEmpty(), timeoutMs)
    }

    override fun fillLoginAndSubmit(
        username: String,
        password: String,
        autoSubmit: Boolean,
        timeoutMs: Long
    ): LiveBrowserLoginResult {
        val raw = evaluateJs(LiveBrowserJsScripts.buildLoginScript(username, password, autoSubmit), timeoutMs)
        val parsed = parseJsonMapSafe(raw)
        val filledUser = parsed["filledUsername"] == true
        val filledPass = parsed["filledPassword"] == true
        val clickedSubmit = parsed["clickedSubmit"] == true
        val clickedTrigger = parsed["clickedLoginTrigger"] == true
        val alreadySignedIn = parsed["alreadySignedIn"] == true
        val msg = (parsed["message"] as? String).orEmpty()
        if (clickedSubmit || clickedTrigger) {
            Thread.sleep(1000)
            waitForDocumentReady(maxWaitMs = 8_000L)
        } else {
            Thread.sleep(350)
        }
        val snap = extractSnapshotWithHydrationWait(lastSnapshot?.url.orEmpty())
        return LiveBrowserLoginResult(
            filledUsername = filledUser,
            filledPassword = filledPass,
            clickedSubmit = clickedSubmit,
            clickedLoginTrigger = clickedTrigger,
            alreadySignedIn = alreadySignedIn,
            message = msg,
            snapshot = snap
        )
    }

    override fun back(timeoutMs: Long): LiveBrowserDomSnapshot {
        evaluateJs("window.history.back(); 'ok'", timeoutMs)
        Thread.sleep(600)
        waitForDocumentReady(maxWaitMs = 5_000L)
        return extractSnapshot(lastSnapshot?.url.orEmpty())
    }

    override fun reload(timeoutMs: Long): LiveBrowserDomSnapshot {
        sendCdp("Page.reload", emptyMap(), timeoutMs = timeoutMs)
        Thread.sleep(500)
        waitForDocumentReady(maxWaitMs = 8_000L)
        return extractSnapshotWithHydrationWait(lastSnapshot?.url.orEmpty())
    }

    private fun waitForDocumentReady(maxWaitMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            val state = evaluateJs("document.readyState", timeoutMs = 2_000L).trim().trim('"')
            if (state == "complete" || state == "interactive") break
            Thread.sleep(250)
        }
    }

    private fun extractSnapshotWithHydrationWait(fallbackUrl: String): LiveBrowserDomSnapshot {
        var snap = extractSnapshot(fallbackUrl)
        var attempts = 0
        while (attempts < 4) {
            val titleLower = snap.title.lowercase()
            val textLower = snap.visibleText.lowercase()
            val looksTransient = titleLower.contains("just a moment") ||
                textLower.contains("checking your browser") ||
                (snap.elements.size < 3 && snap.visibleText.length < 120)
            if (!looksTransient) break
            Thread.sleep(1000)
            snap = extractSnapshot(snap.url.ifBlank { fallbackUrl })
            attempts++
        }
        return snap
    }

    private fun extractSnapshot(fallbackUrl: String, timeoutMs: Long = 10_000L): LiveBrowserDomSnapshot {
        val raw = evaluateJs(LiveBrowserJsScripts.EXTRACT_DOM_SNAPSHOT_JS, timeoutMs)
        val map = parseJsonMapSafe(raw)
        val url = (map["url"] as? String)?.takeIf { it.isNotBlank() } ?: fallbackUrl
        val title = (map["title"] as? String).orEmpty()
        val visibleText = (map["visibleText"] as? String).orEmpty()
        val rawHtml = (map["rawHtml"] as? String).orEmpty()
        val cookieHeader = (map["cookies"] as? String).orEmpty()

        @Suppress("UNCHECKED_CAST")
        val rawElements = (map["elements"] as? List<Map<String, Any?>>).orEmpty()
        val elements = rawElements.mapIndexed { idx, el ->
            LiveBrowserDomElement(
                index = (el["index"] as? Number)?.toInt() ?: (idx + 1),
                tagName = (el["tagName"] as? String).orEmpty(),
                type = (el["type"] as? String).orEmpty(),
                name = (el["name"] as? String).orEmpty(),
                elementId = (el["elementId"] as? String).orEmpty(),
                text = (el["text"] as? String).orEmpty(),
                placeholder = (el["placeholder"] as? String).orEmpty(),
                value = (el["value"] as? String).orEmpty(),
                href = (el["href"] as? String).orEmpty(),
                isClickable = el["isClickable"] == true,
                isInputField = el["isInputField"] == true,
                isSecret = el["isSecret"] == true,
                formId = (el["formId"] as? String).orEmpty()
            )
        }

        val snap = LiveBrowserDomSnapshot(
            url = url,
            title = title,
            statusCode = 200,
            visibleText = visibleText,
            rawHtml = rawHtml,
            cookieHeader = cookieHeader,
            elements = elements
        )
        lastSnapshot = snap
        captureScreenshotPng()
        return snap
    }

    private fun parseJsonMapSafe(raw: String): Map<String, Any?> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            @Suppress("UNCHECKED_CAST")
            JsonUtil.parseJsonStringToMap(raw) as Map<String, Any?>
        }.getOrElse { emptyMap() }
    }

    override fun close() {
        closed = true
        runCatching { webSocket?.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown") }
        webSocket = null
        runCatching { process?.destroyForcibly() }
        process = null
    }

    companion object {
        @Volatile
        private var sharedInstance: HeadlessChromiumDriver? = null

        @Volatile
        private var discoveryAttempted = false

        @Volatile
        private var cachedBinaryPath: String? = null

        /**
         * Discovers an installed Chrome, Edge, or Chromium binary on Windows, macOS, or Linux.
         */
        fun discoverChromiumBinary(): String? {
            if (discoveryAttempted) return cachedBinaryPath
            discoveryAttempted = true

            val envCandidates = listOfNotNull(
                System.getenv("AEGIN_CHROMIUM_PATH")?.trim()?.takeIf { it.isNotBlank() },
                System.getenv("CHROME_BIN")?.trim()?.takeIf { it.isNotBlank() },
                System.getenv("CHROMIUM_BIN")?.trim()?.takeIf { it.isNotBlank() }
            )
            for (c in envCandidates) {
                if (File(c).exists()) {
                    cachedBinaryPath = c
                    return c
                }
            }

            val os = System.getProperty("os.name").orEmpty().lowercase()
            val candidates = when {
                os.contains("win") -> {
                    val pf = System.getenv("ProgramFiles") ?: "C:\\Program Files"
                    val pf86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
                    val localApp = System.getenv("LOCALAPPDATA") ?: ""
                    listOf(
                        "$pf\\Google\\Chrome\\Application\\chrome.exe",
                        "$pf86\\Google\\Chrome\\Application\\chrome.exe",
                        "$localApp\\Google\\Chrome\\Application\\chrome.exe",
                        "$pf86\\Microsoft\\Edge\\Application\\msedge.exe",
                        "$pf\\Microsoft\\Edge\\Application\\msedge.exe",
                        "$localApp\\Chromium\\Application\\chrome.exe"
                    )
                }
                os.contains("mac") -> listOf(
                    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                    "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
                    "/Applications/Chromium.app/Contents/MacOS/Chromium"
                )
                else -> listOf(
                    "/usr/bin/chromium",
                    "/usr/bin/chromium-browser",
                    "/usr/bin/google-chrome",
                    "/usr/bin/google-chrome-stable",
                    "/snap/bin/chromium"
                )
            }

            val found = candidates.firstOrNull { it.isNotBlank() && File(it).exists() }
            cachedBinaryPath = found
            return found
        }

        @Synchronized
        fun getOrCreateIfAvailable(userDataDirPath: String? = null): HeadlessChromiumDriver? {
            sharedInstance?.takeIf { it.isAvailable() }?.let { return it }
            val bin = discoverChromiumBinary() ?: return null
            val driver = HeadlessChromiumDriver(
                executablePath = bin,
                userDataDir = userDataDirPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            )
            sharedInstance = driver
            Runtime.getRuntime().addShutdownHook(Thread {
                runCatching { driver.close() }
            })
            return driver
        }

        @Synchronized
        fun getSharedIfCreated(): HeadlessChromiumDriver? = sharedInstance?.takeIf { it.isAvailable() }

        @Synchronized
        fun shutdownShared() {
            runCatching { sharedInstance?.close() }
            sharedInstance = null
        }

        private fun findFreePort(): Int {
            ServerSocket(0).use { socket ->
                return socket.localPort
            }
        }
    }
}
