package com.reveila.server.ktor.marketplace

import com.reveila.safety.LicenseClaims
import com.reveila.safety.LicenseManager
import com.reveila.safety.LicenseSigner
import com.reveila.safety.LicenseTier
import com.reveila.skills.SkillBundleSigner
import com.reveila.skills.SkillCryptoVerifier
import com.reveila.skills.SkillDeliveryType
import com.reveila.skills.SkillHttpToolSpec
import com.reveila.skills.SkillManifest
import com.reveila.skills.SkillMcpServerSpec
import com.reveila.skills.SkillPackageBundle
import com.reveila.skills.SkillTaskPreset
import com.reveila.util.json.JsonUtil
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private val svcLog = LoggerFactory.getLogger("MarketplaceService")

/**
 * Full-lifecycle backend service for Aegin Subscriptions, On-Demand Skills/Plugins,
 * Google Play Billing + RTDN, Stripe Desktop/Web Billing, Account Linking,
 * Signed `.rskill` CDN Distribution, Community Submissions, and Priority Support Tickets.
 */
class MarketplaceService(
    val config: MarketplaceConfig,
    private val playVerifier: GooglePlayReceiptVerifier = LiveGooglePlayReceiptVerifier(config.googlePlayServiceAccountJson),
    private val stripeGateway: StripeBillingGateway = LiveStripeBillingGateway(config.stripeSecretKey, config.stripeWebhookSecret),
    private val storagePresigner: SkillStoragePresigner? = if (config.hasR2Storage) {
        S3V4SkillPresigner(
            endpoint = config.r2Endpoint!!,
            bucket = config.r2Bucket!!,
            accessKeyId = config.r2AccessKeyId!!,
            secretAccessKey = config.r2SecretAccessKey!!,
            region = config.r2Region
        )
    } else null,
    private val supportNotifier: SupportTicketNotifier = WebhookSupportTicketNotifier(config.supportWebhookUrl)
) {

    companion object {
        const val SKU_SUPPORT_MONTHLY = "aegin_support_plus_monthly"
        const val SKU_SUPPORT_ANNUAL = "aegin_support_plus_annual"
        const val SKU_SKILLS_PASS_MONTHLY = "aegin_skills_pass_monthly"

        private val SUBSCRIPTION_SKUS = setOf(
            SKU_SUPPORT_MONTHLY,
            SKU_SUPPORT_ANNUAL,
            SKU_SKILLS_PASS_MONTHLY
        )
    }

    data class SubjectEntitlement(
        val subjectKey: String,
        var tier: LicenseTier = LicenseTier.FREE,
        var supportActive: Boolean = false,
        var skillsPassActive: Boolean = false,
        var subscriptionExpiresAtSec: Long = 0L,
        val perpetualSkills: MutableSet<String> = linkedSetOf(),
        val linkedDevices: MutableSet<String> = linkedSetOf(),
        val purchaseTokens: MutableMap<String, String> = linkedMapOf() // purchaseToken -> productId
    ) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "subjectKey" to subjectKey,
            "tier" to tier.name,
            "supportActive" to supportActive,
            "skillsPassActive" to skillsPassActive,
            "subscriptionExpiresAtSec" to subscriptionExpiresAtSec,
            "perpetualSkills" to perpetualSkills.sorted(),
            "linkedDevices" to linkedDevices.sorted(),
            "purchaseTokens" to purchaseTokens
        )

        companion object {
            fun fromMap(map: Map<String, Any?>): SubjectEntitlement? {
                val key = map["subjectKey"]?.toString()?.trim().orEmpty()
                if (key.isEmpty()) return null
                val ent = SubjectEntitlement(
                    subjectKey = key,
                    tier = LicenseTier.fromRawOrDefault(map["tier"]?.toString(), LicenseTier.FREE),
                    supportActive = (map["supportActive"] as? Boolean) ?: false,
                    skillsPassActive = (map["skillsPassActive"] as? Boolean) ?: false,
                    subscriptionExpiresAtSec = (map["subscriptionExpiresAtSec"] as? Number)?.toLong() ?: 0L
                )
                (map["perpetualSkills"] as? Iterable<*>)?.forEach { it?.toString()?.let(ent.perpetualSkills::add) }
                (map["linkedDevices"] as? Iterable<*>)?.forEach { it?.toString()?.let(ent.linkedDevices::add) }
                (map["purchaseTokens"] as? Map<*, *>)?.forEach { (k, v) ->
                    if (k != null && v != null) ent.purchaseTokens[k.toString()] = v.toString()
                }
                return ent
            }
        }
    }

    private val lock = ReentrantLock()
    private val entitlementsBySubject = linkedMapOf<String, SubjectEntitlement>()
    private val deviceToSubject = linkedMapOf<String, String>()
    private val tokenToSubject = linkedMapOf<String, String>()
    private val catalogBundles = linkedMapOf<String, SkillPackageBundle>()
    private val communitySubmissions = linkedMapOf<String, MutableMap<String, Any?>>()
    private val supportTickets = mutableListOf<Map<String, Any?>>()

    private val licenseVerifier = LicenseManager(
        publicKeyBase64 = config.licensePublicKeyBase64,
        enforceLicenseGating = true
    )

    private val entitlementsFile = File(config.dataDir, "entitlements.json")
    private val submissionsFile = File(config.dataDir, "submissions.json")
    private val ticketsFile = File(config.dataDir, "tickets.json")
    private val bundlesDir = File(config.dataDir, "bundles")

    init {
        if (!config.dataDir.exists()) config.dataDir.mkdirs()
        if (!bundlesDir.exists()) bundlesDir.mkdirs()
        loadPersistedState()
        seedOfficialStarterCatalog()
    }

    // =========================================================================
    // 1. GOOGLE PLAY BILLING VERIFICATION & RTDN (PHASES 1 & 2)
    // =========================================================================

    fun verifyGooglePlayPurchase(
        deviceId: String,
        productId: String,
        purchaseToken: String,
        isSubscription: Boolean? = null,
        accountId: String = ""
    ): Map<String, Any?> {
        val cleanDevice = deviceId.trim()
        val cleanProduct = productId.trim()
        val cleanToken = purchaseToken.trim()
        if (cleanDevice.isEmpty() || cleanProduct.isEmpty() || cleanToken.isEmpty()) {
            return mapOf("ok" to false, "error" to "deviceId, productId, and purchaseToken are required.")
        }

        val treatAsSub = isSubscription ?: (cleanProduct in SUBSCRIPTION_SKUS)
        val verified = if (treatAsSub) {
            playVerifier.verifySubscription(config.googlePlayPackageName, cleanProduct, cleanToken)
        } else {
            playVerifier.verifyOneTimeProduct(config.googlePlayPackageName, cleanProduct, cleanToken)
        }
        if (!verified.valid) {
            return mapOf("ok" to false, "error" to verified.reason.ifBlank { "Google Play verification failed." })
        }

        val subjectKey = lock.withLock {
            val resolvedKey = resolveOrBindSubjectLocked(
                deviceId = cleanDevice,
                accountId = accountId.ifBlank { verified.obfuscatedAccountId }
            )
            val ent = entitlementsBySubject.getOrPut(resolvedKey) { SubjectEntitlement(resolvedKey) }
            ent.linkedDevices.add(cleanDevice)
            ent.purchaseTokens[cleanToken] = verified.productId
            tokenToSubject[cleanToken] = resolvedKey

            applyProductGrantLocked(
                ent = ent,
                productId = verified.productId,
                active = verified.active,
                expiresAtSec = verified.expiresAtSec
            )
            persistEntitlementsLocked()
            resolvedKey
        }

        return buildEntitlementResponse(subjectKey, extra = mapOf("orderId" to verified.orderId, "playState" to verified.reason))
    }

    /**
     * Handles Google Play Real-Time Developer Notifications (Cloud Pub/Sub push JSON):
     * `{ "message": { "data": "<base64 JSON>" } }`.
     */
    fun handleGooglePlayRtdn(pubsubBody: Map<String, Any?>): Map<String, Any?> {
        val msgObj = pubsubBody["message"] as? Map<*, *>
        val dataB64 = msgObj?.get("data")?.toString()?.trim().orEmpty()
        val decodedMap: Map<String, Any?> = if (dataB64.isNotEmpty()) {
            runCatching {
                val json = String(Base64.getDecoder().decode(dataB64))
                JsonUtil.parseJsonStringToMap(json)
            }.getOrNull() ?: return mapOf("ok" to false, "error" to "Invalid base64 Pub/Sub RTDN data.")
        } else {
            // Allow direct unwrapped payload in internal tests
            pubsubBody
        }

        val subNotif = decodedMap["subscriptionNotification"] as? Map<*, *>
        if (subNotif != null) {
            val purchaseToken = subNotif["purchaseToken"]?.toString()?.trim().orEmpty()
            val subId = subNotif["subscriptionId"]?.toString()?.trim().orEmpty()
            val notifType = (subNotif["notificationType"] as? Number)?.toInt() ?: 0
            if (purchaseToken.isEmpty()) return mapOf("ok" to false, "error" to "Missing purchaseToken in RTDN.")

            val verified = playVerifier.verifySubscription(config.googlePlayPackageName, subId, purchaseToken)
            val revokedOrExpired = notifType in setOf(12, 13) || (verified.valid && !verified.active)

            lock.withLock {
                val subjectKey = tokenToSubject[purchaseToken]
                    ?: verified.obfuscatedAccountId.takeIf { it.isNotBlank() }
                    ?: "play:$purchaseToken"
                val ent = entitlementsBySubject.getOrPut(subjectKey) { SubjectEntitlement(subjectKey) }
                ent.purchaseTokens[purchaseToken] = subId.ifBlank { verified.productId }
                tokenToSubject[purchaseToken] = subjectKey
                applyProductGrantLocked(
                    ent = ent,
                    productId = subId.ifBlank { verified.productId },
                    active = !revokedOrExpired && (verified.active || notifType in setOf(1, 2, 4, 6, 7)),
                    expiresAtSec = verified.expiresAtSec
                )
                persistEntitlementsLocked()
            }
            svcLog.info("Processed Google Play subscription RTDN type=$notifType product=$subId")
            return mapOf("ok" to true, "handled" to "subscriptionNotification", "notificationType" to notifType)
        }

        val otpNotif = decodedMap["oneTimeProductNotification"] as? Map<*, *>
        if (otpNotif != null) {
            val purchaseToken = otpNotif["purchaseToken"]?.toString()?.trim().orEmpty()
            val sku = otpNotif["sku"]?.toString()?.trim().orEmpty()
            val notifType = (otpNotif["notificationType"] as? Number)?.toInt() ?: 0
            // 1 = ONE_TIME_PRODUCT_PURCHASED, 2 = ONE_TIME_PRODUCT_CANCELED (refund/revoke)
            val active = notifType == 1
            lock.withLock {
                val subjectKey = tokenToSubject[purchaseToken] ?: "play:$purchaseToken"
                val ent = entitlementsBySubject.getOrPut(subjectKey) { SubjectEntitlement(subjectKey) }
                ent.purchaseTokens[purchaseToken] = sku
                tokenToSubject[purchaseToken] = subjectKey
                applyProductGrantLocked(ent = ent, productId = sku, active = active, expiresAtSec = 0L)
                persistEntitlementsLocked()
            }
            svcLog.info("Processed Google Play one-time product RTDN type=$notifType sku=$sku")
            return mapOf("ok" to true, "handled" to "oneTimeProductNotification", "notificationType" to notifType)
        }

        return mapOf("ok" to true, "handled" to "ignored_test_or_unknown")
    }

    // =========================================================================
    // 2. STRIPE CHECKOUT & WEBHOOKS FOR DESKTOP / WEB (PHASE 2)
    // =========================================================================

    fun createStripeCheckout(
        deviceId: String,
        productId: String,
        accountId: String = ""
    ): Map<String, Any?> {
        val cleanProduct = productId.trim()
        val isSub = cleanProduct in SUBSCRIPTION_SKUS
        val priceId = resolveStripePriceId(cleanProduct)
        val result = stripeGateway.createCheckoutSession(
            priceId = priceId,
            mode = if (isSub) "subscription" else "payment",
            deviceId = deviceId.trim(),
            accountId = accountId.trim(),
            productId = cleanProduct,
            successUrl = config.stripeSuccessUrl,
            cancelUrl = config.stripeCancelUrl
        )
        return if (result.ok) {
            mapOf("ok" to true, "checkoutUrl" to result.checkoutUrl, "sessionId" to result.sessionId)
        } else {
            mapOf("ok" to false, "error" to result.error)
        }
    }

    fun handleStripeWebhook(rawPayload: String, signatureHeader: String?): Map<String, Any?> {
        if (!stripeGateway.verifyWebhookSignature(rawPayload, signatureHeader)) {
            return mapOf("ok" to false, "status" to 401, "error" to "Invalid Stripe-Signature header.")
        }
        val event = runCatching { JsonUtil.parseJsonStringToMap(rawPayload) }.getOrNull()
            ?: return mapOf("ok" to false, "status" to 400, "error" to "Invalid Stripe webhook JSON.")
        val type = event["type"]?.toString().orEmpty()
        val dataObj = (event["data"] as? Map<*, *>)?.get("object") as? Map<*, *>
            ?: return mapOf("ok" to true, "handled" to "no_object")
        val metadata = dataObj["metadata"] as? Map<*, *>
        val deviceId = metadata?.get("deviceId")?.toString()?.trim().orEmpty()
        val accountId = metadata?.get("accountId")?.toString()?.trim().orEmpty()
            .ifEmpty { dataObj["client_reference_id"]?.toString()?.trim().orEmpty() }
        val productId = metadata?.get("productId")?.toString()?.trim().orEmpty()
        val periodEnd = (dataObj["current_period_end"] as? Number)?.toLong()
            ?: (Instant.now().epochSecond + 30L * 24 * 3600)

        if (productId.isBlank() || (deviceId.isBlank() && accountId.isBlank())) {
            return mapOf("ok" to true, "handled" to "ignored_missing_metadata", "eventType" to type)
        }

        val grantActive = when (type) {
            "checkout.session.completed", "invoice.paid", "customer.subscription.updated" -> true
            "customer.subscription.deleted", "charge.refunded" -> false
            else -> return mapOf("ok" to true, "handled" to "ignored_event", "eventType" to type)
        }

        lock.withLock {
            val subjectKey = resolveOrBindSubjectLocked(
                deviceId = deviceId.ifBlank { accountId },
                accountId = accountId
            )
            val ent = entitlementsBySubject.getOrPut(subjectKey) { SubjectEntitlement(subjectKey) }
            applyProductGrantLocked(
                ent = ent,
                productId = productId,
                active = grantActive,
                expiresAtSec = if (productId in SUBSCRIPTION_SKUS) periodEnd else 0L
            )
            persistEntitlementsLocked()
        }
        svcLog.info("Processed Stripe webhook type=$type product=$productId active=$grantActive")
        return mapOf("ok" to true, "handled" to type, "productId" to productId, "active" to grantActive)
    }

    // =========================================================================
    // 3. ENTITLEMENT REFRESH & CROSS-DEVICE ACCOUNT LINKING (PHASE 2)
    // =========================================================================

    fun linkAccount(deviceId: String, accountId: String): Map<String, Any?> {
        val cleanDevice = deviceId.trim()
        val cleanAccount = accountId.trim().lowercase()
        if (cleanDevice.isEmpty() || cleanAccount.isEmpty()) {
            return mapOf("ok" to false, "error" to "deviceId and accountId (or email) are required.")
        }
        val targetSubject = lock.withLock {
            val accountKey = "acct:$cleanAccount"
            val existingDeviceSubject = deviceToSubject[cleanDevice]
            val target = entitlementsBySubject.getOrPut(accountKey) { SubjectEntitlement(accountKey) }
            if (existingDeviceSubject != null && existingDeviceSubject != accountKey) {
                val old = entitlementsBySubject[existingDeviceSubject]
                if (old != null) {
                    if (old.tier.rank > target.tier.rank) target.tier = old.tier
                    if (old.supportActive) target.supportActive = true
                    if (old.skillsPassActive) target.skillsPassActive = true
                    if (old.subscriptionExpiresAtSec > target.subscriptionExpiresAtSec) {
                        target.subscriptionExpiresAtSec = old.subscriptionExpiresAtSec
                    }
                    target.perpetualSkills.addAll(old.perpetualSkills)
                    target.linkedDevices.addAll(old.linkedDevices)
                    target.purchaseTokens.putAll(old.purchaseTokens)
                    old.purchaseTokens.keys.forEach { tokenToSubject[it] = accountKey }
                    old.linkedDevices.forEach { deviceToSubject[it] = accountKey }
                }
            }
            target.linkedDevices.add(cleanDevice)
            deviceToSubject[cleanDevice] = accountKey
            persistEntitlementsLocked()
            accountKey
        }
        return buildEntitlementResponse(targetSubject, extra = mapOf("linkedAccount" to cleanAccount))
    }

    fun refreshEntitlements(deviceId: String, accountId: String = ""): Map<String, Any?> {
        val cleanDevice = deviceId.trim()
        val cleanAccount = accountId.trim().lowercase()
        if (cleanDevice.isEmpty() && cleanAccount.isEmpty()) {
            return mapOf("ok" to false, "error" to "deviceId or accountId is required.")
        }
        val subjectKey = lock.withLock {
            resolveOrBindSubjectLocked(cleanDevice.ifBlank { cleanAccount }, cleanAccount)
        }
        return buildEntitlementResponse(subjectKey)
    }

    // =========================================================================
    // 4. SKILLS CATALOG, ENTITLED CDN DOWNLOADS & COMMUNITY SUBMISSIONS (PHASES 1 & 3)
    // =========================================================================

    fun getCatalogMap(): Map<String, Any?> {
        val skills = lock.withLock {
            catalogBundles.values.map { bundle ->
                val m = LinkedHashMap<String, Any?>(bundle.manifest.toMap(includeSignature = true))
                m["downloadUrl"] = "${config.publicBaseUrl}/v1/skills/${bundle.manifest.skillId}/download"
                m
            }
        }
        return mapOf(
            "ok" to true,
            "catalogVersion" to 1,
            "signingPublicKeyBase64" to config.licensePublicKeyBase64,
            "supportPlans" to listOf(
                mapOf(
                    "id" to SKU_SUPPORT_MONTHLY,
                    "name" to "Aegin Priority Support (Monthly)",
                    "priceDisplay" to "$4.99 / mo",
                    "playProductId" to SKU_SUPPORT_MONTHLY,
                    "features" to listOf(
                        "24-hour priority engineering support",
                        "One-tap sanitized diagnostic reports",
                        "Cross-device entitlement sync (Phone + Desktop)"
                    )
                ),
                mapOf(
                    "id" to SKU_SUPPORT_ANNUAL,
                    "name" to "Aegin Priority Support (Annual)",
                    "priceDisplay" to "$44.99 / yr",
                    "playProductId" to SKU_SUPPORT_ANNUAL,
                    "features" to listOf(
                        "Save 25% vs monthly billing",
                        "24-hour priority engineering support",
                        "One-tap sanitized diagnostic reports",
                        "Cross-device entitlement sync (Phone + Desktop)"
                    )
                )
            ),
            "skills" to skills
        )
    }

    fun resolveSkillDownload(skillId: String, rvlToken: String?): Pair<Int, Map<String, Any?>> {
        val cleanId = skillId.trim().lowercase()
        val bundle = lock.withLock { catalogBundles[cleanId] }
            ?: return 404 to mapOf("ok" to false, "error" to "Skill '$cleanId' not found in catalog.")

        if (!bundle.manifest.isFree) {
            val lm = LicenseManager(
                publicKeyBase64 = config.licensePublicKeyBase64,
                enforceLicenseGating = true
            )
            val verify = lm.verifyToken(rvlToken)
            val allowed = (verify.signatureVerified && cleanId in verify.claims?.perpetualSkills.orEmpty()) ||
                (verify.valid && (
                    LicenseManager.FEATURE_SKILLS_PASS in verify.claims?.features.orEmpty() ||
                        LicenseManager.skillFeature(cleanId) in verify.claims?.features.orEmpty() ||
                        verify.tier == LicenseTier.ENTERPRISE
                    ))
            if (!allowed) {
                return 403 to mapOf(
                    "ok" to false,
                    "entitlementRequired" to true,
                    "skillId" to cleanId,
                    "playProductId" to bundle.manifest.playProductId,
                    "error" to "Valid entitlement required to download paid skill '$cleanId'."
                )
            }
        }

        // If Cloudflare R2 / S3 is configured, mint a 5-minute AWS SigV4 pre-signed CDN URL
        val presignedUrl = storagePresigner?.generatePresignedGetUrl(
            objectKey = "skills/$cleanId/${bundle.manifest.version}/$cleanId.rskill.json",
            expiresInSeconds = 300L
        )
        return 200 to mapOf(
            "ok" to true,
            "skillId" to cleanId,
            "version" to bundle.manifest.version,
            "deliveryType" to bundle.manifest.deliveryType.name,
            "dynamicFeatureModuleName" to bundle.manifest.dynamicFeatureModuleName,
            "presignedUrl" to presignedUrl,
            "expiresInSeconds" to if (presignedUrl != null) 300 else 0,
            "sha256" to bundle.manifest.sha256,
            "signatureBase64" to bundle.manifest.signatureBase64,
            "bundle" to bundle.toMap(includeSignature = true)
        )
    }

    fun submitCommunitySkill(rawBundleJson: String, submitterEmail: String): Pair<Int, Map<String, Any?>> {
        val bundle = SkillPackageBundle.fromJson(rawBundleJson)
            ?: return 400 to mapOf("ok" to false, "error" to "Invalid .rskill bundle JSON.")
        val audit = SkillCryptoVerifier.auditSkillSubmission(bundle)
        if (!audit.approved) {
            return 422 to mapOf(
                "ok" to false,
                "error" to "Community skill failed automated security audit.",
                "audit" to audit.toMap()
            )
        }

        val submissionId = "sub-${UUID.randomUUID().toString().take(8)}"
        val record = linkedMapOf<String, Any?>(
            "submissionId" to submissionId,
            "skillId" to bundle.manifest.skillId,
            "name" to bundle.manifest.name,
            "version" to bundle.manifest.version,
            "publisher" to bundle.manifest.publisher,
            "submitterEmail" to submitterEmail.trim(),
            "status" to "PENDING_REVIEW",
            "submittedAtMs" to System.currentTimeMillis(),
            "audit" to audit.toMap(),
            "bundleJson" to bundle.toJson(pretty = false)
        )
        lock.withLock {
            communitySubmissions[submissionId] = record
            persistSubmissionsLocked()
        }
        return 201 to mapOf(
            "ok" to true,
            "submissionId" to submissionId,
            "status" to "PENDING_REVIEW",
            "audit" to audit.toMap()
        )
    }

    fun listCommunitySubmissions(): Map<String, Any?> {
        val list = lock.withLock {
            communitySubmissions.values.map { rec ->
                rec.filterKeys { it != "bundleJson" }
            }
        }
        return mapOf("ok" to true, "submissions" to list)
    }

    fun approveAndCountersignSubmission(submissionId: String): Pair<Int, Map<String, Any?>> {
        val rec = lock.withLock { communitySubmissions[submissionId.trim()] }
            ?: return 404 to mapOf("ok" to false, "error" to "Submission '$submissionId' not found.")
        val rawJson = rec["bundleJson"]?.toString().orEmpty()
        val bundle = SkillPackageBundle.fromJson(rawJson)
            ?: return 400 to mapOf("ok" to false, "error" to "Stored bundle JSON is corrupted.")
        val signed = SkillBundleSigner.signBundle(bundle, config.licensePrivateKeyBase64)

        lock.withLock {
            catalogBundles[signed.manifest.skillId] = signed
            File(bundlesDir, "${signed.manifest.skillId}.rskill.json").writeText(signed.toJson(pretty = true))
            rec["status"] = "PUBLISHED"
            rec["publishedAtMs"] = System.currentTimeMillis()
            rec["sha256"] = signed.manifest.sha256
            persistSubmissionsLocked()
        }
        svcLog.info("Countersigned and published community skill '${signed.manifest.skillId}' v${signed.manifest.version}")
        return 200 to mapOf(
            "ok" to true,
            "submissionId" to submissionId,
            "skillId" to signed.manifest.skillId,
            "sha256" to signed.manifest.sha256,
            "signatureBase64" to signed.manifest.signatureBase64
        )
    }

    // =========================================================================
    // 5. PRIORITY SUPPORT TICKETS (PHASE 1)
    // =========================================================================

    fun createSupportTicket(
        rvlToken: String?,
        subject: String,
        message: String,
        category: String = "general",
        contactEmail: String = "",
        diagnostics: Map<String, Any?> = emptyMap()
    ): Pair<Int, Map<String, Any?>> {
        val cleanSubject = subject.trim()
        val cleanMsg = message.trim()
        if (cleanSubject.isEmpty() || cleanMsg.isEmpty()) {
            return 400 to mapOf("ok" to false, "error" to "subject and message are required.")
        }

        val verify = licenseVerifier.verifyToken(rvlToken)
        val hasPriority = verify.valid && (
            LicenseManager.FEATURE_SUPPORT_PRIORITY in verify.claims?.features.orEmpty() ||
                verify.tier.rank >= LicenseTier.PRO.rank
            )
        if (!hasPriority) {
            return 403 to mapOf(
                "ok" to false,
                "upgradeRequired" to true,
                "error" to "An active Aegin Priority Support subscription is required to submit priority tickets."
            )
        }

        // Defense-in-depth: strip any sensitive keys from client-supplied diagnostics
        val safeDiagnostics = diagnostics.filterKeys { k ->
            val lower = k.lowercase()
            !lower.contains("secret") && !lower.contains("password") &&
                !lower.contains("apikey") && !lower.contains("token") && !lower.contains("vaultcontent")
        }

        val ticketId = "SUP-${UUID.randomUUID().toString().uppercase().take(8)}"
        val ticket = linkedMapOf<String, Any?>(
            "ticketId" to ticketId,
            "priority" to "HIGH",
            "slaHours" to 24,
            "licenseId" to verify.claims?.licenseId.orEmpty(),
            "subject" to cleanSubject,
            "message" to cleanMsg,
            "category" to category.trim().ifEmpty { "general" },
            "contactEmail" to contactEmail.trim(),
            "diagnostics" to safeDiagnostics,
            "createdAtMs" to System.currentTimeMillis(),
            "status" to "OPEN"
        )
        lock.withLock {
            supportTickets.add(ticket)
            persistTicketsLocked()
        }
        supportNotifier.notify(ticket)
        return 201 to mapOf(
            "ok" to true,
            "ticketId" to ticketId,
            "slaHours" to 24,
            "status" to "OPEN"
        )
    }

    // =========================================================================
    // INTERNAL HELPERS
    // =========================================================================

    private fun resolveOrBindSubjectLocked(deviceId: String, accountId: String): String {
        val cleanAcct = accountId.trim().lowercase()
        if (cleanAcct.isNotEmpty()) {
            val acctKey = if (cleanAcct.startsWith("acct:")) cleanAcct else "acct:$cleanAcct"
            deviceToSubject[deviceId] = acctKey
            return acctKey
        }
        return deviceToSubject.getOrPut(deviceId) { "dev:$deviceId" }
    }

    private fun applyProductGrantLocked(
        ent: SubjectEntitlement,
        productId: String,
        active: Boolean,
        expiresAtSec: Long
    ) {
        when (productId) {
            SKU_SUPPORT_MONTHLY, SKU_SUPPORT_ANNUAL -> {
                ent.supportActive = active
                if (active) {
                    ent.tier = if (ent.tier.rank < LicenseTier.PRO.rank) LicenseTier.PRO else ent.tier
                    if (expiresAtSec > ent.subscriptionExpiresAtSec) {
                        ent.subscriptionExpiresAtSec = expiresAtSec
                    }
                } else {
                    if (!ent.skillsPassActive) {
                        ent.tier = LicenseTier.FREE
                    }
                    if (expiresAtSec > 0L) ent.subscriptionExpiresAtSec = expiresAtSec
                }
            }
            SKU_SKILLS_PASS_MONTHLY -> {
                ent.skillsPassActive = active
                if (active && expiresAtSec > ent.subscriptionExpiresAtSec) {
                    ent.subscriptionExpiresAtSec = expiresAtSec
                }
            }
            else -> {
                val skillId = resolveSkillIdFromProduct(productId)
                if (active) {
                    ent.perpetualSkills.add(skillId)
                } else {
                    ent.perpetualSkills.remove(skillId)
                }
            }
        }
    }

    private fun resolveSkillIdFromProduct(productId: String): String {
        val norm = productId.trim().lowercase()
        val match = catalogBundles.values.firstOrNull {
            it.manifest.playProductId.equals(norm, ignoreCase = true) ||
                it.manifest.skillId.equals(norm, ignoreCase = true)
        }
        return match?.manifest?.skillId ?: norm
    }

    private fun resolveStripePriceId(productId: String): String {
        val match = lock.withLock {
            catalogBundles.values.firstOrNull {
                it.manifest.skillId.equals(productId, ignoreCase = true) ||
                    it.manifest.playProductId.equals(productId, ignoreCase = true)
            }
        }
        return match?.manifest?.stripePriceId?.takeIf { it.isNotBlank() }
            ?: System.getenv("STRIPE_PRICE_${productId.uppercase().replace('-', '_')}")
            ?: "price_$productId"
    }

    private fun buildEntitlementResponse(subjectKey: String, extra: Map<String, Any?> = emptyMap()): Map<String, Any?> {
        val ent = lock.withLock {
            entitlementsBySubject.getOrPut(subjectKey) { SubjectEntitlement(subjectKey) }
        }
        val nowSec = Instant.now().epochSecond
        val features = linkedSetOf<String>()
        if (ent.supportActive) {
            features.add(LicenseManager.FEATURE_SUPPORT_PRIORITY)
            features.add(LicenseManager.FEATURE_SUPPORT_DIAGNOSTICS)
            features.add(LicenseManager.FEATURE_CLUSTER_SYNC)
        }
        if (ent.skillsPassActive) {
            features.add(LicenseManager.FEATURE_SKILLS_PASS)
        }
        ent.perpetualSkills.forEach { features.add(LicenseManager.skillFeature(it)) }

        val effectiveTier = if (ent.supportActive) LicenseTier.PRO else ent.tier
        val expSec = if (ent.supportActive || ent.skillsPassActive) {
            ent.subscriptionExpiresAtSec.takeIf { it > nowSec } ?: (nowSec + 30L * 24 * 3600)
        } else {
            0L // Lifetime token for perpetual-only skill owners
        }

        val claims = LicenseClaims(
            licenseId = "rvl-${subjectKey.hashCode().toUInt().toString(16)}",
            tier = effectiveTier,
            edition = "individual",
            subject = subjectKey,
            features = features,
            perpetualSkills = ent.perpetualSkills.toSet(),
            issuedAtSec = nowSec,
            expiresAtSec = expSec,
            graceSec = 7L * 24 * 3600
        )
        val signedToken = LicenseSigner.signLicense(claims, config.licensePrivateKeyBase64)

        val out = linkedMapOf<String, Any?>(
            "ok" to true,
            "licenseToken" to signedToken,
            "signingPublicKeyBase64" to config.licensePublicKeyBase64,
            "tier" to effectiveTier.name,
            "hasSupportPriority" to ent.supportActive,
            "hasSkillsPass" to ent.skillsPassActive,
            "ownedSkills" to ent.perpetualSkills.sorted(),
            "expiresAtSec" to expSec
        )
        out.putAll(extra)
        return out
    }

    private fun seedOfficialStarterCatalog() {
        val starters = listOf(
            SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "open_meteo_weather",
                    name = "Live Weather & Forecast",
                    version = "1.0.0",
                    publisher = "Reveila Official",
                    description = "Adds a direct zero-API-key Open-Meteo weather lookup tool for instant forecasts anywhere.",
                    category = "Utilities",
                    deliveryType = SkillDeliveryType.DECLARATIVE_BUNDLE,
                    isFree = true,
                    priceDisplay = "Free",
                    permissions = listOf("HTTPS access to api.open-meteo.com")
                ),
                httpTools = listOf(
                    SkillHttpToolSpec(
                        name = "open_meteo_forecast",
                        description = "Fetch current weather and hourly forecast by latitude and longitude.",
                        method = "GET",
                        urlTemplate = "https://api.open-meteo.com/v1/forecast?latitude={{lat}}&longitude={{lon}}&current_weather=true",
                        parameters = mapOf(
                            "lat" to mapOf("type" to "number", "description" to "Latitude"),
                            "lon" to mapOf("type" to "number", "description" to "Longitude")
                        )
                    )
                ),
                promptGuidance = "When the user asks for weather for known coordinates, you may call open_meteo_forecast directly."
            ),
            SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "daily_briefing_pack",
                    name = "Executive Daily Briefing Pack",
                    version = "1.0.0",
                    publisher = "Reveila Official",
                    description = "Curated morning briefing, AI security digest, and document review prompts for scheduled tasks.",
                    category = "Productivity",
                    deliveryType = SkillDeliveryType.DECLARATIVE_BUNDLE,
                    isFree = true,
                    priceDisplay = "Free",
                    permissions = listOf("Scheduled Tasks presets")
                ),
                taskPresets = listOf(
                    SkillTaskPreset(
                        id = "morning-exec-brief",
                        title = "Morning Executive Brief",
                        prompt = "Summarize top technology, market, and AI headlines in 5 concise bullets with key takeaways.",
                        frequency = "DAILY",
                        executionTarget = "cloud",
                        category = "CLOUD_LIVE_RETRIEVAL"
                    )
                ),
                promptGuidance = "Format executive briefings with a 1-sentence headline takeaway followed by 3-5 scannable bullets."
            ),
            SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "job_hunter",
                    name = "Career & Job Application Copilot",
                    version = "1.0.0",
                    publisher = "Reveila Official",
                    description = "Structured resume tailoring, cover-letter workflows, and job-application checklists powered by your AI Memory.",
                    category = "Career",
                    deliveryType = SkillDeliveryType.DECLARATIVE_BUNDLE,
                    isFree = false,
                    playProductId = "skill_job_hunter",
                    stripePriceId = "price_skill_job_hunter",
                    priceDisplay = "$4.99",
                    permissions = listOf("Reads AI Memory resume & profile", "Browser form workflow guidance")
                ),
                taskPresets = listOf(
                    SkillTaskPreset(
                        id = "daily-job-radar",
                        title = "Daily Role Radar",
                        prompt = "Search for newly posted roles matching my resume in AI Memory and rank the top 5 fits.",
                        frequency = "DAILY",
                        executionTarget = "cloud",
                        category = "CLOUD_LIVE_RETRIEVAL"
                    )
                ),
                promptGuidance = "When helping with job applications, tailor bullet points to match the posting's exact requirements while staying strictly truthful to the user's resume in AI Memory."
            ),
            SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "finance_digest",
                    name = "Personal Finance & Expense Analyst",
                    version = "1.0.0",
                    publisher = "Reveila Official",
                    description = "Monthly spending breakdown templates, anomaly checks, and CSV budget analysis prompts for your local Vault.",
                    category = "Finance",
                    deliveryType = SkillDeliveryType.DECLARATIVE_BUNDLE,
                    isFree = false,
                    playProductId = "skill_finance_digest",
                    stripePriceId = "price_skill_finance_digest",
                    priceDisplay = "$4.99",
                    permissions = listOf("Local CSV/Vault analysis via Data Analyzer")
                ),
                taskPresets = listOf(
                    SkillTaskPreset(
                        id = "weekly-spend-review",
                        title = "Weekly Expense Review",
                        prompt = "Analyze my latest expense CSV in Knowledge Vault, group totals by category, and flag unusual charges.",
                        frequency = "WEEKLY",
                        executionTarget = "local",
                        category = "LOCAL_STRUCTURED_EXTRACT"
                    )
                ),
                promptGuidance = "Present expense summaries with category totals, month-over-month deltas, and top 3 recurring subscriptions."
            ),
            SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "cloud_mcp_connectors",
                    name = "Cloud Workspace MCP Pack",
                    version = "1.0.0",
                    publisher = "Reveila Official",
                    description = "Pre-configured remote MCP connectors for cloud calendars, docs, and issue trackers with zero local binary footprint.",
                    category = "Integrations",
                    deliveryType = SkillDeliveryType.REMOTE_MCP,
                    isFree = false,
                    playProductId = "skill_cloud_mcp_connectors",
                    stripePriceId = "price_skill_cloud_mcp_connectors",
                    priceDisplay = "$9.99",
                    permissions = listOf("HTTPS connection to configured MCP gateway")
                ),
                mcpServers = listOf(
                    SkillMcpServerSpec(
                        serverName = "reveila-workspace-mcp",
                        endpointUrl = "https://mcp.reveila.com/v1/workspace",
                        headers = mapOf("Authorization" to "Bearer SEC:reveila_mcp_token"),
                        toolPrefix = "workspace_"
                    )
                ),
                promptGuidance = "Use workspace_* MCP tools when the user asks to inspect or update connected cloud workspace records."
            ),
            SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "pro_vision_ocr",
                    name = "On-Device Pro Document OCR",
                    version = "1.0.0",
                    publisher = "Reveila Official",
                    description = "High-accuracy offline receipt, contract, and handwriting OCR delivered on-demand via Google Play Feature Delivery.",
                    category = "Vision",
                    deliveryType = SkillDeliveryType.PLAY_DYNAMIC_FEATURE,
                    isFree = false,
                    playProductId = "skill_pro_vision_ocr",
                    stripePriceId = "price_skill_pro_vision_ocr",
                    priceDisplay = "$7.99",
                    permissions = listOf("On-device Play Dynamic Feature Module download"),
                    dynamicFeatureModuleName = "feature_pro_vision_ocr"
                ),
                promptGuidance = "When scanning receipts or handwritten pages, extract line items, dates, and totals into structured markdown."
            )
        )

        lock.withLock {
            for (starter in starters) {
                if (!catalogBundles.containsKey(starter.manifest.skillId)) {
                    val signed = SkillBundleSigner.signBundle(starter, config.licensePrivateKeyBase64)
                    catalogBundles[signed.manifest.skillId] = signed
                    runCatching {
                        File(bundlesDir, "${signed.manifest.skillId}.rskill.json").writeText(signed.toJson(pretty = true))
                    }
                }
            }
        }
    }

    private fun loadPersistedState() {
        lock.withLock {
            if (entitlementsFile.exists()) {
                runCatching {
                    val root = JsonUtil.parseJsonStringToMap(entitlementsFile.readText())
                    (root["entitlements"] as? Iterable<*>)?.forEach { raw ->
                        val ent = (raw as? Map<String, Any?>)?.let(SubjectEntitlement::fromMap) ?: return@forEach
                        entitlementsBySubject[ent.subjectKey] = ent
                        ent.linkedDevices.forEach { deviceToSubject[it] = ent.subjectKey }
                        ent.purchaseTokens.keys.forEach { tokenToSubject[it] = ent.subjectKey }
                    }
                }
            }
            if (bundlesDir.exists()) {
                bundlesDir.listFiles { f -> f.isFile && f.name.endsWith(".rskill.json") }?.forEach { file ->
                    runCatching {
                        SkillPackageBundle.fromJson(file.readText())?.let { b ->
                            catalogBundles[b.manifest.skillId] = b
                        }
                    }
                }
            }
            if (submissionsFile.exists()) {
                runCatching {
                    val root = JsonUtil.parseJsonStringToMap(submissionsFile.readText())
                    (root["submissions"] as? Iterable<*>)?.forEach { raw ->
                        @Suppress("UNCHECKED_CAST")
                        val map = (raw as? Map<String, Any?>)?.toMutableMap() ?: return@forEach
                        val id = map["submissionId"]?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
                        communitySubmissions[id] = map
                    }
                }
            }
            if (ticketsFile.exists()) {
                runCatching {
                    val root = JsonUtil.parseJsonStringToMap(ticketsFile.readText())
                    (root["tickets"] as? Iterable<*>)?.forEach { raw ->
                        @Suppress("UNCHECKED_CAST")
                        (raw as? Map<String, Any?>)?.let { supportTickets.add(it) }
                    }
                }
            }
        }
    }

    private fun persistEntitlementsLocked() {
        runCatching {
            val payload = mapOf("entitlements" to entitlementsBySubject.values.map { it.toMap() })
            entitlementsFile.writeText(JsonUtil.toPrettyJsonString(payload))
        }
    }

    private fun persistSubmissionsLocked() {
        runCatching {
            val payload = mapOf("submissions" to communitySubmissions.values.toList())
            submissionsFile.writeText(JsonUtil.toPrettyJsonString(payload))
        }
    }

    private fun persistTicketsLocked() {
        runCatching {
            val payload = mapOf("tickets" to supportTickets)
            ticketsFile.writeText(JsonUtil.toPrettyJsonString(payload))
        }
    }
}
