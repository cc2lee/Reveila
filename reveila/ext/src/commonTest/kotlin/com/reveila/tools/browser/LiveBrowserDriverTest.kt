package com.reveila.tools.browser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveBrowserDriverTest {

    @Test
    fun liveDriverEnablesSpaObservationClickingAndZeroTrustLogin() {
        val clickedTargets = mutableListOf<String>()
        var injectedUser = ""
        var injectedPass = ""
        var submittedLogin = false

        val fakeSpaDriver = object : LiveBrowserDriver {
            private var state = "HOME"

            override fun navigate(url: String, timeoutMs: Long): LiveBrowserDomSnapshot {
                state = "HOME"
                return LiveBrowserDomSnapshot(
                    url = "https://weather.com/",
                    title = "Weather.com",
                    visibleText = "Current Weather Forecast • Log In",
                    elements = listOf(
                        LiveBrowserDomElement(index = 1, tagName = "button", text = "Log In", isClickable = true),
                        LiveBrowserDomElement(index = 2, tagName = "a", text = "Careers", href = "/careers", isClickable = true)
                    )
                )
            }

            override fun snapshot(timeoutMs: Long): LiveBrowserDomSnapshot = navigate("https://weather.com/", timeoutMs)

            override fun click(target: String, timeoutMs: Long): LiveBrowserDomSnapshot {
                clickedTargets.add(target)
                state = "LOGIN_MODAL"
                return LiveBrowserDomSnapshot(
                    url = "https://weather.com/login",
                    title = "Sign In - Weather.com",
                    visibleText = "Sign In to The Weather Channel",
                    elements = listOf(
                        LiveBrowserDomElement(index = 1, tagName = "input", type = "email", placeholder = "Email", isInputField = true),
                        LiveBrowserDomElement(index = 2, tagName = "input", type = "password", placeholder = "Password", isInputField = true, isSecret = true),
                        LiveBrowserDomElement(index = 3, tagName = "button", type = "submit", text = "Sign In", isClickable = true)
                    )
                )
            }

            override fun type(target: String, text: String, isSecret: Boolean, timeoutMs: Long): LiveBrowserDomSnapshot =
                snapshot(timeoutMs)

            override fun fillLoginAndSubmit(
                username: String,
                password: String,
                autoSubmit: Boolean,
                timeoutMs: Long
            ): LiveBrowserLoginResult {
                injectedUser = username
                injectedPass = password
                submittedLogin = autoSubmit
                state = "LOGGED_IN"
                return LiveBrowserLoginResult(
                    filledUsername = true,
                    filledPassword = true,
                    clickedSubmit = autoSubmit,
                    clickedLoginTrigger = true,
                    message = "Credentials injected and Sign In submitted.",
                    snapshot = LiveBrowserDomSnapshot(
                        url = "https://weather.com/dashboard",
                        title = "Welcome, Alice - Weather.com",
                        visibleText = "Signed in as alice@weather.com",
                        cookieHeader = "twc_session=auth_ok_123",
                        elements = listOf(
                            LiveBrowserDomElement(index = 1, tagName = "button", text = "Account", isClickable = true)
                        )
                    )
                )
            }

            override fun back(timeoutMs: Long): LiveBrowserDomSnapshot = snapshot(timeoutMs)
            override fun reload(timeoutMs: Long): LiveBrowserDomSnapshot = snapshot(timeoutMs)
        }

        val browser = VirtualBrowser().apply {
            liveDriver = fakeSpaDriver
            passwordManager.saveCredential("weather.com", "alice@weather.com", "SuperSecretWeatherPass!")
        }

        // 1. Navigate to SPA homepage -> LLM sees rendered [1] button "Log In"
        browser.navigate("https://weather.com")
        val homeSnapshot = browser.getPageSnapshotForLlm()
        assertTrue(homeSnapshot.contains("Log In"), "LLM snapshot should show JS-rendered Log In button")

        // 2. Click [1] -> opens React login modal
        browser.click("1")
        assertEquals(listOf("1"), clickedTargets)
        val modalSnapshot = browser.getPageSnapshotForLlm()
        assertTrue(modalSnapshot.contains("Sign In"), "LLM snapshot should show opened Sign In modal")

        // 3. Zero-trust autofillLogin -> injects decrypted credentials directly into WebView, never leaks password
        browser.autofillLogin("weather.com", autoSubmit = true)
        assertEquals("alice@weather.com", injectedUser)
        assertEquals("SuperSecretWeatherPass!", injectedPass)
        assertTrue(submittedLogin)

        val postLoginSnapshot = browser.getPageSnapshotForLlm()
        assertTrue(postLoginSnapshot.contains("Welcome, Alice"))
        assertFalse(postLoginSnapshot.contains("SuperSecretWeatherPass!"), "Password must never appear in LLM snapshot")
        assertTrue(browser.cookieJar.getCookieHeader("https://weather.com/dashboard")?.contains("twc_session=auth_ok_123") == true)
    }
}
