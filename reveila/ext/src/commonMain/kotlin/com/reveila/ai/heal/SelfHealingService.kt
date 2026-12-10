package com.reveila.ai.heal

import com.reveila.ai.AutonomousAgent
import com.reveila.ai.DeclarativeTaskInterpreter
import com.reveila.ai.forge.ForgeSubmissionStatus
import com.reveila.ai.forge.PluginForgeService
import com.reveila.safety.FlightRecorder
import com.reveila.system.Constants
import com.reveila.system.Plugin
import com.reveila.system.SystemComponent
import com.reveila.system.SystemContext
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.Uuid

/**
 * Sovereign Self-Healing Runtime (`SystemComponent`).
 *
 * Watches runtime errors from forged plugins, declarative tasks, and components; records
 * structured incidents; verifies AI-proposed patches (via `PluginForgeService` 6-gate audit+compile+smoke-test
 * for Java plugins, or `DeclarativeTaskInterpreter` dry-run for declarative tasks); and applies
 * zero-downtime hot-patches upon 1-tap user approval (`USER_APPROVAL`) or automatically (`AUTONOMOUS`).
 */
open class SelfHealingService : SystemComponent() {

    private val fs = PlatformFileSystem()
    private val incidentsById = LinkedHashMap<String, HealIncident>()

    override fun onStart() {
        logger?.info("SelfHealingService started (enabled=${currentPolicy().enabled}, mode=${currentPolicy().mode}).")
    }

    override fun onStop() {
    }

    fun currentPolicy(): SelfHealPolicy = SelfHealPolicy.fromProperties(context?.properties)

    open fun getStatus(): Map<String, Any?> {
        val policy = currentPolicy()
        val detected = incidentsById.values.count { it.status == HealIncidentStatus.DETECTED }
        val patchReady = incidentsById.values.count { it.status == HealIncidentStatus.PATCH_READY }
        val healed = incidentsById.values.count { it.status == HealIncidentStatus.HEALED }
        return linkedMapOf(
            "enabled" to policy.enabled,
            "mode" to policy.mode.name,
            "errorThreshold" to policy.errorThreshold,
            "maxIncidents" to policy.maxIncidents,
            "detectedCount" to detected,
            "patchReadyCount" to patchReady,
            "healedCount" to healed
        )
    }

    open fun updateSettings(
        enabled: Any?,
        mode: String = Constants.AI_SELF_HEAL_MODE_USER_APPROVAL
    ): Map<String, Any?> {
        val enabledBool = when (enabled) {
            is Boolean -> enabled
            else -> enabled?.toString().equals("true", ignoreCase = true)
        }
        val parsedMode = SelfHealMode.parse(mode)
        val props = context?.properties
        if (props != null) {
            props.setProperty(Constants.AI_SELF_HEAL_ENABLED, enabledBool.toString())
            props.setProperty(Constants.AI_SELF_HEAL_MODE, parsedMode.name)
        }
        persistPropertiesToggle(enabledBool, parsedMode.name)
        return getStatus()
    }

    /**
     * Records a runtime error incident from a forged plugin, declarative task, or component.
     * Deduplicates active incidents for the same `(targetType, targetId)` by incrementing `occurrenceCount`.
     */
    open fun reportError(
        targetType: String,
        targetId: String,
        errorMessage: String,
        stackTrace: String = ""
    ): Map<String, Any?> {
        val policy = currentPolicy()
        if (!policy.enabled) {
            return mapOf(
                "ok" to false,
                "error" to "Self-healing runtime is disabled. Enable '${Constants.AI_SELF_HEAL_ENABLED}=true' in reveila.properties or Aegin Settings."
            )
        }

        val parsedType = HealTargetType.parse(targetType)
        val cleanTargetId = targetId.trim().ifBlank { "unknown" }

        val existing = incidentsById.values.firstOrNull {
            it.targetType == parsedType &&
                it.targetId == cleanTargetId &&
                (it.status == HealIncidentStatus.DETECTED || it.status == HealIncidentStatus.PATCH_READY)
        }
        if (existing != null) {
            val updated = existing.copy(
                errorMessage = errorMessage,
                stackTrace = stackTrace.ifBlank { existing.stackTrace },
                occurrenceCount = existing.occurrenceCount + 1
            )
            incidentsById[existing.incidentId] = updated
            return mapOf(
                "ok" to true,
                "incident" to updated.toMap(),
                "thresholdReached" to (updated.occurrenceCount >= policy.errorThreshold)
            )
        }

        trimIfNeeded(policy.maxIncidents)
        val id = "heal-${Uuid.randomUuid().take(8)}"
        val incident = HealIncident(
            incidentId = id,
            targetType = parsedType,
            targetId = cleanTargetId,
            errorMessage = errorMessage,
            stackTrace = stackTrace,
            occurrenceCount = 1,
            status = HealIncidentStatus.DETECTED,
            createdAtMs = PlatformSystem.currentTimeMillis()
        )
        incidentsById[id] = incident
        recordForensic("SELF_HEAL_INCIDENT_DETECTED", cleanTargetId, mapOf(
            "incidentId" to id,
            "targetType" to parsedType.name,
            "error" to errorMessage.take(300)
        ))

        return mapOf(
            "ok" to true,
            "incident" to incident.toMap(),
            "thresholdReached" to (incident.occurrenceCount >= policy.errorThreshold)
        )
    }

