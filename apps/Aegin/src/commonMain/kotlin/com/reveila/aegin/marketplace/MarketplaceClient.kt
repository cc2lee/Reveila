package com.reveila.aegin.marketplace

import com.reveila.aegin.bridge.AeginBridge
import com.reveila.aegin.diagnostics.SupportDiagnosticsCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
data class MarketplaceSkillItem(
    val skillId: String,
    val name: String,
    val version: String = "1.0.0",
    val publisher: String = "Reveila Official",
    val description: String = "",
    val category: String = "Productivity",
    val deliveryType: String = "DECLARATIVE_BUNDLE",
    val isFree: Boolean = true,
    val playProductId: String = "",
    val stripePriceId: String = "",
    val priceDisplay: String = "Free",
    val permissions: List<String> = emptyList(),
    val dynamicFeatureModuleName: String = "",
    val downloadUrl: String = "",
    val sha256: String = "",
    val signatureBase64: String = ""
)

@Serializable
data class SupportPlanOffer(
    val id: String,
    val name: String,
    val priceDisplay: String,
    val playProductId: String,
    val features: List<String> = emptyList()
)

@Serializable
data class InstalledSkillInfo(
    val skillId: String,
    val name: String,
    val version: String = "1.0.0",
    val publisher: String = "Reveila Official",
    val deliveryType: String = "DECLARATIVE_BUNDLE",
    val isFree: Boolean = true,
    val enabled: Boolean = true,
    val registeredToolNames: List<String> = emptyList(),
    val signatureVerified: Boolean = false,
    val entitlementStatus: String = "ACTIVE"
)

@Serializable
data class EntitlementSnapshot(
    val tier: String = "FREE",
    val hasSupportPriority: Boolean = false,
    val ownedSkills: List<String> = emptyList(),
    val inGracePeriod: Boolean = false,
    val expiresAtSec: Long = 0L,
    val licenseReason: String = "Free edition active.",
    val currentToken: String = "",
    val installedSkills: List<InstalledSkillInfo> = emptyList()
)

@Serializable
data class PlatformPurchaseOutcome(
    val ok: Boolean,
    val cancelled: Boolean = false,
    val productId: String = "",
    val purchaseToken: String = "",
    val isSubscription: Boolean = false,
    val launchedExternalUrl: Boolean = false,
    val message: String = ""
)

@Serializable
data class MarketplaceCatalogResult(
    val ok: Boolean,
    val skills: List<MarketplaceSkillItem> = emptyList(),
    val supportPlans: List<SupportPlanOffer> = emptyList(),
    val signingPublicKeyBase64: String = "",
    val error: String = ""
)

@Serializable
data class MarketplaceActionResult(
    val ok: Boolean,
    val message: String = "",
    val ticketId: String = "",
    val submissionId: String = ""
)

/**
 * Platform-specific billing, Play Feature Delivery, external checkout, and HTTP transport bridge.
 */
expect object PlatformMarketplaceBridge {
    fun getDeviceId(): String
    fun getDefaultMarketplaceBaseUrl(): String
    fun isGooglePlayBillingSupported(): Boolean
    fun openExternalUrl(url: String): Boolean
    fun openSubscriptionManagement(): Boolean

    suspend fun httpGet(url: String, bearerToken: String? = null): Pair<Int, String>
    suspend fun httpPostJson(url: String, jsonBody: String, bearerToken: String? = null): Pair<Int, String>

    /**
     * Queries localized prices from Google Play Billing (Android) or returns empty map on other platforms.
     */
    suspend fun queryLocalizedPrices(productIds: List<String>, subscriptionIds: List<String>): Map<String, String>

    /**
     * Launches Google Play Billing checkout on Android, or Stripe Checkout browser flow on Desktop.
     */
    suspend fun launchPurchase(
        productId: String,
        isSubscription: Boolean,
        accountId: String = "",
        marketplaceBaseUrl: String = getDefaultMarketplaceBaseUrl()
    ): PlatformPurchaseOutcome

    /**
     * Restores active Play subscriptions and owned one-time products on Android.
     */
    suspend fun queryExistingPlayPurchases(): List<PlatformPurchaseOutcome>

    /**
     * Installs an Android Google Play Dynamic Feature Module (Type C native/compiled skill) via SplitInstallManager.
     */
    suspend fun installDynamicFeatureModule(moduleName: String): MarketplaceActionResult
}

