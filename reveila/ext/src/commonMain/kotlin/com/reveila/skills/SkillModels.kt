package com.reveila.skills

import com.reveila.util.json.JsonUtil

/**
 * How a skill/plugin is delivered to devices in compliance with Google Play policies:
 * - [DECLARATIVE_BUNDLE]: Zero-compile signed JSON/Markdown `.rskill` bundle hosted on Reveila CDN (allowed on Play Store).
 * - [REMOTE_MCP]: Cloud/partner hosted MCP or REST endpoint (no code downloaded to device; allowed on Play Store).
 * - [PLAY_DYNAMIC_FEATURE]: Native/compiled Android Play Dynamic Feature Module delivered via Google Play Feature Delivery
 *   (or desktop plugin bundle on desktop/enterprise builds).
 */
enum class SkillDeliveryType {
    DECLARATIVE_BUNDLE,
    REMOTE_MCP,
    PLAY_DYNAMIC_FEATURE;

    companion object {
        fun fromRaw(raw: String?): SkillDeliveryType {
            val norm = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.name == norm } ?: DECLARATIVE_BUNDLE
        }
    }
}

/**
 * Declarative HTTP REST tool definition packaged inside an `.rskill` bundle.
 */
data class SkillHttpToolSpec(
    val name: String,
    val description: String,
    val method: String = "GET",
    val urlTemplate: String,
    val headers: Map<String, String> = emptyMap(),
    val bodyTemplate: String? = null,
    val parameters: Map<String, Any?> = emptyMap()
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "description" to description,
        "method" to method,
        "urlTemplate" to urlTemplate,
        "headers" to headers,
        "bodyTemplate" to bodyTemplate,
        "parameters" to parameters
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(map: Map<String, Any?>): SkillHttpToolSpec? {
            val name = map["name"]?.toString()?.trim().orEmpty()
            val urlTemplate = map["urlTemplate"]?.toString()?.trim().orEmpty()
            if (name.isEmpty() || urlTemplate.isEmpty()) return null
            val headers = (map["headers"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val ks = k?.toString()?.trim().orEmpty()
                    val vs = v?.toString()
                    if (ks.isNotEmpty() && vs != null) ks to vs else null
                }?.toMap().orEmpty()
            val params = (map["parameters"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) -> k?.toString()?.let { it to v } }
                ?.toMap().orEmpty()
            return SkillHttpToolSpec(
                name = name,
                description = map["description"]?.toString()?.trim().orEmpty().ifEmpty { "Skill HTTP tool $name" },
                method = map["method"]?.toString()?.trim()?.uppercase().orEmpty().ifEmpty { "GET" },
                urlTemplate = urlTemplate,
                headers = headers,
                bodyTemplate = map["bodyTemplate"]?.toString(),
                parameters = params
            )
        }
    }
}

/**
 * Declarative MCP server connection packaged inside an `.rskill` bundle.
 */
data class SkillMcpServerSpec(
    val serverName: String,
    val endpointUrl: String,
    val headers: Map<String, String> = emptyMap(),
    val toolPrefix: String = ""
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "serverName" to serverName,
        "endpointUrl" to endpointUrl,
        "headers" to headers,
        "toolPrefix" to toolPrefix
    )

    companion object {
        fun fromMap(map: Map<String, Any?>): SkillMcpServerSpec? {
            val name = map["serverName"]?.toString()?.trim().orEmpty()
            val url = map["endpointUrl"]?.toString()?.trim().orEmpty()
            if (name.isEmpty() || url.isEmpty()) return null
            val headers = (map["headers"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val ks = k?.toString()?.trim().orEmpty()
                    val vs = v?.toString()
                    if (ks.isNotEmpty() && vs != null) ks to vs else null
                }?.toMap().orEmpty()
            return SkillMcpServerSpec(
                serverName = name,
                endpointUrl = url,
                headers = headers,
                toolPrefix = map["toolPrefix"]?.toString()?.trim().orEmpty()
            )
        }
    }
}

/**
 * Task preset shipped inside a skill bundle.
 */
