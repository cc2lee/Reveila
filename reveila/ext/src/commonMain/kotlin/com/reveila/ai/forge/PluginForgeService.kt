package com.reveila.ai.forge

import com.reveila.safety.FlightRecorder
import com.reveila.system.Constants
import com.reveila.system.Plugin
import com.reveila.system.SystemComponent
import com.reveila.system.SystemContext
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil

/**
 * Sovereign Self-Improving Plugin Forge (`SystemComponent`).
 *
 * Orchestrates the 6-gate guarded pipeline for AI-authored plugins:
 * 1. Policy & toggle enforcement (`ai.self.improve.enabled`, `ai.self.improve.mode`, quotas)
 * 2. Manifest & contract synthesis
 * 3. Static security audit (`PluginCodeAuditor`)
 * 4. In-process JDK compilation & JAR packaging (`PlatformPluginCompiler`)
 * 5. Isolated smoke-test execution
 * 6. HITL Approval (`USER_APPROVAL`) or automatic hot-load (`AUTONOMOUS`) via `SystemContext.localPluginHotLoader`
 */
open class PluginForgeService : SystemComponent() {

    private val fs = PlatformFileSystem()
    private val recordsById = mutableMapOf<String, ForgedPluginRecord>()

    override fun onStart() {
        logger?.info("PluginForgeService started (compilerSupported=${PlatformPluginCompiler.isCompilationSupported()}, enabled=${currentPolicy().enabled}).")
    }

    override fun onStop() {
    }

    fun currentPolicy(): PluginForgePolicy {
        return PluginForgePolicy.fromProperties(context?.properties)
    }

    open fun getAuthoringHowTo(): String {
        val sysHome = context?.properties?.getProperty(Constants.SYSTEM_HOME)
        if (!sysHome.isNullOrBlank()) {
            val path = "$sysHome/${Constants.CONFIGS_DIR_NAME}/templates/prompts/plugin-forge-howto.md"
            if (fs.exists(path)) {
                return try {
                    fs.readText(path)
                } catch (_: Exception) {
                    DEFAULT_HOWTO
                }
            }
        }
        return DEFAULT_HOWTO
    }

    companion object {
        private val DEFAULT_HOWTO = """
            Reveila Plugin Forge Contract:
            - Package MUST be 'package com.reveila.forged;' (or subpackage).
            - Public class matching pluginId with a public no-arg constructor and public methods using simple JDK 21 types only (no third-party Maven imports).
            - Prohibited APIs: Runtime.getRuntime(), ProcessBuilder, System.exit(), Unsafe, setAccessible(true), MethodHandles.privateLookupIn, System.load/loadLibrary, URLClassLoader, defineClass, ScriptEngineManager, Files.delete.
            - Provide: pluginId, displayName, description, className, sourceCode, methods[], smokeTestMethod, smokeTestArgs[].
        """.trimIndent()
    }

    open fun isStandaloneMobileBlocked(): Boolean {
        if (PlatformPluginCompiler.isCompilationSupported()) return false
        val props = context?.properties
        val standalone = props?.getProperty(Constants.STANDALONE_MODE, "true")
            ?.equals("true", ignoreCase = true) ?: true
        val leaderUrl = props?.getProperty(Constants.CLUSTER_LEADER_URL)?.trim().orEmpty()
        return standalone || leaderUrl.isEmpty()
    }

    open fun getStatus(): Map<String, Any?> {
        val policy = currentPolicy()
        val standaloneMobileBlocked = isStandaloneMobileBlocked()
        val pending = recordsById.values.count { it.status == ForgeSubmissionStatus.PENDING_APPROVAL }
        val active = recordsById.values.count { it.status == ForgeSubmissionStatus.ACTIVE }
        return linkedMapOf(
            "enabled" to (policy.enabled && !standaloneMobileBlocked),
            "mode" to policy.mode.name,
            "autonomousNeedEnabled" to policy.autonomousNeedEnabled,
            "maxCompileRetries" to policy.maxCompileRetries,
            "maxPlugins" to policy.maxPlugins,
            "clusterPublish" to policy.clusterPublish,
            "compilerSupported" to PlatformPluginCompiler.isCompilationSupported(),
            "standaloneMobileBlocked" to standaloneMobileBlocked,
            "blockedReason" to if (standaloneMobileBlocked) {
                "Unavailable in Mobile Standalone mode (no local JDK compiler). Pair with a Reveila Desktop or Server Lead Node to enable AI Plugin Forging."
            } else {
                ""
            },
            "pendingCount" to pending,
            "activeCount" to active
        )
    }

