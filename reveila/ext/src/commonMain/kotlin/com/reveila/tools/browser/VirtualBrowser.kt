package com.reveila.tools.browser

import com.reveila.service.PlatformHttpEngine
import com.reveila.service.PlatformHttpResponse
import com.reveila.system.SystemComponent
import com.reveila.system.concurrency.PlatformLock
import com.reveila.util.Uuid
import kotlinx.datetime.Clock

/**
 * Sovereign Virtual Browser implementation for background autonomous agent interaction.
 * Provides headless DOM navigation, form population, authentication state persistence,
 * and Human-In-The-Loop (HITL) handoff for security checkpoints (e.g., Captcha, 2FA/MFA).
 */
open class VirtualBrowser : SystemComponent() {

    companion object {
        const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        const val MAX_REDIRECTS = 7
        const val DEFAULT_DUCKDUCKGO_TEMPLATE = "https://html.duckduckgo.com/html/?q={query}"
        const val DEFAULT_GOOGLE_NEWS_RSS_TEMPLATE = "https://news.google.com/rss/search?q={query}&hl=en-US&gl=US&ceid=US:en"
        const val DEFAULT_BING_NEWS_RSS_TEMPLATE = "https://www.bing.com/news/search?q={query}&format=rss"
        const val DEFAULT_BING_SEARCH_TEMPLATE = "https://www.bing.com/search?q={query}"

        /**
         * Domains known to enforce strict Cloudflare/WAF or embedded-WebView blocking where
         * automated browsing and even embedded WebView takeover frequently fail. When a
         * CAPTCHA/bot challenge hits one of these hosts and the user did not explicitly require
         * that exact site, the agent should pivot immediately to open/structured alternatives.
         */
        val STRICT_WAF_DOMAINS: Set<String> = setOf(
            "indeed.com",
            "linkedin.com",
            "glassdoor.com",
            "ziprecruiter.com",
            "monster.com",
            "zillow.com",
            "realtor.com",
            "redfin.com",
            "ticketmaster.com"
        )

        /**
         * Optional platform-wide live WebView driver provider (e.g. Android WebView JS bridge)
         * registered by the host app at startup so all VirtualBrowser instances automatically
         * execute JavaScript and interact with modern SPA pages.
         */
        @kotlin.jvm.Volatile
        var defaultLiveDriverProvider: (() -> LiveBrowserDriver?)? = null

        /** Exposes shared JS DOM-bridge scripts so bytecode slicers retain them for host apps. */
        val liveDomScripts: LiveBrowserJsScripts = LiveBrowserJsScripts
    }

    private val httpEngine = PlatformHttpEngine()
    val cookieJar = CookieJar()
    var passwordManager: PasswordManager = PasswordManager()

    var userAgent: String = DEFAULT_USER_AGENT
    var timeoutSeconds: Long = 30L

    /**
     * Optional global default search URL or template (e.g. "https://html.duckduckgo.com/html/?q={query}"
     * or a direct site URL like "https://news.ycombinator.com"). When blank, built-in smart fallback is used.
     */
    var defaultSearchUrlTemplate: String = ""

    /**
     * Optional per-task search/source URL override active during a scheduled/autonomous task run.
     */
    var activeTaskSearchUrlOverride: String? = null

    private var currentPage: WebPage? = null
    private var lastAttemptedUrl: String = ""
    private val historyStack = mutableListOf<String>()
    private val lock = PlatformLock()

    var takeoverState: UserTakeoverState? = null
        private set

    /** Honest status message from the most recent autofillLogin() call (never contains passwords). */
    var lastLoginOutcomeMessage: String = ""
        private set

    var onTakeoverCallback: ((UserTakeoverState) -> Unit)? = null
    var onPageChangedCallback: ((WebPage?, String) -> Unit)? = null

    /** Optional per-instance live JS-executing browser driver (overrides defaultLiveDriverProvider). */
    var liveDriver: LiveBrowserDriver? = null

    /** Set true by [loadPageForTest] so offline unit tests never spawn a real platform browser. */
    private var loadedViaTestFixture: Boolean = false

    /** Optional HTTP transport override for deterministic offline unit tests. */
    var httpRequestOverride: ((
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>
    ) -> PlatformHttpResponse)? = null

