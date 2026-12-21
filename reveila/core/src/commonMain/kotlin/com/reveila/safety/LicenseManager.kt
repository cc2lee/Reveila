package com.reveila.safety

import com.reveila.crypto.PlatformCryptographer
import com.reveila.system.SystemComponent
import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil

/**
 * Subscription / deployment license tier.
 */
enum class LicenseTier(val rank: Int) {
    FREE(0),
    PRO(1),
    ENTERPRISE(2);

    companion object {
        fun fromRawOrDefault(raw: String?, default: LicenseTier = FREE): LicenseTier {
            val norm = raw?.trim()?.uppercase() ?: return default
            return entries.firstOrNull { it.name == norm } ?: default
        }
    }
}

/**
 * Decoded, cryptographically verified payload of an `RVL1` offline license key.
 */
data class LicenseClaims(
    val licenseId: String,
    val tier: LicenseTier,
    val edition: String = "individual",
    val subject: String = "",
    val tenantId: String = "",
    val maxDevices: Int = 5,
    val features: Set<String> = emptySet(),
    val perpetualSkills: Set<String> = emptySet(),
    val issuedAtSec: Long = 0L,
    val expiresAtSec: Long = 0L, // 0 = Lifetime / perpetual
    val graceSec: Long = 7 * 24 * 3600L
) {
    fun isLifetime(): Boolean = expiresAtSec <= 0L

    fun isExpired(nowSec: Long = PlatformSystem.currentTimeMillis() / 1000L): Boolean {
        if (isLifetime()) return false
        return nowSec > (expiresAtSec + graceSec.coerceAtLeast(0L))
    }

    fun isInGracePeriod(nowSec: Long = PlatformSystem.currentTimeMillis() / 1000L): Boolean {
        if (isLifetime()) return false
        return nowSec > expiresAtSec && nowSec <= (expiresAtSec + graceSec.coerceAtLeast(0L))
    }

    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "lic" to licenseId,
        "tier" to tier.name,
        "edition" to edition,
        "sub" to subject,
        "tenantId" to tenantId,
        "maxDevices" to maxDevices,
        "features" to features.toList().sorted(),
        "iat" to issuedAtSec,
        "exp" to expiresAtSec,
        "graceSec" to graceSec
    ).apply {
        if (perpetualSkills.isNotEmpty()) {
            put("skills", perpetualSkills.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.sorted())
        }
    }

    companion object {
        fun fromMap(map: Map<String, Any?>): LicenseClaims? {
            val lic = map["lic"]?.toString()?.trim().orEmpty()
            if (lic.isEmpty()) return null
            val tier = LicenseTier.fromRawOrDefault(map["tier"]?.toString(), LicenseTier.FREE)
            val edition = map["edition"]?.toString()?.trim()?.lowercase()?.ifEmpty { "individual" } ?: "individual"
            val sub = map["sub"]?.toString()?.trim().orEmpty()
            val tenantId = map["tenantId"]?.toString()?.trim().orEmpty()
            val maxDevices = (map["maxDevices"] as? Number)?.toInt()
                ?: map["maxDevices"]?.toString()?.toIntOrNull()
                ?: 5
            val features = when (val raw = map["features"]) {
                is Iterable<*> -> raw.mapNotNull { it?.toString()?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }.toSet()
                is String -> raw.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
                else -> emptySet()
            }
            val perpetualSkills = when (val raw = map["skills"]) {
                is Iterable<*> -> raw.mapNotNull { it?.toString()?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }.toSet()
                is String -> raw.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
                else -> emptySet()
            }
            val iat = (map["iat"] as? Number)?.toLong() ?: map["iat"]?.toString()?.toLongOrNull() ?: 0L
            val exp = (map["exp"] as? Number)?.toLong() ?: map["exp"]?.toString()?.toLongOrNull() ?: 0L
            val grace = (map["graceSec"] as? Number)?.toLong() ?: map["graceSec"]?.toString()?.toLongOrNull() ?: (7 * 24 * 3600L)

            return LicenseClaims(
                licenseId = lic,
                tier = tier,
                edition = edition,
                subject = sub,
                tenantId = tenantId,
                maxDevices = maxDevices,
                features = features,
                perpetualSkills = perpetualSkills,
                issuedAtSec = iat,
                expiresAtSec = exp,
                graceSec = grace
            )
        }
    }
}

data class LicenseVerificationResult(
    val valid: Boolean,
    val tier: LicenseTier,
    val enforcementEnabled: Boolean,
    val claims: LicenseClaims? = null,
    val inGracePeriod: Boolean = false,
    val reason: String = "",
    val signatureVerified: Boolean = false
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "valid" to valid,
        "tier" to tier.name,
        "enforcementEnabled" to enforcementEnabled,
        "inGracePeriod" to inGracePeriod,
        "signatureVerified" to signatureVerified,
        "reason" to reason,
        "claims" to claims?.toMap()
    )
}