    open fun updateSettings(
        enabled: Any?,
        mode: String = Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL,
        autonomousNeedEnabled: Any? = false
    ): Map<String, Any?> {
        val enabledBool = when (enabled) {
            is Boolean -> enabled
            else -> enabled?.toString().equals("true", ignoreCase = true)
        }
        val autoNeedBool = when (autonomousNeedEnabled) {
            is Boolean -> autonomousNeedEnabled
            else -> autonomousNeedEnabled?.toString().equals("true", ignoreCase = true)
        }
        val parsedMode = PluginForgeMode.parse(mode)
        val props = context?.properties
        if (props != null) {
            props.setProperty(Constants.AI_SELF_IMPROVE_ENABLED, enabledBool.toString())
            props.setProperty(Constants.AI_SELF_IMPROVE_MODE, parsedMode.name)
            props.setProperty(Constants.AI_SELF_IMPROVE_AUTONOMOUS_NEED_ENABLED, autoNeedBool.toString())
        }
        persistPropertiesToggle(enabledBool, parsedMode.name, autoNeedBool)
        return getStatus()
    }

    /**
     * Runs the full guarded forge pipeline on a candidate Java plugin.
     * Can be invoked directly by `PluginForgeTool` (after LLM code synthesis) or via REST/RPC.
     */
    open fun forgePluginFromSource(
        pluginId: String,
        displayName: String,
        description: String,
        className: String,
        sourceCode: String,
        methodsSpec: List<Map<String, Any?>> = emptyList(),
        triggeredBy: String = "USER_PROMPT",
        promptSummary: String = "",
        isAutonomousTrigger: Boolean = false,
        smokeTestMethod: String? = null,
        smokeTestArgs: List<Any?> = emptyList()
    ): Map<String, Any?> {
        val result = forgeInternal(
            pluginId = pluginId.trim(),
            displayName = displayName.trim().ifBlank { pluginId.trim() },
            description = description.trim(),
            className = className.trim(),
            sourceCode = sourceCode,
            methodsSpec = methodsSpec,
            triggeredBy = triggeredBy,
            promptSummary = promptSummary,
            isAutonomousTrigger = isAutonomousTrigger,
            smokeTestMethod = smokeTestMethod,
            smokeTestArgs = smokeTestArgs
        )
        return result.toMap(includeSource = false)
    }

    fun forgeInternal(
        pluginId: String,
        displayName: String,
        description: String,
        className: String,
        sourceCode: String,
        methodsSpec: List<Map<String, Any?>> = emptyList(),
        triggeredBy: String = "USER_PROMPT",
        promptSummary: String = "",
        isAutonomousTrigger: Boolean = false,
        smokeTestMethod: String? = null,
        smokeTestArgs: List<Any?> = emptyList()
    ): PluginForgeResult {
        val policy = currentPolicy()

        // Gate 0: Block on Mobile Standalone (no local JDK compiler and no paired Desktop/Server Lead Node)
        if (isStandaloneMobileBlocked()) {
            return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = pluginId,
                message = "Self-Improving Plugin Forge is blocked in Mobile Standalone mode. Pair with a Reveila Desktop or Server Lead Node in Settings -> Cluster & Node Connection."
            )
        }