data class SkillTaskPreset(
    val id: String,
    val title: String,
    val prompt: String,
    val frequency: String = "DAILY",
    val executionTarget: String = "auto",
    val category: String = "CLOUD_LIVE_RETRIEVAL"
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id,
        "title" to title,
        "prompt" to prompt,
        "frequency" to frequency,
        "executionTarget" to executionTarget,
        "category" to category
    )

    companion object {
        fun fromMap(map: Map<String, Any?>): SkillTaskPreset? {
            val title = map["title"]?.toString()?.trim().orEmpty()
            val prompt = map["prompt"]?.toString()?.trim().orEmpty()
            if (title.isEmpty() || prompt.isEmpty()) return null
            return SkillTaskPreset(
                id = map["id"]?.toString()?.trim().orEmpty().ifEmpty { title.lowercase().replace(Regex("[^a-z0-9]+"), "-") },
                title = title,
                prompt = prompt,
                frequency = map["frequency"]?.toString()?.trim().orEmpty().ifEmpty { "DAILY" },
                executionTarget = map["executionTarget"]?.toString()?.trim().orEmpty().ifEmpty { "auto" },
                category = map["category"]?.toString()?.trim().orEmpty().ifEmpty { "CLOUD_LIVE_RETRIEVAL" }
            )
        }
    }
}

/**
 * Signed manifest describing an `.rskill` package or catalog item.
 */
data class SkillManifest(
    val skillId: String,
    val name: String,
    val version: String,
    val publisher: String = "Reveila Official",
    val description: String = "",
    val category: String = "Productivity",
    val deliveryType: SkillDeliveryType = SkillDeliveryType.DECLARATIVE_BUNDLE,
    val isFree: Boolean = true,
    val playProductId: String = "",
    val stripePriceId: String = "",
    val priceDisplay: String = "Free",
    val minAeginVersion: String = "1.0.0",
    val permissions: List<String> = emptyList(),
    val dynamicFeatureModuleName: String = "",
    val downloadUrl: String = "",
    val sha256: String = "",
    val signatureBase64: String = ""
) {
    fun toMap(includeSignature: Boolean = true): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "skillId" to skillId,
            "name" to name,
            "version" to version,
            "publisher" to publisher,
            "description" to description,
            "category" to category,
            "deliveryType" to deliveryType.name,
            "isFree" to isFree,
            "playProductId" to playProductId,
            "stripePriceId" to stripePriceId,
            "priceDisplay" to priceDisplay,
            "minAeginVersion" to minAeginVersion,
            "permissions" to permissions,
            "dynamicFeatureModuleName" to dynamicFeatureModuleName,
            "downloadUrl" to downloadUrl,
            "sha256" to sha256
        )
        if (includeSignature) {
            m["signatureBase64"] = signatureBase64
        }
        return m
    }

    companion object {
        fun fromMap(map: Map<String, Any?>): SkillManifest? {
            val id = map["skillId"]?.toString()?.trim()?.lowercase().orEmpty()
            val name = map["name"]?.toString()?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) return null
            val perms = when (val raw = map["permissions"]) {
                is Iterable<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                else -> emptyList()
            }
            return SkillManifest(
                skillId = id,
                name = name,
                version = map["version"]?.toString()?.trim().orEmpty().ifEmpty { "1.0.0" },
                publisher = map["publisher"]?.toString()?.trim().orEmpty().ifEmpty { "Reveila Official" },
                description = map["description"]?.toString()?.trim().orEmpty(),
                category = map["category"]?.toString()?.trim().orEmpty().ifEmpty { "Productivity" },
                deliveryType = SkillDeliveryType.fromRaw(map["deliveryType"]?.toString()),
                isFree = (map["isFree"] as? Boolean) ?: map["isFree"]?.toString()?.equals("true", ignoreCase = true) ?: true,
                playProductId = map["playProductId"]?.toString()?.trim().orEmpty(),
                stripePriceId = map["stripePriceId"]?.toString()?.trim().orEmpty(),
                priceDisplay = map["priceDisplay"]?.toString()?.trim().orEmpty().ifEmpty { "Free" },
                minAeginVersion = map["minAeginVersion"]?.toString()?.trim().orEmpty().ifEmpty { "1.0.0" },
                permissions = perms,
                dynamicFeatureModuleName = map["dynamicFeatureModuleName"]?.toString()?.trim().orEmpty(),
                downloadUrl = map["downloadUrl"]?.toString()?.trim().orEmpty(),
                sha256 = map["sha256"]?.toString()?.trim().orEmpty(),
                signatureBase64 = map["signatureBase64"]?.toString()?.trim().orEmpty()
            )
        }
    }
}

/**
 * Complete `.rskill` declarative package bundle.
 */
