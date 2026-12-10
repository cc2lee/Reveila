package com.reveila.ai.heal

import com.reveila.system.Constants
import com.reveila.system.Properties

enum class SelfHealMode {
    USER_APPROVAL,
    AUTONOMOUS;

    companion object {
        fun parse(raw: String?): SelfHealMode = when (raw?.trim()?.uppercase()) {
            Constants.AI_SELF_HEAL_MODE_AUTONOMOUS -> AUTONOMOUS
            else -> USER_APPROVAL
        }
    }
}

enum class HealTargetType {
    FORGED_PLUGIN,
    DECLARATIVE_TASK,
    COMPONENT;

    companion object {
        fun parse(raw: String?): HealTargetType = when (raw?.trim()?.uppercase()) {
            "FORGED_PLUGIN", "PLUGIN" -> FORGED_PLUGIN
            "DECLARATIVE_TASK", "TASK" -> DECLARATIVE_TASK
            else -> COMPONENT
        }
    }
}

enum class HealIncidentStatus {
    DETECTED,
    PATCH_READY,
    HEALED,
    REJECTED,
    FAILED
}

data class SelfHealPolicy(
    val enabled: Boolean = false,
    val mode: SelfHealMode = SelfHealMode.USER_APPROVAL,
    val errorThreshold: Int = 1,
    val maxIncidents: Int = 100
) {
    fun requiresUserApproval(): Boolean = mode != SelfHealMode.AUTONOMOUS

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "enabled" to enabled,
        "mode" to mode.name,
        "errorThreshold" to errorThreshold,
        "maxIncidents" to maxIncidents
    )

    companion object {
        fun fromProperties(props: Properties?): SelfHealPolicy {
            if (props == null) return SelfHealPolicy()
            val enabled = props.getProperty(Constants.AI_SELF_HEAL_ENABLED, "false")
                .equals("true", ignoreCase = true)
            val mode = SelfHealMode.parse(
                props.getProperty(Constants.AI_SELF_HEAL_MODE, Constants.AI_SELF_HEAL_MODE_USER_APPROVAL)
            )
            val threshold = props.getProperty(Constants.AI_SELF_HEAL_ERROR_THRESHOLD, "1")
                ?.toIntOrNull()?.coerceIn(1, 20) ?: 1
            val maxInc = props.getProperty(Constants.AI_SELF_HEAL_MAX_INCIDENTS, "100")
                ?.toIntOrNull()?.coerceIn(10, 1000) ?: 100
            return SelfHealPolicy(
                enabled = enabled,
                mode = mode,
                errorThreshold = threshold,
                maxIncidents = maxInc
            )
        }
    }
}

data class HealIncident(
    val incidentId: String,
    val targetType: HealTargetType,
    val targetId: String,
    val errorMessage: String,
    val stackTrace: String = "",
    val occurrenceCount: Int = 1,
    val status: HealIncidentStatus = HealIncidentStatus.DETECTED,
    val rootCauseDiagnosis: String = "",
    val proposedPatchSummary: String = "",
    val proposedJavaSource: String? = null,
    val proposedTaskMode: String? = null,
    val proposedTaskSteps: List<Map<String, Any?>>? = null,
    val verificationOutput: String = "",
    val rejectionReason: String? = null,
    val createdAtMs: Long,
    val resolvedAtMs: Long? = null
) {
    fun toMap(includePatchPayload: Boolean = false): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "incidentId" to incidentId,
            "targetType" to targetType.name,
            "targetId" to targetId,
            "errorMessage" to errorMessage,
            "stackTrace" to stackTrace.take(1000),
            "occurrenceCount" to occurrenceCount,
            "status" to status.name,
            "rootCauseDiagnosis" to rootCauseDiagnosis,
            "proposedPatchSummary" to proposedPatchSummary,
            "verificationOutput" to verificationOutput,
            "createdAtMs" to createdAtMs
        )
        if (rejectionReason != null) m["rejectionReason"] = rejectionReason
        if (resolvedAtMs != null) m["resolvedAtMs"] = resolvedAtMs
        if (includePatchPayload) {
            if (proposedJavaSource != null) m["proposedJavaSource"] = proposedJavaSource
            if (proposedTaskMode != null) m["proposedTaskMode"] = proposedTaskMode
            if (proposedTaskSteps != null) m["proposedTaskSteps"] = proposedTaskSteps
        }
        return m
    }
}
