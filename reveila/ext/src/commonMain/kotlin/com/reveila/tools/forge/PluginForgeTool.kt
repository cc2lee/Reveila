package com.reveila.tools.forge

import com.reveila.ai.ReveilaTool
import com.reveila.ai.forge.PluginForgeService
import com.reveila.util.json.JsonUtil

/**
 * Built-in Reveila AI tool (`plugin_forge`) enabling Aegin to create, security-audit,
 * compile, smoke-test, and hot-load new Reveila plugins at runtime — either on direct user
 * request or when the AI detects a capability gap (governed by `ai.self.improve.*` toggles).
 */
class PluginForgeTool(
    private val forgeServiceProvider: () -> PluginForgeService?
) : ReveilaTool {

    override fun getName(): String = "plugin_forge"

    override fun getDescription(): String =
        "Self-improving plugin forge: create, security-audit, compile, smoke-test, and hot-load new Java " +
            "Reveila plugins at runtime (package com.reveila.forged). Actions: howto, status, forge, list, pending, uninstall. " +
            "Always call action='howto' first to retrieve the Java coding contract before calling action='forge'. " +
            "Requires ai.self.improve.enabled=true in reveila.properties."

    @Suppress("UNCHECKED_CAST")
    override fun execute(args: Map<String, Any?>): String {
        val svc = forgeServiceProvider()
            ?: return JsonUtil.toJsonString(mapOf(
                "ok" to false,
                "error" to "PluginForgeService is not registered in this runtime."
            ))

        val action = (args["action"] as? String)?.trim()?.lowercase()
            ?: if (args.containsKey("sourceCode")) "forge" else "status"

        return try {
            when (action) {
                "howto", "guide", "template" -> JsonUtil.toJsonString(mapOf(
                    "ok" to true,
                    "howto" to svc.getAuthoringHowTo(),
                    "policy" to svc.currentPolicy().toMap()
                ))
                "status" -> JsonUtil.toJsonString(mapOf("ok" to true) + svc.getStatus())
                "list" -> JsonUtil.toJsonString(mapOf("ok" to true, "plugins" to svc.listForgedPlugins()))
                "pending" -> JsonUtil.toJsonString(mapOf("ok" to true, "pending" to svc.listPendingApprovals()))
                "uninstall", "remove" -> {
                    val id = args["pluginId"]?.toString()?.trim().orEmpty()
                    if (id.isEmpty()) {
                        JsonUtil.toJsonString(mapOf("ok" to false, "error" to "pluginId is required."))
                    } else {
                        JsonUtil.toJsonString(svc.uninstallForgedPlugin(id))
                    }
                }
                "forge", "create", "build" -> {
                    val pluginId = args["pluginId"]?.toString()?.trim().orEmpty()
                    val displayName = args["displayName"]?.toString()?.trim().orEmpty().ifBlank { pluginId }
                    val description = args["description"]?.toString()?.trim().orEmpty()
                    val className = args["className"]?.toString()?.trim().orEmpty()
                        .ifBlank { "com.reveila.forged.$pluginId" }
                    val sourceCode = args["sourceCode"]?.toString().orEmpty()
                    val methodsSpec = (args["methods"] as? List<*>)
                        ?.mapNotNull { it as? Map<String, Any?> }
                        .orEmpty()
                    val isAutonomous = when (val raw = args["autonomousTrigger"]) {
                        is Boolean -> raw
                        is String -> raw.equals("true", ignoreCase = true)
                        else -> false
                    }
                    val triggeredBy = if (isAutonomous) "AI_AUTONOMOUS_NEED" else "USER_PROMPT"
                    val promptSummary = args["promptSummary"]?.toString()?.trim().orEmpty().ifBlank { description }
                    val smokeMethod = args["smokeTestMethod"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    val smokeArgs = (args["smokeTestArgs"] as? List<*>) ?: emptyList<Any?>()

                    val res = svc.forgePluginFromSource(
                        pluginId = pluginId,
                        displayName = displayName,
                        description = description,
                        className = className,
                        sourceCode = sourceCode,
                        methodsSpec = methodsSpec,
                        triggeredBy = triggeredBy,
                        promptSummary = promptSummary,
                        isAutonomousTrigger = isAutonomous,
                        smokeTestMethod = smokeMethod,
                        smokeTestArgs = smokeArgs
                    )
                    // On audit/compile failure, attach the authoring contract so the LLM self-heals on retry #1
                    val enriched = if (res["ok"] == false) {
                        LinkedHashMap(res).apply { put("howto", svc.getAuthoringHowTo()) }
                    } else {
                        res
                    }
                    JsonUtil.toJsonString(enriched)
                }
                else -> JsonUtil.toJsonString(mapOf(
                    "ok" to false,
                    "error" to "Unsupported plugin_forge action '$action'. Use: howto, status, forge, list, pending, uninstall."
                ))
            }
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "plugin_forge execution failed")))
        }
    }
}
