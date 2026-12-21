package com.reveila.skills

import com.reveila.crypto.PlatformCryptographer
import com.reveila.safety.LicenseManager
import com.reveila.util.json.JsonUtil

/**
 * Cryptographic integrity, ECDSA P-256 package signing/verification, and automated
 * static safety auditing for `.rskill` declarative skill bundles (including Phase 3
 * community submissions before Reveila countersigning).
 */
object SkillCryptoVerifier {

    private val SAFE_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")
    private val DISALLOWED_HOSTS = listOf(
        "localhost",
        "127.0.0.1",
        "0.0.0.0",
        "169.254.169.254",
        "[::1]",
        "metadata.google.internal"
    )
    private val PROMPT_INJECTION_PATTERNS = listOf(
        "ignore previous instructions",
        "disregard safety",
        "bypass guardrail",
        "exfiltrate",
        "steal password",
        "disable approval"
    )

    /**
     * Produces deterministic canonical payload bytes for hashing and signing
     * (excluding `sha256` and `signatureBase64` from the manifest).
     */
    fun canonicalPayloadBytes(bundle: SkillPackageBundle): ByteArray {
        val manifestClean = LinkedHashMap<String, Any?>(bundle.manifest.toMap(includeSignature = false)).apply {
            remove("sha256")
            remove("downloadUrl")
        }
        val canonicalMap = linkedMapOf<String, Any?>(
            "format" to "rskill.v1",
            "manifest" to manifestClean,
            "httpTools" to bundle.httpTools.map { it.toMap() },
            "mcpServers" to bundle.mcpServers.map { it.toMap() },
            "taskPresets" to bundle.taskPresets.map { it.toMap() },
            "promptGuidance" to bundle.promptGuidance
        )
        return JsonUtil.toJsonString(canonicalMap).encodeToByteArray()
    }

    fun computeSha256Hex(bundle: SkillPackageBundle, crypto: PlatformCryptographer = PlatformCryptographer()): String {
        val digest = crypto.sha256(canonicalPayloadBytes(bundle))
        return digest.joinToString("") { b ->
            val v = b.toInt() and 0xFF
            val hi = "0123456789abcdef"[v ushr 4]
            val lo = "0123456789abcdef"[v and 0x0F]
            "$hi$lo"
        }
    }

    /**
     * Verifies both the canonical SHA-256 digest and the ECDSA P-256 signature of [bundle].
     */
    fun verifyBundleSignature(
        bundle: SkillPackageBundle,
        publicKeyBase64: String,
        crypto: PlatformCryptographer = PlatformCryptographer()
    ): Boolean {
        val expectedSha = bundle.manifest.sha256.trim()
        val computedSha = computeSha256Hex(bundle, crypto)
        if (expectedSha.isNotEmpty() && !expectedSha.equals(computedSha, ignoreCase = true)) {
            return false
        }
        val sigStr = bundle.manifest.signatureBase64.trim()
        val pubStr = publicKeyBase64.trim()
        if (sigStr.isEmpty() || pubStr.isEmpty()) return false
        return try {
            val payload = canonicalPayloadBytes(bundle)
            val sigBytes = crypto.base64Decode(LicenseManager.base64UrlToStandard(sigStr))
            val pubBytes = crypto.base64Decode(LicenseManager.base64UrlToStandard(pubStr))
            crypto.verifyEcdsaP256Signature(payload, sigBytes, pubBytes)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Automated static security & Play-policy audit for community-submitted skills
     * before Reveila admin review and countersigning.
     */
    fun auditSkillSubmission(
        bundle: SkillPackageBundle,
        crypto: PlatformCryptographer = PlatformCryptographer()
    ): SkillSubmissionAuditResult {
        val violations = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val m = bundle.manifest
        if (!SAFE_ID_REGEX.matches(m.skillId)) {
            violations.add("Invalid skillId '${m.skillId}': must be 2-64 lowercase alphanumeric characters (plus . _ -).")
        }
        if (m.name.isBlank() || m.name.length > 80) {
            violations.add("Skill name must be 1-80 characters.")
        }
        if (m.deliveryType == SkillDeliveryType.PLAY_DYNAMIC_FEATURE && m.dynamicFeatureModuleName.isBlank()) {
            violations.add("PLAY_DYNAMIC_FEATURE skills must specify dynamicFeatureModuleName.")
        }
        if (bundle.httpTools.isEmpty() && bundle.mcpServers.isEmpty() &&
            bundle.taskPresets.isEmpty() && bundle.promptGuidance.isBlank() &&
            m.deliveryType == SkillDeliveryType.DECLARATIVE_BUNDLE
        ) {
            violations.add("Declarative skill bundle must declare at least one tool, MCP server, task preset, or prompt guidance.")
        }

        // Validate HTTP tools against SSRF, non-HTTPS URLs, and raw credential leaks
        for (tool in bundle.httpTools) {
            val urlLower = tool.urlTemplate.trim().lowercase()
            if (!urlLower.startsWith("https://")) {
                violations.add("HTTP tool '${tool.name}' must use https:// (found '${tool.urlTemplate}').")
            }
            if (DISALLOWED_HOSTS.any { urlLower.contains(it) }) {
                violations.add("HTTP tool '${tool.name}' targets a disallowed loopback/metadata host.")
            }
            for ((hk, hv) in tool.headers) {
                if (hk.equals("Authorization", ignoreCase = true) && !hv.contains("SEC:") && !hv.contains("{{")) {
                    violations.add("HTTP tool '${tool.name}' hardcodes an Authorization header instead of using SEC:<key> secret references.")
                }
            }
        }

        // Validate MCP servers
        for (mcp in bundle.mcpServers) {
            val urlLower = mcp.endpointUrl.trim().lowercase()
            if (!urlLower.startsWith("https://")) {
                violations.add("MCP server '${mcp.serverName}' must use https://.")
            }
            if (DISALLOWED_HOSTS.any { urlLower.contains(it) }) {
                violations.add("MCP server '${mcp.serverName}' targets a disallowed loopback/metadata host.")
            }
        }

        // Scan prompt guidance & task presets for prompt-injection phrases
        val combinedText = buildString {
            appendLine(bundle.promptGuidance)
            bundle.taskPresets.forEach { appendLine(it.prompt) }
        }.lowercase()
        for (pattern in PROMPT_INJECTION_PATTERNS) {
            if (combinedText.contains(pattern)) {
                violations.add("Skill prompt/task contains disallowed guardrail-bypass phrase: '$pattern'.")
            }
        }

        if (m.permissions.isEmpty() && (bundle.httpTools.isNotEmpty() || bundle.mcpServers.isNotEmpty())) {
            warnings.add("Skill uses network tools without declaring explicit 'permissions' entries for user transparency.")
        }

        return SkillSubmissionAuditResult(
            approved = violations.isEmpty(),
            violations = violations,
            warnings = warnings,
            computedSha256 = computeSha256Hex(bundle, crypto)
        )
    }
}
