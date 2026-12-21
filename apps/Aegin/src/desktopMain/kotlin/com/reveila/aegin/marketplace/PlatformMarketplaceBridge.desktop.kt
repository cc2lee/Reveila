package com.reveila.aegin.marketplace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.UUID

/**
 * Desktop (Windows/macOS/Linux) implementation backed by Stripe Checkout in the system browser
 * + local RVL1 offline entitlement sync.
 */
actual object PlatformMarketplaceBridge {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val configDir: File
        get() = File(System.getProperty("user.home"), ".aegin").apply { if (!exists()) mkdirs() }

    actual fun getDeviceId(): String {
        val f = File(configDir, "device-id.txt")
        if (f.exists()) {
            val saved = runCatching { f.readText().trim() }.getOrNull()
            if (!saved.isNullOrBlank()) return saved
        }
        val generated = "desk-${UUID.randomUUID()}"
        runCatching { f.writeText(generated) }
        return generated
    }

    actual fun getDefaultMarketplaceBaseUrl(): String {
        return System.getenv("REVEILA_MARKETPLACE_BASE_URL")?.trim()?.takeIf { it.isNotEmpty() }
            ?: "https://api.reveila.com"
    }

    actual fun isGooglePlayBillingSupported(): Boolean = false

    actual fun openExternalUrl(url: String): Boolean {
        return try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    actual fun openSubscriptionManagement(): Boolean {
        return openExternalUrl("https://reveila.com/account/billing")
    }

    actual suspend fun httpGet(url: String, bearerToken: String?): Pair<Int, String> =
        JvmMarketplaceHttp.get(url, bearerToken)

    actual suspend fun httpPostJson(url: String, jsonBody: String, bearerToken: String?): Pair<Int, String> =
        JvmMarketplaceHttp.postJson(url, jsonBody, bearerToken)

    actual suspend fun queryLocalizedPrices(
        productIds: List<String>,
        subscriptionIds: List<String>
    ): Map<String, String> = emptyMap()

    actual suspend fun launchPurchase(
        productId: String,
        isSubscription: Boolean,
        accountId: String,
        marketplaceBaseUrl: String
    ): PlatformPurchaseOutcome {
        val cleanBase = marketplaceBaseUrl.trimEnd('/')
        val body = buildJsonObject {
            put("deviceId", getDeviceId())
            put("productId", productId)
            if (accountId.isNotBlank()) put("accountId", accountId.trim())
        }.toString()
        val (code, resp) = httpPostJson("$cleanBase/v1/billing/stripe/checkout", body)
        val obj = runCatching { json.parseToJsonElement(resp).jsonObject }.getOrNull()
        val checkoutUrl = obj?.get("checkoutUrl")?.jsonPrimitive?.contentOrNull.orEmpty()
        if (code in 200..299 && checkoutUrl.isNotBlank()) {
            openExternalUrl(checkoutUrl)
            return PlatformPurchaseOutcome(
                ok = true,
                productId = productId,
                isSubscription = isSubscription,
                launchedExternalUrl = true,
                message = "Opened Stripe Checkout in your browser."
            )
        }
        val err = obj?.get("error")?.jsonPrimitive?.contentOrNull
            ?: "Stripe checkout unavailable (HTTP $code). You can also activate an RVL1 license key directly."
        return PlatformPurchaseOutcome(ok = false, message = err)
    }

    actual suspend fun queryExistingPlayPurchases(): List<PlatformPurchaseOutcome> = emptyList()

    actual suspend fun installDynamicFeatureModule(moduleName: String): MarketplaceActionResult {
        // Desktop builds run compiled plugins directly via Reveila's PluginProvisioner (no Play DFM needed)
        return MarketplaceActionResult(ok = true, message = "Desktop runtime supports native module '$moduleName' directly.")
    }
}