    /**
     * Submits an AI-authored Java patch for a failing forged plugin.
     * Verifies the patch through `PluginForgeService` (static audit + JDK compile + isolated smoke test).
     * Stages as `PATCH_READY` in `USER_APPROVAL` mode, or hot-patches immediately in `AUTONOMOUS` mode.
     */
    open fun proposePluginPatch(
        incidentId: String,
        rootCauseDiagnosis: String,
        patchSummary: String,
        className: String,
        patchedSourceCode: String,
        smokeTestMethod: String? = null,
        smokeTestArgs: List<Any?> = emptyList(),
        forgeServiceOverride: PluginForgeService? = null
    ): Map<String, Any?> {
        val policy = currentPolicy()
        if (!policy.enabled) {
            return mapOf("ok" to false, "error" to "Self-healing runtime is disabled.")
        }
        val incident = incidentsById[incidentId]
            ?: return mapOf("ok" to false, "error" to "Incident '$incidentId' not found.")

        val forgeService = forgeServiceOverride ?: resolveForgeService()
            ?: return mapOf("ok" to false, "error" to "PluginForgeService is not available.")

        // Run the full 6-gate audit + compile + smoke-test pipeline (always stages as PENDING_APPROVAL first)
        val forgeRes = forgeService.forgeInternal(
            pluginId = incident.targetId,
            displayName = incident.targetId,
            description = patchSummary.ifBlank { "Self-healed patch for ${incident.targetId}" },
            className = className.ifBlank { "com.reveila.forged.${incident.targetId}" },
            sourceCode = patchedSourceCode,
            triggeredBy = "SELF_HEAL:$incidentId",
            promptSummary = rootCauseDiagnosis,
            isAutonomousTrigger = false,
            smokeTestMethod = smokeTestMethod,
            smokeTestArgs = smokeTestArgs
        )

        if (!forgeRes.ok) {
            val failed = incident.copy(
                status = HealIncidentStatus.FAILED,
                rootCauseDiagnosis = rootCauseDiagnosis,
                proposedPatchSummary = patchSummary,
                proposedJavaSource = patchedSourceCode,
                verificationOutput = forgeRes.diagnostics.joinToString("; ").ifBlank { forgeRes.message }
            )
            incidentsById[incidentId] = failed
            return mapOf(
                "ok" to false,
                "incident" to failed.toMap(includePatchPayload = true),
                "diagnostics" to forgeRes.diagnostics,
                "error" to forgeRes.message
            )
        }

        val ready = incident.copy(
            status = if (forgeRes.status == ForgeSubmissionStatus.ACTIVE) HealIncidentStatus.HEALED else HealIncidentStatus.PATCH_READY,
            rootCauseDiagnosis = rootCauseDiagnosis,
            proposedPatchSummary = patchSummary,
            proposedJavaSource = patchedSourceCode,
            verificationOutput = forgeRes.record?.smokeTestOutput ?: "Audit, compile & smoke test passed."
        )
        incidentsById[incidentId] = ready
        recordForensic("SELF_HEAL_PLUGIN_PATCH_VERIFIED", incident.targetId, mapOf(
            "incidentId" to incidentId,
            "status" to ready.status.name
        ))

        if (!policy.requiresUserApproval() && ready.status == HealIncidentStatus.PATCH_READY) {
            return approveHeal(incidentId, forgeServiceOverride = forgeService)
        }

        return mapOf(
            "ok" to true,
            "incident" to ready.toMap(includePatchPayload = true),
            "message" to "Verified plugin patch for '${incident.targetId}' is ready. Waiting for 1-tap approval in Aegin."
        )
    }

