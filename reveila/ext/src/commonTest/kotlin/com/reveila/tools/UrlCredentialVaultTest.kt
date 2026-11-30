package com.reveila.tools

import com.reveila.ai.ReveilaToolCoordinator
import com.reveila.crypto.Cryptographer
import com.reveila.safety.SecretManager
import com.reveila.service.DataService
import com.reveila.system.BasePlatformAdapter
import com.reveila.system.Context
import com.reveila.system.PlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Proxy
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.logging.PlatformLogger
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class UrlCredentialVaultTest {

    private fun freshDir(tag: String): String {
        val dir = "./build/tmp/url-cred-$tag-${PlatformSystem.currentTimeMillis()}"
        val fs = PlatformFileSystem()
        if (fs.exists(dir)) fs.delete(dir, recursive = true)
        fs.createDirectories(dir)
        return dir
    }

    private fun buildStartedSecretManager(dir: String): SecretManager {
        val fs = PlatformFileSystem()
        val configsDir = fs.resolve(dir, "configs")
        fs.createDirectories(configsDir)
        fs.writeText(fs.resolve(configsDir, "reveila.properties"), "system.name=VaultTest\n", append = false)
        val props = Properties(
            mapOf(
                "system.home" to dir,
                "data.dir" to fs.resolve(dir, "data")
            )
        )
        val adapter = BasePlatformAdapter(props)
        val dataService = DataService()
        val sm = SecretManager()
        val dsProxy = object : Proxy {
            override fun getName(): String = "DataService"
            override fun getRequiredRoles(): List<String> = emptyList()
            override fun invoke(methodName: String, args: Array<out Any?>?): Any? {
                return when (methodName) {
                    "getRepository" -> dataService.getRepository(args?.firstOrNull()?.toString().orEmpty())
                    else -> null
                }
            }
            override fun getInstance(): Any = dataService
        }
        val ctx = object : Context {
            override fun getLogger(): PlatformLogger? = null
            override fun getProxy(name: String): Proxy = dsProxy
            override val properties: Properties = props
            override val platformAdapter: PlatformAdapter = adapter
            override val cryptographer: Cryptographer? = adapter.getCryptographer()
        }
        dataService.context = ctx
        dataService.start()
        sm.context = ctx
        sm.start()
        return sm
    }

    @Test
    fun storesUrlLinkedLoginAndApiKeyEncryptedWithoutEchoingPlaintext() {
        val dir = freshDir("vault")
        val sm = buildStartedSecretManager(dir)
        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { sm },
            downloadManagerProvider = { null }
        )

        // 1. Store URL-linked Username + Password
        val loginJson = coordinator.handleSecretVaultUserAction(
            action = "store_credential",
            key = "",
            value = "SuperSecretP@ss123!",
            category = "WEBSITE_LOGIN",
            domain = "https://portal.acme.com/login",
            username = "alice@acme.com"
        )
        assertFalse(loginJson.contains("SuperSecretP@ss123!"), "Vault receipt must never echo plaintext password")
        val loginMap = JsonUtil.parseJsonStringToMap(loginJson)
        assertEquals(true, loginMap["ok"])
        assertEquals("portal.acme.com", loginMap["domain"])
        assertEquals("SEC:web:portal.acme.com", loginMap["secretRef"])

        // Verify stored in both PasswordManager (for browser/agent autofill) and SecretManager
        val savedCred = coordinator.passwordManager.findCredentialForUrl("https://portal.acme.com/dashboard")
        assertNotNull(savedCred)
        assertEquals("alice@acme.com", savedCred.username)
        assertEquals("SuperSecretP@ss123!", savedCred.password)
        assertEquals("SuperSecretP@ss123!", sm.getSecret("web:portal.acme.com"))

        // 2. Store URL-linked API Key
        val apiJson = coordinator.handleSecretVaultUserAction(
            action = "store_credential",
            key = "",
            value = "sk_live_9876543210abcdef",
            category = "API_KEY",
            domain = "https://api.stripe.com/v1/charges",
            username = ""
        )
        assertFalse(apiJson.contains("sk_live_9876543210abcdef"), "Vault receipt must never echo plaintext API key")
        val apiMap = JsonUtil.parseJsonStringToMap(apiJson)
        assertEquals(true, apiMap["ok"])
        assertEquals("api:api.stripe.com", apiMap["secretKey"])
        assertEquals("SEC:api:api.stripe.com", apiMap["secretRef"])
        assertEquals("sk_live_9876543210abcdef", sm.getSecret("api:api.stripe.com"))
    }

    @Test
    fun autofillLoginAutoNavigatesToTargetDomainAndHandlesDynamicLoginPage() {
        val dir = freshDir("signin-flow")
        val sm = buildStartedSecretManager(dir)
        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { sm },
            downloadManagerProvider = { null }
        )

        var navigatedUrl = ""
        coordinator.virtualBrowser.httpRequestOverride = { url, method, _, _, _ ->
            if (method == "GET") navigatedUrl = url
            com.reveila.service.PlatformHttpResponse(
                statusCode = 200,
                headers = emptyMap(),
                body = """<html><head><title>Weather.com Sign In</title></head><body><form id="loginForm" action="/auth"><input type="email" name="email"/><input type="password" name="password"/><button type="submit">Sign In</button></form></body></html>"""
            )
        }

        // 1. Before credentials are saved, authorizeAndExecute must pause with WEBSITE_LOGIN credential card
        val session = com.reveila.ai.AgentSession("sess-weather", "trace-weather", spaceId = "main-space")
        val toolCall = mapOf(
            "name" to "virtual_browser",
            "arguments" to mapOf("action" to "login", "domain" to "weather.com", "url" to "https://weather.com", "submit" to true)
        )
        var capturedRequestId = ""
        try {
            coordinator.authorizeAndExecute(toolCall, session, "alice", null, requireInteractiveAuth = true)
        } catch (sec: com.reveila.error.SecurityException) {
            val msg = sec.message.orEmpty()
            assertEquals(true, msg.startsWith("APPROVAL_REQUIRED|"))
            capturedRequestId = msg.split("|")[1]
        }
        assertEquals(true, capturedRequestId.isNotBlank())
        val pending = ToolActivityHub.getSnapshot().pendingAuthorization
        assertNotNull(pending)
        assertEquals(true, pending.requiresCredentials)
        assertEquals("WEBSITE_LOGIN", pending.credentialType)
        assertEquals("weather.com", pending.credentialDomain)

        // 2. User submits credentials in the card -> saves encrypted, auto-navigates to https://weather.com, and signs in
        val resolution = coordinator.resolvePendingAuthorization(
            requestId = capturedRequestId,
            decision = "APPROVE_ONCE",
            approverId = "alice",
            username = "alice@weather.com",
            password = "WeatherSecretPassword!"
        )
        assertEquals(true, resolution.approved)
        assertEquals("https://weather.com", navigatedUrl)
        assertFalse(resolution.toolOutput.contains("WeatherSecretPassword!"))
        assertEquals("alice@weather.com", coordinator.passwordManager.getCredential("weather.com")?.username)
    }
}