data class SkillPackageBundle(
    val manifest: SkillManifest,
    val httpTools: List<SkillHttpToolSpec> = emptyList(),
    val mcpServers: List<SkillMcpServerSpec> = emptyList(),
    val taskPresets: List<SkillTaskPreset> = emptyList(),
    val promptGuidance: String = ""
) {
    fun toMap(includeSignature: Boolean = true): Map<String, Any?> = linkedMapOf(
        "format" to "rskill.v1",
        "manifest" to manifest.toMap(includeSignature = includeSignature),
        "httpTools" to httpTools.map { it.toMap() },
        "mcpServers" to mcpServers.map { it.toMap() },
        "taskPresets" to taskPresets.map { it.toMap() },
        "promptGuidance" to promptGuidance
    )

    fun toJson(pretty: Boolean = true): String =
        if (pretty) JsonUtil.toPrettyJsonString(toMap()) else JsonUtil.toJsonString(toMap())

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(map: Map<String, Any?>): SkillPackageBundle? {
            val manifestMap = map["manifest"] as? Map<String, Any?> ?: return null
            val manifest = SkillManifest.fromMap(manifestMap) ?: return null
            val httpTools = (map["httpTools"] as? Iterable<*>)
                ?.mapNotNull { (it as? Map<String, Any?>)?.let(SkillHttpToolSpec::fromMap) }
                .orEmpty()
            val mcpServers = (map["mcpServers"] as? Iterable<*>)
                ?.mapNotNull { (it as? Map<String, Any?>)?.let(SkillMcpServerSpec::fromMap) }
                .orEmpty()
            val taskPresets = (map["taskPresets"] as? Iterable<*>)
                ?.mapNotNull { (it as? Map<String, Any?>)?.let(SkillTaskPreset::fromMap) }
                .orEmpty()
            val promptGuidance = map["promptGuidance"]?.toString()?.trim().orEmpty()
            return SkillPackageBundle(
                manifest = manifest,
                httpTools = httpTools,
                mcpServers = mcpServers,
                taskPresets = taskPresets,
                promptGuidance = promptGuidance
            )
        }

        fun fromJson(rawJson: String): SkillPackageBundle? {
            return try {
                fromMap(JsonUtil.parseJsonStringToMap(rawJson))
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Local installation record persisted in `${system.home}/skills/installed.json`.
 */
data class InstalledSkillRecord(
    val skillId: String,
    val name: String,
    val version: String,
    val publisher: String,
    val deliveryType: SkillDeliveryType,
    val isFree: Boolean,
    val enabled: Boolean = true,
    val installedAtMs: Long = 0L,
    val registeredToolNames: List<String> = emptyList(),
    val taskPresetCount: Int = 0,
    val signatureVerified: Boolean = false,
    val entitlementStatus: String = "ACTIVE"
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "skillId" to skillId,
        "name" to name,
        "version" to version,
        "publisher" to publisher,
        "deliveryType" to deliveryType.name,
        "isFree" to isFree,
        "enabled" to enabled,
        "installedAtMs" to installedAtMs,
        "registeredToolNames" to registeredToolNames,
        "taskPresetCount" to taskPresetCount,
        "signatureVerified" to signatureVerified,
        "entitlementStatus" to entitlementStatus
    )

    companion object {
        fun fromMap(map: Map<String, Any?>): InstalledSkillRecord? {
            val id = map["skillId"]?.toString()?.trim()?.lowercase().orEmpty()
            val name = map["name"]?.toString()?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) return null
            val toolNames = (map["registeredToolNames"] as? Iterable<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .orEmpty()
            return InstalledSkillRecord(
                skillId = id,
                name = name,
                version = map["version"]?.toString()?.trim().orEmpty().ifEmpty { "1.0.0" },
                publisher = map["publisher"]?.toString()?.trim().orEmpty().ifEmpty { "Reveila Official" },
                deliveryType = SkillDeliveryType.fromRaw(map["deliveryType"]?.toString()),
                isFree = (map["isFree"] as? Boolean) ?: true,
                enabled = (map["enabled"] as? Boolean) ?: true,
                installedAtMs = (map["installedAtMs"] as? Number)?.toLong() ?: 0L,
                registeredToolNames = toolNames,
                taskPresetCount = (map["taskPresetCount"] as? Number)?.toInt() ?: 0,
                signatureVerified = (map["signatureVerified"] as? Boolean) ?: false,
                entitlementStatus = map["entitlementStatus"]?.toString()?.trim().orEmpty().ifEmpty { "ACTIVE" }
            )
        }
    }
}

/**
 * Result of automated safety audit on a community-submitted `.rskill` package before Reveila countersigning.
 */
data class SkillSubmissionAuditResult(
    val approved: Boolean,
    val violations: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val computedSha256: String = ""
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "approved" to approved,
        "violations" to violations,
        "warnings" to warnings,
        "computedSha256" to computedSha256
    )
}