    /**
     * Submits AI-repaired declarative/hybrid steps for a failing task.
     * Dry-runs the patched steps via `DeclarativeTaskInterpreter` before marking `PATCH_READY` (or applying in `AUTONOMOUS`).
     */
    open fun proposeTaskStepPatch(
        incidentId: String,
        rootCauseDiagnosis: String,
        patchSummary: String,
        executionMode: String,
        patchedSteps: List<Map<String, Any?>>,
        dryRunInitialVars: Map<String, Any?> = emptyMap(),
        autonomousAgentOverride: AutonomousAgent? = null
    ): Map<String, Any?> {
        val policy = currentPolicy()
        if (!policy.enabled) {
            return mapOf("ok" to false, "error" to "Self-healing runtime is disabled.")
        }
        val incident = incidentsById[incidentId]
            ?: return mapOf("ok" to false, "error" to "Incident '$incidentId' not found.")

        val parsedMode = DeclarativeTaskInterpreter.ExecutionMode.parse(executionMode)
        val dryRun = DeclarativeTaskInterpreter.execute(
            steps = patchedSteps,
            mode = parsedMode,
            initialVars = dryRunInitialVars
        )

        if (!dryRun.ok) {
            val failed = incident.copy(
                status = HealIncidentStatus.FAILED,
                rootCauseDiagnosis = rootCauseDiagnosis,
                proposedPatchSummary = patchSummary,
                proposedTaskMode = parsedMode.name,
                proposedTaskSteps = patchedSteps,
                verificationOutput = dryRun.error ?: "Declarative dry-run failed."
            )
            incidentsById[incidentId] = failed
            return mapOf(
                "ok" to false,
                "incident" to failed.toMap(includePatchPayload = true),
                "error" to (dryRun.error ?: "Declarative dry-run failed.")
            )
        }

        val ready = incident.copy(
            status = HealIncidentStatus.PATCH_READY,
            rootCauseDiagnosis = rootCauseDiagnosis,
            proposedPatchSummary = patchSummary,
            proposedTaskMode = parsedMode.name,
            proposedTaskSteps = patchedSteps,
            verificationOutput = "Dry-run passed (${dryRun.stepsExecuted} steps): ${dryRun.output.take(160)}"
        )
        incidentsById[incidentId] = ready
        recordForensic("SELF_HEAL_TASK_PATCH_VERIFIED", incident.targetId, mapOf(
            "incidentId" to incidentId,
            "steps" to patchedSteps.size
        ))

        if (!policy.requiresUserApproval()) {
            return approveHeal(incidentId, autonomousAgentOverride = autonomousAgentOverride)
        }

        return mapOf(
            "ok" to true,
            "incident" to ready.toMap(includePatchPayload = true),
            "message" to "Verified task patch for '${incident.targetId}' is ready. Waiting for 1-tap approval in Aegin."
        )
    }

    open fun approveHeal(
        incidentId: String,
        forgeServiceOverride: PluginForgeService? = null,
        autonomousAgentOverride: AutonomousAgent? = null
    ): Map<String, Any?> {
        val incident = incidentsById[incidentId]
            ?: return mapOf("ok" to false, "error" to "Incident '$incidentId' not found.")

        if (incident.status != HealIncidentStatus.PATCH_READY) {
            return mapOf("ok" to false, "error" to "Incident '$incidentId' is not PATCH_READY (status=${incident.status}).")
        }

        when (incident.targetType) {
            HealTargetType.FORGED_PLUGIN -> {
                val forgeService = forgeServiceOverride ?: resolveForgeService()
                    ?: return mapOf("ok" to false, "error" to "PluginForgeService unavailable.")
                val res = forgeService.approvePlugin(incident.targetId)
                if (res["ok"] != true) {
                    return mapOf("ok" to false, "error" to (res["message"]?.toString() ?: "Hot-patch activation failed."))
                }
            }
            HealTargetType.DECLARATIVE_TASK -> {
                val steps = incident.proposedTaskSteps
                    ?: return mapOf("ok" to false, "error" to "No patched task steps stored on incident.")
                val agent = autonomousAgentOverride ?: resolveAutonomousAgent()
                if (agent != null) {
                    agent.attachDeclarativeSteps(
                        incident.targetId,
                        incident.proposedTaskMode ?: "DECLARATIVE",
                        steps
                    )
                }
            }
            HealTargetType.COMPONENT -> {
                // Component config / diagnostic resolution acknowledged
            }
        }

        val healed = incident.copy(
            status = HealIncidentStatus.HEALED,
            resolvedAtMs = PlatformSystem.currentTimeMillis()
        )
        incidentsById[incidentId] = healed
        recordForensic("SELF_HEAL_APPLIED", incident.targetId, mapOf("incidentId" to incidentId))
        return mapOf(
            "ok" to true,
            "incident" to healed.toMap(includePatchPayload = false),
            "message" to "Hot-patch applied and '${incident.targetId}' is healed."
        )
    }