/**
 * Shared client orchestrator connecting Aegin's UI, [PlatformMarketplaceBridge] (Play Billing / Stripe / Play DFM),
 * the Reveila Marketplace API (`/v1/...`), and the local engine's [com.reveila.skills.SkillRegistryService].
 */
object AeginMarketplaceClient {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    const val SKU_SUPPORT_MONTHLY = "aegin_support_plus_monthly"
    const val SKU_SUPPORT_ANNUAL = "aegin_support_plus_annual"

    suspend fun getLocalEntitlementSnapshot(): EntitlementSnapshot {
        return try {
            val raw = AeginBridge.invoke("SkillRegistryService", "getInstalledSkillsJson", emptyList())
            val obj = json.parseToJsonElement(raw).jsonObject
            val installedArr = obj["installed"]?.jsonArray ?: JsonArray(emptyList())
            val installed = installedArr.mapNotNull { el ->
                val m = el.jsonObject
                val id = m["skillId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                InstalledSkillInfo(
                    skillId = id,
                    name = m["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    version = m["version"]?.jsonPrimitive?.contentOrNull ?: "1.0.0",
                    publisher = m["publisher"]?.jsonPrimitive?.contentOrNull ?: "Reveila Official",
                    deliveryType = m["deliveryType"]?.jsonPrimitive?.contentOrNull ?: "DECLARATIVE_BUNDLE",
                    isFree = m["isFree"]?.jsonPrimitive?.booleanOrNull ?: true,
                    enabled = m["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                    registeredToolNames = m["registeredToolNames"]?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    signatureVerified = m["signatureVerified"]?.jsonPrimitive?.booleanOrNull ?: false,
                    entitlementStatus = m["entitlementStatus"]?.jsonPrimitive?.contentOrNull ?: "ACTIVE"
                )
            }
            EntitlementSnapshot(
                tier = obj["tier"]?.jsonPrimitive?.contentOrNull ?: "FREE",
                hasSupportPriority = obj["hasSupportPriority"]?.jsonPrimitive?.booleanOrNull ?: false,
                ownedSkills = obj["ownedSkills"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                inGracePeriod = obj["inGracePeriod"]?.jsonPrimitive?.booleanOrNull ?: false,
                expiresAtSec = obj["expiresAtSec"]?.jsonPrimitive?.longOrNull ?: 0L,
                licenseReason = obj["licenseReason"]?.jsonPrimitive?.contentOrNull ?: "Free edition active.",
                currentToken = obj["currentToken"]?.jsonPrimitive?.contentOrNull ?: "",
                installedSkills = installed
            )
        } catch (_: Exception) {
            EntitlementSnapshot()
        }
    }

    suspend fun fetchCatalog(baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()): MarketplaceCatalogResult {
        val cleanBase = baseUrl.trimEnd('/')
        return try {
            val (code, body) = PlatformMarketplaceBridge.httpGet("$cleanBase/v1/skills/catalog")
            if (code !in 200..299) {
                return buildBuiltInOfflineCatalog(
                    error = "Marketplace server unreachable (HTTP $code) — showing starter catalog."
                )
            }
            val root = json.parseToJsonElement(body).jsonObject
            val skills = root["skills"]?.jsonArray?.mapNotNull { el ->
                val m = el.jsonObject
                val id = m["skillId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                MarketplaceSkillItem(
                    skillId = id,
                    name = m["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    version = m["version"]?.jsonPrimitive?.contentOrNull ?: "1.0.0",
                    publisher = m["publisher"]?.jsonPrimitive?.contentOrNull ?: "Reveila Official",
                    description = m["description"]?.jsonPrimitive?.contentOrNull ?: "",
                    category = m["category"]?.jsonPrimitive?.contentOrNull ?: "Productivity",
                    deliveryType = m["deliveryType"]?.jsonPrimitive?.contentOrNull ?: "DECLARATIVE_BUNDLE",
                    isFree = m["isFree"]?.jsonPrimitive?.booleanOrNull ?: true,
                    playProductId = m["playProductId"]?.jsonPrimitive?.contentOrNull ?: "",
                    stripePriceId = m["stripePriceId"]?.jsonPrimitive?.contentOrNull ?: "",
                    priceDisplay = m["priceDisplay"]?.jsonPrimitive?.contentOrNull ?: "Free",
                    permissions = m["permissions"]?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                    dynamicFeatureModuleName = m["dynamicFeatureModuleName"]?.jsonPrimitive?.contentOrNull ?: "",
                    downloadUrl = m["downloadUrl"]?.jsonPrimitive?.contentOrNull ?: "",
                    sha256 = m["sha256"]?.jsonPrimitive?.contentOrNull ?: "",
                    signatureBase64 = m["signatureBase64"]?.jsonPrimitive?.contentOrNull ?: ""
                )
            }.orEmpty()

            val plans = root["supportPlans"]?.jsonArray?.mapNotNull { el ->
                val m = el.jsonObject
                val id = m["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                SupportPlanOffer(
                    id = id,
                    name = m["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    priceDisplay = m["priceDisplay"]?.jsonPrimitive?.contentOrNull ?: "",
                    playProductId = m["playProductId"]?.jsonPrimitive?.contentOrNull ?: id,
                    features = m["features"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                )
            }.orEmpty()

            // Enrich prices with localized Google Play Billing pricing when on Android
            val localized = if (PlatformMarketplaceBridge.isGooglePlayBillingSupported()) {
                PlatformMarketplaceBridge.queryLocalizedPrices(
                    productIds = skills.mapNotNull { it.playProductId.takeIf(String::isNotBlank) },
                    subscriptionIds = plans.map { it.playProductId }
                )
            } else emptyMap()

            val pricedSkills = skills.map { s ->
                val localPrice = localized[s.playProductId]
                if (!localPrice.isNullOrBlank()) s.copy(priceDisplay = localPrice) else s
            }
            val pricedPlans = plans.map { p ->
                val localPrice = localized[p.playProductId]
                if (!localPrice.isNullOrBlank()) p.copy(priceDisplay = localPrice) else p
            }

            MarketplaceCatalogResult(
                ok = true,
                skills = pricedSkills,
                supportPlans = pricedPlans,
                signingPublicKeyBase64 = root["signingPublicKeyBase64"]?.jsonPrimitive?.contentOrNull ?: ""
            )
        } catch (e: Exception) {
            buildBuiltInOfflineCatalog(error = "Offline preview (${e.message ?: "no marketplace connection"})")
        }
    }

    /**
     * Purchases a Support Plan or Paid Skill via Google Play Billing (Android) or Stripe Checkout (Desktop),
     * then verifies the receipt with the Marketplace API and installs the returned signed `RVL1` token locally.
     */
    suspend fun purchaseProduct(
        productId: String,
        isSubscription: Boolean,
        accountId: String = "",
        baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()
    ): MarketplaceActionResult {
        val outcome = PlatformMarketplaceBridge.launchPurchase(
            productId = productId,
            isSubscription = isSubscription,
            accountId = accountId,
            marketplaceBaseUrl = baseUrl
        )
        if (outcome.cancelled) {
            return MarketplaceActionResult(ok = false, message = "Purchase cancelled.")
        }
        if (!outcome.ok) {
            return MarketplaceActionResult(ok = false, message = outcome.message.ifBlank { "Purchase could not be completed." })
        }
        if (outcome.launchedExternalUrl) {
            return MarketplaceActionResult(
                ok = true,
                message = "Checkout opened in your browser. After completing payment, tap 'Restore / Sync' to activate."
            )
        }
        return verifyPlayTokenAndSync(
            productId = outcome.productId.ifBlank { productId },
            purchaseToken = outcome.purchaseToken,
            isSubscription = isSubscription,
            accountId = accountId,
            baseUrl = baseUrl
        )
    }

    suspend fun restoreAndSyncPurchases(
        accountId: String = "",
        baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()
    ): MarketplaceActionResult {
        val cleanBase = baseUrl.trimEnd('/')
        val playPurchases = PlatformMarketplaceBridge.queryExistingPlayPurchases()
        var syncedCount = 0
        for (p in playPurchases) {
            if (p.ok && p.purchaseToken.isNotBlank()) {
                val res = verifyPlayTokenAndSync(
                    productId = p.productId,
                    purchaseToken = p.purchaseToken,
                    isSubscription = p.isSubscription,
                    accountId = accountId,
                    baseUrl = cleanBase
                )
                if (res.ok) syncedCount++
            }
        }
        // Always refresh server-side entitlements (captures Stripe, RTDN renewals, and linked accounts)
        val payload = buildJsonObject {
            put("deviceId", PlatformMarketplaceBridge.getDeviceId())
            if (accountId.isNotBlank()) put("accountId", accountId.trim())
        }.toString()
        val (code, body) = PlatformMarketplaceBridge.httpPostJson("$cleanBase/v1/entitlements/refresh", payload)
        if (code in 200..299) {
            val token = runCatching {
                json.parseToJsonElement(body).jsonObject["licenseToken"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            if (!token.isNullOrBlank()) {
                AeginBridge.invoke("SkillRegistryService", "syncEntitlementToken", listOf(token))
                return MarketplaceActionResult(
                    ok = true,
                    message = if (syncedCount > 0) "Restored $syncedCount purchase(s) and synced entitlements."
                    else "Entitlements synced with Reveila."
                )
            }
        }
        return if (syncedCount > 0) {
            MarketplaceActionResult(ok = true, message = "Restored $syncedCount purchase(s).")
        } else {
            MarketplaceActionResult(ok = false, message = "Could not reach Reveila Marketplace server to sync entitlements.")
        }
    }

    suspend fun installLicenseKeyManually(rvlToken: String): MarketplaceActionResult {
        val trimmed = rvlToken.trim()
        if (trimmed.isEmpty()) return MarketplaceActionResult(ok = false, message = "Enter an RVL1 license key.")
        return try {
            val raw = AeginBridge.invoke("SkillRegistryService", "syncEntitlementToken", listOf(trimmed))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
            val reason = obj["license"]?.jsonObject?.get("reason")?.jsonPrimitive?.contentOrNull
                ?: if (ok) "License key activated." else "Invalid license key."
            MarketplaceActionResult(ok = ok, message = reason)
        } catch (e: Exception) {
            MarketplaceActionResult(ok = false, message = e.message ?: "Failed to install license key.")
        }
    }

    suspend fun linkAccount(
        accountEmail: String,
        baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()
    ): MarketplaceActionResult {
        val clean = accountEmail.trim()
        if (!clean.contains("@")) {
            return MarketplaceActionResult(ok = false, message = "Enter a valid email address for cross-device sync.")
        }
        val cleanBase = baseUrl.trimEnd('/')
        val bodyJson = buildJsonObject {
            put("deviceId", PlatformMarketplaceBridge.getDeviceId())
            put("accountId", clean)
        }.toString()
        val (code, resp) = PlatformMarketplaceBridge.httpPostJson("$cleanBase/v1/entitlements/link-account", bodyJson)
        if (code !in 200..299) {
            return MarketplaceActionResult(ok = false, message = "Account link failed (HTTP $code).")
        }
        val token = runCatching {
            json.parseToJsonElement(resp).jsonObject["licenseToken"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        if (!token.isNullOrBlank()) {
            AeginBridge.invoke("SkillRegistryService", "syncEntitlementToken", listOf(token))
        }
        return MarketplaceActionResult(ok = true, message = "Linked $clean for Phone ↔ Desktop entitlement sync.")
    }

    suspend fun installSkill(
        skill: MarketplaceSkillItem,
        baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()
    ): MarketplaceActionResult {
        val snapshot = getLocalEntitlementSnapshot()

        // Type C: Play Dynamic Feature Module (compiled/native plugin delivered via Play Feature Delivery)
        if (skill.deliveryType == "PLAY_DYNAMIC_FEATURE" && skill.dynamicFeatureModuleName.isNotBlank()) {
            val dfmRes = PlatformMarketplaceBridge.installDynamicFeatureModule(skill.dynamicFeatureModuleName)
            if (!dfmRes.ok) return dfmRes
        }

        val cleanBase = baseUrl.trimEnd('/')
        val downloadEndpoint = skill.downloadUrl.ifBlank { "$cleanBase/v1/skills/${skill.skillId}/download" }
        val (code, body) = PlatformMarketplaceBridge.httpGet(
            url = downloadEndpoint,
            bearerToken = snapshot.currentToken.takeIf { it.isNotBlank() }
        )
        if (code == 403) {
            return MarketplaceActionResult(
                ok = false,
                message = "Purchase required before downloading '${skill.name}'."
            )
        }
        if (code !in 200..299) {
            return MarketplaceActionResult(ok = false, message = "Download failed (HTTP $code).")
        }

        val root = json.parseToJsonElement(body).jsonObject
        val presignedUrl = root["presignedUrl"]?.jsonPrimitive?.contentOrNull
        val bundleJsonStr = if (!presignedUrl.isNullOrBlank()) {
            val (cdnCode, cdnBody) = PlatformMarketplaceBridge.httpGet(presignedUrl)
            if (cdnCode in 200..299 && cdnBody.isNotBlank()) cdnBody
            else root["bundle"]?.toString().orEmpty()
        } else {
            root["bundle"]?.toString().orEmpty()
        }
        if (bundleJsonStr.isBlank()) {
            return MarketplaceActionResult(ok = false, message = "Server did not return a valid .rskill bundle.")
        }

        val installRaw = AeginBridge.invoke("SkillRegistryService", "installSkillBundleJson", listOf(bundleJsonStr))
        val installObj = json.parseToJsonElement(installRaw).jsonObject
        val ok = installObj["ok"]?.jsonPrimitive?.booleanOrNull == true
        val msg = if (ok) {
            "Installed '${skill.name}' v${skill.version} and activated its tools."
        } else {
            installObj["error"]?.jsonPrimitive?.contentOrNull ?: "Skill installation failed."
        }
        return MarketplaceActionResult(ok = ok, message = msg)
    }

    suspend fun uninstallSkill(skillId: String): MarketplaceActionResult {
        return try {
            val raw = AeginBridge.invoke("SkillRegistryService", "uninstallSkill", listOf(skillId))
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
            MarketplaceActionResult(
                ok = ok,
                message = if (ok) "Removed skill '$skillId'." else obj["error"]?.jsonPrimitive?.contentOrNull ?: "Uninstall failed."
            )
        } catch (e: Exception) {
            MarketplaceActionResult(ok = false, message = e.message ?: "Uninstall failed.")
        }
    }

    suspend fun submitCommunitySkill(
        bundleJson: String,
        submitterEmail: String,
        baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()
    ): MarketplaceActionResult {
        val cleanBase = baseUrl.trimEnd('/')
        val payload = buildJsonObject {
            put("bundleJson", bundleJson.trim())
            put("submitterEmail", submitterEmail.trim())
        }.toString()
        val (code, body) = PlatformMarketplaceBridge.httpPostJson("$cleanBase/v1/skills/submit", payload)
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val ok = code in 200..299 && obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
        val subId = obj?.get("submissionId")?.jsonPrimitive?.contentOrNull.orEmpty()
        val msg = if (ok) {
            "Submitted for Reveila security review & countersigning (ID: $subId)."
        } else {
            obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "Submission failed (HTTP $code)."
        }
        return MarketplaceActionResult(ok = ok, message = msg, submissionId = subId)
    }

    suspend fun submitPrioritySupportTicket(
        subject: String,
        message: String,
        category: String,
        contactEmail: String,
        includeSanitizedDiagnostics: Boolean,
        buildVersion: String,
        baseUrl: String = PlatformMarketplaceBridge.getDefaultMarketplaceBaseUrl()
    ): MarketplaceActionResult {
        val snapshot = getLocalEntitlementSnapshot()
        val cleanBase = baseUrl.trimEnd('/')
        val diagnosticsObj = if (includeSanitizedDiagnostics) {
            val (deviceSummary, recentLogs) = withContext(Dispatchers.Default) {
                SupportDiagnosticsCollector.buildTicketDiagnostics(buildVersion)
            }
            buildJsonObject {
                put("appVersion", buildVersion.ifBlank { "1.0.0" })
                put("tier", snapshot.tier)
                put("installedSkillCount", snapshot.installedSkills.size)
                put("platform", if (PlatformMarketplaceBridge.isGooglePlayBillingSupported()) "android" else "desktop")
                put("device", buildJsonObject {
                    deviceSummary.forEach { (k, v) -> put(k, v) }
                })
                if (recentLogs.isNotBlank()) {
                    put("recentLogs", recentLogs)
                }
                put("privacyNote", "No Knowledge Vault files, AI Memory contents, chat messages, or secrets included.")
            }
        } else {
            JsonObject(emptyMap())
        }
        val payload = buildJsonObject {
            put("subject", subject.trim())
            put("message", message.trim())
            put("category", category.trim().ifEmpty { "general" })
            put("contactEmail", contactEmail.trim())
            put("diagnostics", diagnosticsObj)
        }.toString()

        val (code, body) = PlatformMarketplaceBridge.httpPostJson(
            url = "$cleanBase/v1/support/tickets",
            jsonBody = payload,
            bearerToken = snapshot.currentToken.takeIf { it.isNotBlank() }
        )
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val ok = code in 200..299 && obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true
        val ticketId = obj?.get("ticketId")?.jsonPrimitive?.contentOrNull.orEmpty()
        val msg = if (ok) {
            "Priority ticket $ticketId submitted (24h SLA)."
        } else {
            obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "Failed to submit ticket (HTTP $code)."
        }
        return MarketplaceActionResult(ok = ok, message = msg, ticketId = ticketId)
    }

    private suspend fun verifyPlayTokenAndSync(
        productId: String,
        purchaseToken: String,
        isSubscription: Boolean,
        accountId: String,
        baseUrl: String
    ): MarketplaceActionResult {
        val cleanBase = baseUrl.trimEnd('/')
        val payload = buildJsonObject {
            put("deviceId", PlatformMarketplaceBridge.getDeviceId())
            put("productId", productId)
            put("purchaseToken", purchaseToken)
            put("isSubscription", isSubscription)
            if (accountId.isNotBlank()) put("accountId", accountId.trim())
        }.toString()
        val (code, body) = PlatformMarketplaceBridge.httpPostJson("$cleanBase/v1/billing/google-play/verify", payload)
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        if (code !in 200..299 || obj?.get("ok")?.jsonPrimitive?.booleanOrNull != true) {
            val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "Receipt verification failed (HTTP $code)."
            return MarketplaceActionResult(ok = false, message = err)
        }
        val rvlToken = obj["licenseToken"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (rvlToken.isNotBlank()) {
            AeginBridge.invoke("SkillRegistryService", "syncEntitlementToken", listOf(rvlToken))
        }
        return MarketplaceActionResult(ok = true, message = "Purchase verified and unlocked!")
    }

    private fun buildBuiltInOfflineCatalog(error: String): MarketplaceCatalogResult = MarketplaceCatalogResult(
        ok = false,
        error = error,
        supportPlans = listOf(
            SupportPlanOffer(
                id = SKU_SUPPORT_MONTHLY,
                name = "Aegin Priority Support (Monthly)",
                priceDisplay = "$4.99 / mo",
                playProductId = SKU_SUPPORT_MONTHLY,
                features = listOf(
                    "24-hour priority engineering support",
                    "One-tap sanitized diagnostic reports",
                    "Cross-device entitlement sync (Phone + Desktop)"
                )
            ),
            SupportPlanOffer(
                id = SKU_SUPPORT_ANNUAL,
                name = "Aegin Priority Support (Annual)",
                priceDisplay = "$44.99 / yr",
                playProductId = SKU_SUPPORT_ANNUAL,
                features = listOf(
                    "Save 25% vs monthly billing",
                    "24-hour priority engineering support",
                    "One-tap sanitized diagnostic reports",
                    "Cross-device entitlement sync (Phone + Desktop)"
                )
            )
        ),
        skills = listOf(
            MarketplaceSkillItem(
                skillId = "open_meteo_weather",
                name = "Live Weather & Forecast",
                description = "Zero-API-key Open-Meteo weather lookup tool for instant forecasts.",
                category = "Utilities",
                deliveryType = "DECLARATIVE_BUNDLE",
                isFree = true,
                priceDisplay = "Free",
                permissions = listOf("HTTPS access to api.open-meteo.com")
            ),
            MarketplaceSkillItem(
                skillId = "daily_briefing_pack",
                name = "Executive Daily Briefing Pack",
                description = "Curated morning briefing and AI security digest presets for scheduled tasks.",
                category = "Productivity",
                deliveryType = "DECLARATIVE_BUNDLE",
                isFree = true,
                priceDisplay = "Free",
                permissions = listOf("Scheduled Tasks presets")
            ),
            MarketplaceSkillItem(
                skillId = "job_hunter",
                name = "Career & Job Application Copilot",
                description = "Resume tailoring, cover-letter workflows, and role-radar tasks using your AI Memory.",
                category = "Career",
                deliveryType = "DECLARATIVE_BUNDLE",
                isFree = false,
                playProductId = "skill_job_hunter",
                priceDisplay = "$4.99",
                permissions = listOf("Reads AI Memory resume & profile")
            ),
            MarketplaceSkillItem(
                skillId = "finance_digest",
                name = "Personal Finance & Expense Analyst",
                description = "Monthly spending breakdown templates and CSV budget analysis prompts for your local Vault.",
                category = "Finance",
                deliveryType = "DECLARATIVE_BUNDLE",
                isFree = false,
                playProductId = "skill_finance_digest",
                priceDisplay = "$4.99",
                permissions = listOf("Local CSV/Vault analysis")
            ),
            MarketplaceSkillItem(
                skillId = "cloud_mcp_connectors",
                name = "Cloud Workspace MCP Pack",
                description = "Pre-configured remote MCP connectors for cloud calendars, docs, and issue trackers.",
                category = "Integrations",
                deliveryType = "REMOTE_MCP",
                isFree = false,
                playProductId = "skill_cloud_mcp_connectors",
                priceDisplay = "$9.99",
                permissions = listOf("HTTPS connection to configured MCP gateway")
            ),
            MarketplaceSkillItem(
                skillId = "pro_vision_ocr",
                name = "On-Device Pro Document OCR",
                description = "High-accuracy offline receipt, contract, and handwriting OCR via Google Play Feature Delivery.",
                category = "Vision",
                deliveryType = "PLAY_DYNAMIC_FEATURE",
                isFree = false,
                playProductId = "skill_pro_vision_ocr",
                priceDisplay = "$7.99",
                permissions = listOf("On-device Play Dynamic Feature Module"),
                dynamicFeatureModuleName = "feature_pro_vision_ocr"
            )
        )
    )
}
