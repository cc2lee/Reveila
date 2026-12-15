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

    fun isVisibleTakeoverActive(): Boolean {
        if (!visibleTakeoverActive.get()) return false
        if (process?.isAlive == true) return true
        return debugPort > 0 && listOpenCdpPages(debugPort).isNotEmpty()
    }

    fun browserDisplayName(): String {
        val lower = executablePath.lowercase()
        return when {
            lower.contains("msedge") || lower.contains("microsoft edge") -> "Microsoft Edge"
            lower.contains("brave") -> "Brave"
            lower.contains("vivaldi") -> "Vivaldi"
            lower.contains("opera") -> "Opera"
            lower.contains("chrome") && !lower.contains("chromium") -> "Google Chrome"
            else -> "Chromium"
        }
    }

    /**
     * Brings the currently open visible browser window to the OS foreground (even if minimized
     * or behind Aegin Desktop, where CDP `Page.bringToFront` alone is blocked by OS focus locks).
     */
    fun bringVisibleWindowToFront() {
        runCatching { sendCdp("Page.bringToFront", emptyMap(), timeoutMs = 2_500L) }
        val pid = runCatching { process?.takeIf { it.isAlive }?.pid() }.getOrNull() ?: -1L
        val os = System.getProperty("os.name").orEmpty().lowercase()
        Thread({
            runCatching {
                when {
                    os.contains("win") -> {
                        val procName = File(executablePath).nameWithoutExtension
                        // Find the browser main window (direct PID if alive, otherwise latest window of that browser)
                        val ps = """
                            Add-Type -TypeDefinition '
                            using System;
                            using System.Runtime.InteropServices;
                            public class WinFocus {
                                [DllImport("user32.dll")] public static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
                                [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr hWnd);
                                [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
                            }';
                            ${'$'}p = if ($pid -gt 0) { Get-Process -Id $pid -ErrorAction SilentlyContinue } else { ${'$'}null };
                            ${'$'}h = if (${'$'}p -and ${'$'}p.MainWindowHandle -ne 0) { ${'$'}p.MainWindowHandle } else {
                                (Get-Process -Name '$procName' -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.MainWindowHandle -ne 0 } | Sort-Object StartTime -Descending | Select-Object -First 1).MainWindowHandle
                            };
                            if (${'$'}h -and ${'$'}h -ne 0) {
                                if ([WinFocus]::IsIconic(${'$'}h)) { [WinFocus]::ShowWindowAsync(${'$'}h, 9) | Out-Null }
                                else { [WinFocus]::ShowWindowAsync(${'$'}h, 5) | Out-Null }
                                [WinFocus]::SetForegroundWindow(${'$'}h) | Out-Null
                            }
                        """.trimIndent().replace("\n", " ")
                        ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps)
                            .start()
                            .waitFor(4, TimeUnit.SECONDS)
                    }
                    os.contains("mac") -> {
                        val appName = browserDisplayName()
                        val script = if (pid > 0) {
                            "tell application \"System Events\" to set frontmost of first process whose unix id is $pid to true"
                        } else {
                            "tell application \"$appName\" to activate"
                        }
                        ProcessBuilder("osascript", "-e", script).start().waitFor(3, TimeUnit.SECONDS)
                    }
                    else -> {
                        if (pid > 0) {
                            ProcessBuilder("xdotool", "search", "--pid", pid.toString(), "windowactivate")
                                .start().waitFor(3, TimeUnit.SECONDS)
                        }
                    }
                }
            }
        }, "reveila-browser-focus").apply { isDaemon = true }.start()
    }

    private fun listOpenCdpPages(port: Int): List<Map<String, Any?>> {
        if (port <= 0) return emptyList()
        return runCatching {
            val req = java.net.http.HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:$port/json/list"))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build()
            val resp = httpClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString())
            if (resp.statusCode() != 200 || resp.body().isBlank()) return@runCatching emptyList()
            JsonUtil.parseJsonStringToList(resp.body()).mapNotNull { item ->
                @Suppress("UNCHECKED_CAST")
                val map = item as? Map<String, Any?>
                if (map?.get("type") == "page") map else null
            }
        }.getOrDefault(emptyList())
    }

    private fun activateCdpTab(port: Int, targetId: String): Boolean {
        if (port <= 0 || targetId.isBlank()) return false
        return runCatching {
            val req = java.net.http.HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:$port/json/activate/$targetId"))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build()
            val resp = httpClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString())
            resp.statusCode() in 200..299
        }.getOrDefault(false)
    }

    private fun normalizeUrlForTabMatch(raw: String): String {
        return raw.trim()
            .lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .trimEnd('/')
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

        // If already open in visible mode, reuse existing tab (never spawn duplicate tabs!) and focus OS window
        if (visibleTakeoverActive.get() && (process?.isAlive == true || (debugPort > 0 && listOpenCdpPages(debugPort).isNotEmpty()))) {
            val openPages = listOpenCdpPages(debugPort)
            val desiredNorm = normalizeUrlForTabMatch(targetUrl)
            val matchingTab = if (desiredNorm.isNotBlank() && desiredNorm != "about:blank") {
                openPages.firstOrNull { page ->
                    val tabNorm = normalizeUrlForTabMatch((page["url"] as? String).orEmpty())
                    tabNorm == desiredNorm || (tabNorm.isNotBlank() && tabNorm.startsWith("$desiredNorm/"))
                }
            } else {
                openPages.firstOrNull()
            }

            if (matchingTab != null) {
                val tabId = (matchingTab["id"] as? String).orEmpty()
                val tabWs = (matchingTab["webSocketDebuggerUrl"] as? String).orEmpty()
                activateCdpTab(debugPort, tabId)
                if (tabWs.isNotBlank() && webSocket == null) {
                    runCatching { connectWebSocketTo(tabWs) }
                }
            } else if (targetUrl.startsWith("http", ignoreCase = true)) {
                val firstTab = openPages.firstOrNull()
                val tabId = (firstTab?.get("id") as? String).orEmpty()
                val tabWs = (firstTab?.get("webSocketDebuggerUrl") as? String).orEmpty()
                if (tabId.isNotBlank()) activateCdpTab(debugPort, tabId)
                if (tabWs.isNotBlank() && webSocket == null) {
                    runCatching { connectWebSocketTo(tabWs) }
                }
                if (webSocket != null) {
                    runCatching { sendCdp("Page.navigate", mapOf("url" to targetUrl), timeoutMs = 8_000L) }
                }
            }
            bringVisibleWindowToFront()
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

    val viewportWidth: Int get() = 1280
    val viewportHeight: Int get() = 900

    /**
     * Ensures the persistent CDP browser is running and displaying [url] (without spawning any
     * external OS browser window) so the user can interact directly inside Aegin's viewport.
     */
    fun ensureInteractiveSessionReady(url: String): ByteArray? {
        if (!isAvailable()) return lastScreenshotPng
        return runCatching {
            ensureConnected()
            val cur = lastSnapshot?.url.orEmpty()
            if (url.startsWith("http", ignoreCase = true) && cur.isBlank()) {
                sendCdp("Page.navigate", mapOf("url" to url), timeoutMs = 8_000L)
                Thread.sleep(900L)
            }
            captureScreenshotPng()
        }.getOrNull() ?: lastScreenshotPng
    }

    /**
     * Dispatches a real left mouse click at CDP viewport coordinates `(x, y)` inside the active tab.
     */
    fun dispatchMouseClick(x: Double, y: Double): ByteArray? {
        if (webSocket == null || process?.isAlive != true) return lastScreenshotPng
        val cx = x.coerceIn(0.0, viewportWidth.toDouble())
        val cy = y.coerceIn(0.0, viewportHeight.toDouble())
        runCatching {
            sendCdp("Input.dispatchMouseEvent", mapOf("type" to "mouseMoved", "x" to cx, "y" to cy), timeoutMs = 2_000L)
            sendCdp(
                "Input.dispatchMouseEvent",
                mapOf("type" to "mousePressed", "x" to cx, "y" to cy, "button" to "left", "clickCount" to 1),
                timeoutMs = 2_000L
            )
            sendCdp(
                "Input.dispatchMouseEvent",
                mapOf("type" to "mouseReleased", "x" to cx, "y" to cy, "button" to "left", "clickCount" to 1),
                timeoutMs = 2_000L
            )
        }
        Thread.sleep(160L)
        return captureScreenshotPng()
    }

    /**
     * Dispatches a mouse scroll wheel event at CDP viewport coordinates `(x, y)`.
     */
    fun dispatchMouseWheel(x: Double, y: Double, deltaX: Double, deltaY: Double): ByteArray? {
        if (webSocket == null || process?.isAlive != true) return lastScreenshotPng
        val cx = x.coerceIn(0.0, viewportWidth.toDouble())
        val cy = y.coerceIn(0.0, viewportHeight.toDouble())
        runCatching {
            sendCdp(
                "Input.dispatchMouseEvent",
                mapOf(
                    "type" to "mouseWheel",
                    "x" to cx,
                    "y" to cy,
                    "deltaX" to deltaX,
                    "deltaY" to deltaY
                ),
                timeoutMs = 2_000L
            )
        }
        Thread.sleep(100L)
        return captureScreenshotPng()
    }

    /**
     * Inserts printable text directly into the focused DOM input inside the active CDP tab.
     */
    fun dispatchInsertText(text: String): ByteArray? {
        if (text.isEmpty() || webSocket == null || process?.isAlive != true) return lastScreenshotPng
        runCatching {
            sendCdp("Input.insertText", mapOf("text" to text), timeoutMs = 2_000L)
        }
        Thread.sleep(90L)
        return captureScreenshotPng()
    }

    /**
     * Dispatches a non-printable control key (Enter, Backspace, Tab, Escape, Arrow keys) to the active CDP tab.
     */
    fun dispatchKeyPress(key: String, code: String, windowsVirtualKeyCode: Int): ByteArray? {
        if (webSocket == null || process?.isAlive != true) return lastScreenshotPng
        runCatching {
            val base = mapOf(
                "key" to key,
                "code" to code,
                "windowsVirtualKeyCode" to windowsVirtualKeyCode,
                "nativeVirtualKeyCode" to windowsVirtualKeyCode
            )
            sendCdp("Input.dispatchKeyEvent", base + ("type" to "rawKeyDown"), timeoutMs = 2_000L)
            sendCdp("Input.dispatchKeyEvent", base + ("type" to "keyUp"), timeoutMs = 2_000L)
        }
        Thread.sleep(130L)
        return captureScreenshotPng()
    }

    /**
     * Captures the live URL, cookie header, and rendered HTML from the currently active CDP tab
     * WITHOUT closing or restarting the browser process — preserving all cookies, localStorage,
     * and solved verification state seamlessly for Aegin's agent to continue.
     */
    @Synchronized
    fun captureLiveStateForReturn(timeoutMs: Long = 5_000L): Triple<String, String, String> {
        val snap = runCatching {
            if (webSocket != null && process?.isAlive == true) {
                extractSnapshot(lastSnapshot?.url.orEmpty(), timeoutMs = timeoutMs)
            } else {
                lastSnapshot
            }
        }.getOrNull() ?: lastSnapshot
        captureScreenshotPng()
        return Triple(
            snap?.url.orEmpty(),
            snap?.cookieHeader.orEmpty(),
            snap?.rawHtml.orEmpty()
        )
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
            val defaultBrowserHint = detectOsDefaultBrowserHint(os)
            val candidates = when {
                os.contains("win") -> {
                    val pf = System.getenv("ProgramFiles") ?: "C:\\Program Files"
                    val pf86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
                    val localApp = System.getenv("LOCALAPPDATA") ?: ""
                    val edgePaths = listOf(
                        "$pf86\\Microsoft\\Edge\\Application\\msedge.exe",
                        "$pf\\Microsoft\\Edge\\Application\\msedge.exe"
                    )
                    val chromePaths = listOf(
                        "$pf\\Google\\Chrome\\Application\\chrome.exe",
                        "$pf86\\Google\\Chrome\\Application\\chrome.exe",
                        "$localApp\\Google\\Chrome\\Application\\chrome.exe"
                    )
                    val bravePaths = listOf(
                        "$pf\\BraveSoftware\\Brave-Browser\\Application\\brave.exe",
                        "$localApp\\BraveSoftware\\Brave-Browser\\Application\\brave.exe"
                    )
                    val vivaldiPaths = listOf(
                        "$localApp\\Vivaldi\\Application\\vivaldi.exe",
                        "$pf\\Vivaldi\\Application\\vivaldi.exe"
                    )
                    val chromiumPaths = listOf("$localApp\\Chromium\\Application\\chrome.exe")
                    prioritizeByDefaultHint(
                        hint = defaultBrowserHint,
                        groups = listOf(
                            "edge" to edgePaths,
                            "chrome" to chromePaths,
                            "brave" to bravePaths,
                            "vivaldi" to vivaldiPaths,
                            "chromium" to chromiumPaths
                        )
                    )
                }
                os.contains("mac") -> prioritizeByDefaultHint(
                    hint = defaultBrowserHint,
                    groups = listOf(
                        "edge" to listOf("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge"),
                        "chrome" to listOf("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"),
                        "brave" to listOf("/Applications/Brave Browser.app/Contents/MacOS/Brave Browser"),
                        "vivaldi" to listOf("/Applications/Vivaldi.app/Contents/MacOS/Vivaldi"),
                        "chromium" to listOf("/Applications/Chromium.app/Contents/MacOS/Chromium")
                    )
                )
                else -> prioritizeByDefaultHint(
                    hint = defaultBrowserHint,
                    groups = listOf(
                        "edge" to listOf("/usr/bin/microsoft-edge", "/usr/bin/microsoft-edge-stable"),
                        "chrome" to listOf("/usr/bin/google-chrome", "/usr/bin/google-chrome-stable"),
                        "brave" to listOf("/usr/bin/brave-browser"),
                        "vivaldi" to listOf("/usr/bin/vivaldi"),
                        "chromium" to listOf("/usr/bin/chromium", "/usr/bin/chromium-browser", "/snap/bin/chromium")
                    )
                )
            }

            val found = candidates.firstOrNull { it.isNotBlank() && File(it).exists() }
            cachedBinaryPath = found
            return found
        }

        private fun prioritizeByDefaultHint(
            hint: String,
            groups: List<Pair<String, List<String>>>
        ): List<String> {
            val preferred = groups.filter { it.first == hint }.flatMap { it.second }
            val rest = groups.filter { it.first != hint }.flatMap { it.second }
            return preferred + rest
        }

        /**
         * Reads the OS default HTTPS browser preference so Aegin uses the user's preferred
         * Chromium-based browser (Edge, Chrome, Brave, Vivaldi, Chromium) first before falling back.
         */
        private fun detectOsDefaultBrowserHint(osLower: String): String {
            return runCatching {
                val raw = when {
                    osLower.contains("win") -> {
                        val p = ProcessBuilder(
                            "reg", "query",
                            "HKCU\\Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\https\\UserChoice",
                            "/v", "ProgId"
                        ).redirectErrorStream(true).start()
                        val out = p.inputStream.bufferedReader().readText()
                        p.waitFor(2, TimeUnit.SECONDS)
                        out
                    }
                    osLower.contains("mac") -> {
                        val p = ProcessBuilder(
                            "sh", "-c",
                            "defaults read com.apple.LaunchServices/com.apple.launchservices.secure LSHandlers 2>/dev/null | grep -A2 'https' | head -n 5"
                        ).redirectErrorStream(true).start()
                        val out = p.inputStream.bufferedReader().readText()
                        p.waitFor(2, TimeUnit.SECONDS)
                        out
                    }
                    else -> {
                        val p = ProcessBuilder("xdg-settings", "get", "default-web-browser")
                            .redirectErrorStream(true).start()
                        val out = p.inputStream.bufferedReader().readText()
                        p.waitFor(2, TimeUnit.SECONDS)
                        out
                    }
                }.lowercase()
                when {
                    raw.contains("edge") -> "edge"
                    raw.contains("brave") -> "brave"
                    raw.contains("vivaldi") -> "vivaldi"
                    raw.contains("chromium") -> "chromium"
                    raw.contains("chrome") -> "chrome"
                    else -> ""
                }
            }.getOrDefault("")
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