    private fun resolveLiveDriver(): LiveBrowserDriver? {
        if (httpRequestOverride != null || loadedViaTestFixture) return null
        val driver = liveDriver ?: defaultLiveDriverProvider?.invoke() ?: defaultPlatformLiveBrowserDriver()
        return driver?.takeIf { it.isAvailable() }
    }

    private fun syncFromLiveSnapshot(snapshot: LiveBrowserDomSnapshot, actionLabel: String): WebPage {
        if (snapshot.cookieHeader.isNotBlank() && snapshot.url.isNotBlank()) {
            val domain = CookieJar.extractDomain(snapshot.url)
            val cookies = snapshot.cookieHeader.split(";")
                .map { it.trim() }
                .filter { it.contains("=") }
                .mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) null else BrowserCookie(
                        name = part.substring(0, eq).trim(),
                        value = part.substring(eq + 1).trim(),
                        domain = domain
                    )
                }
            if (cookies.isNotEmpty()) cookieJar.addAll(cookies)
        }
        val page = snapshot.toWebPage()
        if (page.url.isNotBlank()) {
            lastAttemptedUrl = page.url
            lock.withLock {
                if (historyStack.lastOrNull() != page.url) historyStack.add(page.url)
            }
        }
        currentPage = page
        onPageChangedCallback?.invoke(page, actionLabel)
        checkAndTriggerTakeoverIfNeeded(page)
        return page
    }

    @Throws(Exception::class)
    override fun onStart() {
        logger.info("[VirtualBrowser] Started Virtual Browser engine.")
    }

    @Throws(Exception::class)
    override fun onStop() {
        cookieJar.clear()
        historyStack.clear()
        currentPage = null
        takeoverState = null
        logger.info("[VirtualBrowser] Stopped Virtual Browser engine.")
    }

    /**
     * Resolves a user-configured URL or search template into a concrete request URL.
     * Supports `{query}` / `%s` placeholders, trailing query parameters (`?q=`, `&q=`), or direct page/feed URLs.
     */
    fun resolveSearchUrl(templateOrUrl: String, query: String): String {
        val raw = templateOrUrl.trim()
        require(raw.isNotBlank()) { "Search URL template must not be blank." }
        val encoded = urlEncode(query.trim())
        val substituted = when {
            raw.contains("{query}", ignoreCase = true) -> raw.replace(Regex("\\{query\\}", RegexOption.IGNORE_CASE), encoded)
            raw.contains("%s") -> raw.replace("%s", encoded)
            raw.endsWith("=") || raw.endsWith("?") || raw.endsWith("&") -> "$raw$encoded"
            else -> raw
        }
        return normalizeUrl(substituted)
    }

    /**
     * Searches the web and loads the parsed results page, honoring per-call / per-task / global
     * configured search URLs first and falling back cleanly if an endpoint serves an anti-bot
     * challenge or error status.
     */
    @kotlin.jvm.JvmOverloads
    fun search(query: String, searchUrlOverride: String? = null): WebPage {
        val cleanQuery = query.trim()
        require(cleanQuery.isNotBlank()) { "Search query must not be blank." }
        val encoded = urlEncode(cleanQuery)
        val lower = cleanQuery.lowercase()
        val isNewsIntent = listOf("news", "headline", "brief", "breaking", "latest").any { lower.contains(it) }

        val configuredPrimary = searchUrlOverride?.trim()?.takeIf { it.isNotBlank() }
            ?: activeTaskSearchUrlOverride?.trim()?.takeIf { it.isNotBlank() }
            ?: defaultSearchUrlTemplate.trim().takeIf { it.isNotBlank() }

        val candidates = buildList {
            if (configuredPrimary != null) {
                add(resolveSearchUrl(configuredPrimary, cleanQuery))
            }
            if (isNewsIntent) {
                add("https://news.google.com/rss/search?q=$encoded&hl=en-US&gl=US&ceid=US:en")
                add("https://www.bing.com/news/search?q=$encoded&format=rss")
            }
            add("https://html.duckduckgo.com/html/?q=$encoded")
            add("https://www.bing.com/search?q=$encoded")
            if (!isNewsIntent) {
                add("https://news.google.com/rss/search?q=$encoded&hl=en-US&gl=US&ceid=US:en")
            }
        }.distinct()

        var chosen: WebPage? = null
        val previousTimeout = timeoutSeconds
        try {
            timeoutSeconds = minOf(timeoutSeconds, 10L)
            for (candidateUrl in candidates) {
                val attempt = try {
                    executeRequestWithRedirects(candidateUrl, method = "GET", payload = null, contentType = null)
                } catch (_: Exception) {
                    null
                }
                if (attempt != null) {
                    val lowerBody = attempt.contentText.lowercase()
                    val isJsStub = lowerBody.contains("enable javascript") ||
                        lowerBody.contains("javascript is required") ||
                        lowerBody.contains("if you are having trouble seeing or completing this challenge") ||
                        lowerBody.contains("please click here if you are not redirected") ||
                        (attempt.contentText.trim().length < 220 && attempt.elements.size < 5)
                    if (!isJsStub) {
                        chosen = attempt
                    } else if (chosen == null) {
                        chosen = attempt
                    }
                    if (!attempt.isSecurityChallenge && !isJsStub && attempt.statusCode in 200..399 && attempt.statusCode != 202) {
                        break
                    }
                }
            }
        } finally {
            timeoutSeconds = previousTimeout
        }

        val finalPage = chosen ?: navigate(candidates.first())
        lock.withLock {
            historyStack.add(finalPage.url)
        }
        currentPage = finalPage
        onPageChangedCallback?.invoke(finalPage, "Searched '${cleanQuery}' on ${finalPage.url}")
        checkAndTriggerTakeoverIfNeeded(finalPage)
        return finalPage
    }

    /**
     * Navigates to a specific URL, automatically managing cookies and following redirects.
     */
    fun navigate(url: String): WebPage {
        val targetUrl = normalizeUrl(url)
        lastAttemptedUrl = targetUrl
        // Clear any stale takeover state from a previous page before loading the new URL.
        takeoverState = null
        val driver = resolveLiveDriver()
        if (driver != null) {
            try {
                val snap = driver.navigate(targetUrl)
                if (snap.url.isNotBlank() || snap.elements.isNotEmpty() || snap.visibleText.isNotBlank()) {
                    return syncFromLiveSnapshot(snap, "Navigated to ${snap.url.ifBlank { targetUrl }}")
                }
            } catch (e: Exception) {
                logger.warning("[VirtualBrowser] Live driver navigate failed for $targetUrl (${e.message}); falling back to HTTP.")
            }
        }
        val page = executeRequestWithRedirects(targetUrl, method = "GET", payload = null, contentType = null)
        lock.withLock {
            historyStack.add(page.url)
        }
        currentPage = page
        onPageChangedCallback?.invoke(page, "Navigated to ${page.url}")

        checkAndTriggerTakeoverIfNeeded(page)
        return page
    }

    /**
     * Types text into a form input or textarea identified by element index, selector, or name.
     */
    fun type(target: String, text: String): WebPage {
        val driver = resolveLiveDriver()
        if (driver != null && currentPage != null) {
            val snap = driver.type(target = target, text = text, isSecret = false)
            return syncFromLiveSnapshot(snap, "Typed into $target: ${text.take(40)}")
        }
        val page = currentPage ?: throw IllegalStateException("No active page loaded in browser. Call navigate() first.")
        val elem = findElement(page, target) ?: throw IllegalArgumentException("Element not found on page for target: '$target'")

        elem.value = text

        // Update corresponding field in parent form if present
        for (form in page.forms) {
            val field = form.fields.find { it.name == elem.name }
            if (field != null) {
                field.value = text
            }
        }

        val label = if (elem.isSecret) "[secret]" else text.take(40)
        onPageChangedCallback?.invoke(page, "Typed into ${elem.name ?: target}: $label")
        return page
    }

    /**
     * Clicks an element. If it's a link, navigates to its destination.
     * If it's a submit button, submits its enclosing form.
     */
    fun click(target: String): WebPage {
        val driver = resolveLiveDriver()
        if (driver != null && currentPage != null) {
            val snap = driver.click(target)
            return syncFromLiveSnapshot(snap, "Clicked '$target'")
        }
        val page = currentPage ?: throw IllegalStateException("No active page loaded in browser. Call navigate() first.")
        val elem = findElement(page, target) ?: throw IllegalArgumentException("Element not found on page for target: '$target'")

        if (!elem.href.isNullOrBlank()) {
            val resolvedUrl = resolveRelativeUrl(page.url, elem.href)
            return navigate(resolvedUrl)
        }

        if (elem.type == "submit" || elem.tagName == "button") {
            return submit(elem.formId)
        }

        return page
    }

    /**
     * Submits a form on the current page with all populated field values.
     */
    fun submit(formTarget: String? = null): WebPage {
        val page = currentPage ?: throw IllegalStateException("No active page loaded in browser. Call navigate() first.")
        val form = if (!formTarget.isNullOrBlank()) {
            page.forms.find { it.id == formTarget || it.index.toString() == formTarget }
                ?: page.forms.firstOrNull()
        } else {
            page.forms.firstOrNull()
        } ?: throw IllegalStateException("No form available to submit on page: ${page.url}")

        val targetUrl = resolveRelativeUrl(page.url, form.action.ifBlank { page.url })

        val formData = form.fields.joinToString("&") { field ->
            val encodedName = urlEncode(field.name)
            val encodedValue = urlEncode(field.value)
            "$encodedName=$encodedValue"
        }

        val submittedPage = if (form.method.equals("GET", ignoreCase = true)) {
            val separator = if (targetUrl.contains("?")) "&" else "?"
            val fullUrl = if (formData.isNotBlank()) "$targetUrl$separator$formData" else targetUrl
            navigate(fullUrl)
        } else {
            val pageResult = executeRequestWithRedirects(
                targetUrl = targetUrl,
                method = "POST",
                payload = formData,
                contentType = "application/x-www-form-urlencoded"
            )
            lock.withLock {
                historyStack.add(pageResult.url)
            }
            currentPage = pageResult
            onPageChangedCallback?.invoke(pageResult, "Submitted form to ${pageResult.url}")
            checkAndTriggerTakeoverIfNeeded(pageResult)
            pageResult
        }

        return submittedPage
    }

    /**
     * Automatically retrieves stored credentials for the current page (or specified domain),
     * auto-fills username and password into the DOM login fields, marks secrets to prevent leaking
     * into LLM snapshots, and optionally submits the form.
     */
    fun autofillLogin(
        domainOrUrl: String? = null,
        formTarget: String? = null,
        autoSubmit: Boolean = true
    ): WebPage {
        val rawTarget = domainOrUrl?.trim().orEmpty()
        val desiredDomain = if (rawTarget.isNotBlank()) CookieJar.extractDomain(rawTarget) else ""
        val existingPage = currentPage
        val existingDomain = if (existingPage != null) CookieJar.extractDomain(existingPage.url) else ""

        val page = if (existingPage == null || (desiredDomain.isNotBlank() && !existingDomain.equals(desiredDomain, ignoreCase = true))) {
            val navUrl = if (rawTarget.isNotBlank()) {
                normalizeUrl(rawTarget)
            } else {
                throw IllegalStateException("No active page loaded in browser and no target domain/URL provided.")
            }
            navigate(navUrl)
        } else {
            existingPage
        }

        val targetDomain = desiredDomain.ifBlank { CookieJar.extractDomain(page.url) }

        val credential = passwordManager.findCredentialForUrl(page.url)
            ?: passwordManager.getCredential(targetDomain)
            ?: throw IllegalArgumentException("No stored credentials found in password manager for domain: '$targetDomain'")

        // If a live JS-executing WebView driver is available, inject credentials directly into the
        // rendered SPA DOM using React-safe native setters (never exposing the password to the LLM).
        val driver = resolveLiveDriver()
        if (driver != null) {
            val loginResult = driver.fillLoginAndSubmit(
                username = credential.username,
                password = credential.password,
                autoSubmit = autoSubmit
            )
            val updatedPage = syncFromLiveSnapshot(
                loginResult.snapshot,
                if (loginResult.clickedSubmit) "Submitted sign-in on $targetDomain" else "Opened sign-in on $targetDomain"
            )
            val stillHasPasswordField = updatedPage.elements.any { it.isSecret || it.type.equals("password", ignoreCase = true) }
            val stillOnLoginUrl = updatedPage.url.lowercase().let {
                it.contains("/login") || it.contains("/signin") || it.contains("/sign-in")
            }
            if (loginResult.alreadySignedIn) {
                lastLoginOutcomeMessage = "You are already signed into $targetDomain."
                return updatedPage
            } else if (!loginResult.filledUsername && !loginResult.filledPassword) {
                lastLoginOutcomeMessage = "Opened ${updatedPage.url}. I couldn't locate the sign-in form automatically — tap the Live Browser to complete sign-in."
                logger.info("[VirtualBrowser] Live driver could not locate login inputs on ${updatedPage.url}; requesting Live Browser handoff.")
                requestUserTakeover(
                    TakeoverReason.LOGIN_REQUIRED,
                    lastLoginOutcomeMessage,
                    targetUrl = updatedPage.url.ifBlank { page.url }
                )
            } else if (autoSubmit && (!loginResult.clickedSubmit || (stillOnLoginUrl && stillHasPasswordField))) {
                lastLoginOutcomeMessage = "Entered your saved credentials on $targetDomain, but the page remained on the sign-in screen (it may require verification, CAPTCHA, or updated credentials). Tap the Live Browser to finish signing in."
                requestUserTakeover(
                    TakeoverReason.LOGIN_REQUIRED,
                    lastLoginOutcomeMessage,
                    targetUrl = updatedPage.url.ifBlank { page.url }
                )
            } else if (autoSubmit) {
                lastLoginOutcomeMessage = "Signed into $targetDomain successfully."
            } else {
                lastLoginOutcomeMessage = "Filled your saved credentials on $targetDomain."
            }
            return updatedPage
        }

        // Find target form (static HTML fallback)
        val form = if (!formTarget.isNullOrBlank()) {
            page.forms.find { it.id == formTarget || it.index.toString() == formTarget }
        } else {
            // Find form containing password field
            page.forms.find { f -> f.fields.any { it.isSecret || it.type == "password" } }
                ?: page.forms.firstOrNull()
        }

        if (form == null) {
            logger.info("[VirtualBrowser] Loaded ${page.url} (dynamic JS login page). Requesting Live Browser handoff for $targetDomain.")
            requestUserTakeover(
                TakeoverReason.LOGIN_REQUIRED,
                "Loaded ${page.url}. This site renders its sign-in form dynamically; tap Live Browser to complete sign-in (credentials for $targetDomain are saved in Password Vault)."
            )
            return page
        }

        // Find username input field
        val userField = form.fields.find {
            it.name.contains("user", ignoreCase = true) ||
            it.name.contains("email", ignoreCase = true) ||
            it.name.contains("login", ignoreCase = true) ||
            it.type in listOf("text", "email")
        }

        // Find password input field
        val passField = form.fields.find {
            it.isSecret || it.type == "password" || it.name.contains("pass", ignoreCase = true)
        }

        if (userField != null) {
            userField.value = credential.username
            val domElem = page.elements.find { it.name == userField.name || it.elementId == userField.name }
            domElem?.value = credential.username
        }

        if (passField != null) {
            passField.value = credential.password
            val domElem = page.elements.find { it.name == passField.name || it.elementId == passField.name }
            if (domElem != null) {
                domElem.value = credential.password
            }
        }

        logger.info("[VirtualBrowser] Auto-filled credentials for user: ${credential.username} on domain: $targetDomain")
        onPageChangedCallback?.invoke(page, "Auto-filled credentials for $targetDomain")

        if (autoSubmit) {
            return submit(form.id ?: form.index.toString())
        }
        return page
    }

    /**
     * Navigates back in history stack.
     */
    fun back(): WebPage? {
        val prevUrl = lock.withLock {
            if (historyStack.size > 1) {
                historyStack.removeAt(historyStack.lastIndex) // Remove current
                historyStack.removeAt(historyStack.lastIndex) // Pop previous to re-navigate
            } else {
                null
            }
        }
        return prevUrl?.let { navigate(it) } ?: currentPage
    }

    /**
     * Reloads current page.
     */
    fun reload(): WebPage? {
        return currentPage?.url?.let { navigate(it) }
    }

    /**
     * Returns the current loaded page model.
     */
    fun getCurrentPage(): WebPage? = currentPage

    /**
     * Injects a parsed WebPage directly for unit testing and offline sandbox simulation.
     */
    fun loadPageForTest(page: WebPage) {
        loadedViaTestFixture = true
        currentPage = page
        onPageChangedCallback?.invoke(page, "Loaded ${page.url}")
    }

    /**
     * Produces a token-efficient text snapshot of the current page optimized for LLM reasoning.
     */
    fun getPageSnapshotForLlm(): String {
        val page = currentPage ?: return "No page loaded in VirtualBrowser. Use browser_navigate to load a web page."
        val sb = StringBuilder()

        sb.appendLine("=== BROWSER SNAPSHOT ===")
        sb.appendLine("Title: ${page.title}")
        sb.appendLine("URL: ${page.url}")
        sb.appendLine("Status: ${page.statusCode}")

        if (page.isSecurityChallenge) {
            sb.appendLine("⚠️ SECURITY CHALLENGE DETECTED: ${page.detectedChallengeType?.name}")
            if (page.detectedChallengeType == TakeoverReason.CAPTCHA_DETECTED) {
                val host = CookieJar.extractDomain(page.url).lowercase()
                val isStrictWafHost = STRICT_WAF_DOMAINS.any { host == it || host.endsWith(".$it") }
                if (isStrictWafHost) {
                    sb.appendLine("FAST-PIVOT GUIDANCE: '$host' enforces strict anti-bot/WebView blocking and often blocks even after manual takeover.")
                } else {
                    sb.appendLine("FAST-PIVOT GUIDANCE: This site returned a bot/WAF challenge.")
                }
                sb.appendLine("- If the user did NOT explicitly require this exact website (e.g. general job search, news, weather, prices, research): DO NOT retry this domain and DO NOT call request_takeover. Pivot immediately to open/structured sources (search snippets, RSS/Atom feeds, public job boards like USAJobs/Remotive/Greenhouse/Lever/company career pages, Wikipedia, Open-Meteo, etc.).")
                sb.appendLine("- Only call request_takeover if the user explicitly asked to access or sign into this specific website. If embedded browser access remains blocked, advise the user they can open it in their device's Chrome/Edge browser and use Share -> Aegin.")
            } else {
                sb.appendLine("Action required: Agent must request user takeover to solve challenge.")
            }
        }

        sb.appendLine("\n--- INTERACTIVE ELEMENTS ---")
        if (page.elements.isEmpty()) {
            sb.appendLine("(No interactive elements found on this page)")
        } else {
            for (elem in page.elements) {
                val tagInfo = elem.tagName.uppercase()
                val typeInfo = if (elem.type != null) " (${elem.type})" else ""
                val nameInfo = if (elem.name != null) " name=\"${elem.name}\"" else ""
                val idInfo = if (elem.elementId != null) " id=\"${elem.elementId}\"" else ""
                val phInfo = if (!elem.placeholder.isNullOrBlank()) " placeholder=\"${elem.placeholder}\"" else ""
                val valInfo = if (elem.isSecret) " [SECRET]" else if (!elem.value.isNullOrBlank()) " value=\"${elem.value}\"" else ""
                val textInfo = if (elem.text.isNotBlank() && elem.text != elem.placeholder) " text=\"${elem.text.take(40)}\"" else ""
                val hrefInfo = if (!elem.href.isNullOrBlank()) " href=\"${elem.href}\"" else ""

                sb.appendLine("[${elem.index}] $tagInfo$typeInfo$nameInfo$idInfo$phInfo$valInfo$textInfo$hrefInfo")
            }
        }

        sb.appendLine("\n--- MAIN PAGE CONTENT ---")
        val lines = page.contentText.lines().take(40)
        for (l in lines) {
            if (l.isNotBlank()) sb.appendLine(l)
        }
        if (page.contentText.lines().size > 40) {
            sb.appendLine("... [Content truncated for brevity] ...")
        }

        return sb.toString()
    }

    /**
     * Escalates control to the user when facing CAPTCHA, 2FA/MFA, or ambiguous barriers.
     */
    @kotlin.jvm.JvmOverloads
    fun requestUserTakeover(
        reason: TakeoverReason,
        message: String,
        targetUrl: String? = null
    ): UserTakeoverState {
        val page = currentPage
        val urlFromMessage = Regex("https?://[^\\s)\"'>]+", RegexOption.IGNORE_CASE)
            .find(message)
            ?.value
            ?.trimEnd('.', ',', ';', ')')
            .orEmpty()
        val bareDomainFromMessage = if (urlFromMessage.isBlank()) {
            Regex("""\b([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*\.(?:com|org|net|io|ai|app|dev|co|gov|edu|ca|uk)(?:/[^\s,;!?"')]*)?)""", RegexOption.IGNORE_CASE)
                .find(message)
                ?.groupValues
                ?.getOrNull(1)
                ?.trimEnd('.', ',', ';', ')')
                ?.let { normalizeUrl(it) }
                .orEmpty()
        } else {
            ""
        }
        val resolvedUrl = targetUrl?.trim()?.takeIf { it.isNotBlank() }?.let { normalizeUrl(it) }
            ?: page?.url?.takeIf { it.isNotBlank() }
            ?: urlFromMessage.takeIf { it.isNotBlank() }
            ?: bareDomainFromMessage.takeIf { it.isNotBlank() }
            ?: lastAttemptedUrl
        if (resolvedUrl.isNotBlank()) {
            lastAttemptedUrl = resolvedUrl
        }
        val state = UserTakeoverState(
            status = TakeoverStatus.WAITING_FOR_USER_CONTROL.name,
            reason = reason.name,
            message = message,
            currentUrl = resolvedUrl,
            targetDomain = resolvedUrl.takeIf { it.isNotBlank() }?.let { CookieJar.extractDomain(it) } ?: "",
            timestampMs = Clock.System.now().toEpochMilliseconds(),
            activeSessionId = Uuid.randomUuid()
        )
        this.takeoverState = state
        onTakeoverCallback?.invoke(state)
        logger.warning("[VirtualBrowser] Handoff initiated to User for reason: ${reason.name} url=$resolvedUrl - $message")
        return state
    }

    /**
     * Clears any active takeover pause state (e.g., when the user manually takes over control).
     */
    fun clearTakeoverState() {
        takeoverState = null
    }

    /**
     * Resumes autonomous execution after the user has completed verification in the interactive webview/browser.
     */
    fun resumeFromUserTakeover(newCookies: List<BrowserCookie>? = null, resumeUrl: String? = null): WebPage {
        if (!newCookies.isNullOrEmpty()) {
            cookieJar.addAll(newCookies)
            logger.info("[VirtualBrowser] Ingested ${newCookies.size} updated session cookies from user takeover.")
        }

        takeoverState = null
        val target = resumeUrl ?: currentPage?.url ?: throw IllegalStateException("No URL to resume browsing.")
        logger.info("[VirtualBrowser] Resuming autonomous agent execution at: $target")
        val page = navigate(target)
        onPageChangedCallback?.invoke(page, "Resumed agent control at ${page.url}")
        return page
    }

    /**
     * Synchronizes live WebView cookies, URL, and DOM HTML after user interaction in the
     * large takeover window without losing session authentication.
     */
    fun updateFromLiveWebView(
        url: String,
        title: String? = null,
        cookieHeader: String? = null,
        rawHtml: String? = null,
        resumeControl: Boolean = false
    ): WebPage? {
        val normalized = normalizeUrl(url)
        lastAttemptedUrl = normalized
        val domain = CookieJar.extractDomain(normalized)
        if (!cookieHeader.isNullOrBlank() && domain.isNotBlank()) {
            val cookies = cookieHeader.split(";")
                .mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) null else BrowserCookie(
                        name = part.substring(0, eq).trim(),
                        value = part.substring(eq + 1).trim(),
                        domain = domain
                    )
                }
            if (cookies.isNotEmpty()) {
                cookieJar.addAll(cookies)
            }
        }
        if (resumeControl) {
            takeoverState = null
        }
        val updatedPage = if (!rawHtml.isNullOrBlank()) {
            val parsed = HtmlParser.parse(normalized, 200, rawHtml, emptyMap())
            val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: parsed.title
            parsed.copy(title = resolvedTitle).also { p ->
                currentPage = p
                lock.withLock {
                    if (historyStack.lastOrNull() != p.url) historyStack.add(p.url)
                }
            }
        } else if (resumeControl) {
            val driver = resolveLiveDriver()
            val liveSnap = driver?.snapshot()
            if (liveSnap != null && liveSnap.error == null && liveSnap.url.isNotBlank()) {
                syncFromLiveSnapshot(liveSnap, "Resumed agent control at ${liveSnap.url}")
            } else if (currentPage?.url != normalized) {
                navigate(normalized)
            } else {
                currentPage
            }
        } else if (currentPage?.url != normalized) {
            navigate(normalized)
        } else {
            currentPage
        }
        val actionLabel = if (!updatedPage?.title.isNullOrBlank()) {
            "${updatedPage?.title} • $normalized"
        } else {
            normalized
        }
        onPageChangedCallback?.invoke(updatedPage, actionLabel)
        return updatedPage
    }

    private fun executeRequestWithRedirects(
        targetUrl: String,
        method: String,
        payload: String?,
        contentType: String?
    ): WebPage {
        var currentUrl = targetUrl
        var currentMethod = method
        var currentPayload = payload
        var currentContentType = contentType
        var redirectCount = 0

        var lastResponse: PlatformHttpResponse? = null

        while (redirectCount < MAX_REDIRECTS) {
            val headers = mutableMapOf(
                "User-Agent" to userAgent,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "en-US,en;q=0.9"
            )

            val cookieHeader = cookieJar.getCookieHeader(currentUrl)
            if (!cookieHeader.isNullOrBlank()) {
                headers["Cookie"] = cookieHeader
            }

            val response = httpRequestOverride?.invoke(
                currentUrl,
                currentMethod,
                currentPayload,
                currentContentType,
                headers
            ) ?: httpEngine.execute(
                url = currentUrl,
                method = currentMethod,
                payload = currentPayload,
                contentType = currentContentType,
                headers = headers,
                timeoutSeconds = timeoutSeconds
            )
            lastResponse = response

            // Record any new cookies from response
            cookieJar.parseResponseCookies(currentUrl, response.headers)

            // Follow HTTP Redirects (301, 302, 303, 307, 308)
            if (response.statusCode in listOf(301, 302, 303, 307, 308)) {
                val location = response.headers.entries
                    .firstOrNull { it.key.equals("Location", ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()

                if (!location.isNullOrBlank()) {
                    val nextUrl = resolveRelativeUrl(currentUrl, location)
                    redirectCount++
                    currentUrl = nextUrl

                    // 303 always converts to GET. 301 and 302 typically convert POST to GET in browser standards.
                    if (response.statusCode == 303 || ((response.statusCode == 301 || response.statusCode == 302) && currentMethod == "POST")) {
                        currentMethod = "GET"
                        currentPayload = null
                        currentContentType = null
                    }
                    continue
                }
            }

            break
        }

        val resp = lastResponse ?: throw Exception("Failed to receive response from: $targetUrl")
        val rawHtml = resp.body ?: ""
        return HtmlParser.parse(currentUrl, resp.statusCode, rawHtml, resp.headers)
    }

    private fun findElement(page: WebPage, target: String): InteractiveElement? {
        val trimmed = target.trim().removePrefix("[").removeSuffix("]")

        // 1. By Index
        val index = trimmed.toIntOrNull()
        if (index != null) {
            return page.elements.find { it.index == index }
        }

        // 2. By ID (#submit)
        val idTarget = if (trimmed.startsWith("#")) trimmed.substring(1) else trimmed
        val byId = page.elements.find { it.elementId.equals(idTarget, ignoreCase = true) }
        if (byId != null) return byId

        // 3. By Name
        val byName = page.elements.find { it.name.equals(trimmed, ignoreCase = true) }
        if (byName != null) return byName

        // 4. By Text
        return page.elements.find { it.text.contains(trimmed, ignoreCase = true) }
    }

    private fun checkAndTriggerTakeoverIfNeeded(page: WebPage) {
        if (page.isSecurityChallenge && page.detectedChallengeType != null) {
            requestUserTakeover(
                reason = page.detectedChallengeType,
                message = "Automated browsing encountered a ${page.detectedChallengeType.name} challenge on ${page.url}. Please complete verification in browser."
            )
        }
    }

    private fun normalizeUrl(url: String): String {
        return if (!url.startsWith("http://") && !url.startsWith("https://")) {
            "https://$url"
        } else {
            url
        }
    }

    private fun resolveRelativeUrl(baseUrl: String, relative: String): String {
        if (relative.startsWith("http://") || relative.startsWith("https://")) {
            return relative
        }
        val baseClean = if (baseUrl.endsWith("/")) baseUrl.dropLast(1) else baseUrl
        val domain = CookieJar.extractDomain(baseUrl)
        val scheme = if (baseUrl.startsWith("http://")) "http://" else "https://"

        return if (relative.startsWith("/")) {
            "$scheme$domain$relative"
        } else {
            val lastSlash = baseClean.lastIndexOf('/')
            val parentPath = if (lastSlash > 8) baseClean.substring(0, lastSlash + 1) else "$scheme$domain/"
            "$parentPath$relative"
        }
    }

    private fun urlEncode(value: String): String {
        return value
            .replace("%", "%25")
            .replace(" ", "%20")
            .replace("&", "%26")
            .replace("=", "%3D")
            .replace("+", "%2B")
            .replace("?", "%3F")
            .replace("#", "%23")
    }
}