    open fun rejectHeal(incidentId: String, reason: String = "Rejected by user"): Map<String, Any?> {
        val incident = incidentsById[incidentId]
            ?: return mapOf("ok" to false, "error" to "Incident '$incidentId' not found.")
        val rejected = incident.copy(
            status = HealIncidentStatus.REJECTED,
            rejectionReason = reason,
            resolvedAtMs = PlatformSystem.currentTimeMillis()
        )
        incidentsById[incidentId] = rejected
        recordForensic("SELF_HEAL_REJECTED", incident.targetId, mapOf("incidentId" to incidentId, "reason" to reason))
        return mapOf("ok" to true, "incident" to rejected.toMap(includePatchPayload = false))
    }

    open fun listPendingHeals(): List<Map<String, Any?>> {
        return incidentsById.values
            .filter { it.status == HealIncidentStatus.PATCH_READY }
            .sortedByDescending { it.createdAtMs }
            .map { it.toMap(includePatchPayload = true) }
    }

    open fun listIncidents(statusFilter: String? = null): List<Map<String, Any?>> {
        val filter = statusFilter?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        return incidentsById.values
            .filter { filter == null || it.status.name == filter }
            .sortedByDescending { it.createdAtMs }
            .map { it.toMap(includePatchPayload = false) }
    }

    private fun resolveForgeService(): PluginForgeService? {
        return try {
            val ctx = context as? SystemContext ?: return null
            if (!ctx.hasProxy("PluginForgeService")) return null
            ctx.getProxy("PluginForgeService").getInstance() as? PluginForgeService
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveAutonomousAgent(): AutonomousAgent? {
        return try {
            val ctx = context as? SystemContext ?: return null
            if (!ctx.hasProxy("AutonomousAgent")) return null
            ctx.getProxy("AutonomousAgent").getInstance() as? AutonomousAgent
        } catch (_: Exception) {
            null
        }
    }

    private fun trimIfNeeded(maxIncidents: Int) {
        while (incidentsById.size >= maxIncidents) {
            val oldestKey = incidentsById.keys.firstOrNull() ?: break
            incidentsById.remove(oldestKey)
        }
    }

    private fun persistPropertiesToggle(enabled: Boolean, mode: String) {
        try {
            val sysHome = context?.properties?.getProperty(Constants.SYSTEM_HOME) ?: return
            val propPath = "$sysHome/${Constants.CONFIGS_DIR_NAME}/reveila.properties"
            if (!fs.exists(propPath)) return
            val lines = fs.readText(propPath).lines().toMutableList()
            upsertPropLine(lines, Constants.AI_SELF_HEAL_ENABLED, enabled.toString())
            upsertPropLine(lines, Constants.AI_SELF_HEAL_MODE, mode)
            fs.writeText(propPath, lines.joinToString("\n"))
        } catch (e: Exception) {
            logger?.warning("Could not persist self-heal toggle to reveila.properties: ${e.message}")
        }
    }

    private fun upsertPropLine(lines: MutableList<String>, key: String, value: String) {
        val idx = lines.indexOfFirst { it.trimStart().startsWith("$key=") }
        if (idx >= 0) {
            lines[idx] = "$key=$value"
        } else {
            lines.add("$key=$value")
        }
    }

    private fun recordForensic(event: String, targetId: String, meta: Map<String, Any?>) {
        try {
            val ctx = context as? SystemContext ?: return
            if (ctx.hasProxy("FlightRecorder")) {
                val fr = ctx.getProxy("FlightRecorder").getInstance()
                if (fr is FlightRecorder) {
                    val plugin = Plugin.create(targetId, "default", "SelfHealingService", "SYSTEM")
                    val nonNullMeta = meta.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
                    fr.recordStep(plugin, event, nonNullMeta)
                }
            }
        } catch (_: Exception) {
        }
    }
}
