package com.reveila.tools.heal

import com.reveila.ai.ReveilaTool
import com.reveila.ai.heal.SelfHealingService
import com.reveila.util.json.JsonUtil

/**
 * Built-in Reveila AI tool (`self_heal`) enabling Aegin to inspect detected runtime incidents,
 * diagnose root causes, submit verified Java plugin patches or declarative task step patches,
 * and trigger 1-tap user approval or autonomous hot-patching.
 */
class SelfHealingTool(
    private val healingServiceProvider: () -> SelfHealingService?
) : ReveilaTool {

    override fun getName(): String = "self_heal"

    override fun getDescription(): String =
        "Self-healing runtime tool: inspect detected error incidents in forged plugins or declarative tasks, " +
            "propose audited/verified Java plugin patches or repaired declarative task steps, and manage pending heals. " +
            "Actions: status, list_incidents, pending, report_error, propose_plugin_patch, propose_task_patch, approve, reject. " +
            "Requires ai.self.heal.enabled=true in reveila.properties."

    @Suppress("UNCHECKED_CAST")
    override fun execute(args: Map<String, Any?>): String {
        val svc = healingServiceProvider()
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "SelfHealingService is not registered."))

        val action = (args["action"] as? String)?.trim()?.lowercase() ?: "list_incidents"

        return try {
            when (action) {
                "status" -> JsonUtil.toJsonString(mapOf("ok" to true) + svc.getStatus())
                "list_incidents", "incidents", "list" -> JsonUtil.toJsonString(mapOf(
                    "ok" to true,
                    "incidents" to svc.listIncidents(args["status"]?.toString())
                ))
                "pending" -> JsonUtil.toJsonString(mapOf(
                    "ok" to true,
                    "pending" to svc.listPendingHeals()
                ))
                "report_error", "report" -> JsonUtil.toJsonString(svc.reportError(
                    targetType = args["targetType"]?.toString() ?: "COMPONENT",
                    targetId = args["targetId"]?.toString() ?: "unknown",
                    errorMessage = args["errorMessage"]?.toString() ?: "",
                    stackTrace = args["stackTrace"]?.toString() ?: ""
                ))
                "propose_plugin_patch" -> JsonUtil.toJsonString(svc.proposePluginPatch(
                    incidentId = args["incidentId"]?.toString().orEmpty(),
                    rootCauseDiagnosis = args["rootCause"]?.toString().orEmpty(),
                    patchSummary = args["patchSummary"]?.toString().orEmpty(),
                    className = args["className"]?.toString().orEmpty(),
                    patchedSourceCode = args["sourceCode"]?.toString().orEmpty(),
                    smokeTestMethod = args["smokeTestMethod"]?.toString()?.takeIf { it.isNotBlank() },
                    smokeTestArgs = (args["smokeTestArgs"] as? List<*>) ?: emptyList<Any?>()
                ))
                "propose_task_patch" -> JsonUtil.toJsonString(svc.proposeTaskStepPatch(
                    incidentId = args["incidentId"]?.toString().orEmpty(),
                    rootCauseDiagnosis = args["rootCause"]?.toString().orEmpty(),
                    patchSummary = args["patchSummary"]?.toString().orEmpty(),
                    executionMode = args["executionMode"]?.toString() ?: "DECLARATIVE",
                    patchedSteps = (args["steps"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty(),
                    dryRunInitialVars = (args["dryRunVars"] as? Map<String, Any?>).orEmpty()
                ))
                "approve" -> JsonUtil.toJsonString(svc.approveHeal(args["incidentId"]?.toString().orEmpty()))
                "reject" -> JsonUtil.toJsonString(svc.rejectHeal(
                    args["incidentId"]?.toString().orEmpty(),
                    args["reason"]?.toString() ?: "Rejected by user"
                ))
                else -> JsonUtil.toJsonString(mapOf(
                    "ok" to false,
                    "error" to "Unsupported self_heal action '$action'. Use: status, list_incidents, pending, report_error, propose_plugin_patch, propose_task_patch, approve, reject."
                ))
            }
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "self_heal execution failed")))
        }
    }
}
