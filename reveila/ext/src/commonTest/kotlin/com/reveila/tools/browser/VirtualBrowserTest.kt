package com.reveila.tools.browser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VirtualBrowserTest {

    @Test
    fun testHtmlParserFormsAndElements() {
        val html = """
            <!DOCTYPE html>
            <html>
            <head><title>Reveila Portal Login</title></head>
            <body>
                <h1>Welcome Back</h1>
                <p>Please enter your credentials to access your dashboard.</p>
                <form id="loginForm" action="/auth/login" method="POST">
                    <input type="text" name="username" placeholder="Username or Email" id="user-input" />
                    <input type="password" name="password" placeholder="Password" />
                    <input type="checkbox" name="rememberMe" value="true" /> Remember Me
                    <button type="submit" id="submit-btn">Sign In</button>
                </form>
                <a href="/reset-password">Forgot Password?</a>
            </body>
            </html>
        """.trimIndent()

        val page = HtmlParser.parse("https://portal.reveila.com/login", 200, html, emptyMap())

        assertEquals("Reveila Portal Login", page.title)
        assertFalse(page.isSecurityChallenge)

        // Verify forms
        assertEquals(1, page.forms.size)
        val form = page.forms[0]
        assertEquals("/auth/login", form.action)
        assertEquals("POST", form.method)

        // Verify elements
        assertTrue(page.elements.isNotEmpty())
        val userInput = page.elements.find { it.name == "username" }
        assertNotNull(userInput)
        assertEquals("user-input", userInput.elementId)
        assertTrue(userInput.isInputField)

        val passInput = page.elements.find { it.name == "password" }
        assertNotNull(passInput)
        assertTrue(passInput.isSecret)

        val submitBtn = page.elements.find { it.elementId == "submit-btn" }
        assertNotNull(submitBtn)
        assertTrue(submitBtn.isClickable)

        val link = page.elements.find { it.tagName == "a" }
        assertNotNull(link)
        assertEquals("/reset-password", link.href)
    }

    @Test
    fun testSecurityChallengeDetection() {
        val captchaHtml = """
            <html>
            <head><title>Security Check</title></head>
            <body>
                <p>Verify you are human to proceed.</p>
                <div class="g-recaptcha" data-sitekey="12345"></div>
            </body>
            </html>
        """.trimIndent()

        val page = HtmlParser.parse("https://protected.com/challenge", 403, captchaHtml, emptyMap())
        assertTrue(page.isSecurityChallenge)
        assertEquals(TakeoverReason.CAPTCHA_DETECTED, page.detectedChallengeType)

        val mfaHtml = """
            <html>
            <head><title>Two-Factor Authentication</title></head>
            <body>
                <p>Please enter the 6-digit code from your authenticator app.</p>
                <input type="text" name="otp" />
            </body>
            </html>
        """.trimIndent()

        val mfaPage = HtmlParser.parse("https://protected.com/2fa", 200, mfaHtml, emptyMap())
        assertTrue(mfaPage.isSecurityChallenge)
        assertEquals(TakeoverReason.MFA_OTP_REQUIRED, mfaPage.detectedChallengeType)

        val ddgBotHtml = """
            <html><head><title>DuckDuckGo</title></head><body>
            <p>Unfortunately, bots use DuckDuckGo too. Please complete the following challenge to confirm this search was made by a human.</p>
            <button name="challenge-submit">Submit</button>
            </body></html>
        """.trimIndent()
        val ddgPage = HtmlParser.parse("https://html.duckduckgo.com/html/?q=news", 202, ddgBotHtml, emptyMap())
        assertTrue(ddgPage.isSecurityChallenge)
        assertEquals(TakeoverReason.CAPTCHA_DETECTED, ddgPage.detectedChallengeType)

        // Normal rich webpage that merely embeds reCAPTCHA/WebAuthn scripts must NOT falsely trigger CAPTCHA_DETECTED
        val fillerParagraph = "Current weather forecast, hourly updates, radar maps, and career opportunities at The Weather Company. ".repeat(25)
        val normalSiteHtml = """
            <html>
            <head>
                <title>Weather.com - National and Local Weather Radar</title>
                <script src="https://www.google.com/recaptcha/api.js?render=explicit"></script>
                <script>window.__webauthn = true; const hcaptcha = null;</script>
            </head>
            <body>
                <main><h1>Weather Forecast</h1><p>$fillerParagraph</p></main>
                <footer>This site is protected by reCAPTCHA and the Google Privacy Policy applies.</footer>
            </body>
            </html>
        """.trimIndent()
        val normalPage = HtmlParser.parse("https://weather.com", 200, normalSiteHtml, emptyMap())
        assertFalse(normalPage.isSecurityChallenge, "Normal webpage with reCAPTCHA script/footer must not trigger false CAPTCHA_DETECTED")
    }

    @Test
    fun testCookieJarManagement() {
        val jar = CookieJar()
        val headers = mapOf(
            "Set-Cookie" to listOf(
                "session_id=reveila_sess_999; Domain=reveila.com; Path=/; Secure; HttpOnly",
                "pref_theme=dark; Domain=.reveila.com; Path=/"
            )
        )

        jar.parseResponseCookies("https://reveila.com/dashboard", headers)

        val cookieHeader = jar.getCookieHeader("https://portal.reveila.com/api/data")
        assertNotNull(cookieHeader)
        assertTrue(cookieHeader.contains("pref_theme=dark"))

        // JSON serialization
        val json = jar.toJson()
        assertTrue(json.contains("reveila_sess_999"))

        val restoredJar = CookieJar()
        restoredJar.fromJson(json)
        assertEquals(2, restoredJar.getAllCookies().size)
    }

    @Test
    fun testVirtualBrowserToolExecution() {
        val tool = VirtualBrowserTool()
        assertEquals("virtual_browser", tool.getName())

        // Test snapshot on empty browser
        val snapshot = tool.execute(mapOf("action" to "snapshot"))
        assertTrue(snapshot.contains("No page loaded"))

        // Test search description and validation
        assertTrue(tool.getDescription().contains("\"action\": \"search\""))
        val missingQuery = tool.execute(mapOf("action" to "search"))
        assertTrue(missingQuery.contains("Error: 'query' parameter is required"))

        // Test user takeover escalation command
        val takeoverResult = tool.execute(
            mapOf(
                "action" to "request_takeover",
                "reason" to "CAPTCHA_DETECTED",
                "message" to "Cloudflare Turnstile challenge encountered."
            )
        )
        assertTrue(takeoverResult.contains("USER TAKEOVER INITIATED"))
        assertTrue(takeoverResult.contains("CAPTCHA_DETECTED"))
    }

    @Test
    fun testConfigurableSearchUrlResolution() {
        val browser = VirtualBrowser()

        assertEquals(
            "https://html.duckduckgo.com/html/?q=ai%20news",
            browser.resolveSearchUrl("https://html.duckduckgo.com/html/?q={query}", "ai news")
        )
        assertEquals(
            "https://searx.example.org/search?q=world%20headlines",
            browser.resolveSearchUrl("https://searx.example.org/search?q=", "world headlines")
        )
        assertEquals(
            "https://news.ycombinator.com",
            browser.resolveSearchUrl("https://news.ycombinator.com", "tech brief")
        )
        assertEquals(
            "https://www.reuters.com",
            browser.resolveSearchUrl("www.reuters.com", "finance")
        )
    }

    @Test
    fun testRssFeedParsedAsInteractiveHtmlPage() {
        val rssXml = "\uFEFF" + """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>AI Security News</title>
                <item>
                  <title>New Sovereign AI Guardrails Released</title>
                  <link>https://example.com/articles/guardrails</link>
                  <pubDate>Thu, 19 Nov 2026 12:00:00 GMT</pubDate>
                  <source>TechDaily</source>
                  <description>&lt;a href="https://example.com/articles/guardrails"&gt;Overview of local-first agentic security controls.&lt;/a&gt;</description>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        val page = HtmlParser.parse(
            url = "https://news.google.com/rss/search?q=ai+security",
            statusCode = 200,
            rawHtml = rssXml,
            headers = emptyMap()
        )

        assertEquals("AI Security News", page.title)
        assertTrue(page.rawHtml.contains("<!-- reveila-feed-html -->"))
        assertTrue(page.rawHtml.contains("<!DOCTYPE html>"))
        assertTrue(page.rawHtml.contains("https://example.com/articles/guardrails"))
        assertTrue(!page.contentText.contains("<a href"))
        assertTrue(page.elements.any { it.tagName == "a" && it.href == "https://example.com/articles/guardrails" })
        assertTrue(page.contentText.contains("New Sovereign AI Guardrails Released"))
    }

    @Test
    fun testFastWafPivotGuidanceForStrictDomain() {
        val browser = VirtualBrowser()
        val indeedBlocked = HtmlParser.parse(
            url = "https://www.indeed.com/jobs?q=enterprise+architect",
            statusCode = 403,
            rawHtml = "<html><head><title>Just a moment...</title></head><body>Verify you are human</body></html>",
            headers = emptyMap()
        )
        browser.loadPageForTest(indeedBlocked)
        val snapshot = browser.getPageSnapshotForLlm()

        assertTrue(snapshot.contains("SECURITY CHALLENGE DETECTED: CAPTCHA_DETECTED"))
        assertTrue(snapshot.contains("FAST-PIVOT GUIDANCE"))
        assertTrue(snapshot.contains("www.indeed.com"))
        assertTrue(snapshot.contains("DO NOT retry this domain and DO NOT call request_takeover"))
        assertTrue(snapshot.contains("Share -> Aegin"))
    }
}
