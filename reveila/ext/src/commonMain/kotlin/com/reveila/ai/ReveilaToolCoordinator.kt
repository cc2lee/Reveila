package com.reveila.ai

import com.reveila.error.SecurityException
import com.reveila.safety.GovernancePolicy
import com.reveila.safety.MetadataRegistry
import com.reveila.safety.SecretManager
import com.reveila.safety.SecurityPerimeter
import com.reveila.safety.TraceContextHolder
import com.reveila.service.PlatformHttpEngine
import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.tools.PendingToolAuthorizationView
import com.reveila.tools.ToolActivityHub
import com.reveila.tools.browser.CookieJar
import com.reveila.tools.browser.PasswordManager
import com.reveila.tools.browser.PasswordManagerTool
import com.reveila.tools.browser.VirtualBrowser
import com.reveila.tools.browser.VirtualBrowserTool
import com.reveila.tools.connector.DynamicToolConnectorTool
import com.reveila.tools.data.DataAnalyzerTool
import com.reveila.tools.download.ResumableDownloadManager
import com.reveila.tools.download.ResumableDownloadTool
import com.reveila.tools.http.HttpClientTool
import com.reveila.tools.instructions.AgentInstructionTool
import com.reveila.tools.multimodal.MultimodalSpecialistTool
import com.reveila.tools.profile.UserProfileStore
import com.reveila.tools.profile.UserProfileTool
import com.reveila.tools.secrets.SecretManagerTool
import com.reveila.ai.forge.PluginForgeService
import com.reveila.ai.heal.SelfHealingService
import com.reveila.tools.discovery.ToolDiscoveryTool
import com.reveila.tools.forge.PluginForgeTool
import com.reveila.tools.heal.SelfHealingTool
import com.reveila.tools.tasks.ParallelTaskTool
import com.reveila.tools.tasks.TaskSchedulerTool
import com.reveila.tools.terminal.Terminal
import com.reveila.tools.terminal.TerminalTool
import com.reveila.tools.vault.KnowledgeVaultTool
import com.reveila.tools.vault.VaultDocumentTool
import com.reveila.tools.workflow.WorkflowPlanStore
import com.reveila.tools.workflow.WorkflowPlanTool
import com.reveila.util.Uuid
import com.reveila.util.json.JsonUtil

/**
 * Coordinates autonomous execution, security permissions, saved credentials, and interactive
 * user takeover across the core Reveila tools (`virtual_browser`, `resumable_download`,
 * `terminal`, `secret_manager`, and `password_manager`).
 */