        // Gate 1: Toggle & policy enforcement
        val (allowed, denyReason) = policy.canForge(isAutonomousTrigger)
        if (!allowed) {
            return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = pluginId,
                message = denyReason ?: "Plugin forging denied by policy."
            )
        }

        val activeOrPendingCount = recordsById.values.count {
            it.status == ForgeSubmissionStatus.ACTIVE || it.status == ForgeSubmissionStatus.PENDING_APPROVAL
        }
        if (activeOrPendingCount >= policy.maxPlugins && !recordsById.containsKey(pluginId)) {
            return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = pluginId,
                message = "Forged plugin quota exceeded (max=${policy.maxPlugins}). Uninstall unused plugins first."
            )
        }

        // Gate 3: Static security audit
        val audit = PluginCodeAuditor.audit(
            pluginId = pluginId,
            sourceCode = sourceCode,
            internetAccessBlocked = policy.internetAccessBlocked
        )
        if (!audit.passed) {
            recordForensic("FORGE_AUDIT_REJECTED", pluginId, mapOf("violations" to audit.violations))
            return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = pluginId,
                message = "Static security audit failed: ${audit.violations.joinToString("; ")}",
                diagnostics = audit.violations
            )
        }

        // Gate 4 & 5: In-process compilation, JAR packaging, and isolated smoke test
        val stagingRoot = resolveStagingRoot()
        val compileResult = PlatformPluginCompiler.compilePackageAndSmokeTest(
            pluginId = pluginId,
            className = className,
            sourceCode = sourceCode,
            stagingDirPath = stagingRoot,
            smokeTestMethodName = smokeTestMethod,
            smokeTestArgs = smokeTestArgs,
            timeoutSeconds = 10L
        )
        if (!compileResult.success || compileResult.jarPath == null || compileResult.sha256 == null) {
            recordForensic("FORGE_COMPILE_FAILED", pluginId, mapOf("diagnostics" to compileResult.diagnostics))
            return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = pluginId,
                message = "Compilation or smoke test failed.",
                diagnostics = compileResult.diagnostics
            )
        }

        // Build Reveila plugin manifest JSON
        val manifestJson = buildPluginManifestJson(
            pluginId = pluginId,
            displayName = displayName,
            description = description,
            className = className,
            methodsSpec = methodsSpec
        )
        val manifestPath = "$stagingRoot/$pluginId/$pluginId.json"
        fs.writeText(manifestPath, manifestJson)

        val initialStatus = if (policy.requiresUserApproval()) {
            ForgeSubmissionStatus.PENDING_APPROVAL
        } else {
            ForgeSubmissionStatus.ACTIVE
        }

        val record = ForgedPluginRecord(
            pluginId = pluginId,
            displayName = displayName,
            version = "1.0.0",
            description = description,
            className = className,
            sourceCode = sourceCode,
            manifestJson = manifestJson,
            jarPath = compileResult.jarPath,
            manifestPath = manifestPath,
            sha256 = compileResult.sha256,
            status = initialStatus,
            triggeredBy = triggeredBy,
            promptSummary = promptSummary,
            createdAtMs = PlatformSystem.currentTimeMillis(),
            smokeTestOutput = compileResult.smokeTestOutput
        )
        recordsById[pluginId] = record

        // Gate 6: HITL Approval or Autonomous Hot-Load
        if (policy.requiresUserApproval()) {
            recordForensic("FORGE_PENDING_APPROVAL", pluginId, mapOf("sha256" to record.sha256))
            return PluginForgeResult(
                ok = true,
                status = ForgeSubmissionStatus.PENDING_APPROVAL,
                pluginId = pluginId,
                message = "Plugin '$displayName' passed security audit, compiled, and passed smoke tests. Waiting for user approval in Aegin to hot-load.",
                record = record,
                diagnostics = compileResult.diagnostics
            )
        }

        return activateRecord(record)
    }

    open fun listPendingApprovals(): List<Map<String, Any?>> {
        return recordsById.values
            .filter { it.status == ForgeSubmissionStatus.PENDING_APPROVAL }
            .sortedByDescending { it.createdAtMs }
            .map { it.toMap(includeSource = true) }
    }

    open fun listForgedPlugins(): List<Map<String, Any?>> {
        return recordsById.values
            .sortedByDescending { it.createdAtMs }
            .map { it.toMap(includeSource = false) }
    }

    open fun getForgedPluginDetail(pluginId: String): Map<String, Any?>? {
        return recordsById[pluginId]?.toMap(includeSource = true)
    }

    open fun approvePlugin(pluginId: String): Map<String, Any?> {
        val record = recordsById[pluginId]
            ?: return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = pluginId,
                message = "No forged plugin found with id '$pluginId'."
            ).toMap()

        if (record.status != ForgeSubmissionStatus.PENDING_APPROVAL) {
            return PluginForgeResult(
                ok = false,
                status = record.status,
                pluginId = pluginId,
                message = "Plugin '$pluginId' is not pending approval (current status=${record.status}).",
                record = record
            ).toMap()
        }

        return activateRecord(record).toMap(includeSource = false)
    }

    open fun rejectPlugin(pluginId: String, reason: String = "Rejected by user"): Map<String, Any?> {
        val record = recordsById[pluginId]
            ?: return mapOf("ok" to false, "error" to "Plugin '$pluginId' not found.")
        val rejected = record.copy(
            status = ForgeSubmissionStatus.REJECTED,
            rejectionReason = reason
        )
        recordsById[pluginId] = rejected
        recordForensic("FORGE_REJECTED", pluginId, mapOf("reason" to reason))
        return mapOf("ok" to true, "pluginId" to pluginId, "status" to rejected.status.name)
    }

    open fun uninstallForgedPlugin(pluginId: String): Map<String, Any?> {
        val ctx = context as? SystemContext
        val uninstalled = ctx?.localPluginUninstaller?.invoke(pluginId) ?: false
        val existing = recordsById[pluginId]
        if (existing != null) {
            recordsById[pluginId] = existing.copy(status = ForgeSubmissionStatus.UNINSTALLED)
        }
        recordForensic("FORGE_UNINSTALLED", pluginId, mapOf("engineUninstalled" to uninstalled))
        return mapOf("ok" to true, "pluginId" to pluginId, "uninstalled" to uninstalled)
    }

    private fun activateRecord(record: ForgedPluginRecord): PluginForgeResult {
        val ctx = context as? SystemContext
        val loader = ctx?.localPluginHotLoader
        val loaded = if (loader != null) {
            try {
                loader.invoke(record.pluginId, record.jarPath, record.manifestPath)
            } catch (e: Exception) {
                val failed = record.copy(status = ForgeSubmissionStatus.FAILED)
                recordsById[record.pluginId] = failed
                return PluginForgeResult(
                    ok = false,
                    status = ForgeSubmissionStatus.FAILED,
                    pluginId = record.pluginId,
                    message = "Hot-load failed for '${record.pluginId}': ${e.message}",
                    record = failed
                )
            }
        } else {
            // Standalone unit-test context without full Reveila engine hook
            true
        }

        if (!loaded) {
            val failed = record.copy(status = ForgeSubmissionStatus.FAILED)
            recordsById[record.pluginId] = failed
            return PluginForgeResult(
                ok = false,
                status = ForgeSubmissionStatus.FAILED,
                pluginId = record.pluginId,
                message = "Reveila engine rejected hot-load for '${record.pluginId}'.",
                record = failed
            )
        }

        val active = record.copy(status = ForgeSubmissionStatus.ACTIVE)
        recordsById[record.pluginId] = active
        recordForensic("FORGE_HOT_LOADED", record.pluginId, mapOf(
            "sha256" to record.sha256,
            "className" to record.className
        ))

        return PluginForgeResult(
            ok = true,
            status = ForgeSubmissionStatus.ACTIVE,
            pluginId = record.pluginId,
            message = "Plugin '${record.displayName}' (${record.pluginId}) is now hot-loaded and active in Reveila.",
            record = active
        )
    }

    private fun buildPluginManifestJson(
        pluginId: String,
        displayName: String,
        description: String,
        className: String,
        methodsSpec: List<Map<String, Any?>>
    ): String {
        val pluginMap = linkedMapOf<String, Any?>(
            "name" to pluginId,
            "displayName" to displayName,
            "version" to "1.0.0",
            "description" to description,
            "author" to "AI-FORGE",
            "class" to className,
            "hot-deploy" to true,
            "exposeAsTool" to true,
            "required-roles" to listOf("user"),
            "methods" to methodsSpec,
            "agency_perimeter" to linkedMapOf(
                "accessScopes" to emptyList<String>(),
                "allowedDomains" to emptyList<String>(),
                "internetAccessBlocked" to currentPolicy().internetAccessBlocked,
                "maxMemoryMb" to 256,
                "maxCpuCores" to 1,
                "maxExecutionSec" to 15,
                "delegationAllowed" to false
            )
        )
        return JsonUtil.toJsonString(mapOf("plugin" to pluginMap))
    }

    private fun resolveStagingRoot(): String {
        val sysHome = context?.properties?.getProperty(Constants.SYSTEM_HOME) ?: "."
        val dir = "$sysHome/temp/plugin-forge"
        fs.createDirectories(dir)
        return dir
    }

    private fun persistPropertiesToggle(enabled: Boolean, mode: String, autonomousNeed: Boolean) {
        try {
            val sysHome = context?.properties?.getProperty(Constants.SYSTEM_HOME) ?: return
            val propPath = "$sysHome/${Constants.CONFIGS_DIR_NAME}/reveila.properties"
            if (!fs.exists(propPath)) return
            val lines = fs.readText(propPath).lines().toMutableList()
            upsertPropLine(lines, Constants.AI_SELF_IMPROVE_ENABLED, enabled.toString())
            upsertPropLine(lines, Constants.AI_SELF_IMPROVE_MODE, mode)
            upsertPropLine(lines, Constants.AI_SELF_IMPROVE_AUTONOMOUS_NEED_ENABLED, autonomousNeed.toString())
            fs.writeText(propPath, lines.joinToString("\n"))
        } catch (e: Exception) {
            logger?.warning("Could not persist self-improve toggle to reveila.properties: ${e.message}")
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

    private fun recordForensic(event: String, pluginId: String, meta: Map<String, Any?>) {
        try {
            val ctx = context as? SystemContext ?: return
            if (ctx.hasProxy("FlightRecorder")) {
                val fr = ctx.getProxy("FlightRecorder").getInstance()
                if (fr is FlightRecorder) {
                    val plugin = Plugin.create(pluginId, "default", "PluginForgeService", "SYSTEM")
                    val nonNullMeta = meta.entries.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
                    fr.recordStep(plugin, event, nonNullMeta)
                }
            }
        } catch (_: Exception) {
        }
    }
}
