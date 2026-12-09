package com.reveila.ai.forge

import com.reveila.system.Constants
import com.reveila.system.Properties

enum class PluginForgeMode {
    USER_APPROVAL,
    AUTONOMOUS,
    PROMPT_ONLY;

    companion object {
        fun parse(raw: String?): PluginForgeMode {
            return when (raw?.trim()?.uppercase()) {
                Constants.AI_SELF_IMPROVE_MODE_AUTONOMOUS -> AUTONOMOUS
                Constants.AI_SELF_IMPROVE_MODE_PROMPT_ONLY -> PROMPT_ONLY
                else -> USER_APPROVAL
            }
        }
    }
}

enum class ForgeSubmissionStatus {
    PENDING_APPROVAL,
    ACTIVE,
    REJECTED,
    FAILED,
    UNINSTALLED
}

data class PluginForgePolicy(
    val enabled: Boolean = false,
    val mode: PluginForgeMode = PluginForgeMode.USER_APPROVAL,
    val autonomousNeedEnabled: Boolean = false,
    val maxCompileRetries: Int = 3,
    val maxPlugins: Int = 50,
    val clusterPublish: Boolean = false,
    val internetAccessBlocked: Boolean = false
) {
    fun canForge(isAutonomousTrigger: Boolean): Pair<Boolean, String?> {
        if (!enabled) {
            return false to "Self-improving plugin forge is disabled. Enable '${Constants.AI_SELF_IMPROVE_ENABLED}=true' in reveila.properties or Aegin Settings."
        }
        if (isAutonomousTrigger && (!autonomousNeedEnabled || mode == PluginForgeMode.PROMPT_ONLY)) {
            return false to "Autonomous AI-triggered plugin forging is disabled by policy (mode=$mode, autonomousNeedEnabled=$autonomousNeedEnabled)."
        }
        return true to null
    }

    fun requiresUserApproval(): Boolean = mode != PluginForgeMode.AUTONOMOUS

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "enabled" to enabled,
        "mode" to mode.name,
        "autonomousNeedEnabled" to autonomousNeedEnabled,
        "maxCompileRetries" to maxCompileRetries,
        "maxPlugins" to maxPlugins,
        "clusterPublish" to clusterPublish,
        "internetAccessBlocked" to internetAccessBlocked
    )

    companion object {
        fun fromProperties(props: Properties?): PluginForgePolicy {
            if (props == null) return PluginForgePolicy()
            val enabled = props.getProperty(Constants.AI_SELF_IMPROVE_ENABLED, "false")
                .equals("true", ignoreCase = true)
            val mode = PluginForgeMode.parse(
                props.getProperty(Constants.AI_SELF_IMPROVE_MODE, Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL)
            )
            val autoNeed = props.getProperty(Constants.AI_SELF_IMPROVE_AUTONOMOUS_NEED_ENABLED, "false")
                .equals("true", ignoreCase = true)
            val retries = props.getProperty(Constants.AI_SELF_IMPROVE_MAX_COMPILE_RETRIES, "3")
                ?.toIntOrNull()?.coerceIn(1, 5) ?: 3
            val maxPlugins = props.getProperty(Constants.AI_SELF_IMPROVE_MAX_PLUGINS, "50")
                ?.toIntOrNull()?.coerceIn(1, 500) ?: 50
            val clusterPub = props.getProperty(Constants.AI_SELF_IMPROVE_CLUSTER_PUBLISH, "false")
                .equals("true", ignoreCase = true)
            return PluginForgePolicy(
                enabled = enabled,
                mode = mode,
                autonomousNeedEnabled = autoNeed,
                maxCompileRetries = retries,
                maxPlugins = maxPlugins,
                clusterPublish = clusterPub
            )
        }
    }
}

data class PluginAuditResult(
    val passed: Boolean,
    val violations: List<String> = emptyList()
)

data class PluginCompileResult(
    val success: Boolean,
    val jarPath: String? = null,
    val sha256: String? = null,
    val diagnostics: List<String> = emptyList(),
    val smokeTestPassed: Boolean = false,
    val smokeTestOutput: String = ""
)

data class ForgedPluginRecord(
    val pluginId: String,
    val displayName: String,
    val version: String,
    val description: String,
    val className: String,
    val sourceCode: String,
    val manifestJson: String,
    val jarPath: String,
    val manifestPath: String,
    val sha256: String,
    val status: ForgeSubmissionStatus,
    val triggeredBy: String,
    val promptSummary: String,
    val createdAtMs: Long,
    val smokeTestOutput: String = "",
    val rejectionReason: String? = null
) {
    fun toMap(includeSource: Boolean = false): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "pluginId" to pluginId,
            "displayName" to displayName,
            "version" to version,
            "description" to description,
            "className" to className,
            "sha256" to sha256,
            "status" to status.name,
            "triggeredBy" to triggeredBy,
            "promptSummary" to promptSummary,
            "createdAtMs" to createdAtMs,
            "smokeTestOutput" to smokeTestOutput
        )
        if (rejectionReason != null) m["rejectionReason"] = rejectionReason
        if (includeSource) {
            m["sourceCode"] = sourceCode
            m["manifestJson"] = manifestJson
        }
        return m
    }
}

data class PluginForgeResult(
    val ok: Boolean,
    val status: ForgeSubmissionStatus,
    val pluginId: String? = null,
    val message: String,
    val record: ForgedPluginRecord? = null,
    val diagnostics: List<String> = emptyList()
) {
    fun toMap(includeSource: Boolean = false): Map<String, Any?> = linkedMapOf(
        "ok" to ok,
        "status" to status.name,
        "pluginId" to pluginId,
        "message" to message,
        "record" to record?.toMap(includeSource),
        "diagnostics" to diagnostics
    )
}
