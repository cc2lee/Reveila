package com.reveila.aegin.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.reveila.tools.browser.LiveBrowserDomElement
import com.reveila.tools.browser.LiveBrowserDomSnapshot
import com.reveila.tools.browser.LiveBrowserDriver
import com.reveila.tools.browser.LiveBrowserJsScripts
import com.reveila.tools.browser.LiveBrowserLoginResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Android WebView-backed [LiveBrowserDriver] that executes real Chromium JavaScript,
 * renders modern React/Next.js SPAs (like weather.com), extracts the visible interactive
 * DOM element tree (`data-reveila-id`), dispatches real pointer/click/input events, and
 * injects decrypted credentials directly without exposing passwords to the LLM.
 *
 * Shares [CookieManager] with [com.reveila.aegin.ui.components.PlatformLiveWebView] so
 * authenticated sessions transfer seamlessly between autonomous execution and user takeover.
 */
class AndroidLiveBrowserDriver(
    private val appContext: Context
) : LiveBrowserDriver {

    companion object {
        private const val TAG = "AndroidLiveBrowserDrv"
        private const val VIEWPORT_WIDTH = 1080
        private const val VIEWPORT_HEIGHT = 1920
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true }
    private val opLock = Any()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var pageFinishedLatch: CountDownLatch? = null

    @Volatile
    var uiProgressListener: ((Int) -> Unit)? = null

    /**
     * Returns the shared Chromium [WebView] on the Android main thread so the visible
     * Live Browser dialog attaches to the exact same live DOM that the AI agent operates on.
     */
    fun getOrCreateSharedWebViewForUi(): WebView {
        val wv = ensureWebViewOnMainThread()
        (wv.parent as? android.view.ViewGroup)?.removeView(wv)
        return wv
    }

    override fun isAvailable(): Boolean = Looper.myLooper() != Looper.getMainLooper()

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebViewOnMainThread(): WebView {
        webView?.let { return it }
        val wv = WebView(appContext.applicationContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            val nativeUa = try {
                WebSettings.getDefaultUserAgent(appContext)
                    .replace("; wv)", ")")
                    .replace("Version/4.0 ", "")
            } catch (_: Exception) {
                settings.userAgentString
            }
            if (!nativeUa.isNullOrBlank()) {
                settings.userAgentString = nativeUa
            }
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Unable to clear X-Requested-With allow list: ${e.message}")
            }
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    uiProgressListener?.invoke(newProgress)
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pageFinishedLatch?.countDown()
                }
            }
            // Give the offscreen WebView a real mobile viewport so getBoundingClientRect() works
            val widthSpec = View.MeasureSpec.makeMeasureSpec(VIEWPORT_WIDTH, View.MeasureSpec.EXACTLY)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(VIEWPORT_HEIGHT, View.MeasureSpec.EXACTLY)
            measure(widthSpec, heightSpec)
            layout(0, 0, VIEWPORT_WIDTH, VIEWPORT_HEIGHT)
        }
        webView = wv
        return wv
    }

    override fun navigate(url: String, timeoutMs: Long): LiveBrowserDomSnapshot = synchronized(opLock) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return LiveBrowserDomSnapshot(url = url, error = "Cannot block main thread for WebView navigate.")
        }
        val latch = CountDownLatch(1)
        pageFinishedLatch = latch
        runOnMainBlocking(timeoutMs) {
            val wv = ensureWebViewOnMainThread()
            wv.loadUrl(url)
        }
        latch.await(timeoutMs.coerceAtMost(12_000L), TimeUnit.MILLISECONDS)
        // Allow SPA JS hydration (React/Next.js) to render initial buttons/forms
        Thread.sleep(1_400L)
        extractSnapshotWithHydrationWait(timeoutMs)
    }

    override fun snapshot(timeoutMs: Long): LiveBrowserDomSnapshot = synchronized(opLock) {
        extractSnapshotWithHydrationWait(timeoutMs, maxAttempts = 3)
    }

    override fun click(target: String, timeoutMs: Long): LiveBrowserDomSnapshot = synchronized(opLock) {
        val latch = CountDownLatch(1)
        pageFinishedLatch = latch
        val raw = evalJsBlocking(LiveBrowserJsScripts.buildClickScript(target), timeoutMs)
        Log.d(TAG, "click($target) -> $raw")
        // Wait briefly in case the click triggered navigation or a React modal render
        latch.await(3_000L, TimeUnit.MILLISECONDS)
        Thread.sleep(1_100L)
        extractSnapshotWithHydrationWait(timeoutMs)
    }

    private fun extractSnapshotWithHydrationWait(
        timeoutMs: Long,
        maxAttempts: Int = 5
    ): LiveBrowserDomSnapshot {
        var snap = extractSnapshotInternal(timeoutMs)
        var attempt = 1
        while (attempt < maxAttempts && snap.elements.isEmpty()) {
            Thread.sleep(800L)
            snap = extractSnapshotInternal(timeoutMs)
            attempt++
        }
        return snap
    }

    override fun type(target: String, text: String, isSecret: Boolean, timeoutMs: Long): LiveBrowserDomSnapshot =
        synchronized(opLock) {
            val raw = evalJsBlocking(LiveBrowserJsScripts.buildTypeScript(target, text), timeoutMs)
            if (!isSecret) {
                Log.d(TAG, "type($target) -> $raw")
            }
            Thread.sleep(700L)
            val snap = extractSnapshotInternal(timeoutMs)
            if (snap.elements.isEmpty() && snap.visibleText.isBlank()) {
                Thread.sleep(650L)
                extractSnapshotInternal(timeoutMs)
            } else {
                snap
            }
        }

    override fun fillLoginAndSubmit(
        username: String,
        password: String,
        autoSubmit: Boolean,
        timeoutMs: Long
    ): LiveBrowserLoginResult = synchronized(opLock) {
        // Poll up to 8 times (~5s) for login inputs to finish hydrating (or after clicking Sign In trigger)
        var clickedTrigger = false
        var outcome = LiveBrowserLoginResult(message = "Login form not yet rendered.")
        for (attempt in 1..8) {
            val latch = CountDownLatch(1)
            pageFinishedLatch = latch
            val raw = evalJsBlocking(
                LiveBrowserJsScripts.buildLoginScript(username, password, autoSubmit = false),
                timeoutMs
            )
            outcome = parseLoginOutcome(raw)
            Log.i(TAG, "fillLogin attempt=$attempt filledUser=${outcome.filledUsername} filledPass=${outcome.filledPassword} trigger=${outcome.clickedLoginTrigger} alreadySignedIn=${outcome.alreadySignedIn} msg=${outcome.message}")
            if (outcome.alreadySignedIn || outcome.filledUsername || outcome.filledPassword) {
                break
            }
            if (outcome.clickedLoginTrigger) {
                clickedTrigger = true
                latch.await(3_500L, TimeUnit.MILLISECONDS)
                Thread.sleep(1_200L)
            } else {
                Thread.sleep(650L)
            }
        }

        // Wait briefly for React/Formik validation to enable the Submit button, then click Submit
        var clickedSubmit = outcome.clickedSubmit
        if (autoSubmit && (outcome.filledUsername || outcome.filledPassword) && !clickedSubmit) {
            Thread.sleep(500L)
            val submitLatch = CountDownLatch(1)
            pageFinishedLatch = submitLatch
            val submitRaw = evalJsBlocking(LiveBrowserJsScripts.SUBMIT_LOGIN_BUTTON_JS, timeoutMs)
            val submitObj = try { json.parseToJsonElement(submitRaw).jsonObject } catch (_: Exception) { null }
            clickedSubmit = submitObj?.get("clickedSubmit")?.jsonPrimitive?.booleanOrNull ?: false
            val submitMsg = submitObj?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
            Log.i(TAG, "fillLogin submit clickedSubmit=$clickedSubmit msg=$submitMsg")
            if (clickedSubmit) {
                submitLatch.await(4_500L, TimeUnit.MILLISECONDS)
                Thread.sleep(1_800L)
            }
            outcome = outcome.copy(
                clickedSubmit = clickedSubmit,
                message = if (clickedSubmit) "Credentials injected and Sign In submitted." else "${outcome.message} ($submitMsg)"
            )
        }

        flushCookies()
        val snap = extractSnapshotInternal(timeoutMs)
        Log.i(TAG, "fillLogin post-submit url=${snap.url} title=${snap.title} elements=${snap.elements.size}")
        outcome.copy(clickedLoginTrigger = clickedTrigger, snapshot = snap)
    }

    override fun back(timeoutMs: Long): LiveBrowserDomSnapshot = synchronized(opLock) {
        val latch = CountDownLatch(1)
        pageFinishedLatch = latch
        runOnMainBlocking(timeoutMs) {
            val wv = ensureWebViewOnMainThread()
            if (wv.canGoBack()) wv.goBack()
        }
        latch.await(3_000L, TimeUnit.MILLISECONDS)
        Thread.sleep(700L)
        extractSnapshotInternal(timeoutMs)
    }

    override fun reload(timeoutMs: Long): LiveBrowserDomSnapshot = synchronized(opLock) {
        val latch = CountDownLatch(1)
        pageFinishedLatch = latch
        runOnMainBlocking(timeoutMs) {
            ensureWebViewOnMainThread().reload()
        }
        latch.await(6_000L, TimeUnit.MILLISECONDS)
        Thread.sleep(1_000L)
        extractSnapshotInternal(timeoutMs)
    }

    private fun flushCookies() {
        try {
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    private fun extractSnapshotInternal(timeoutMs: Long): LiveBrowserDomSnapshot {
        val rawJson = evalJsBlocking(LiveBrowserJsScripts.EXTRACT_DOM_SNAPSHOT_JS, timeoutMs)
        if (rawJson.isBlank()) {
            return LiveBrowserDomSnapshot(error = "WebView returned empty DOM snapshot.")
        }
        return try {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            val currentUrl = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val visibleText = obj["visibleText"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val error = obj["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val elements = obj["elements"]?.jsonArray?.mapNotNull { item ->
                val e = item.jsonObject
                val idx = e["index"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
                LiveBrowserDomElement(
                    index = idx,
                    tagName = e["tagName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    type = e["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    name = e["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    elementId = e["elementId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    text = e["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    placeholder = e["placeholder"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    ariaLabel = e["ariaLabel"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    value = e["value"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    href = e["href"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    isClickable = e["isClickable"]?.jsonPrimitive?.booleanOrNull ?: false,
                    isInputField = e["isInputField"]?.jsonPrimitive?.booleanOrNull ?: false,
                    isSecret = e["isSecret"]?.jsonPrimitive?.booleanOrNull ?: false,
                    formId = e["formId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            } ?: emptyList()
            val cookies = try {
                if (currentUrl.isNotBlank()) CookieManager.getInstance().getCookie(currentUrl).orEmpty() else ""
            } catch (_: Exception) {
                ""
            }
            LiveBrowserDomSnapshot(
                url = currentUrl,
                title = title,
                statusCode = 200,
                visibleText = visibleText,
                elements = elements,
                cookieHeader = cookies,
                error = error
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse WebView DOM snapshot: ${e.message}")
            LiveBrowserDomSnapshot(error = "Snapshot parse error: ${e.message}")
        }
    }

    private fun parseLoginOutcome(rawJson: String): LiveBrowserLoginResult {
        if (rawJson.isBlank()) return LiveBrowserLoginResult(message = "Login script returned empty result.")
        return try {
            val obj = json.parseToJsonElement(rawJson).jsonObject
            LiveBrowserLoginResult(
                filledUsername = obj["filledUsername"]?.jsonPrimitive?.booleanOrNull ?: false,
                filledPassword = obj["filledPassword"]?.jsonPrimitive?.booleanOrNull ?: false,
                clickedSubmit = obj["clickedSubmit"]?.jsonPrimitive?.booleanOrNull ?: false,
                clickedLoginTrigger = obj["clickedLoginTrigger"]?.jsonPrimitive?.booleanOrNull ?: false,
                alreadySignedIn = obj["alreadySignedIn"]?.jsonPrimitive?.booleanOrNull ?: false,
                message = obj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        } catch (e: Exception) {
            LiveBrowserLoginResult(message = "Login parse error: ${e.message}")
        }
    }

    private fun evalJsBlocking(script: String, timeoutMs: Long): String {
        val resultRef = AtomicReference("")
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val wv = ensureWebViewOnMainThread()
                wv.evaluateJavascript(script) { value ->
                    resultRef.set(unquoteWebViewJsResult(value))
                    latch.countDown()
                }
            } catch (e: Exception) {
                Log.w(TAG, "evaluateJavascript error: ${e.message}")
                latch.countDown()
            }
        }
        latch.await(timeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
        return resultRef.get().orEmpty()
    }

    private fun runOnMainBlocking(timeoutMs: Long, block: () -> Unit) {
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                block()
            } catch (e: Exception) {
                Log.w(TAG, "Main-thread WebView action error: ${e.message}")
            } finally {
                latch.countDown()
            }
        }
        latch.await(timeoutMs.coerceAtMost(10_000L), TimeUnit.MILLISECONDS)
    }

    private fun unquoteWebViewJsResult(raw: String?): String {
        if (raw == null || raw == "null") return ""
        val trimmed = raw.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return try {
                json.decodeFromString<String>(trimmed)
            } catch (_: Exception) {
                trimmed.removeSurrounding("\"")
            }
        }
        return trimmed
    }
}