/**
 * Offline-verifiable ECDSA P-256 (`SHA256withECDSA`) license manager for Reveila-Suite & Aegin.
 *
 * Key Format: `RVL1.<base64url(payloadJson)>.<base64url(derSignature)>`
 *
 * By default (`enforceLicenseGating = false`), Aegin ships in **Free / Early-Access** mode so all
 * personal features work out of the box with zero friction until you choose to enable enforcement
 * via `license.enforcement.enabled=true` (or programmatically).
 */
open class LicenseManager(
    private var publicKeyBase64: String = "",
    private var enforceLicenseGating: Boolean = false,
    private val clockSec: () -> Long = { PlatformSystem.currentTimeMillis() / 1000L },
    private val crypto: PlatformCryptographer = PlatformCryptographer()
) : SystemComponent() {

    companion object {
        const val COMPONENT_NAME: String = "LicenseManager"
        const val TOKEN_PREFIX: String = "RVL1"
        const val LICENSE_FILE_NAME: String = "license.key"

        const val FEATURE_CLUSTER_SYNC: String = "cluster_sync"
        const val FEATURE_MULTIMODAL_SPECIALISTS: String = "multimodal_specialists"
        const val FEATURE_CHANNELS: String = "channels"
        const val FEATURE_ENTERPRISE_GOVERNANCE: String = "enterprise_governance"
        const val FEATURE_SUPPORT_PRIORITY: String = "support.priority"
        const val FEATURE_SUPPORT_DIAGNOSTICS: String = "support.diagnostics"
        const val FEATURE_SKILLS_PASS: String = "skills.all_access"
        const val SKILL_FEATURE_PREFIX: String = "skill:"

        fun skillFeature(skillId: String): String =
            "$SKILL_FEATURE_PREFIX${skillId.trim().lowercase()}"

        val FREE_FEATURES: Set<String> = setOf(
            "local_ai",
            "spaces",
            "knowledge_vault",
            "standing_instructions",
            "basic_tasks"
        )

        val PRO_FEATURES: Set<String> = FREE_FEATURES + setOf(
            FEATURE_CLUSTER_SYNC,
            FEATURE_MULTIMODAL_SPECIALISTS,
            FEATURE_CHANNELS,
            FEATURE_SUPPORT_PRIORITY,
            FEATURE_SUPPORT_DIAGNOSTICS
        )

        val ENTERPRISE_FEATURES: Set<String> = PRO_FEATURES + setOf(
            FEATURE_ENTERPRISE_GOVERNANCE,
            "multi_tenant",
            "ciso_flight_recorder",
            "dual_model_audit"
        )

        fun base64UrlToStandard(input: String): String {
            val replaced = input.trim().replace('-', '+').replace('_', '/')
            val pad = (4 - (replaced.length % 4)) % 4
            return replaced + "=".repeat(pad)
        }

        fun standardToBase64Url(input: String): String {
            return input.trim().replace('+', '-').replace('/', '_').trimEnd('=')
        }
    }

    private val lock = PlatformLock()
    private var currentStatus: LicenseVerificationResult = LicenseVerificationResult(
        valid = true,
        tier = LicenseTier.FREE,
        enforcementEnabled = enforceLicenseGating,
        reason = "Free / Early-Access edition active."
    )

    override fun onStart() {
        val props = context?.properties
        props?.getProperty("license.enforcement.enabled")?.trim()?.let { raw ->
            enforceLicenseGating = raw.equals("true", ignoreCase = true)
        }
        props?.getProperty("license.public.key")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            publicKeyBase64 = it
        }
        reloadLicense()
        logger.info("LicenseManager started (tier=${currentStatus.tier}, enforcement=$enforceLicenseGating).")
    }

    override fun onStop() {
    }

    fun setEnforcementEnabled(enabled: Boolean) {
        lock.withLock {
            enforceLicenseGating = enabled
            currentStatus = currentStatus.copy(enforcementEnabled = enabled)
        }
    }

    fun isEnforcementEnabled(): Boolean = lock.withLock { enforceLicenseGating }

    fun setPublicKeyBase64(pubKeyB64: String) {
        lock.withLock {
            publicKeyBase64 = pubKeyB64.trim()
        }
    }

    fun getStatus(): LicenseVerificationResult = lock.withLock { currentStatus }

    /**
     * Checks whether [feature] is unlocked for the current installation.
     * When `enforceLicenseGating == false` (default free launch mode), all personal/Pro features are allowed.
     */
    open fun hasFeature(feature: String): Boolean {
        val norm = feature.trim().lowercase()
        if (norm.isEmpty()) return true
        val status = getStatus()
        if (!status.enforcementEnabled) {
            return true
        }
        if (norm in FREE_FEATURES) return true
        if (!status.valid) return false

        val explicitFeatures = status.claims?.features.orEmpty()
        if (norm in explicitFeatures) return true

        return when (status.tier) {
            LicenseTier.ENTERPRISE -> norm in ENTERPRISE_FEATURES
            LicenseTier.PRO -> norm in PRO_FEATURES
            LicenseTier.FREE -> norm in FREE_FEATURES
        }
    }

    fun isPro(): Boolean {
        val status = getStatus()
        return !status.enforcementEnabled || (status.valid && status.tier.rank >= LicenseTier.PRO.rank)
    }

    fun isEnterprise(): Boolean {
        val status = getStatus()
        return status.valid && status.tier == LicenseTier.ENTERPRISE
    }

    /**
     * Returns true when the user has an active Priority Support Plan subscription
     * (or Pro/Enterprise tier when valid). Unlike core free Aegin features, support plan
     * gating explicitly requires an active subscription or Pro/Enterprise entitlement.
     */
    open fun hasSupportPriority(): Boolean {
        val status = getStatus()
        if (!status.valid) return false
        val features = status.claims?.features.orEmpty()
        return FEATURE_SUPPORT_PRIORITY in features ||
            status.tier.rank >= LicenseTier.PRO.rank
    }

    /**
     * Returns true when [skillId] is unlocked via:
     * 1. Perpetual one-time purchase (`claims.perpetualSkills`, survives subscription expiration!),
     * 2. Active subscription feature (`skill:<id>` or `skills.all_access`), or
     * 3. Non-enforced dev/free-access mode (`enforceLicenseGating == false`).
     */
    open fun hasSkill(skillId: String): Boolean {
        val norm = skillId.trim().lowercase()
        if (norm.isEmpty()) return false
        val status = getStatus()
        if (!status.enforcementEnabled) return true

        val claims = status.claims ?: return false
        // Perpetual one-time purchases remain valid as long as the token signature verified,
        // even if an attached Support Plan subscription has expired.
        if (status.signatureVerified && norm in claims.perpetualSkills) {
            return true
        }
        if (!status.valid) return false
        return FEATURE_SKILLS_PASS in claims.features ||
            skillFeature(norm) in claims.features ||
            status.tier == LicenseTier.ENTERPRISE
    }

    /**
     * Lists all skill IDs owned either perpetually or via active subscription features.
     */
    open fun ownedSkillIds(): Set<String> {
        val status = getStatus()
        val claims = status.claims ?: return emptySet()
        val out = linkedSetOf<String>()
        if (status.signatureVerified) {
            out.addAll(claims.perpetualSkills)
        }
        if (status.valid) {
            claims.features
                .filter { it.startsWith(SKILL_FEATURE_PREFIX) }
                .mapTo(out) { it.removePrefix(SKILL_FEATURE_PREFIX) }
        }
        return out
    }

    open fun getCurrentToken(): String? = readLicenseFile()
        ?: context?.properties?.getProperty("reveila.license.key")?.trim()?.takeIf { it.isNotEmpty() }

    open fun getStatusJson(): String {
        val status = getStatus()
        val map = LinkedHashMap<String, Any?>(status.toMap())
        map["hasSupportPriority"] = hasSupportPriority()
        map["ownedSkills"] = ownedSkillIds().sorted()
        map["hasSkillsPass"] = status.valid && (FEATURE_SKILLS_PASS in status.claims?.features.orEmpty())
        return JsonUtil.toJsonString(map)
    }

    /**
     * Verifies an `RVL1` license token offline without modifying stored state.
     */
    open fun verifyToken(
        rawToken: String?,
        expectedTenantId: String? = null
    ): LicenseVerificationResult {
        val token = rawToken?.trim().orEmpty()
        val enforced = isEnforcementEnabled()
        if (token.isEmpty()) {
            return LicenseVerificationResult(
                valid = !enforced,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                reason = if (enforced) "No license key installed." else "Free / Early-Access edition active."
            )
        }

        val parts = token.split('.')
        if (parts.size != 3 || parts[0] != TOKEN_PREFIX) {
            return LicenseVerificationResult(
                valid = false,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                reason = "Malformed license key format (expected RVL1.<payload>.<signature>)."
            )
        }

        val pubKeyStr = lock.withLock { publicKeyBase64 }
        if (pubKeyStr.isBlank()) {
            return LicenseVerificationResult(
                valid = false,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                reason = "License public key is not configured."
            )
        }

        val payloadBytes: ByteArray
        val sigBytes: ByteArray
        val pubKeyBytes: ByteArray
        try {
            payloadBytes = crypto.base64Decode(base64UrlToStandard(parts[1]))
            sigBytes = crypto.base64Decode(base64UrlToStandard(parts[2]))
            pubKeyBytes = crypto.base64Decode(base64UrlToStandard(pubKeyStr))
        } catch (e: Exception) {
            return LicenseVerificationResult(
                valid = false,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                reason = "Failed to decode license key Base64: ${e.message}"
            )
        }

        val sigOk = try {
            crypto.verifyEcdsaP256Signature(payloadBytes, sigBytes, pubKeyBytes)
        } catch (_: Exception) {
            false
        }
        if (!sigOk) {
            return LicenseVerificationResult(
                valid = false,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                reason = "Invalid cryptographic signature on license key."
            )
        }

        val claims = try {
            val json = payloadBytes.decodeToString()
            LicenseClaims.fromMap(JsonUtil.parseJsonStringToMap(json))
        } catch (e: Exception) {
            null
        } ?: return LicenseVerificationResult(
            valid = false,
            tier = LicenseTier.FREE,
            enforcementEnabled = enforced,
            reason = "License payload JSON is invalid."
        )

        val now = clockSec()
        if (claims.isExpired(now)) {
            return LicenseVerificationResult(
                valid = false,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                claims = claims,
                signatureVerified = true,
                reason = "License [${claims.licenseId}] expired."
            )
        }

        val expectedTenant = expectedTenantId?.trim()?.takeIf { it.isNotEmpty() }
            ?: context?.properties?.getProperty("reveila.tenant.id")?.trim()?.takeIf { it.isNotEmpty() }
        if (claims.tier == LicenseTier.ENTERPRISE &&
            claims.tenantId.isNotBlank() &&
            !expectedTenant.isNullOrBlank() &&
            !claims.tenantId.equals(expectedTenant, ignoreCase = true)
        ) {
            return LicenseVerificationResult(
                valid = false,
                tier = LicenseTier.FREE,
                enforcementEnabled = enforced,
                claims = claims,
                signatureVerified = true,
                reason = "Enterprise license is bound to tenant '${claims.tenantId}', not '$expectedTenant'."
            )
        }

        val inGrace = claims.isInGracePeriod(now)
        return LicenseVerificationResult(
            valid = true,
            tier = claims.tier,
            enforcementEnabled = enforced,
            claims = claims,
            inGracePeriod = inGrace,
            signatureVerified = true,
            reason = if (inGrace) "License [${claims.licenseId}] valid (in renewal grace period)." else "License [${claims.licenseId}] verified (${claims.tier.name})."
        )
    }

    /**
     * Validates and persists [rawToken] to `${system.home}/configs/license.key` if valid.
     */
    open fun installLicenseKey(rawToken: String, expectedTenantId: String? = null): LicenseVerificationResult {
        val result = verifyToken(rawToken, expectedTenantId)
        if ((result.valid || result.signatureVerified) && result.claims != null) {
            lock.withLock {
                currentStatus = result
            }
            saveLicenseFile(rawToken.trim())
        }
        return result
    }

    /**
     * Reloads the active license from `${system.home}/configs/license.key` or `reveila.license.key`.
     */
    open fun reloadLicense(): LicenseVerificationResult {
        val token = readLicenseFile()
            ?: context?.properties?.getProperty("reveila.license.key")?.trim()?.takeIf { it.isNotEmpty() }
        val result = verifyToken(token)
        lock.withLock {
            currentStatus = result
        }
        return result
    }

    private fun resolveLicenseFilePath(): String? {
        val home = context?.properties?.getProperty("system.home")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val fs = PlatformFileSystem()
        val configsDir = fs.resolve(home, "configs")
        if (!fs.exists(configsDir)) {
            try {
                fs.createDirectories(configsDir)
            } catch (_: Exception) {
            }
        }
        return fs.resolve(configsDir, LICENSE_FILE_NAME)
    }

    private fun readLicenseFile(): String? {
        val path = resolveLicenseFilePath() ?: return null
        val fs = PlatformFileSystem()
        if (!fs.exists(path)) return null
        return try {
            fs.readText(path).trim().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveLicenseFile(token: String) {
        val path = resolveLicenseFilePath() ?: return
        try {
            PlatformFileSystem().writeText(path, token, append = false)
        } catch (_: Exception) {
        }
    }
}