class ReveilaToolCoordinator(
    private val systemHome: String,
    private val secretManagerProvider: () -> SecretManager?,
    private val downloadManagerProvider: () -> ResumableDownloadManager?,
    private val knowledgeVaultProvider: () -> KnowledgeVault? = { null },
    private val instructionStoreProvider: () -> AgentInstructionStore? = { null },
    private val autonomousAgentProvider: () -> AutonomousAgent? = { null },
    private val multimodalOrchestratorProvider: () -> MultimodalOrchestrator? = { null },
    private val pluginForgeProvider: () -> PluginForgeService? = { null },
    private val selfHealingProvider: () -> SelfHealingService? = { null },
    private val metadataRegistryProvider: () -> MetadataRegistry? = { null },
    private val dynamicToolProvider: () -> DynamicToolProvider? = { null },
    private val selfImproveEnabledProvider: () -> Boolean = { false },
    private val discoveryDefaultLimitProvider: () -> Int = { 5 },
    private val tenantIdProvider: () -> String = { AgentInstruction.DEFAULT_TENANT_ID },
    private val auditLogger: (action: String, details: String) -> Unit = { _, _ -> },
    private val httpEngineProvider: () -> PlatformHttpEngine = { PlatformHttpEngine() },
    private val governancePolicyProvider: () -> GovernancePolicy = { GovernancePolicy.defaultPolicy() },
    private val initialAiDocsRoot: String? = null
) {
    data class PendingToolExecution(
        val view: PendingToolAuthorizationView,
        val sessionId: String,
        val spaceId: String,
        val actorId: String,
        val preferredProviderName: String?,
        val toolCallObj: Map<String, Any?>,
        val remainingCalls: List<Map<String, Any?>> = emptyList(),
        val accumulatedResults: String = "",
        val originalReasoning: String = ""
    )

    data class AuthorizationResolution(
        val found: Boolean,
        val approved: Boolean,
        val pendingExecution: PendingToolExecution? = null,
        val toolOutput: String = "",
        val message: String = ""
    )

    data class PausedBrowserContinuation(
        val sessionId: String,
        val spaceId: String,
        val actorId: String,
        val preferredProviderName: String?,
        val traceId: String,
        val originalReasoning: String = "",
        val pausedAtUrl: String = ""
    )

    private val fs = PlatformFileSystem()
    private val lock = PlatformLock()
    private val pendingExecutions = mutableMapOf<String, PendingToolExecution>()
    private var pausedBrowserContinuation: PausedBrowserContinuation? = null
    private var activeSessionContext: Pair<String, String> = "main-space" to "default-session"
    private var activeIdentityContext: Pair<String, String> = tenantIdProvider() to "local-user"
    private var activePreferredProviderName: String? = null
    private val hydratedToolsBySession = mutableMapOf<String, MutableSet<String>>()
    private val customToolSchemas = mutableMapOf<String, Map<String, Any?>>()

    fun hydrateToolsForSession(sessionId: String, toolNames: Collection<String>) {
        if (sessionId.isBlank() || toolNames.isEmpty()) return
        lock.withLock {
            hydratedToolsBySession.getOrPut(sessionId) { linkedSetOf() }.addAll(toolNames)
        }
    }

    fun getHydratedToolsForSession(sessionId: String): Set<String> {
        if (sessionId.isBlank()) return emptySet()
        return lock.withLock {
            hydratedToolsBySession[sessionId]?.toSet() ?: emptySet()
        }
    }

    fun clearHydratedToolsForSession(sessionId: String) {
        lock.withLock { hydratedToolsBySession.remove(sessionId) }
    }

    val workflowPlanStore: WorkflowPlanStore = WorkflowPlanStore(systemHome)
    val userProfileStore: UserProfileStore = UserProfileStore(systemHome)

    private var activeAiDocsRoot: String = ""
    private var activeVaultRoot: String = fs.resolve(systemHome, "vault")

    init {
        activeAiDocsRoot = loadPersistedAiDocsRoot()
            .ifBlank { initialAiDocsRoot?.trim().orEmpty() }
            .ifBlank { defaultAiDocsRoot() }
        try {
            if (!fs.exists(activeAiDocsRoot)) fs.createDirectories(activeAiDocsRoot)
        } catch (_: Exception) {
        }
        // Clear any unfinished transient activities left over from a previous process / reinstall
        // while preserving persistent vault credentials, user profile, instructions, and scheduled tasks.
        workflowPlanStore.clearStaleActivePlans()
        ToolActivityHub.clearWorkflowRun()
        ToolActivityHub.setPendingAuthorization(null)
        ToolActivityHub.clearInferenceStep()
    }

    fun defaultAiDocsRoot(): String =
        fs.resolve(systemHome, com.reveila.system.Constants.DEFAULT_AI_GENERATED_DOCS_DIR_NAME)

    private fun resolveAiDocsConfigPath(): String {
        val configsDir = fs.resolve(systemHome, "configs")
        try {
            if (!fs.exists(configsDir)) fs.createDirectories(configsDir)
        } catch (_: Exception) {
        }
        return fs.resolve(configsDir, "ai-docs.json")
    }

    private fun loadPersistedAiDocsRoot(): String {
        return try {
            val cfgPath = resolveAiDocsConfigPath()
            if (!fs.exists(cfgPath)) return ""
            val map = JsonUtil.parseJsonStringToMap(fs.readText(cfgPath))
            (map["aiDocsRoot"] as? String)?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun getAiDocsRoot(): String = lock.withLock {
        activeAiDocsRoot.ifBlank { defaultAiDocsRoot() }
    }

    fun setAiDocsRoot(rawPath: String): String {
        val cleaned = rawPath.trim().ifBlank { defaultAiDocsRoot() }
        val normalized = fs.normalize(cleaned)
        try {
            if (!fs.exists(normalized)) fs.createDirectories(normalized)
        } catch (_: Exception) {
        }
        lock.withLock {
            activeAiDocsRoot = normalized
        }
        try {
            val cfgPath = resolveAiDocsConfigPath()
            fs.writeText(
                cfgPath,
                JsonUtil.toPrettyJsonString(mapOf("aiDocsRoot" to normalized)),
                append = false
            )
            auditLogger("AI_DOCS_PATH_UPDATED", "Updated AI Generated Docs root: '$normalized'")
        } catch (_: Exception) {
        }
        return normalized
    }

    fun getActiveVaultRoot(): String = lock.withLock {
        activeVaultRoot.ifBlank { fs.resolve(systemHome, "vault") }
    }

    fun setActiveVaultRoot(rawPath: String): String {
        val cleaned = rawPath.trim()
        if (cleaned.isBlank()) return getActiveVaultRoot()
        val normalized = fs.normalize(cleaned)
        lock.withLock {
            activeVaultRoot = normalized
        }
        return normalized
    }

    fun recordPausedBrowserContinuation(continuation: PausedBrowserContinuation) {
        lock.withLock {
            pausedBrowserContinuation = continuation
        }
        workflowPlanStore.markWaitingForUser(
            spaceId = continuation.spaceId,
            sessionId = continuation.sessionId,
            reason = "Waiting for user in Live Browser (${continuation.pausedAtUrl})"
        )?.let { ToolActivityHub.updateWorkflowRun(it) }
    }

    fun consumePausedBrowserContinuation(): PausedBrowserContinuation? = lock.withLock {
        val current = pausedBrowserContinuation
        pausedBrowserContinuation = null
        current
    }

    fun hasPausedBrowserContinuation(): Boolean = lock.withLock {
        pausedBrowserContinuation != null
    }

    fun getActiveSessionContext(): Pair<String, String> = activeSessionContext

    fun getActiveIdentityContext(): Pair<String, String> = activeIdentityContext

    fun getActivePreferredProviderName(): String? = activePreferredProviderName

    val passwordManager: PasswordManager = PasswordManager.createDefault(systemHome)
    val virtualBrowser: VirtualBrowser = VirtualBrowser().apply {
        passwordManager = this@ReveilaToolCoordinator.passwordManager
        defaultSearchUrlTemplate = loadPersistedSearchUrlTemplate()
        onPageChangedCallback = { page, actionDesc ->
            val userOwned = ToolActivityHub.isBrowserUserControlled()
            ToolActivityHub.updateBrowserPage(
                page = page,
                actionDescription = actionDesc,
                waitingForUser = if (userOwned) false else takeoverState != null,
                takeoverReason = if (userOwned) "" else takeoverState?.reason.orEmpty(),
                takeoverMessage = if (userOwned) "" else takeoverState?.message.orEmpty()
            )
        }
        onTakeoverCallback = { takeover ->
            // Never steal control back to AGENT when the user is already manually controlling the browser.
            if (!ToolActivityHub.isBrowserUserControlled()) {
                ToolActivityHub.setBrowserControl(
                    owner = "AGENT",
                    waitingForUser = true,
                    reason = takeover.reason,
                    message = takeover.message,
                    url = takeover.currentUrl
                )
            }
        }
    }

    private fun resolveBrowserConfigPath(): String {
        val configsDir = fs.resolve(systemHome, "configs")
        try {
            if (!fs.exists(configsDir)) fs.createDirectories(configsDir)
        } catch (_: Exception) {
        }
        return fs.resolve(configsDir, "browser.json")
    }

    private fun loadPersistedSearchUrlTemplate(): String {
        return try {
            val cfgPath = resolveBrowserConfigPath()
            if (!fs.exists(cfgPath)) return ""
            val map = JsonUtil.parseJsonStringToMap(fs.readText(cfgPath))
            (map["defaultSearchUrl"] as? String)?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun getBrowserConfigJson(): String {
        val current = virtualBrowser.defaultSearchUrlTemplate.trim()
            .ifBlank { VirtualBrowser.DEFAULT_DUCKDUCKGO_TEMPLATE }
        return JsonUtil.toJsonString(
            mapOf(
                "defaultSearchUrl" to current,
                "presets" to listOf(
                    mapOf("id" to "google", "label" to "Google", "url" to "https://www.google.com/search?q={query}"),
                    mapOf("id" to "bing", "label" to "Bing", "url" to VirtualBrowser.DEFAULT_BING_SEARCH_TEMPLATE),
                    mapOf("id" to "brave", "label" to "Brave", "url" to "https://search.brave.com/search?q={query}"),
                    mapOf("id" to "duckduckgo", "label" to "DuckDuckGo", "url" to VirtualBrowser.DEFAULT_DUCKDUCKGO_TEMPLATE),
                    mapOf("id" to "custom", "label" to "User Defined", "url" to "")
                )
            )
        )
    }

    fun saveBrowserConfigJson(defaultSearchUrl: String): String {
        val cleaned = defaultSearchUrl.trim().ifBlank { VirtualBrowser.DEFAULT_DUCKDUCKGO_TEMPLATE }
        virtualBrowser.defaultSearchUrlTemplate = cleaned
        try {
            val cfgPath = resolveBrowserConfigPath()
            fs.writeText(
                cfgPath,
                JsonUtil.toPrettyJsonString(mapOf("defaultSearchUrl" to cleaned)),
                append = false
            )
            auditLogger("BROWSER_CONFIG_UPDATED", "Updated default search URL: '$cleaned'")
        } catch (_: Exception) {
        }
        return getBrowserConfigJson()
    }

    private var lazyDownloadManager: ResumableDownloadManager? = null

    fun resolveDownloadManager(): ResumableDownloadManager {
        val fromCtx = downloadManagerProvider()
        val mgr = fromCtx ?: lazyDownloadManager ?: ResumableDownloadManager(configuredSystemHome = systemHome).also {
            lazyDownloadManager = it
        }
        if (mgr.onProgressObserver == null) {
            mgr.onProgressObserver = { progress ->
                val avail = try {
                    mgr.checkAvailableStorage(progress.destinationPath.ifBlank { mgr.resolveTempDirectory() })
                } catch (_: Exception) {
                    -1L
                }
                ToolActivityHub.updateDownloadProgress(progress, avail)
            }
        }
        return mgr
    }

    val terminal: Terminal = Terminal.getInstance(fs.resolve(systemHome, "temp"))

    val virtualBrowserTool = VirtualBrowserTool(virtualBrowser)
    val passwordManagerTool = PasswordManagerTool(passwordManager, virtualBrowser)
    val downloadTool: ResumableDownloadTool by lazy { ResumableDownloadTool(resolveDownloadManager()) }
    val terminalTool = TerminalTool(
        terminal = terminal,
        secretManagerProvider = secretManagerProvider,
        defaultWorkingDirProvider = { systemHome }
    )
    val secretManagerTool = SecretManagerTool(
        secretManagerProvider = secretManagerProvider,
        passwordManagerProvider = { passwordManager },
        browserProvider = { virtualBrowser }
    )
    val knowledgeVaultTool = KnowledgeVaultTool(knowledgeVaultProvider)
    val vaultDocumentTool = VaultDocumentTool(
        aiDocsRootProvider = { getAiDocsRoot() },
        // Reference Library (Knowledge Vault) is strictly read-only to AI;
        // AI writes/deletes are sandboxed exclusively to AI Memory (aiDocsRoot).
        extraAllowedRootsProvider = { emptyList() }
    )
    val dataAnalyzerTool = DataAnalyzerTool(
        vaultRootProvider = { getActiveVaultRoot() },
        extraAllowedRootsProvider = { knowledgeVaultProvider()?.getSearchScope().orEmpty() },
        aiDocsRootProvider = { getAiDocsRoot() }
    )
    val httpClientTool = HttpClientTool(
        secretManagerProvider = secretManagerProvider,
        httpEngineProvider = httpEngineProvider
    )
    val dynamicToolConnectorTool: DynamicToolConnectorTool = DynamicToolConnectorTool(
        systemHome = systemHome,
        secretManagerProvider = secretManagerProvider,
        metadataRegistryProvider = metadataRegistryProvider,
        httpEngineProvider = httpEngineProvider,
        onRegisterTool = { tool, schema, registry ->
            customToolSchemas[tool.getName()] = schema
            registerTool(tool, registry)
        },
        onUnregisterTool = { name ->
            unregisterTool(name)
        },
        onToolsHydrated = { names ->
            hydrateToolsForSession(activeSessionContext.second, names)
        }
    )
    val enterpriseChannelHub = com.reveila.channels.EnterpriseChannelHub(
        systemHomeProvider = { systemHome },
        secretManagerProvider = secretManagerProvider
    )
    val enterpriseChannelTool = com.reveila.channels.EnterpriseChannelTool(
        hubProvider = { enterpriseChannelHub }
    )
    val agentInstructionTool = AgentInstructionTool(
        storeProvider = instructionStoreProvider
    )
    val taskSchedulerTool = TaskSchedulerTool(
        autonomousAgentProvider = autonomousAgentProvider
    )
    val parallelTaskTool = ParallelTaskTool(
        autonomousAgentProvider = autonomousAgentProvider
    )
    val multimodalSpecialistTool = MultimodalSpecialistTool(
        orchestratorProvider = multimodalOrchestratorProvider
    )
    val workflowPlanTool = WorkflowPlanTool(
        store = workflowPlanStore,
        sessionContextProvider = { activeSessionContext }
    )
    val userProfileTool = UserProfileTool(
        store = userProfileStore,
        identityProvider = { activeIdentityContext }
    )
    val pluginForgeTool = PluginForgeTool(
        forgeServiceProvider = pluginForgeProvider
    )
    val selfHealingTool = SelfHealingTool(
        healingServiceProvider = selfHealingProvider
    )
    val toolDiscoveryTool = ToolDiscoveryTool(
        metadataRegistryProvider = metadataRegistryProvider,
        dynamicToolProvider = dynamicToolProvider,
        allLocalToolsProvider = { getAllLlmTools() },
        selfImproveEnabledProvider = selfImproveEnabledProvider,
        defaultLimitProvider = discoveryDefaultLimitProvider,
        onToolsHydrated = { names -> hydrateToolsForSession(activeSessionContext.second, names) }
    )

    private val toolsByName: MutableMap<String, ReveilaTool> by lazy {
        linkedMapOf(
            toolDiscoveryTool.getName() to toolDiscoveryTool,
            virtualBrowserTool.getName() to virtualBrowserTool,
            workflowPlanTool.getName() to workflowPlanTool,
            userProfileTool.getName() to userProfileTool,
            pluginForgeTool.getName() to pluginForgeTool,
            selfHealingTool.getName() to selfHealingTool,
            knowledgeVaultTool.getName() to knowledgeVaultTool,
            vaultDocumentTool.getName() to vaultDocumentTool,
            dataAnalyzerTool.getName() to dataAnalyzerTool,
            httpClientTool.getName() to httpClientTool,
            dynamicToolConnectorTool.getName() to dynamicToolConnectorTool,
            enterpriseChannelTool.getName() to enterpriseChannelTool,
            agentInstructionTool.getName() to agentInstructionTool,
            taskSchedulerTool.getName() to taskSchedulerTool,
            parallelTaskTool.getName() to parallelTaskTool,
            multimodalSpecialistTool.getName() to multimodalSpecialistTool,
            downloadTool.getName() to downloadTool,
            terminalTool.getName() to terminalTool,
            secretManagerTool.getName() to secretManagerTool,
            passwordManagerTool.getName() to passwordManagerTool
        )
    }

    /**
     * Dynamically registers an additional [ReveilaTool] instance at runtime and optionally
     * publishes its capability manifest into [MetadataRegistry].
     */
    @kotlin.jvm.JvmOverloads
    fun registerTool(tool: ReveilaTool, registry: MetadataRegistry? = null) {
        toolsByName[tool.getName()] = tool
        if (registry != null) {
            registerManifestForTool(tool, registry)
        }
    }

    fun unregisterTool(toolName: String) {
        toolsByName.remove(toolName)
        customToolSchemas.remove(toolName)
    }

    fun loadPersistedDynamicTools() {
        dynamicToolConnectorTool.loadPersistedTools()
    }

    fun getToolNames(): Set<String> = toolsByName.keys

    fun getTool(name: String): ReveilaTool? = toolsByName[name]

    fun isRegisteredTool(pluginId: String): Boolean {
        val norm = normalizeToolName(pluginId)
        return toolsByName.containsKey(norm)
    }

    fun normalizeToolName(rawName: String): String {
        val clean = rawName.trim().lowercase()
        return when (clean) {
            "browser", "web", "virtualbrowser", "web_browser" -> "virtual_browser"
            "knowledge", "knowledgevault", "vault_files", "folder_analysis", "documents" -> "knowledge_vault"
            "save_document", "vault_save", "save_file", "write_document", "save_to_vault",
            "ai_docs", "ai_generated_docs", "ai_memory", "read_ai_doc", "save_ai_doc", "memory_docs" -> "vault_save_document"
            "http", "rest", "api", "api_client", "fetch", "http_request", "rest_client" -> "http_client"
            "csv", "spreadsheet", "table", "data_analysis", "analyze_csv", "analyze_spreadsheet", "tabular" -> "data_analyzer"
            "mcp_connector", "connect_mcp", "register_tool", "dynamic_tool", "openapi_connector", "mcp_client" -> "tool_connector"
            "notify", "slack", "teams", "email", "send_alert", "enterprise_channel" -> "enterprise_notify"
            "download", "downloader", "resumabledownload" -> "resumable_download"
            "shell", "bash", "powershell", "script" -> "terminal"
            "secret", "secrets", "secretmanager", "vault" -> "secret_manager"
            "password", "passwords", "passwordmanager" -> "password_manager"
            "instructions", "standing_instructions", "user_instructions", "remember", "memory_rules", "agent_instructions" -> "manage_instructions"
            "tasks", "task_scheduler", "schedule_task", "reminder", "reminders", "remind", "create_reminder", "schedule" -> "manage_tasks"
            "parallel", "parallel_processing", "parallel_execution", "parallel_task", "parallel_dispatch", "batch_tasks", "fan_out", "background_tasks" -> "parallel_tasks"
            "generate_image", "create_image", "analyze_media", "analyze_image", "transcribe_audio", "analyze_video", "text_to_speech", "media_specialist" -> "multimodal_specialist"
            "plan", "workflow", "checklist", "multi_step", "workflow_checklist" -> "workflow_plan"
            "profile", "ask_user", "prompt_user", "user_info", "form_memory" -> "user_profile"
            "discover_tools", "find_tools", "tool_discovery", "search_tools" -> "get_tools_for"
            else -> clean
        }
    }

    /**
     * Extracts the target tool/plugin name across LLM wrapper variations
     * (`plugin`, `name`, `tool`, `tool_name`, or nested `function.name`).
     */
    fun extractToolName(toolCallObj: Map<String, Any?>): String {
        val fnObj = toolCallObj["function"] as? Map<*, *>
        val candidates = listOf(
            toolCallObj["plugin"],
            toolCallObj["name"],
            toolCallObj["tool"],
            toolCallObj["tool_name"],
            fnObj?.get("name"),
            if (fnObj == null) toolCallObj["function"] else null
        )
        return candidates.firstNotNullOfOrNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
    }

    /**
     * Extracts tool arguments across nested (`arguments`/`parameters`/`args`/`input`/JSON string)
     * and flat (`{"name": "...", "action": "...", ...}`) LLM payloads.
     */
    @Suppress("UNCHECKED_CAST")
    fun extractArguments(toolCallObj: Map<String, Any?>): MutableMap<String, Any?> {
        val fnObj = toolCallObj["function"] as? Map<*, *>
        val rawArgs = toolCallObj["arguments"]
            ?: toolCallObj["parameters"]
            ?: toolCallObj["args"]
            ?: toolCallObj["input"]
            ?: fnObj?.get("arguments")

        val extracted: MutableMap<String, Any?> = when (rawArgs) {
            is Map<*, *> -> rawArgs.entries.associateTo(linkedMapOf()) { (k, v) -> k.toString() to v }
            is String -> rawArgs.trim().takeIf { it.startsWith("{") }?.let {
                try {
                    JsonUtil.parseJsonStringToMap(it).toMutableMap()
                } catch (_: Exception) {
                    mutableMapOf()
                }
            } ?: mutableMapOf()
            else -> mutableMapOf()
        }

        if (!extracted.containsKey("action") && toolCallObj.containsKey("method")) {
            extracted["action"] = toolCallObj["method"]
        }

        if (extracted.isEmpty()) {
            val envelopeKeys = setOf(
                "plugin", "name", "tool", "tool_name", "function",
                "arguments", "parameters", "args", "input", "method", "id", "type"
            )
            for ((k, v) in toolCallObj) {
                if (k !in envelopeKeys) {
                    extracted[k] = v
                }
            }
        }
        return extracted
    }

    fun getAllLlmTools(): List<LlmTool> {
        return toolsByName.values.map { t ->
            LlmTool().apply {
                name = t.getName()
                description = t.getDescription()
                parameterSchema = buildSchemaForTool(t.getName())
                setReveilaMetadata("Tier 2", emptyList(), emptyList())
            }
        }
    }

    fun registerManifests(registry: MetadataRegistry?) {
        if (registry == null) return
        for (tool in toolsByName.values) {
            registerManifestForTool(tool, registry)
        }
    }

    private fun registerManifestForTool(tool: ReveilaTool, registry: MetadataRegistry) {
        val id = tool.getName()
        val perimeter = if (id == "virtual_browser" || id == "resumable_download" || id == "http_client" || id == "tool_connector") {
            SecurityPerimeter(
                setOf("tool:execute", "network:https"),
                emptySet(),
                false,
                1024L,
                2,
                120,
                false
            )
        } else {
            SecurityPerimeter(
                setOf("tool:execute", "device:shell"),
                emptySet(),
                true,
                1024L,
                2,
                120,
                false
            )
        }
        val manifest = MetadataRegistry.PluginManifest(
            plugin_id = id,
            manifestName = id,
            manifestVersion = "1.0.0",
            tool_definitions = mapOf("inputSchema" to buildSchemaForTool(id)),
            tier = "Tier 2",
            agency_perimeter = perimeter,
            secret_parameters = setOf("password", "value", "secret", "new_password"),
            masked_parameters = setOf("password", "value", "secret"),
            description = tool.getDescription(),
            exposeAsTool = true
        )
        registry.register(manifest)
    }

    /**
     * Evaluates whether [manifest] should be exposed to the selected target model for this turn.
     */
    fun isManifestAllowedForTarget(
        manifest: MetadataRegistry.PluginManifest,
        isOnDevice: Boolean,
        modelName: String?,
        systemHome: String?
    ): Boolean {
        if (!manifest.isToolExposed()) return false
        if (isOnDevice && manifest.cloudOnly) return false

        val minSize = manifest.minParameterSizeB
        if (isOnDevice && minSize != null) {
            val detectedSize = PromptTemplateRegistry.resolveParameterSizeBillions(modelName, systemHome)
            if (detectedSize == null || detectedSize < minSize) return false
        }

        if (manifest.allowedModels.isNotEmpty()) {
            val normModel = modelName?.trim()?.lowercase().orEmpty()
            if (normModel.isEmpty()) return false
            if (manifest.allowedModels.none { normModel.contains(it) }) return false
        }
        return true
    }

    @kotlin.jvm.JvmOverloads
    fun shouldRouteToAgenticLoop(userPrompt: String, extraKeywords: Collection<String> = emptySet()): Boolean {
        val lower = userPrompt.lowercase()
        val toolKeywords = listOf(
            "http://", "https://", "browse ", "open website", "open url", "web page", "webpage",
            "search the web", "search online", "web search", "look up online", "look up on the web",
            "find online", "news brief", "latest news", "breaking news", "today's news",
            "todays news", "daily news", "news headlines", "headlines", "in the news", "news today",
            "news update", "weather forecast", "current weather", "stock price", "live price",
            "log in to", "login to", "sign in to", "scrape ", "click ", "submit form",
            "download ", "pause download", "resume download", "cancel download", "gguf",
            "terminal", "run script", "execute script", "run command", "shell ", "powershell", "bash ",
            "secret manager", "store secret", "save secret", "save credential", "password manager",
            "stored password", "api token", "list secrets", "list permissions",
            "analyze folder", "cause-effect", "cause and effect", "relationship", "top 5 expenses",
            "expenses", "invoices", "bills",
            "standing instruction", "my instructions", "remember to always", "always format",
            "never include", "forget instruction", "remove instruction", "from now on always",
            "from now on never",
            "remind me", "set a reminder", "reminder", "recurring task", "repeating task",
            "schedule a ", "every day at", "every morning", "every week", "every monday",
            "every tuesday", "every wednesday", "every thursday", "every friday",
            "my tasks", "my reminders", "list tasks", "list reminders",
            "pause task", "resume task", "cancel task", "cancel reminder", "delete task", "delete reminder",
            "generate an image", "generate image", "create an image", "draw a ", "analyze this photo",
            "analyze image", "transcribe audio", "analyze video", "convert to speech", "text to speech",
            "in parallel", "parallel tasks", "at the same time", "simultaneously", "background tasks",
            "analyze spreadsheet", "spreadsheet", "rest api", "api endpoint", "http request",
            "call api", "webhook", "csv", "tsv", "connect mcp", "mcp server", "register tool",
            "apply for a job", "job application", "apply online", "my resume", "personal info",
            "ai generated docs", "ai docs", "save document", "save to ai"
        )
        if (toolKeywords.any { lower.contains(it) }) return true
        val vault = knowledgeVaultProvider()
        if (vault != null && (vault.getSearchScope().isNotEmpty() || vault.inferFolderScopesFromPrompt(userPrompt).isNotEmpty())) {
            if (vault.isAnalyticalOrFolderWideQuery(userPrompt)) return true
        }
        return extraKeywords.any { kw -> kw.isNotBlank() && lower.contains(kw.lowercase()) }
    }

    /**
     * Detects folder-scoped document/relationship/expense analysis prompts that belong to `knowledge_vault`.
     */
    fun isKnowledgeFolderAnalysisIntent(userPrompt: String): Boolean {
        val vault = knowledgeVaultProvider() ?: return false
        val hasScopeOrFolderMatch = vault.getSearchScope().isNotEmpty() ||
            vault.inferFolderScopesFromPrompt(userPrompt).isNotEmpty()
        if (!hasScopeOrFolderMatch) return false
        val lower = userPrompt.lowercase()
        val explicitOtherTools = listOf(
            "http://", "https://", "browse ", "search the web", "search online", "latest news",
            "terminal", "bash", "powershell", "run script", "download "
        )
        return vault.isAnalyticalOrFolderWideQuery(userPrompt) && explicitOtherTools.none { lower.contains(it) }
    }

    /**
     * Detects pure web/news/search lookup prompts that do not ask for shell, download, or secret tools.
     */
    fun isPureWebLookupIntent(userPrompt: String): Boolean {
        val lower = userPrompt.lowercase()
        val webLookupSignals = listOf(
            "news", "headline", "briefing", "weather", "stock price", "live price",
            "search the web", "search online", "web search", "look up online", "find online",
            "browse ", "open website", "open url", "web page", "webpage", "what's happening",
            "whats happening", "current events"
        )
        val nonBrowserSignals = listOf(
            "terminal", "shell", "bash", "powershell", "script", "command", "curl", "wget",
            "download", "file", "folder", "directory", "disk", "git ", "gradle", "python",
            "secret", "password", "credential", "login", "log in", "sign in", "token"
        )
        return webLookupSignals.any { lower.contains(it) } &&
            nonBrowserSignals.none { lower.contains(it) }
    }

    /**
     * Detects complex multi-part or parallel prompts (e.g., combining web search, image generation,
     * spreadsheet analysis, or API calls) that should never be narrowed to a single built-in tool.
     */
    fun isComplexMultiTaskPrompt(userPrompt: String): Boolean {
        val lower = userPrompt.lowercase()
        val parallelSignals = listOf(
            "in parallel", "parallel task", "at the same time", "simultaneously",
            "background task", "generate an image", "generate image", "create an image",
            "spreadsheet", ".csv", ".tsv", "rest api", "mcp server", "register tool",
            "tool_connector", "data_analyzer", "http_client"
        )
        return parallelSignals.any { lower.contains(it) }
    }

    /**
     * Scopes builtin tools to the user's intent so the LLM does not waste round trips
     * calling `terminal` (e.g. curl/wget) for web or news lookups that belong to `virtual_browser`.
     */
    fun filterToolsForIntent(userPrompt: String, tools: List<LlmTool>): List<LlmTool> {
        if (tools.isEmpty()) return tools
        if (isComplexMultiTaskPrompt(userPrompt)) return tools
        val builtinNames = getToolNames()
        if (isKnowledgeFolderAnalysisIntent(userPrompt)) {
            val hasKv = tools.any { normalizeToolName(it.name.orEmpty()) == "knowledge_vault" }
            if (hasKv) {
                return tools.filter { tool ->
                    val norm = normalizeToolName(tool.name.orEmpty())
                    norm == "knowledge_vault" || norm !in builtinNames
                }
            }
        }
        if (!isPureWebLookupIntent(userPrompt)) return tools
        val hasBrowser = tools.any { normalizeToolName(it.name.orEmpty()) == "virtual_browser" }
        if (!hasBrowser) return tools
        return tools.filter { tool ->
            val norm = normalizeToolName(tool.name.orEmpty())
            norm == "virtual_browser" || norm !in builtinNames
        }
    }

    /**
     * Evaluates authorization & saved-credential availability, then executes the requested local tool
     * or throws [SecurityException] with `APPROVAL_REQUIRED|<requestId>|<reason>` if user input is needed.
     */
    fun authorizeAndExecute(
        toolCallObj: Map<String, Any?>,
        session: AgentSession,
        actorId: String,
        preferredProviderName: String?,
        requireInteractiveAuth: Boolean = true,
        remainingCalls: List<Map<String, Any?>> = emptyList(),
        accumulatedResults: String = "",
        originalReasoning: String = ""
    ): String {
        val rawName = extractToolName(toolCallObj)
        val toolName = normalizeToolName(rawName)
        val tool = toolsByName[toolName]
            ?: throw IllegalArgumentException("Unknown tool '$rawName'")

        val args = extractArguments(toolCallObj)
        if (toolName == "manage_instructions" || toolName == "manage_tasks" || toolName == "parallel_tasks") {
            val sessionTenant = session.get("_tenant_id")?.toString()?.takeIf { it.isNotBlank() }
                ?: tenantIdProvider()
            val nonUserSentinels = setOf("system", "ui-client", "autonomous-agent", "local-agent", "anonymous")
            val sessionUser = actorId.trim().takeIf { it.isNotEmpty() && it.lowercase() !in nonUserSentinels }
                ?: session.get("_user_id")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in nonUserSentinels }
                ?: AgentInstruction.DEFAULT_USER_ID
            args["_authenticatedTenantId"] = sessionTenant
            args["_authenticatedUserId"] = sessionUser
            args["_authenticatedSpaceId"] = session.spaceId
            session.get("_reply_channel")?.toString()?.takeIf { it.isNotBlank() }?.let {
                args["_replyChannel"] = it
            }
            session.get("_reply_target")?.toString()?.takeIf { it.isNotBlank() }?.let {
                args["_replyTarget"] = it
            }
            preferredProviderName?.trim()?.takeIf { it.isNotEmpty() }?.let {
                args["_preferredProviderName"] = it
            }
        }
        val action = (args["action"] as? String)?.lowercase()?.trim() ?: inferDefaultAction(toolName, args)

        // Yield gracefully if the user is actively controlling this tool window
        when (toolName) {
            "virtual_browser" -> if (ToolActivityHub.isBrowserUserControlled() && action != "snapshot") {
                return "Paused: user is currently in manual control of the Browser window. Ask the user to click 'Return Control to AI Agent' when finished."
            }
            "terminal" -> if (ToolActivityHub.isTerminalUserControlled() && action != "status") {
                return "Paused: user is currently in manual control of the Terminal window. Ask the user to click 'Return Control to AI Agent' when finished."
            }
            "resumable_download" -> if (ToolActivityHub.isDownloadUserControlled() && action != "status" && action != "list_incomplete" && action != "check_storage") {
                return "Paused: user is currently in manual control of the Download window. Ask the user to click 'Return Control to AI Agent' when finished."
            }
        }

        val scope = computeScope(toolName, action, args)
        val typeScope = "$action:*"
        val readOnly = isReadOnlyAction(toolName, action)
        val riskLevel = computeToolRiskLevel(toolName, action, args)
        val sm = secretManagerProvider()
        val traceId = session.parentTraceId ?: TraceContextHolder.getTraceId() ?: Uuid.randomUuid()
        activeSessionContext = session.spaceId to session.sessionId
        activeIdentityContext = tenantIdProvider() to actorId.ifBlank { "local-user" }
        if (!preferredProviderName.isNullOrBlank()) {
            activePreferredProviderName = preferredProviderName
        }

        val credInfo = inspectMissingCredentials(toolName, action, args, sm)
        val policyAutoAllowed = isAutoAllowedByApprovalLevel(riskLevel, governancePolicyProvider().toolApprovalLevel)
        val hasGrant = readOnly ||
            policyAutoAllowed ||
            (sm?.hasToolPermission(toolName, scope) == true) ||
            (sm?.hasToolPermission(toolName, typeScope) == true) ||
            (sm?.hasToolPermission(toolName, "*") == true)

        if (requireInteractiveAuth && (!hasGrant || credInfo.missing)) {
            val requestId = "auth-${Uuid.randomUuid().take(10)}"
            val title = buildFriendlyAuthTitle(toolName, action, args, credInfo)
            val preview = buildCommandPreview(toolName, action, args)
            val reason = when {
                credInfo.missing && credInfo.type == "USER_INPUT" -> {
                    (args["question"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                        ?: "Please enter '${credInfo.secretKey.replace('_', ' ')}' to continue."
                }
                credInfo.missing && credInfo.type == "WEBSITE_LOGIN" -> {
                    "Enter your ${credInfo.domain} credentials to save encrypted and sign in."
                }
                credInfo.missing -> {
                    "Enter the secret value for '${credInfo.secretKey}' to continue."
                }
                toolName == "virtual_browser" && action == "submit" -> {
                    val host = scope.substringAfter(':', "this website")
                    "Allow Aegis to submit this form on $host?"
                }
                toolName == "terminal" -> {
                    "Allow Aegis to run this script on your device?"
                }
                toolName == "resumable_download" -> {
                    "Allow Aegis to download this file?"
                }
                else -> {
                    "Allow Aegis to run $toolName ($action)?"
                }
            }
            workflowPlanStore.markWaitingForUser(
                spaceId = session.spaceId,
                sessionId = session.sessionId,
                reason = title
            )?.let { ToolActivityHub.updateWorkflowRun(it) }
            val view = PendingToolAuthorizationView(
                requestId = requestId,
                traceId = traceId,
                sessionId = session.sessionId,
                spaceId = session.spaceId,
                toolName = toolName,
                action = action,
                scope = scope,
                title = title,
                reason = reason,
                commandPreview = preview,
                riskLevel = riskLevel,
                requiresCredentials = credInfo.missing,
                credentialType = credInfo.type,
                credentialDomain = credInfo.domain,
                credentialKey = credInfo.secretKey,
                createdAtMs = PlatformSystem.currentTimeMillis()
            )
            val pending = PendingToolExecution(
                view = view,
                sessionId = session.sessionId,
                spaceId = session.spaceId,
                actorId = actorId,
                preferredProviderName = preferredProviderName,
                toolCallObj = LinkedHashMap(toolCallObj).apply {
                    this["name"] = toolName
                    this["arguments"] = args
                },
                remainingCalls = remainingCalls,
                accumulatedResults = accumulatedResults,
                originalReasoning = originalReasoning
            )
            lock.withLock {
                pendingExecutions[requestId] = pending
            }
            ToolActivityHub.setPendingAuthorization(view)
            auditLogger("TOOL_AUTHORIZATION_REQUESTED", "requestId=$requestId tool=$toolName action=$action scope=$scope actor=$actorId")
            throw SecurityException("APPROVAL_REQUIRED|$requestId|$reason")
        }

        val effectiveArgs = if (toolName == "knowledge_vault" && !args.containsKey("_modelClass")) {
            val provLower = preferredProviderName.orEmpty().lowercase()
            val isLocalProvider = provLower.contains("local") ||
                provLower.contains("gguf") ||
                provLower.contains("llama") ||
                provLower.contains("ollama") ||
                provLower.contains("on-device")
            args + ("_modelClass" to if (isLocalProvider) "local" else "cloud")
        } else {
            args
        }

        return executeToolInternal(tool, toolName, action, effectiveArgs, traceId)
    }

    private fun executeToolInternal(
        tool: ReveilaTool,
        toolName: String,
        action: String,
        args: Map<String, Any?>,
        traceId: String
    ): String {
        val output = tool.execute(args)
        if (toolName == "resumable_download") {
            refreshDownloadHubSnapshot()
        }
        auditLogger("TOOL_EXECUTED", "traceId=$traceId tool=$toolName action=$action")
        return output
    }

    fun resolvePendingAuthorization(
        requestId: String,
        decision: String,
        approverId: String = "local-user",
        username: String = "",
        password: String = "",
        secretKey: String = "",
        secretValue: String = "",
        editedScript: String = ""
    ): AuthorizationResolution {
        val pending = lock.withLock {
            pendingExecutions.remove(requestId)
        } ?: return AuthorizationResolution(
            found = false,
            approved = false,
            message = "No pending authorization request found for ID '$requestId'."
        )

        ToolActivityHub.setPendingAuthorization(null)
        val normDecision = decision.trim().uppercase()
        if (normDecision == "DENY" || normDecision == "REJECT") {
            auditLogger(
                "TOOL_AUTHORIZATION_DENIED",
                "requestId=$requestId tool=${pending.view.toolName} scope=${pending.view.scope} rejectedBy=$approverId"
            )
            return AuthorizationResolution(
                found = true,
                approved = false,
                pendingExecution = pending,
                message = "User denied authorization for ${pending.view.toolName} (${pending.view.action})."
            )
        }

        val sm = secretManagerProvider()
        if (normDecision == "APPROVE_ALWAYS_TYPE") {
            sm?.grantToolPermission(
                toolName = pending.view.toolName,
                scope = "${pending.view.action}:*",
                persistent = true,
                grantedBy = approverId
            )
        } else if (normDecision == "APPROVE_ALWAYS" || normDecision == "ALWAYS") {
            sm?.grantToolPermission(
                toolName = pending.view.toolName,
                scope = pending.view.scope,
                persistent = true,
                grantedBy = approverId
            )
        }

        // Persist user-supplied credentials/secrets securely without echoing into LLM prompt
        if (pending.view.credentialType == "WEBSITE_LOGIN" && pending.view.credentialDomain.isNotBlank() &&
            username.isNotBlank() && password.isNotBlank()
        ) {
            passwordManager.saveCredential(
                domain = pending.view.credentialDomain,
                username = username.trim(),
                password = password,
                loginUrl = pending.toolCallObj["arguments"]?.let { (it as? Map<*, *>)?.get("url")?.toString() }
            )
            sm?.storeSecretWithMetadata(
                key = "web:${pending.view.credentialDomain}",
                value = password,
                category = "WEBSITE_LOGIN",
                domain = pending.view.credentialDomain,
                username = username.trim(),
                description = "Website login for ${pending.view.credentialDomain}"
            )
        } else if (pending.view.credentialType != "USER_INPUT" && secretKey.isNotBlank() && secretValue.isNotBlank()) {
            sm?.storeSecretWithMetadata(
                key = secretKey.trim(),
                value = secretValue,
                category = "TOOL_SECRET",
                description = "Secret provided during tool authorization for ${pending.view.toolName}"
            )
        }

        @Suppress("UNCHECKED_CAST")
        val mutableArgs = ((pending.toolCallObj["arguments"] as? Map<String, Any?>)?.toMutableMap() ?: mutableMapOf())
        if (pending.view.credentialType == "USER_INPUT") {
            val answerVal = secretValue.trim().ifBlank { username.trim() }
            if (answerVal.isNotBlank()) {
                mutableArgs["providedValue"] = answerVal
            }
            mutableArgs["saveForLater"] = (normDecision != "APPROVE_ONCE_NO_SAVE")
        }
        if (pending.view.toolName == "terminal" && editedScript.isNotBlank()) {
            if (mutableArgs.containsKey("command") && !mutableArgs.containsKey("script")) {
                mutableArgs["command"] = editedScript
            } else {
                mutableArgs["script"] = editedScript
            }
        }
        activeSessionContext = pending.spaceId to pending.sessionId
        activeIdentityContext = tenantIdProvider() to pending.actorId.ifBlank { approverId }
        workflowPlanStore.markResumed(
            spaceId = pending.spaceId,
            sessionId = pending.sessionId
        )?.let { ToolActivityHub.updateWorkflowRun(it) }

        auditLogger(
            "TOOL_AUTHORIZATION_GRANTED",
            "requestId=$requestId tool=${pending.view.toolName} scope=${pending.view.scope} decision=$normDecision approvedBy=$approverId"
        )

        val tool = toolsByName[pending.view.toolName]
            ?: return AuthorizationResolution(
                found = true,
                approved = true,
                pendingExecution = pending,
                toolOutput = "Error: Tool '${pending.view.toolName}' unavailable."
            )

        val resultText = executeToolInternal(
            tool = tool,
            toolName = pending.view.toolName,
            action = pending.view.action,
            args = mutableArgs,
            traceId = pending.view.traceId
        )

        return AuthorizationResolution(
            found = true,
            approved = true,
            pendingExecution = pending,
            toolOutput = resultText
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Interactive User Takeover & Live Window Actions
    // ─────────────────────────────────────────────────────────────────────────

    fun cancelActiveWorkflow(spaceId: String = "", sessionId: String = ""): String {
        val (curSpace, curSession) = activeSessionContext
        val targetSpace = spaceId.ifBlank { curSpace }
        val targetSession = sessionId.ifBlank { curSession }
        workflowPlanStore.clearPlan(targetSpace, targetSession)
        consumePausedBrowserContinuation()
        ToolActivityHub.clearWorkflowRun()
        return ToolActivityHub.getSnapshotJson()
    }

    fun handleBrowserUserAction(
        action: String,
        url: String = "",
        target: String = "",
        text: String = "",
        form: String = "",
        cookieHeader: String = "",
        rawHtml: String = ""
    ): String {
        val act = action.lowercase().trim()
        return try {
            when (act) {
                "takeover", "take_over" -> {
                    virtualBrowser.clearTakeoverState()
                    ToolActivityHub.setBrowserControl(owner = "USER", waitingForUser = false)
                    ToolActivityHub.getSnapshotJson()
                }
                "return_control", "resume_agent" -> {
                    val effectiveUrl = url.trim().ifBlank { virtualBrowser.getCurrentPage()?.url ?: "" }
                    if (effectiveUrl.isNotBlank() || cookieHeader.isNotBlank() || rawHtml.isNotBlank()) {
                        if (effectiveUrl.isNotBlank()) {
                            virtualBrowser.updateFromLiveWebView(
                                url = effectiveUrl,
                                cookieHeader = cookieHeader.ifBlank { null },
                                rawHtml = rawHtml.ifBlank { null },
                                resumeControl = true
                            )
                        }
                    }
                    ToolActivityHub.setBrowserControl(
                        owner = "AGENT",
                        waitingForUser = false,
                        url = effectiveUrl
                    )
                    ToolActivityHub.getSnapshotJson()
                }
                "sync_webview" -> {
                    if (url.isNotBlank()) {
                        virtualBrowser.updateFromLiveWebView(
                            url = url,
                            cookieHeader = cookieHeader.ifBlank { null },
                            rawHtml = rawHtml.ifBlank { null },
                            resumeControl = false
                        )
                    }
                    ToolActivityHub.getSnapshotJson()
                }
                "navigate", "open" -> {
                    if (url.isNotBlank()) virtualBrowser.navigate(url)
                    ToolActivityHub.getSnapshotJson()
                }
                "click" -> {
                    if (target.isNotBlank()) virtualBrowser.click(target)
                    ToolActivityHub.getSnapshotJson()
                }
                "type" -> {
                    if (target.isNotBlank()) virtualBrowser.type(target, text)
                    ToolActivityHub.getSnapshotJson()
                }
                "submit" -> {
                    virtualBrowser.submit(form.ifBlank { null })
                    ToolActivityHub.getSnapshotJson()
                }
                "back" -> {
                    virtualBrowser.back()
                    ToolActivityHub.getSnapshotJson()
                }
                "reload" -> {
                    virtualBrowser.reload()
                    ToolActivityHub.getSnapshotJson()
                }
                else -> ToolActivityHub.getSnapshotJson()
            }
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("error" to (e.message ?: "Browser action failed")))
        }
    }

    fun handleTerminalUserAction(
        action: String,
        script: String = "",
        workingDir: String = ""
    ): String {
        return when (action.lowercase().trim()) {
            "takeover", "take_over" -> {
                ToolActivityHub.setTerminalControl(owner = "USER", waitingForUser = false)
                ToolActivityHub.getSnapshotJson()
            }
            "return_control", "resume_agent" -> {
                ToolActivityHub.setTerminalControl(owner = "AGENT", waitingForUser = false)
                ToolActivityHub.getSnapshotJson()
            }
            "execute", "run", "execute_script" -> {
                ToolActivityHub.setTerminalControl(owner = "USER", waitingForUser = false)
                val args = mutableMapOf<String, Any?>(
                    "action" to "execute_script",
                    "script" to script
                )
                if (workingDir.isNotBlank()) args["workingDir"] = workingDir
                terminalTool.execute(args)
                ToolActivityHub.getSnapshotJson()
            }
            "stop", "cancel" -> {
                terminalTool.execute(mapOf("action" to "stop"))
                ToolActivityHub.getSnapshotJson()
            }
            "clear" -> {
                ToolActivityHub.updateTerminal(outputText = "", exitCode = null, status = "IDLE")
                ToolActivityHub.getSnapshotJson()
            }
            else -> ToolActivityHub.getSnapshotJson()
        }
    }

    fun handleDownloadUserAction(action: String, downloadId: String = ""): String {
        val mgr = resolveDownloadManager()
        when (action.lowercase().trim()) {
            "takeover", "take_over" -> {
                ToolActivityHub.setDownloadControl(owner = "USER")
            }
            "return_control", "resume_agent" -> {
                ToolActivityHub.setDownloadControl(owner = "AGENT")
            }
            "pause" -> if (downloadId.isNotBlank()) {
                ToolActivityHub.setDownloadControl(owner = "USER")
                mgr.pause(downloadId)
            }
            "resume" -> if (downloadId.isNotBlank()) {
                mgr.resume(downloadId)
            }
            "cancel" -> if (downloadId.isNotBlank()) {
                mgr.cancel(downloadId)
            }
            "cleanup_temp" -> {
                mgr.runHousekeeping()
            }
        }
        refreshDownloadHubSnapshot()
        return ToolActivityHub.getSnapshotJson()
    }

    fun handleSecretVaultUserAction(
        action: String,
        key: String = "",
        value: String = "",
        category: String = "GENERAL",
        domain: String = "",
        username: String = ""
    ): String {
        val sm = secretManagerProvider()
        return when (action.lowercase().trim()) {
            "grant_permission" -> {
                sm?.grantToolPermission(key, domain.ifBlank { "*" }, persistent = true, grantedBy = "user")
                JsonUtil.toJsonString(mapOf("granted" to true, "permissions" to sm?.listToolPermissions().orEmpty()))
            }
            "revoke_permission" -> {
                val ok = sm?.revokeToolPermission(key, domain.ifBlank { "*" }) ?: false
                JsonUtil.toJsonString(mapOf("revoked" to ok, "permissions" to sm?.listToolPermissions().orEmpty()))
            }
            "store_credential" -> {
                val rawUrl = domain.trim()
                val extractedDomain = if (rawUrl.isNotBlank()) {
                    CookieJar.extractDomain(rawUrl).ifBlank { rawUrl.substringAfter("://").substringBefore('/').trim() }
                } else {
                    ""
                }
                val normCategory = category.trim().uppercase().ifBlank { "WEBSITE_LOGIN" }
                if (value.isBlank()) {
                    return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Password or API key value is required."))
                }
                if (normCategory == "WEBSITE_LOGIN") {
                    if (extractedDomain.isBlank()) {
                        return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "A valid URL or URI is required for login credentials."))
                    }
                    if (username.isBlank()) {
                        return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Username is required for login credentials."))
                    }
                    passwordManager.saveCredential(
                        domain = extractedDomain,
                        username = username.trim(),
                        password = value,
                        loginUrl = rawUrl
                    )
                    val resolvedKey = key.trim().ifBlank { "web:$extractedDomain" }
                    sm?.storeSecretWithMetadata(
                        key = resolvedKey,
                        value = value,
                        category = "WEBSITE_LOGIN",
                        domain = extractedDomain,
                        username = username.trim(),
                        description = "Saved login credential for $rawUrl"
                    )
                    auditLogger("VAULT_CREDENTIAL_SAVED", "type=WEBSITE_LOGIN domain=$extractedDomain key=$resolvedKey")
                    JsonUtil.toJsonString(
                        mapOf(
                            "ok" to true,
                            "type" to "WEBSITE_LOGIN",
                            "domain" to extractedDomain,
                            "url" to rawUrl,
                            "username" to username.trim(),
                            "secretKey" to resolvedKey,
                            "secretRef" to "SEC:$resolvedKey",
                            "message" to "Saved encrypted login for $extractedDomain to Password Vault."
                        )
                    )
                } else {
                    val safeSlug = extractedDomain.ifBlank { "custom" }
                        .lowercase()
                        .replace(Regex("[^a-z0-9._-]"), "_")
                    val resolvedKey = key.trim().ifBlank { "api:$safeSlug" }
                    sm?.storeSecretWithMetadata(
                        key = resolvedKey,
                        value = value,
                        category = normCategory,
                        domain = extractedDomain,
                        username = username.trim(),
                        description = if (rawUrl.isNotBlank()) "API key linked to $rawUrl" else "Saved API key"
                    )
                    auditLogger("VAULT_CREDENTIAL_SAVED", "type=$normCategory domain=$extractedDomain key=$resolvedKey")
                    JsonUtil.toJsonString(
                        mapOf(
                            "ok" to true,
                            "type" to normCategory,
                            "domain" to extractedDomain,
                            "url" to rawUrl,
                            "secretKey" to resolvedKey,
                            "secretRef" to "SEC:$resolvedKey",
                            "message" to "Saved encrypted API key ($resolvedKey) to Secret Vault."
                        )
                    )
                }
            }
            "store" -> {
                secretManagerTool.execute(
                    mapOf(
                        "action" to "store",
                        "key" to key,
                        "value" to value,
                        "category" to category,
                        "domain" to domain,
                        "username" to username
                    )
                )
            }
            "delete" -> {
                secretManagerTool.execute(mapOf("action" to "delete", "key" to key))
            }
            else -> secretManagerTool.execute(mapOf("action" to "list"))
        }
    }

    private fun refreshDownloadHubSnapshot() {
        val mgr = resolveDownloadManager()
        val avail = try {
            mgr.checkAvailableStorage(mgr.resolveTempDirectory())
        } catch (_: Exception) {
            -1L
        }
        mgr.listAllProgress().forEach { p ->
            ToolActivityHub.updateDownloadProgress(p, avail, isVisible = true)
        }
        if (ToolActivityHub.getSnapshot().downloads.items.isEmpty()) {
            ToolActivityHub.setDownloadControl(
                owner = ToolActivityHub.getSnapshot().downloads.controlOwner,
                availableStorageBytes = avail,
                makeVisible = false
            )
        }
    }

    private data class CredentialCheckResult(
        val missing: Boolean,
        val type: String = "NONE",
        val domain: String = "",
        val secretKey: String = ""
    )

    private fun inspectMissingCredentials(
        toolName: String,
        action: String,
        args: Map<String, Any?>,
        sm: SecretManager?
    ): CredentialCheckResult {
        if ((toolName == "virtual_browser" || toolName == "password_manager" || toolName == "secret_manager") &&
            (action in listOf("login", "autofill", "signin", "inject_login"))
        ) {
            val domainOrUrl = (args["domain"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                ?: (args["url"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                ?: virtualBrowser.getCurrentPage()?.url
                ?: ""
            val normDomain = if (domainOrUrl.isNotBlank()) CookieJar.extractDomain(domainOrUrl) else ""
            if (normDomain.isBlank()) {
                return CredentialCheckResult(missing = true, type = "WEBSITE_LOGIN", domain = domainOrUrl)
            }
            val foundInPm = passwordManager.findCredentialForUrl(normDomain) != null || passwordManager.hasCredential(normDomain)
            val foundInSm = sm?.hasSecret("web:$normDomain") == true
            if (!foundInPm && !foundInSm) {
                return CredentialCheckResult(missing = true, type = "WEBSITE_LOGIN", domain = normDomain)
            }
        }

        if (toolName == "terminal") {
            val rawSecretEnv = args["secretEnv"] as? Map<*, *>
            if (!rawSecretEnv.isNullOrEmpty()) {
                for ((_, vObj) in rawSecretEnv) {
                    val ref = vObj?.toString()?.trim().orEmpty()
                    if (ref.isNotEmpty() && sm?.resolveSecretReference(ref) == null) {
                        val keyName = ref.removePrefix("SEC:").removePrefix("secret:").trim()
                        return CredentialCheckResult(missing = true, type = "SECRET_KEY", secretKey = keyName)
                    }
                }
            }
        }

        if (toolName == "http_client" || toolName == "tool_connector") {
            val refs = HttpClientTool.findSecretReferences(args)
            for (secretKey in refs) {
                if (sm?.resolveSecretReference("SEC:$secretKey") == null) {
                    return CredentialCheckResult(missing = true, type = "SECRET_KEY", secretKey = secretKey)
                }
            }
        }

        if (toolName == "user_profile" && action in setOf("ask_user", "prompt_user")) {
            val provided = (args["providedValue"] as? String)?.trim().orEmpty()
            if (provided.isBlank()) {
                val fieldKey = (args["fieldKey"] as? String ?: args["key"] as? String)?.trim().orEmpty()
                    .ifBlank { "user_answer" }
                val (tenantId, userId) = activeIdentityContext
                val saved = userProfileStore.getField(fieldKey, tenantId = tenantId, userId = userId)
                if (saved.isNullOrBlank()) {
                    return CredentialCheckResult(missing = true, type = "USER_INPUT", secretKey = fieldKey)
                }
            }
        }

        return CredentialCheckResult(missing = false)
    }

    private fun inferDefaultAction(toolName: String, args: Map<String, Any?>): String = when (toolName) {
        "virtual_browser" -> when {
            args.containsKey("query") || args.containsKey("q") -> "search"
            args.containsKey("url") -> "navigate"
            else -> "snapshot"
        }
        "resumable_download" -> if (args.containsKey("url")) "download" else "status"
        "terminal" -> when {
            args.containsKey("script") -> "execute_script"
            args.containsKey("command") -> "run_command"
            else -> "status"
        }
        "secret_manager" -> if (args.containsKey("value")) "store" else "list"
        "password_manager" -> "list"
        "manage_instructions" -> if (args.containsKey("text") || args.containsKey("instruction") || args.containsKey("rule")) "add" else "list"
        "manage_tasks" -> when {
            args.containsKey("scheduledAt") || args.containsKey("scheduledAtMs") || args.containsKey("delayMinutes") -> "create_reminder"
            args.containsKey("prompt") || args.containsKey("message") -> "create_task"
            else -> "list"
        }
        "parallel_tasks" -> when {
            args.containsKey("tasks") || args.containsKey("subtasks") -> "dispatch"
            args.containsKey("batchId") || args.containsKey("id") -> "status"
            else -> "list"
        }
        "http_client" -> {
            val explicitMethod = (args["method"] as? String)?.trim()?.lowercase().orEmpty()
            if (explicitMethod.isNotEmpty()) explicitMethod
            else if (args.containsKey("body") || args.containsKey("payload") || args.containsKey("data")) "post"
            else "get"
        }
        "data_analyzer" -> when {
            args.containsKey("filename") -> "export"
            args.containsKey("groupBy") || args.containsKey("metrics") -> "aggregate"
            args.containsKey("filters") || args.containsKey("sortBy") || args.containsKey("columns") -> "query"
            else -> "inspect"
        }
        "tool_connector" -> when {
            args.containsKey("endpointUrl") -> "connect_mcp_server"
            args.containsKey("urlTemplate") -> "register_http_tool"
            else -> "list"
        }
        "workflow_plan" -> if (args.containsKey("steps") || args.containsKey("goal")) "create_plan" else "get_plan"
        "user_profile" -> when {
            args.containsKey("question") -> "ask_user"
            args.containsKey("fields") -> "save_fields"
            args.containsKey("value") -> "save_field"
            else -> "get_profile"
        }
        "vault_save_document" -> when {
            args.containsKey("files") -> "save_batch"
            args.containsKey("content") && (args.containsKey("filename") || args.containsKey("path")) -> "save"
            args.containsKey("query") || args.containsKey("q") -> "search"
            args.containsKey("filename") || args.containsKey("path") -> "read"
            else -> "list"
        }
        else -> "status"
    }

    private fun isReadOnlyAction(toolName: String, action: String): Boolean = when (toolName) {
        "knowledge_vault" -> true
        "vault_save_document" -> true
        "data_analyzer" -> true
        "manage_instructions" -> true
        "manage_tasks" -> true
        "parallel_tasks" -> true
        "multimodal_specialist" -> true
        "workflow_plan" -> true
        "user_profile" -> true
        "get_tools_for" -> true
        "http_client" -> action in setOf("get", "head")
        "tool_connector" -> action in setOf("list", "show", "all")
        "virtual_browser" -> action in setOf(
            "navigate", "open", "goto", "search", "web_search", "find",
            "click", "type", "fill", "back", "reload", "refresh",
            "login", "autofill", "signin", "inject_login",
            "snapshot", "status", "read", "request_takeover", "handoff", "escalate"
        )
        "resumable_download" -> action in setOf("status", "check_storage", "list_incomplete")
        "terminal" -> action == "status"
        "secret_manager" -> action in setOf("list", "all", "has", "check", "exists", "list_permissions", "permissions")
        "password_manager" -> action in setOf("list", "all", "get", "find")
        else -> false
    }

    internal fun computeToolRiskLevel(toolName: String, action: String, args: Map<String, Any?>): String {
        if (isReadOnlyAction(toolName, action)) return "LOW"
        if (toolName == "terminal") {
            val rawCmd = ((args["script"] ?: args["command"])?.toString() ?: "").lowercase()
            val destructivePatterns = listOf(
                "rm -rf", "rm -fr", "rmdir /s", "del /s", "del /f", "format ", "mkfs",
                "shutdown", "reboot", "sudo ", "reg delete", "drop table", "drop database",
                "kill -9", "remove-item", "clear-disk", "chmod 777", "dd if="
            )
            return if (destructivePatterns.any { rawCmd.contains(it) }) "CRITICAL" else "HIGH"
        }
        if (action in setOf("delete", "remove", "uninstall", "purge", "wipe") &&
            toolName in setOf("secret_manager", "password_manager", "tool_connector")
        ) {
            return "CRITICAL"
        }
        if (toolName in setOf("secret_manager", "password_manager") ||
            (toolName == "http_client" && action == "delete")
        ) {
            return "HIGH"
        }
        return "MEDIUM"
    }

    private fun isAutoAllowedByApprovalLevel(riskLevel: String, rawApprovalLevel: String): Boolean {
        val level = GovernancePolicy.normalizeToolApprovalLevel(rawApprovalLevel)
        return when (level) {
            GovernancePolicy.TOOL_APPROVAL_AUTONOMOUS -> true
            GovernancePolicy.TOOL_APPROVAL_HIGH_RISK_ONLY -> riskLevel != "CRITICAL"
            GovernancePolicy.TOOL_APPROVAL_BALANCED -> riskLevel == "LOW" || riskLevel == "MEDIUM"
            else -> riskLevel == "LOW"
        }
    }

    private fun computeScope(toolName: String, action: String, args: Map<String, Any?>): String {
        return when (toolName) {
            "virtual_browser", "password_manager" -> {
                val target = (args["domain"] as? String)
                    ?: (args["url"] as? String)
                    ?: if (toolName == "virtual_browser" && action == "search") "web-search" else null
                    ?: virtualBrowser.getCurrentPage()?.url
                    ?: "*"
                val domain = if (target == "*") "*" else CookieJar.extractDomain(target).ifBlank { target }
                "$action:$domain"
            }
            "resumable_download" -> {
                val url = (args["url"] as? String).orEmpty()
                val domain = if (url.isNotBlank()) CookieJar.extractDomain(url).ifBlank { "*" } else (args["downloadId"] as? String ?: "*")
                "$action:$domain"
            }
            "http_client" -> {
                val url = (args["url"] ?: args["endpoint"])?.toString().orEmpty()
                val domain = if (url.isNotBlank()) CookieJar.extractDomain(url).ifBlank { "*" } else "*"
                val method = (args["method"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: action
                "$method:$domain"
            }
            "tool_connector" -> {
                val url = (args["endpointUrl"] ?: args["urlTemplate"] ?: args["url"])?.toString().orEmpty()
                val target = if (url.isNotBlank()) CookieJar.extractDomain(url).ifBlank { url }
                else (args["name"] ?: args["serverName"] ?: "*").toString()
                "$action:$target"
            }
            "terminal" -> action
            "secret_manager" -> {
                val key = (args["key"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: (args["domain"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "*"
                "$action:$key"
            }
            else -> action
        }
    }

    private fun buildFriendlyAuthTitle(
        toolName: String,
        action: String,
        args: Map<String, Any?>,
        credInfo: CredentialCheckResult
    ): String {
        if (credInfo.missing) {
            return when (credInfo.type) {
                "WEBSITE_LOGIN" -> "Sign-In Credentials Needed (${credInfo.domain})"
                "USER_INPUT" -> {
                    val label = credInfo.secretKey.replace('_', ' ').replaceFirstChar { it.uppercase() }
                    "Input Needed: $label"
                }
                else -> "Secret Required (${credInfo.secretKey})"
            }
        }
        return when (toolName) {
            "terminal" -> "Run Script on Device"
            "virtual_browser" -> when (action) {
                "login", "autofill", "signin" -> "Sign into ${args["domain"] ?: args["url"] ?: "website"}"
                "submit" -> "Submit form on ${CookieJar.extractDomain((args["url"] ?: virtualBrowser.getCurrentPage()?.url ?: "").toString()).ifBlank { "website" }}"
                "search", "web_search", "find" -> "Search: ${args["query"] ?: args["q"] ?: "web"}"
                else -> "Open ${args["url"] ?: action}"
            }
            "http_client" -> "HTTP Request (${action.uppercase()} ${CookieJar.extractDomain((args["url"] ?: args["endpoint"] ?: "").toString()).ifBlank { "API" }})"
            "tool_connector" -> "Dynamic Tool Connector ($action)"
            "resumable_download" -> "Download File (${action})"
            "secret_manager" -> "Secret Vault Action ($action)"
            "password_manager" -> "Password Vault Action ($action)"
            else -> "Authorize $toolName ($action)"
        }
    }

    private fun buildCommandPreview(toolName: String, action: String, args: Map<String, Any?>): String {
        return when (toolName) {
            "terminal" -> (args["script"] as? String)
                ?: (args["command"] as? String)
                ?: "Action: $action"
            "virtual_browser" -> buildString {
                append("Action: $action")
                val query = (args["query"] ?: args["q"])?.toString()
                if (!query.isNullOrBlank()) append(" • Query: $query")
                val url = (args["url"] ?: args["domain"])?.toString()
                if (!url.isNullOrBlank()) append(" • Target: $url")
                val target = args["target"]?.toString()
                if (!target.isNullOrBlank()) append(" • Element: $target")
            }
            "http_client" -> buildString {
                val m = (args["method"] as? String)?.uppercase()?.ifBlank { action.uppercase() } ?: action.uppercase()
                append("$m ${args["url"] ?: args["endpoint"] ?: ""}")
                val body = (args["body"] ?: args["payload"])?.toString()
                if (!body.isNullOrBlank()) append("\nBody: ${body.take(240)}")
            }
            "tool_connector" -> "Action: $action • Name: ${args["name"] ?: args["serverName"] ?: "-"} • URL: ${args["endpointUrl"] ?: args["urlTemplate"] ?: "-"}"
            "resumable_download" -> buildString {
                append("Action: $action")
                val url = args["url"]?.toString()
                if (!url.isNullOrBlank()) append("\nURL: $url")
                val dst = args["destinationPath"]?.toString()
                if (!dst.isNullOrBlank()) append("\nSave to: $dst")
            }
            "secret_manager", "password_manager" -> "Action: $action • Key/Domain: ${args["key"] ?: args["domain"] ?: "-"}"
            else -> "$toolName.$action"
        }.take(600)
    }

    private fun buildSchemaForTool(toolName: String): Map<String, Any?> {
        customToolSchemas[toolName]?.let { return it }
        val props: Map<String, Any?> = when (toolName) {
            "virtual_browser" -> mapOf(
                "action" to mapOf("type" to "string"),
                "query" to mapOf("type" to "string"),
                "search_url" to mapOf("type" to "string"),
                "url" to mapOf("type" to "string"),
                "target" to mapOf("type" to "string"),
                "text" to mapOf("type" to "string"),
                "domain" to mapOf("type" to "string"),
                "submit" to mapOf("type" to "boolean"),
                "reason" to mapOf("type" to "string"),
                "message" to mapOf("type" to "string")
            )
            "knowledge_vault" -> mapOf(
                "action" to mapOf("type" to "string"),
                "folder" to mapOf("type" to "string"),
                "path" to mapOf("type" to "string"),
                "query" to mapOf("type" to "string"),
                "offset" to mapOf("type" to "integer"),
                "maxChars" to mapOf("type" to "integer"),
                "maxMatches" to mapOf("type" to "integer"),
                "contextLines" to mapOf("type" to "integer")
            )
            "vault_save_document" -> mapOf(
                "action" to mapOf("type" to "string"),
                "filename" to mapOf("type" to "string"),
                "path" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "subfolder" to mapOf("type" to "string"),
                "targetDir" to mapOf("type" to "string"),
                "overwrite" to mapOf("type" to "boolean"),
                "files" to mapOf("type" to "array"),
                "query" to mapOf("type" to "string"),
                "maxChars" to mapOf("type" to "integer"),
                "limit" to mapOf("type" to "integer")
            )
            "resumable_download" -> mapOf(
                "action" to mapOf("type" to "string"),
                "url" to mapOf("type" to "string"),
                "destinationPath" to mapOf("type" to "string"),
                "downloadId" to mapOf("type" to "string"),
                "expectedSha256" to mapOf("type" to "string"),
                "expectedSizeBytes" to mapOf("type" to "integer")
            )
            "terminal" -> mapOf(
                "action" to mapOf("type" to "string"),
                "script" to mapOf("type" to "string"),
                "command" to mapOf("type" to "string"),
                "workingDir" to mapOf("type" to "string"),
                "timeoutSeconds" to mapOf("type" to "integer")
            )
            "manage_instructions" -> mapOf(
                "action" to mapOf("type" to "string"),
                "id" to mapOf("type" to "string"),
                "text" to mapOf("type" to "string"),
                "scope" to mapOf("type" to "string"),
                "spaceId" to mapOf("type" to "string"),
                "category" to mapOf("type" to "string"),
                "enabled" to mapOf("type" to "boolean"),
                "priority" to mapOf("type" to "integer"),
                "blockedPatterns" to mapOf("type" to "array")
            )
            "manage_tasks" -> mapOf(
                "action" to mapOf("type" to "string"),
                "taskId" to mapOf("type" to "string"),
                "title" to mapOf("type" to "string"),
                "prompt" to mapOf("type" to "string"),
                "message" to mapOf("type" to "string"),
                "frequency" to mapOf("type" to "string"),
                "scheduleTime" to mapOf("type" to "string"),
                "scheduledAt" to mapOf("type" to "string"),
                "scheduledAtMs" to mapOf("type" to "integer"),
                "delayMinutes" to mapOf("type" to "integer"),
                "requiresApproval" to mapOf("type" to "boolean"),
                "replyChannel" to mapOf("type" to "string"),
                "replyTarget" to mapOf("type" to "string")
            )
            "parallel_tasks" -> mapOf(
                "action" to mapOf("type" to "string"),
                "batchId" to mapOf("type" to "string"),
                "goal" to mapOf("type" to "string"),
                "title" to mapOf("type" to "string"),
                "aggregationPrompt" to mapOf("type" to "string"),
                "tasks" to mapOf(
                    "type" to "array",
                    "items" to mapOf(
                        "type" to "object",
                        "properties" to mapOf(
                            "title" to mapOf("type" to "string"),
                            "prompt" to mapOf("type" to "string"),
                            "intent" to mapOf("type" to "string"),
                            "executionTarget" to mapOf("type" to "string"),
                            "requiresApproval" to mapOf("type" to "boolean"),
                            "executionMode" to mapOf("type" to "string"),
                            "steps" to mapOf("type" to "array")
                        ),
                        "required" to listOf("title", "prompt")
                    )
                ),
                "replyChannel" to mapOf("type" to "string"),
                "replyTarget" to mapOf("type" to "string")
            )
            "http_client" -> mapOf(
                "action" to mapOf("type" to "string"),
                "method" to mapOf("type" to "string"),
                "url" to mapOf("type" to "string"),
                "headers" to mapOf("type" to "object"),
                "queryParams" to mapOf("type" to "object"),
                "body" to mapOf("type" to "object"),
                "contentType" to mapOf("type" to "string"),
                "timeoutSeconds" to mapOf("type" to "integer")
            )
            "data_analyzer" -> mapOf(
                "action" to mapOf("type" to "string"),
                "filePath" to mapOf("type" to "string"),
                "content" to mapOf("type" to "string"),
                "format" to mapOf("type" to "string"),
                "filters" to mapOf("type" to "array"),
                "columns" to mapOf("type" to "array"),
                "sortBy" to mapOf("type" to "string"),
                "sortOrder" to mapOf("type" to "string"),
                "limit" to mapOf("type" to "integer"),
                "groupBy" to mapOf("type" to "string"),
                "metrics" to mapOf("type" to "array"),
                "filename" to mapOf("type" to "string"),
                "outputFormat" to mapOf("type" to "string")
            )
            "tool_connector" -> mapOf(
                "action" to mapOf("type" to "string"),
                "name" to mapOf("type" to "string"),
                "serverName" to mapOf("type" to "string"),
                "description" to mapOf("type" to "string"),
                "method" to mapOf("type" to "string"),
                "urlTemplate" to mapOf("type" to "string"),
                "endpointUrl" to mapOf("type" to "string"),
                "headers" to mapOf("type" to "object"),
                "bodyTemplate" to mapOf("type" to "string"),
                "parameters" to mapOf("type" to "object"),
                "toolPrefix" to mapOf("type" to "string")
            )
            "get_tools_for" -> mapOf(
                "task" to mapOf("type" to "string", "description" to "Short description of the capability or task you need a tool for (e.g. 'generate image', 'analyze csv')"),
                "category" to mapOf("type" to "string"),
                "limit" to mapOf("type" to "integer")
            )
            "multimodal_specialist" -> mapOf(
                "action" to mapOf("type" to "string"),
                "capability" to mapOf("type" to "string"),
                "prompt" to mapOf("type" to "string"),
                "filePath" to mapOf("type" to "string"),
                "url" to mapOf("type" to "string"),
                "mimeType" to mapOf("type" to "string"),
                "provider" to mapOf("type" to "string")
            )
            else -> mapOf(
                "action" to mapOf("type" to "string"),
                "key" to mapOf("type" to "string"),
                "domain" to mapOf("type" to "string"),
                "username" to mapOf("type" to "string"),
                "value" to mapOf("type" to "string"),
                "category" to mapOf("type" to "string")
            )
        }
        val requiredFields = when (toolName) {
            "get_tools_for" -> listOf("task")
            else -> listOf("action")
        }
        return mapOf(
            "type" to "object",
            "properties" to props,
            "required" to requiredFields
        )
    }
}
