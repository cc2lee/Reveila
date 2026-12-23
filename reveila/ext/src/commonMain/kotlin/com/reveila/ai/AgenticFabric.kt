package com.reveila.ai

import com.reveila.error.ExceptionCollection
import com.reveila.error.ExecutionTimeoutException
import com.reveila.error.SecurityException
import com.reveila.system.concurrency.TimeoutExecutor
import com.reveila.safety.CommandChainAudit
import com.reveila.safety.FlightRecorder
import com.reveila.safety.GovernancePolicy
import com.reveila.safety.InvocationResult
import com.reveila.safety.ManagedInvocation
import com.reveila.safety.MetadataRegistry
import com.reveila.safety.SecretManager
import com.reveila.safety.SecurityPerimeter
import com.reveila.safety.TraceContextHolder
import com.reveila.safety.TraceContextSnapshot
import com.reveila.service.DataService
import com.reveila.system.Constants
import com.reveila.system.Plugin
import com.reveila.system.RolePrincipal
import com.reveila.system.Subject
import com.reveila.system.SystemComponent
import com.reveila.system.UserPrincipal
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.tools.ToolActivityHub
import com.reveila.tools.download.ResumableDownloadManager
import com.reveila.util.Uuid
import com.reveila.util.json.JsonUtil
import kotlin.jvm.JvmOverloads

/**
 * Agentic AI Runtime Fabric.
 * Implements a cross-platform, sovereign agentic execution engine featuring:
 * 1. Robust multi-turn AI reasoning, tool execution, feedback, and sliding context loop.
 * 2. Real-time guardrail monitoring (prompt inspection, output DLP, Dual-Model consensus).
 * 3. Neutral data access layer integration via DataService / Repository.
 * 4. Multi-agent delegation (Manager-Worker) with global immutable trace lineage.
 */
open class AgenticFabric : SystemComponent() {

    companion object {
        const val COMPONENT_NAME: String = "AgenticFabric"
        const val GOVERNANCE_CONFIRM_PREFIX: String = "[[AEGIN_GOVERNANCE_CONFIRMED]]"
        const val ERROR_CODE_TIMEOUT: String = "AI_LOOP_TIMEOUT"
        const val ERROR_CODE_CONNECTIVITY: String = "CONNECTIVITY_ERROR"
        const val ERROR_CODE_LLM_FAILURE: String = "LLM_FAILURE"

        private const val STATUS = "status"
        private const val REASONING = "reasoning"
        private const val RESULT = "result"
        private const val CONFIDENCE_SCORE = "confidence-score"
        private const val TOOL_CALL = "tool-call"
    }

    private var bridge: ManagedInvocation? = null
    internal var sessionManager: AgentSessionManager? = null
    private var orchestrationService: OrchestrationService? = null
    private var metadataRegistry: MetadataRegistry? = null
    private var llmFactory: LlmProviderFactory? = null
    private var toolProvider: DynamicToolProvider? = null
    private var intentValidator: AiIntentValidator? = null
    private var flightRecorder: FlightRecorder? = null
    private var dataService: DataService? = null
    private var secretManager: SecretManager? = null
    private var instructionStore: AgentInstructionStore? = null
    private var multimodalOrchestrator: MultimodalOrchestrator? = null
    private var toolCoordinator: ReveilaToolCoordinator? = null
    private var governancePolicy: GovernancePolicy = GovernancePolicy.defaultPolicy()

    var aiLoopLimit: Int = 5
    var aiLoopTurnTimeoutMs: Long = 60_000L
    var aiLoopTotalTimeoutMs: Long = 180_000L
    private var showReasoning: Boolean = false

    open fun reloadGovernancePolicy() {
        val fs = PlatformFileSystem()
        val home = context?.properties?.getProperty("system.home") ?: "system-home/standard"
        val policyPath = fs.resolve(fs.resolve(home, "configs"), "governance-policy.json")
        this.governancePolicy = if (fs.exists(policyPath)) {
            GovernancePolicy.load(fs, policyPath)
        } else {
            GovernancePolicy.defaultPolicy()
        }
        this.intentValidator?.reloadPolicy()
    }

    @Throws(Exception::class)
    override fun onStart() {
        showReasoning = context?.properties?.getProperty("ai.show.reasoning", "false")?.equals("true", ignoreCase = true) == true
        context?.properties?.getProperty("ai.loop.turn.timeout.ms")?.toLongOrNull()?.takeIf { it > 0L }?.let {
            aiLoopTurnTimeoutMs = it
        }
        context?.properties?.getProperty("ai.loop.total.timeout.ms")?.toLongOrNull()?.takeIf { it > 0L }?.let {
            aiLoopTotalTimeoutMs = it
        }

        fun <T> resolveRequired(name: String): T {
            val p = context?.getProxy(name) ?: throw IllegalStateException("$name not found.")
            val target = p.getInstance()
            @Suppress("UNCHECKED_CAST")
            return (target as? T) ?: throw IllegalStateException("$name could not be cast.")
        }

        this.bridge = resolveRequired("ManagedInvocation")
        this.sessionManager = resolveRequired("AgentSessionManager")
        this.orchestrationService = resolveRequired("OrchestrationService")
        this.metadataRegistry = resolveRequired("MetadataRegistry")
        this.llmFactory = resolveRequired("LlmProviderFactory")

        try {
            val p = context?.getProxy("DynamicToolProvider")
            if (p != null) {
                this.toolProvider = p.getInstance() as? DynamicToolProvider
            }
        } catch (e: Exception) {
            // Optional
        }

        try {
            val ivProxy = context?.getProxy("IntentValidator")
            this.intentValidator = (ivProxy?.getInstance() as? AiIntentValidator) ?: ivProxy as? AiIntentValidator
        } catch (e: Exception) {
            // Optional
        }

        try {
            val frProxy = context?.getProxy("FlightRecorder")
            this.flightRecorder = (frProxy?.getInstance() as? FlightRecorder) ?: frProxy as? FlightRecorder
        } catch (e: Exception) {
            // Optional
        }

        try {
            val dsProxy = context?.getProxy("DataService")
            this.dataService = (dsProxy?.getInstance() as? DataService) ?: dsProxy as? DataService
        } catch (e: Exception) {
            // Optional
        }

        try {
            val smProxy = context?.getProxy("SecretManager")
            this.secretManager = (smProxy?.getInstance() as? SecretManager) ?: smProxy as? SecretManager
        } catch (e: Exception) {
            // Optional
        }

        try {
            val isProxy = context?.getProxy(AgentInstructionStore.COMPONENT_NAME)
            this.instructionStore = (isProxy?.getInstance() as? AgentInstructionStore) ?: isProxy as? AgentInstructionStore
        } catch (e: Exception) {
            // Optional
        }

        // Load Governance Policy from governance-policy.json
        reloadGovernancePolicy()

        val home = context?.properties?.getProperty("system.home") ?: "system-home/standard"
        if (this.instructionStore == null) {
            this.instructionStore = AgentInstructionStore(
                configuredDataService = dataService,
                configuredSystemHome = home
            ).also { it.loadBootstrapConfigFile() }
        }
        val coordinator = ReveilaToolCoordinator(
            systemHome = home,
            secretManagerProvider = {
                secretManager ?: try {
                    val p = context?.getProxy("SecretManager")
                    ((p?.getInstance() as? SecretManager) ?: p as? SecretManager)?.also { secretManager = it }
                } catch (_: Exception) {
                    null
                }
            },
            downloadManagerProvider = {
                try {
                    val p = context?.getProxy("ResumableDownloadManager")
                    (p?.getInstance() as? ResumableDownloadManager) ?: p as? ResumableDownloadManager
                } catch (_: Exception) {
                    null
                }
            },
            knowledgeVaultProvider = {
                try {
                    val p = context?.getProxy("KnowledgeVault")
                    (p?.getInstance() as? KnowledgeVault) ?: p as? KnowledgeVault
                } catch (_: Exception) {
                    null
                }
            },
            instructionStoreProvider = { getInstructionStore() },
            autonomousAgentProvider = {
                try {
                    val p = context?.getProxy("AutonomousAgent")
                    (p?.getInstance() as? AutonomousAgent) ?: p as? AutonomousAgent
                } catch (_: Exception) {
                    null
                }
            },
            multimodalOrchestratorProvider = { getMultimodalOrchestrator() },
            pluginForgeProvider = {
                try {
                    val p = context?.getProxy("PluginForgeService")
                    (p?.getInstance() as? com.reveila.ai.forge.PluginForgeService)
                        ?: p as? com.reveila.ai.forge.PluginForgeService
                } catch (_: Exception) {
                    null
                }
            },
            selfHealingProvider = {
                try {
                    val p = context?.getProxy("SelfHealingService")
                    (p?.getInstance() as? com.reveila.ai.heal.SelfHealingService)
                        ?: p as? com.reveila.ai.heal.SelfHealingService
                } catch (_: Exception) {
                    null
                }
            },
            metadataRegistryProvider = { metadataRegistry },
            dynamicToolProvider = { toolProvider },
            selfImproveEnabledProvider = {
                com.reveila.ai.forge.PluginForgePolicy.fromProperties(context?.properties).enabled
            },
            discoveryDefaultLimitProvider = {
                context?.properties?.getProperty(Constants.AI_TOOLS_DISCOVERY_DEFAULT_LIMIT, "5")
                    ?.toIntOrNull()?.coerceIn(1, 15) ?: 5
            },
            tenantIdProvider = { resolveTenantId() },
            auditLogger = { action, details -> recordAuditLog(action, details) },
            governancePolicyProvider = { governancePolicy },
            initialAiDocsRoot = context?.properties?.getProperty(Constants.AI_GENERATED_DOCS_DIR)
        )
        coordinator.loadPersistedDynamicTools()
        coordinator.registerManifests(metadataRegistry)
        this.toolCoordinator = coordinator

        logger.info("AgenticFabric started with policy [${governancePolicy.policyName}] (aiLoopLimit=$aiLoopLimit, tools=5).")
    }

    open fun getToolCoordinator(): ReveilaToolCoordinator? = toolCoordinator

    open fun getAiDocsRoot(): String {
        val coord = toolCoordinator
        if (coord != null) return coord.getAiDocsRoot()
        val home = context?.properties?.getProperty("system.home") ?: "system-home/standard"
        val configured = context?.properties?.getProperty(Constants.AI_GENERATED_DOCS_DIR)?.trim().orEmpty()
        return configured.ifBlank { PlatformFileSystem().resolve(home, Constants.DEFAULT_AI_GENERATED_DOCS_DIR_NAME) }
    }

    open fun setAiDocsRoot(path: String): String {
        return toolCoordinator?.setAiDocsRoot(path) ?: path.trim()
    }

    open fun setActiveVaultRoot(path: String): String {
        return toolCoordinator?.setActiveVaultRoot(path) ?: path.trim()
    }

    open fun getMultimodalOrchestrator(): MultimodalOrchestrator {
        val existing = multimodalOrchestrator
        if (existing != null) return existing
        return MultimodalOrchestrator(
            llmFactoryProvider = { llmFactory },
            auditLogger = { action, details -> recordAuditLog(action, details) }
        ).also { multimodalOrchestrator = it }
    }

    open fun getMultimodalSpecialistsJson(): String {
        return JsonUtil.toJsonString(
            mapOf("specialists" to getMultimodalOrchestrator().describeConfiguredSpecialists())
        )
    }

    open fun transcribeAudioFileJson(filePath: String): String {
        val cleanPath = filePath.trim()
        if (cleanPath.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Audio file path is required."))
        }
        val mime = when {
            cleanPath.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
            cleanPath.endsWith(".mp3", ignoreCase = true) -> "audio/mpeg"
            cleanPath.endsWith(".ogg", ignoreCase = true) -> "audio/ogg"
            else -> "audio/wav"
        }
        val attachment = MediaAttachment(
            modality = MediaModality.AUDIO,
            mimeType = mime,
            filePath = cleanPath,
            fileName = cleanPath.replace('\\', '/').substringAfterLast('/')
        )
        val res = getMultimodalOrchestrator().invokeSpecialist(
            capability = ModelCapability.AUDIO_INPUT,
            prompt = "Transcribe this spoken message verbatim with proper capitalization and punctuation. Return only the transcript.",
            attachments = listOf(attachment)
        )
        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to res.ok,
                "provider" to res.providerName,
                "transcript" to res.textOutput.trim(),
                "error" to (res.error ?: "")
            )
        )
    }

    /**
     * Multimodal "Conductor + Specialists" entry point for prompts with attached photos, audio,
     * video, or documents. Automatically delegates unsupported modalities to configured Specialist
     * LLMs and lets the main Worker LLM synthesize the final response.
     */
    @kotlin.jvm.JvmOverloads
    open fun askAgentWithAttachments(
        userIntent: String,
        attachments: List<MediaAttachment>,
        spaceId: String = AgentSession.DEFAULT_SPACE_ID,
        spaceName: String? = null,
        sessionId: String? = null,
        systemPrompt: String? = null,
        assistantMode: String? = null
    ): Map<String, Any?> {
        val normalizedSpaceId = AgentSession.normalizeSpaceId(spaceId)
        val resolvedSpaceName = AgentSession.displayNameForSpace(normalizedSpaceId, spaceName ?: spaceId)
        val session = orchestrationService?.getOrCreateSpaceSession(
            spaceId = normalizedSpaceId,
            spaceName = resolvedSpaceName,
            preferredSessionId = sessionId
        )

        val primaryWorker = assistantMode?.trim()?.takeIf { it.isNotEmpty() && !it.equals("Auto", ignoreCase = true) }
            ?.let { llmFactory?.getProvider(it) }
            ?: llmFactory?.getActiveProvider()

        val prep = getMultimodalOrchestrator().preprocessAttachments(
            userPrompt = userIntent,
            attachments = attachments,
            primaryWorker = primaryWorker
        )

        if (session != null && prep.passthroughAttachments.isNotEmpty()) {
            session.put("_pending_attachments", prep.passthroughAttachments)
        }

        val response = askAgentInSpace(
            userIntent = prep.enrichedPrompt,
            spaceId = normalizedSpaceId,
            spaceName = resolvedSpaceName,
            sessionId = session?.sessionId ?: sessionId,
            systemPrompt = systemPrompt,
            assistantMode = assistantMode
        ).toMutableMap()

        session?.put("_pending_attachments", null)

        if (prep.specialistResults.isNotEmpty()) {
            response["specialistSteps"] = prep.specialistResults.map { step ->
                linkedMapOf(
                    "capability" to step.capability.name,
                    "provider" to step.providerName,
                    "ok" to step.ok
                )
            }
        }
        return response
    }

    open fun getInstructionStore(): AgentInstructionStore {
        val existing = instructionStore
        if (existing != null) return existing
        val home = context?.properties?.getProperty("system.home") ?: "system-home/standard"
        return AgentInstructionStore(
            configuredDataService = dataService,
            configuredSystemHome = home
        ).also {
            it.loadBootstrapConfigFile()
            instructionStore = it
        }
    }

    private fun resolveTenantId(session: AgentSession? = null, explicitTenantId: String? = null): String {
        val candidate = explicitTenantId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.get("_tenant_id")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: context?.properties?.getProperty("reveila.tenant.id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: AgentInstruction.DEFAULT_TENANT_ID
        return AgentInstruction.normalizeTenantId(candidate)
    }

    private fun isRealUserId(raw: String?): Boolean {
        val norm = raw?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return false
        return norm !in setOf("system", "ui-client", "autonomous-agent", "local-agent", "anonymous", "local-user")
    }

    private fun resolveUserId(session: AgentSession? = null, explicitUserId: String? = null): String {
        val candidate = explicitUserId?.takeIf { isRealUserId(it) }
            ?: session?.get("_user_id")?.toString()?.takeIf { isRealUserId(it) }
            ?: TraceContextHolder.getContext()?.actorId?.takeIf { isRealUserId(it) }
            ?: context?.properties?.getProperty("reveila.user.id")?.takeIf { isRealUserId(it) }
            ?: AgentInstruction.DEFAULT_USER_ID
        return AgentInstruction.normalizeUserId(candidate)
    }

    private fun isMobileHost(): Boolean {
        val osName = PlatformSystem.getOsInfo().name.lowercase()
        val vmName = PlatformSystem.getProperty("java.vm.name")?.lowercase().orEmpty()
        val runtimeName = PlatformSystem.getProperty("java.runtime.name")?.lowercase().orEmpty()
        return osName.contains("android") ||
            osName.contains("ios") ||
            vmName.contains("dalvik") ||
            runtimeName.contains("android")
    }

    private fun resolvePlatformResponseStyleConstraint(
        isOnDevice: Boolean,
        isSmallLocal: Boolean
    ): String {
        return when {
            isMobileHost() && (isOnDevice || isSmallLocal) ->
                "Response Style (Mobile • Concise Summary First): Always lead with a brief, scannable summary (~60-120 words or 2-4 short bullets) answering the core question directly. Do not dump long tables, raw metadata, or multi-section reports unless the user explicitly asks for a full breakdown; if more detail is available, end with one short line offering to expand."
            isMobileHost() ->
                "Response Style (Mobile • Concise Summary First): Always lead with a concise, scannable summary (~80-150 words or 3-5 short bullets) that fits comfortably on one phone screen. Avoid exhaustive tables, raw page dumps, or secondary trivia unless the user explicitly asks to dive deeper; when richer details exist, end with a brief offer to expand."
            else ->
                "Response Style (Progressive Disclosure): Always lead with a concise, direct summary first. Keep everyday questions brief (2-4 sentences or compact bullets), and avoid dumping exhaustive tables or multi-section reports unless the user explicitly asks for a deep dive; offer to expand when substantial additional detail is available."
        }
    }

    private fun buildEffectiveConstraints(
        baseConstraint: String?,
        session: AgentSession?,
        isSmallLocal: Boolean = false,
        isOnDevice: Boolean = isSmallLocal
    ): String? {
        val tenantId = resolveTenantId(session)
        val userId = resolveUserId(session)
        val charBudget = if (isSmallLocal) 1200 else AgentInstructionStore.DEFAULT_PROMPT_CHAR_BUDGET
        val standing = getInstructionStore().renderForPrompt(
            tenantId = tenantId,
            userId = userId,
            spaceId = session?.spaceId,
            maxChars = charBudget
        )
        val platformStyle = resolvePlatformResponseStyleConstraint(
            isOnDevice = isOnDevice,
            isSmallLocal = isSmallLocal
        )
        val forgeHint = resolvePluginForgeHint()
        val healHint = resolveSelfHealHint()
        val parallelTasksHint = resolveParallelTasksHint()
        val capabilityGapHint = resolveCapabilityGapHint()
        val installedSkillGuidance = runCatching {
            val p = context?.getProxy(com.reveila.skills.SkillRegistryService.COMPONENT_NAME)
            val svc = (p?.getInstance() as? com.reveila.skills.SkillRegistryService)
                ?: p as? com.reveila.skills.SkillRegistryService
            svc?.collectActiveSkillGuidance()?.takeIf { it.isNotBlank() }
        }.getOrNull()
        val parts = listOfNotNull(
            baseConstraint?.trim()?.takeIf { it.isNotEmpty() },
            platformStyle,
            forgeHint,
            healHint,
            parallelTasksHint,
            capabilityGapHint,
            installedSkillGuidance,
            standing?.trim()?.takeIf { it.isNotEmpty() }
        )
        return if (parts.isEmpty()) null else parts.joinToString("\n\n")
    }

    private fun resolveCapabilityGapHint(): String {
        return "Capability-Gap & Self-Extension Protocol: " +
            "(1) First check existing tools via get_tools_for(task=...) or solve with generic primitives " +
            "(virtual_browser, http_client for REST/GraphQL APIs with SEC:<key> secret refs, data_analyzer for CSV/TSV/JSON tables, " +
            "parallel_tasks for concurrent background work, multimodal_specialist, manage_tasks, terminal). " +
            "(2) If a specialized tool is still missing, use virtual_browser to research the API documentation, how-to, or available MCP server. " +
            "(3) Then recommend or create the specialized tool using the lightest path: " +
            "tool_connector(action='register_http_tool' or 'connect_mcp_server') for zero-compile REST/MCP tools across Mobile/Desktop/Server, " +
            "manage_tasks(executionMode='DECLARATIVE' or 'HYBRID') for deterministic pipelines, " +
            "or plugin_forge(action='howto' -> 'forge') only when custom compiled Java logic is required."
    }

    private fun resolveParallelTasksHint(): String {
        return "Parallel Background Processing: when a user prompt involves multiple independent or long-running tasks " +
            "(such as generating an image while analyzing a spreadsheet, or researching multiple topics simultaneously), " +
            "call parallel_tasks(action='dispatch', goal=..., tasks=[{title, prompt}, ...], aggregationPrompt=...) " +
            "to run them concurrently as background Reveila tasks. Immediately reply to the user confirming what is " +
            "running in parallel so they are not kept waiting; the system will automatically aggregate all results " +
            "and deliver the composed final answer back to chat when complete."
    }

    private fun resolveSelfHealHint(): String? {
        val policy = com.reveila.ai.heal.SelfHealPolicy.fromProperties(context?.properties)
        if (!policy.enabled) return null
        return "Self-Healing Runtime is enabled (mode=${policy.mode.name}): you can call self_heal(action='list_incidents') to inspect failing plugins or declarative tasks and propose verified patches via propose_plugin_patch or propose_task_patch."
    }

    private fun resolvePluginForgeHint(): String? {
        val props = context?.properties
        val policy = com.reveila.ai.forge.PluginForgePolicy.fromProperties(props)
        if (!policy.enabled) return null
        if (!com.reveila.ai.forge.PlatformPluginCompiler.isCompilationSupported()) {
            val standalone = props?.getProperty(Constants.STANDALONE_MODE, "true")
                ?.equals("true", ignoreCase = true) ?: true
            val leaderUrl = props?.getProperty(Constants.CLUSTER_LEADER_URL)?.trim().orEmpty()
            if (standalone || leaderUrl.isEmpty()) return null
        }
        val preferenceRule =
            "Prefer manage_tasks(executionMode='DECLARATIVE' or 'HYBRID', steps=[...]) for scheduled workflows, API/JSON/CSV/regex/math/threshold pipelines, or chaining existing tools. " +
                "Use plugin_forge (compiled Java) only when a reusable custom capability exceeds declarative step ops."
        return if (policy.autonomousNeedEnabled && policy.mode != com.reveila.ai.forge.PluginForgeMode.PROMPT_ONLY) {
            "Self-Improving Plugin Forge is enabled: $preferenceRule Call plugin_forge(action='howto') then plugin_forge(action='forge') to build and hot-load new Java plugins when requested by the user or when no existing tool can solve a task."
        } else {
            "Self-Improving Plugin Forge is enabled: $preferenceRule When the user asks to create a new Java plugin/capability, call plugin_forge(action='howto') first to get the coding contract, then plugin_forge(action='forge')."
        }
    }

    /**
     * Two-tier lazy tool filtering: when `ai.tools.lazy.discovery.enabled=true`, sends only the
     * pinned core tools + `get_tools_for` + tools dynamically hydrated into the current session
     * (plus `plugin_forge` if self-improvement is enabled).
     */
    internal fun applyTwoTierToolFiltering(
        candidateTools: List<LlmTool>,
        session: AgentSession?
    ): List<LlmTool> {
        val props = context?.properties
        val lazyEnabled = props?.getProperty(Constants.AI_TOOLS_LAZY_DISCOVERY_ENABLED, "false")
            .equals("true", ignoreCase = true)
        if (!lazyEnabled) return candidateTools

        val pinnedRaw = props?.getProperty(Constants.AI_TOOLS_CORE_PINNED, Constants.DEFAULT_CORE_PINNED_TOOLS)
            ?: Constants.DEFAULT_CORE_PINNED_TOOLS
        val combinedPinned = "$pinnedRaw,${Constants.DEFAULT_CORE_PINNED_TOOLS}"
        val allowedNames = combinedPinned.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { name -> toolCoordinator?.normalizeToolName(name) ?: name }
            .toMutableSet()

        allowedNames.add(com.reveila.tools.discovery.ToolDiscoveryTool.TOOL_NAME)
        if (com.reveila.ai.forge.PluginForgePolicy.fromProperties(props).enabled) {
            allowedNames.add("plugin_forge")
        }
        if (com.reveila.ai.heal.SelfHealPolicy.fromProperties(props).enabled) {
            allowedNames.add("self_heal")
        }
        val sessionId = session?.sessionId
        if (!sessionId.isNullOrBlank()) {
            allowedNames.addAll(toolCoordinator?.getHydratedToolsForSession(sessionId).orEmpty())
        }

        return candidateTools.filter { tool ->
            val name = tool.name ?: return@filter false
            name in allowedNames
        }
    }

    @kotlin.jvm.JvmOverloads
    open fun listStandingInstructions(
        spaceId: String? = null,
        tenantId: String? = null,
        userId: String? = null,
        includeDisabled: Boolean = false
    ): List<Map<String, Any?>> {
        return getInstructionStore().listInstructions(
            tenantId = resolveTenantId(explicitTenantId = tenantId),
            userId = resolveUserId(explicitUserId = userId),
            spaceId = spaceId,
            includeDisabled = includeDisabled
        ).map { it.toMap() }
    }

    @kotlin.jvm.JvmOverloads
    open fun saveStandingInstruction(
        text: String,
        scope: String = "USER_GLOBAL",
        spaceId: String? = null,
        category: String? = null,
        blockedPatterns: List<String> = emptyList(),
        priority: Int = 100,
        locked: Boolean = false,
        tenantId: String? = null,
        userId: String? = null,
        deviceId: String? = null
    ): Map<String, Any?> {
        val saved = getInstructionStore().addInstruction(
            text = text,
            tenantId = resolveTenantId(explicitTenantId = tenantId),
            userId = resolveUserId(explicitUserId = userId),
            scope = InstructionScope.fromRawOrDefault(scope),
            spaceId = spaceId,
            category = category?.takeIf { it.isNotBlank() }?.let { InstructionCategory.fromRawOrDefault(it) },
            blockedPatterns = blockedPatterns,
            priority = priority,
            locked = locked,
            deviceId = deviceId
        )
        recordAuditLog("STANDING_INSTRUCTION_SAVED", "id=${saved.id} tenant=${saved.tenantId} user=${saved.userId} scope=${saved.scope}")
        return saved.toMap()
    }

    @kotlin.jvm.JvmOverloads
    open fun removeStandingInstruction(
        id: String,
        tenantId: String? = null,
        userId: String? = null,
        isTenantAdmin: Boolean = false,
        deviceId: String? = null
    ): Boolean {
        val removed = getInstructionStore().removeInstruction(
            id = id,
            tenantId = resolveTenantId(explicitTenantId = tenantId),
            userId = resolveUserId(explicitUserId = userId),
            isTenantAdmin = isTenantAdmin,
            deviceId = deviceId
        )
        if (removed) {
            recordAuditLog("STANDING_INSTRUCTION_REMOVED", "id=$id")
        }
        return removed
    }

    open fun askAgent(userIntent: String, sessionId: String?, systemPrompt: String?): Map<String, Any?> {
        return askAgentWithMode(userIntent, sessionId, systemPrompt, assistantMode = null)
    }

    open fun askAgentWithMode(
        userIntent: String,
        sessionId: String?,
        systemPrompt: String?,
        assistantMode: String?
    ): Map<String, Any?> {
        var actualSessionId = sessionId
        if (actualSessionId.isNullOrBlank()) {
            actualSessionId = Uuid.randomUuid()
        }

        var session = orchestrationService?.getSession(actualSessionId)
        if (session == null) {
            session = orchestrationService?.createSession(actualSessionId, actualSessionId)
            if (!systemPrompt.isNullOrBlank()) {
                session?.addMessage(
                    ReveilaMessage.system(
                        "Context carried over from previous session: $systemPrompt",
                        spaceId = session.spaceId
                    )
                )
            }
        }

        val principal = RolePrincipal("ui-client")
        val subject = Subject()
        subject.principals.add(principal)

        val modeOverride = assistantMode?.trim()?.takeIf { it.isNotEmpty() }
        val mayUseLocalModel = modeOverride == null ||
            modeOverride.equals("Auto", ignoreCase = true) ||
            modeOverride.equals("On-Device Model", ignoreCase = true)
        val jsonResponse = if (session != null) {
            if (mayUseLocalModel) {
                LocalInferencePriorityGate.withInteractive {
                    processIntent(session, subject, userIntent, preferredProviderName = modeOverride)
                }
            } else {
                processIntent(session, subject, userIntent, preferredProviderName = modeOverride)
            }
        } else {
            buildErrorResponse("OrchestrationService is not available")
        }
        val interpretation = interpretAiResponse(jsonResponse)
        val uiResponse = mutableMapOf<String, Any?>()
        val govConfirmReq = jsonResponse["governanceConfirmationRequired"] == true
        uiResponse["answer"] = if (govConfirmReq) {
            jsonResponse[RESULT]?.toString()?.takeIf { it.isNotBlank() } ?: interpretation
        } else {
            interpretation
        }
        uiResponse["status"] = jsonResponse[STATUS] ?: Constants.AI_STATUS_COMPLETED
        if (jsonResponse["retryable"] == true) {
            uiResponse["retryable"] = true
        }
        val errCode = jsonResponse["errorCode"]?.toString()
        if (!errCode.isNullOrBlank()) {
            uiResponse["errorCode"] = errCode
        }
        if (jsonResponse["toolAttachment"] != null) {
            uiResponse["toolAttachment"] = jsonResponse["toolAttachment"]
        }
        if (govConfirmReq) {
            uiResponse["governanceConfirmationRequired"] = true
            uiResponse["governanceReason"] = jsonResponse["governanceReason"]?.toString().orEmpty()
            uiResponse["matchedKeywords"] = jsonResponse["matchedKeywords"] ?: emptyList<String>()
        }
        uiResponse["waitingForUser"] = (jsonResponse[STATUS]?.toString()?.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true) == true) ||
            ToolActivityHub.getSnapshot().waitingForUserInput
        uiResponse["sessionId"] = session?.sessionId ?: actualSessionId
        uiResponse["spaceId"] = session?.spaceId ?: AgentSession.DEFAULT_SPACE_ID
        uiResponse["spaceName"] = session?.spaceName ?: AgentSession.DEFAULT_SPACE_NAME

        if (isDebug) {
            logger.info("Final response to UI client: $uiResponse")
        }

        return uiResponse
    }

    /**
     * Prepares a multi-turn session, injects KnowledgeVault RAG context, and formats the chat prompt
     * for in-process native streaming while preserving session continuity.
     */
    open fun prepareStreamingTurn(
        userIntent: String,
        sessionId: String?,
        systemPrompt: String?
    ): Map<String, String> {
        return prepareStreamingTurnWithMode(userIntent, sessionId, systemPrompt, assistantMode = null)
    }

    open fun prepareStreamingTurnWithMode(
        userIntent: String,
        sessionId: String?,
        systemPrompt: String?,
        assistantMode: String?
    ): Map<String, String> {
        val hasConfirmPrefix = userIntent.startsWith(GOVERNANCE_CONFIRM_PREFIX)
        val cleanIntent = if (hasConfirmPrefix) {
            userIntent.removePrefix(GOVERNANCE_CONFIRM_PREFIX).trimStart()
        } else {
            userIntent
        }
        val isEnterpriseEdition = context?.properties?.getProperty("app.edition")
            ?.trim()?.equals("enterprise", ignoreCase = true) == true
        val allowGovernanceConfirm = !isEnterpriseEdition &&
            context?.properties?.getProperty("ai.governance.action")?.trim().equals("CONFIRM", ignoreCase = true)
        val promptEval = intentValidator?.evaluatePrompt(cleanIntent) ?: governancePolicy.evaluatePrompt(cleanIntent)
        val needsGovernanceGate = promptEval.isBlocked || promptEval.requiresHitlApproval || promptEval.requiresDualModelAudit
        if (needsGovernanceGate && (!hasConfirmPrefix || !allowGovernanceConfirm)) {
            return mapOf(
                "routeToAgenticLoop" to "true",
                "taskCategory" to TaskRoutingCategory.LOCAL_DEVICE_ACTION.name,
                "sessionId" to (sessionId ?: Uuid.randomUuid())
            )
        }

        val actualSessionId = if (sessionId.isNullOrBlank()) Uuid.randomUuid() else sessionId
        val existingSession = orchestrationService?.getSession(actualSessionId)
        val routingPrompt = resolveRoutingPromptWithSessionContext(existingSession, cleanIntent)

        val systemHome = context?.properties?.getProperty("system.home")
        val effectiveMode = assistantMode?.trim()?.takeIf { it.isNotEmpty() }
            ?: llmFactory?.getConfiguredAssistantName()
            ?: "Auto"
        val isAutoRequested = effectiveMode.equals("Auto", ignoreCase = true)
        val assessment = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = routingPrompt,
            executionTarget = "auto",
            systemHome = systemHome,
            localProvider = if (isAutoRequested) llmFactory?.getProvider("On-Device Model") else null,
            allowLocalSlm = isAutoRequested
        )
        val govSel = llmFactory?.resolveGovernanceProviderForIntent(assessment.taskCategory)
        if (govSel != null && !govSel.isCapable) {
            return mapOf(
                "error" to "⚠️ ${govSel.errorMessage}",
                "sessionId" to actualSessionId
            )
        }
        val workerSel = when {
            isAutoRequested ->
                llmFactory?.resolveWorkerProviderForIntent(assessment.taskCategory, forceAuto = true)
            else ->
                llmFactory?.resolveExplicitProviderForIntent(effectiveMode, assessment.taskCategory)
        }
        if (workerSel != null && !workerSel.isCapable) {
            return mapOf(
                "error" to "⚠️ ${workerSel.errorMessage}",
                "sessionId" to actualSessionId
            )
        }
        if (workerSel != null && !workerSel.providerName.equals("On-Device Model", ignoreCase = true)) {
            // Auto mode or explicit Cloud selection routed to a Cloud LLM -> signal bridge to use askAgent instead of local GGUF stream
            return mapOf(
                "routeToCloud" to "true",
                "providerName" to workerSel.providerName,
                "taskCategory" to assessment.taskCategory,
                "sessionId" to actualSessionId
            )
        }
        val extraKeywords = metadataRegistry?.getLocalRoutingKeywords().orEmpty()
        if (toolCoordinator?.shouldRouteToAgenticLoop(routingPrompt, extraKeywords) == true) {
            return mapOf(
                "routeToAgenticLoop" to "true",
                "taskCategory" to assessment.taskCategory,
                "sessionId" to actualSessionId
            )
        }

        var session = existingSession
        if (session == null) {
            session = orchestrationService?.createSession(actualSessionId, actualSessionId)
            if (!systemPrompt.isNullOrBlank()) {
                session?.addMessage(
                    ReveilaMessage.system(
                        "Context carried over from previous session: $systemPrompt",
                        spaceId = session.spaceId
                    )
                )
            }
        }
        val rawWorker = unwrapProvider(workerSel?.provider ?: llmFactory?.getActiveProvider())
        if (session != null) {
            enforceSlidingWindow(session, preferredProviderName = workerSel?.provider?.getName())
        }

        val rawRagSnippets = searchKnowledgeVault(cleanIntent)
        val ragSnippets = resolveStreamingVaultContext(cleanIntent, rawRagSnippets)
        val activeSpaceName = session?.spaceName?.takeIf { it.isNotBlank() } ?: AgentSession.DEFAULT_SPACE_NAME
        val activeModel = (rawWorker as? BaseLlmProvider)?.model
            ?.takeIf { it.isNotBlank() }
            ?: context?.properties?.getProperty("ai.llm.model.name")?.takeIf { it.isNotBlank() }
            ?: LocalLlamaProvider.nativeDelegate?.getLoadedModelPath()
        val isSmallLocal = PromptTemplateRegistry.isSmallLocalModel(activeModel, systemHome)
        val aiMemorySnippets = searchAiMemoryContext(cleanIntent, isSmallLocal = isSmallLocal)

        val streamingConstraints = buildEffectiveConstraints(
            baseConstraint = null,
            session = session,
            isSmallLocal = isSmallLocal,
            isOnDevice = true
        )
        val rendered = Prompt.buildSystemPrompt(
            role = "Aegis (pronounced AY-jis; also responds to EE-jis), your AI assistant in the Aegin app (pronounced AY-jin), powered by Reveila (pronounced reh-VAY-la) in the '$activeSpaceName' Space. When introducing yourself, say \"I'm Aegis, your assistant in the Aegin app\", and clearly note that advanced capabilities (such as image generation, web browsing, document analysis, or automated tasks) are subject to the configured LLM and enabled tools. Never argue about pronunciation; if asked, state that Aegis is pronounced AY-jis, Aegin is AY-jin, and Reveila is reh-VAY-la",
            spaceName = activeSpaceName,
            tools = emptyList(),
            vaultContext = ragSnippets,
            aiMemoryContext = aiMemorySnippets,
            constraints = streamingConstraints,
            modelName = activeModel,
            systemHome = systemHome,
            mode = PromptMode.CONVERSATIONAL
        )
        val historyWindow = rendered.resolvedTemplate.maxHistoryMessages ?: 6

        val messages = mutableListOf<ReveilaMessage>()
        messages.add(ReveilaMessage.system(rendered.systemPrompt))
        if (session != null) {
            messages.addAll(buildSpaceContextMessages(session, maxHistoryMessages = historyWindow))
        }
        messages.add(ReveilaMessage.user(cleanIntent, spaceId = session?.spaceId))

        val (formattedPrompt, stopToken) = LocalLlamaProvider.formatMessages(messages, activeModel, systemHome)
        return mapOf(
            "sessionId" to (session?.sessionId ?: actualSessionId),
            "spaceId" to (session?.spaceId ?: AgentSession.DEFAULT_SPACE_ID),
            "spaceName" to activeSpaceName,
            "formattedPrompt" to formattedPrompt,
            "stopToken" to stopToken,
            "templateId" to rendered.resolvedTemplate.templateId
        )
    }

    @kotlin.jvm.JvmOverloads
    open fun resetSpaceContext(
        spaceId: String,
        spaceName: String? = null
    ): Boolean {
        val target = AgentSession.normalizeSpaceId(spaceId)
        val resetTs = orchestrationService?.resetSpaceContext(target, spaceName)
            ?: sessionManager?.resetSpaceContext(target, spaceName)
            ?: return false
        ToolActivityHub.clearTransientWindows()
        recordAuditLog(
            "CONTEXT_RESET",
            "User cleared AI context for space [$target] at $resetTs. Prior turns marked Do Not Include In Context (audit logs preserved)."
        )
        return true
    }

    @kotlin.jvm.JvmOverloads
    open fun askAgentInSpace(
        userIntent: String,
        spaceId: String,
        spaceName: String? = null,
        sessionId: String? = null,
        systemPrompt: String? = null,
        assistantMode: String? = null
    ): Map<String, Any?> {
        val normalizedSpaceId = AgentSession.normalizeSpaceId(spaceId)
        val resolvedSpaceName = AgentSession.displayNameForSpace(normalizedSpaceId, spaceName ?: spaceId)
        val session = orchestrationService?.getOrCreateSpaceSession(
            spaceId = normalizedSpaceId,
            spaceName = resolvedSpaceName,
            preferredSessionId = sessionId
        )
        if (session != null && !systemPrompt.isNullOrBlank() && session.summary.isBlank() && session.chatMemory.messages().isEmpty()) {
            session.updateSummary(systemPrompt)
        }
        val response = askAgentWithMode(
            userIntent,
            session?.sessionId ?: sessionId ?: AgentSession.sessionIdForSpace(normalizedSpaceId),
            systemPrompt,
            assistantMode
        ).toMutableMap()
        response["spaceId"] = normalizedSpaceId
        response["spaceName"] = resolvedSpaceName
        return response
    }

    @kotlin.jvm.JvmOverloads
    open fun prepareStreamingTurnInSpace(
        userIntent: String,
        spaceId: String,
        spaceName: String? = null,
        sessionId: String? = null,
        systemPrompt: String? = null,
        assistantMode: String? = null
    ): Map<String, Any?> {
        val normalizedSpaceId = AgentSession.normalizeSpaceId(spaceId)
        val resolvedSpaceName = AgentSession.displayNameForSpace(normalizedSpaceId, spaceName ?: spaceId)
        val session = orchestrationService?.getOrCreateSpaceSession(
            spaceId = normalizedSpaceId,
            spaceName = resolvedSpaceName,
            preferredSessionId = sessionId
        )
        if (session != null && !systemPrompt.isNullOrBlank() && session.summary.isBlank() && session.chatMemory.messages().isEmpty()) {
            session.updateSummary(systemPrompt)
        }
        return prepareStreamingTurnWithMode(
            userIntent,
            session?.sessionId ?: sessionId ?: AgentSession.sessionIdForSpace(normalizedSpaceId),
            systemPrompt,
            assistantMode
        )
    }

    /**
     * Commits a completed streaming turn into the session's chat memory and persists the session.
     */
    @kotlin.jvm.JvmOverloads
    open fun commitStreamingTurn(
        sessionId: String,
        userIntent: String,
        assistantAnswer: String,
        spaceId: String? = null,
        spaceName: String? = null
    ): Boolean {
        var session = orchestrationService?.getSession(sessionId)
        if (session == null && !spaceId.isNullOrBlank()) {
            session = orchestrationService?.getOrCreateSpaceSession(spaceId, spaceName, sessionId)
        }
        if (session == null) return false
        if (!spaceId.isNullOrBlank()) {
            session.assignSpace(spaceId, spaceName)
        }
        session.addMessage(ReveilaMessage.user(userIntent, spaceId = session.spaceId))
        session.addMessage(ReveilaMessage.assistant(assistantAnswer, spaceId = session.spaceId))
        enforceSlidingWindow(session)
        sessionManager?.saveSession(session.sessionId, session)
        return true
    }

    open fun interpretAiResponse(jsonResponse: Map<String, Any?>): String {
        var prettyAnswer = ""
        try {
            var status = jsonResponse[STATUS]?.toString() ?: ""
            var reasoning = jsonResponse[REASONING]?.toString() ?: ""
            var result = jsonResponse[RESULT]?.toString() ?: ""

            if (reasoning == "null") reasoning = ""
            if (result == "null") result = ""

            if (status.equals(Constants.AI_STATUS_COMPLETED, ignoreCase = true) ||
                status.equals(Constants.AI_STATUS_INSUFFICIENT_CONTEXT, ignoreCase = true)
            ) {
                if (showReasoning && reasoning.isNotBlank()) {
                    prettyAnswer = if (result.isNotBlank()) {
                        "$result\n\nReasoning: $reasoning"
                    } else {
                        reasoning
                    }
                } else if (result.isNotBlank()) {
                    prettyAnswer = result
                } else if (reasoning.isNotBlank()) {
                    prettyAnswer = reasoning
                } else {
                    throw IllegalStateException("AI indicated completion but did not provide reasoning or result.")
                }
            } else if (status.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true)) {
                prettyAnswer = "I need authorization to proceed."
                if (showReasoning && reasoning.isNotBlank()) {
                    prettyAnswer = "$prettyAnswer\n\nReasoning: $reasoning"
                }
            } else if (status.equals(Constants.AI_STATUS_FAILED, ignoreCase = true)) {
                if (reasoning.isNotBlank()) {
                    prettyAnswer = reasoning
                } else {
                    throw IllegalStateException("The AI indicated failure but did not provide reasoning.")
                }
            } else if (status.equals(Constants.AI_STATUS_TOOL_CALL, ignoreCase = true)) {
                prettyAnswer = "Performing background actions..."
                if (showReasoning && reasoning.isNotBlank()) {
                    prettyAnswer = "$prettyAnswer\n\nReasoning: $reasoning"
                }
            } else {
                throw IllegalStateException("Unexpected status from AI response: $status")
            }
        } catch (e: Exception) {
            val errMsg = if (e.message == null) "" else ": ${e.message}"
            prettyAnswer = "${e::class.simpleName ?: "Exception"}$errMsg\n\nOriginal AI response: $jsonResponse"
        }

        return stripInternalProtocolEnvelopes(stripRawBrowserSnapshot(prettyAnswer))
    }

    internal fun stripInternalProtocolEnvelopes(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed

        var fallbackResultFromEnvelope: String? = null

        fun extractMalformedEnvelopeResult(raw: String): String? {
            val clean = raw.trim()
            if (!clean.startsWith("{")) return null
            val hasStatusKey = Regex("\"status\"\\s*:\\s*\"(?:COMPLETED|TOOL[ _]CALL|ESCALATE|FAILED|INSUFFICIENT[ _]CONTEXT)\"", RegexOption.IGNORE_CASE)
                .containsMatchIn(clean)
            val hasMetaKey = Regex("\"(?:reasoning|confidence[-_]score|tool[_-]calls?)\"\\s*:", RegexOption.IGNORE_CASE)
                .containsMatchIn(clean)
            if (!hasStatusKey || !hasMetaKey) return null

            val resultStartMatch = Regex("\"result\"\\s*:\\s*\"", RegexOption.IGNORE_CASE).find(clean)
                ?: Regex("\"reasoning\"\\s*:\\s*\"", RegexOption.IGNORE_CASE).find(clean)
                ?: return null
            val contentStart = resultStartMatch.range.last + 1
            if (contentStart >= clean.length) return null

            val tail = clean.substring(contentStart)
            // Find the closing quote right before the next sibling protocol key, or the final closing `"}`
            val nextKeyRegex = Regex(
                "\"\\s*,\\s*\"(?:confidence[-_]score|reasoning|status|tool[_-]calls?|toolAttachment|sessionId|errorCode|retryable)\"\\s*:",
                RegexOption.IGNORE_CASE
            )
            val nextKeyMatch = nextKeyRegex.find(tail)
            val rawValue = when {
                nextKeyMatch != null -> tail.substring(0, nextKeyMatch.range.first)
                else -> {
                    val endObjMatch = Regex("\"\\s*\\}\\s*$").find(tail)
                    if (endObjMatch != null) tail.substring(0, endObjMatch.range.first) else tail.trimEnd('"', '}', ' ', '\n', '\r')
                }
            }
            return unescapeJsonStringFragment(rawValue).trim().takeIf { it.isNotBlank() && it != "null" }
        }

        fun extractEnvelopeResultIfInternal(jsonCandidate: String): Pair<Boolean, String?> {
            val clean = jsonCandidate.trim()
            if (!clean.startsWith("{")) return false to null
            val parsed = if (clean.endsWith("}")) {
                runCatching { JsonUtil.parseJsonStringToMap(clean) }.getOrNull()
            } else {
                null
            }
            if (parsed != null) {
                val hasStatus = parsed["status"]?.toString()?.uppercase() in setOf(
                    "COMPLETED", "TOOL CALL", "TOOL_CALL", "ESCALATE", "FAILED", "INSUFFICIENT CONTEXT", "INSUFFICIENT_CONTEXT"
                )
                val hasProtocolMeta = parsed.containsKey("reasoning") ||
                    parsed.containsKey("confidence-score") ||
                    parsed.containsKey("confidence_score") ||
                    parsed.containsKey("tool_calls")
                if (!hasStatus || !hasProtocolMeta) return false to null
                val extracted = parsed["result"]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                    ?: parsed["reasoning"]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                return true to extracted
            }
            // Fallback for malformed JSON envelopes (e.g. unescaped quotes inside "result" or truncated tail)
            val salvaged = extractMalformedEnvelopeResult(clean)
            return if (salvaged != null) true to salvaged else false to null
        }

        // 1. If the entire response is a bare internal protocol JSON object, unwrap its result directly
        val (wholeIsEnv, wholeExtracted) = extractEnvelopeResultIfInternal(trimmed)
        if (wholeIsEnv && !wholeExtracted.isNullOrBlank()) {
            return stripInternalProtocolEnvelopes(wholeExtracted)
        }

        // 2. Strip any fenced ```json ... ``` or ``` ... ``` blocks that are internal Reveila protocol envelopes
        val fencedRegex = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", RegexOption.IGNORE_CASE)
        var cleaned = fencedRegex.replace(trimmed) { match ->
            val (isEnv, extracted) = extractEnvelopeResultIfInternal(match.groupValues[1])
            if (isEnv) {
                if (fallbackResultFromEnvelope.isNullOrBlank() && !extracted.isNullOrBlank()) {
                    fallbackResultFromEnvelope = extracted
                }
                ""
            } else {
                match.value
            }
        }.trim()

        // 3. Strip a trailing bare internal protocol JSON object appended after prose
        val lastBraceStart = cleaned.lastIndexOf("\n{")
        if (lastBraceStart >= 0 && cleaned.endsWith("}")) {
            val tail = cleaned.substring(lastBraceStart).trim()
            val (isEnv, extracted) = extractEnvelopeResultIfInternal(tail)
            if (isEnv) {
                if (fallbackResultFromEnvelope.isNullOrBlank() && !extracted.isNullOrBlank()) {
                    fallbackResultFromEnvelope = extracted
                }
                cleaned = cleaned.substring(0, lastBraceStart).trim()
            }
        }

        return cleaned.ifBlank { fallbackResultFromEnvelope?.trim().orEmpty() }.ifBlank { trimmed }
    }

    private fun unescapeJsonStringFragment(fragment: String): String {
        val sb = StringBuilder(fragment.length)
        var i = 0
        while (i < fragment.length) {
            val ch = fragment[i]
            if (ch == '\\' && i + 1 < fragment.length) {
                when (val next = fragment[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    else -> { sb.append(ch); sb.append(next); i += 2 }
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun stripRawBrowserSnapshot(text: String): String {
        val markerIdx = text.indexOf("=== BROWSER SNAPSHOT ===")
        if (markerIdx < 0) return text
        val prefix = text.substring(0, markerIdx).trim()
        return prefix.ifBlank { "Updated page in the Live Browser." }
    }

    /**
     * Extracts the first complete balanced JSON object from an LLM response, unwrapping accidental
     * markdown fences or double-brace `{{ ... }}` envelopes and ignoring any trailing second JSON block.
     */
    internal fun extractCanonicalAgentJsonObject(raw: String): String {
        var cleaned = JsonUtil.clean(raw).orEmpty().trim()
        // Unwrap accidental double-brace envelope like `{{ "status": ... }}`
        while (cleaned.startsWith("{{") && cleaned.endsWith("}}") && cleaned.length > 4) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        val firstBrace = cleaned.indexOf('{')
        if (firstBrace < 0) return cleaned
        var depth = 0
        var inString = false
        var escaped = false
        for (i in firstBrace until cleaned.length) {
            val ch = cleaned[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inString) {
                if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return cleaned.substring(firstBrace, i + 1)
                    }
                }
            }
        }
        return cleaned
    }

    open fun summarizeSession(sessionId: String): String {
        try {
            val session = orchestrationService?.getSession(sessionId) ?: return ""
            val worker = llmFactory?.getActiveProvider() ?: return ""

            val historyDump = session.chatMemory.messages().joinToString("\n") { m ->
                "${m.role().name}: ${m.content()}"
            }

            val request = LlmRequest.builder()
                .addMessage(
                    ReveilaMessage.system(
                        "Summarize the following chat history briefly for context preservation in a new session."
                    )
                )
                .addMessage(ReveilaMessage.user(historyDump))
                .build()

            return worker.invoke(request).content ?: ""
        } catch (e: Exception) {
            logger.warning("Failed to summarize session: ${e.message}")
            return ""
        }
    }

    /**
     * Executes the comprehensive Agentic AI loop for a given intent and session.
     */
    open fun processIntent(session: AgentSession, subject: Subject, intent: String): Map<String, Any?> {
        return processIntent(session, subject, intent, preferredProviderName = null)
    }

    open fun processIntent(
        session: AgentSession,
        subject: Subject,
        rawIntent: String,
        preferredProviderName: String?
    ): Map<String, Any?> {
        val isEnterpriseEdition = context?.properties?.getProperty("app.edition")
            ?.trim()?.equals("enterprise", ignoreCase = true) == true
        val allowGovernanceConfirm = !isEnterpriseEdition &&
            context?.properties?.getProperty("ai.governance.action")?.trim().equals("CONFIRM", ignoreCase = true)
        val hasConfirmPrefix = rawIntent.startsWith(GOVERNANCE_CONFIRM_PREFIX)
        val intent = if (hasConfirmPrefix) {
            rawIntent.removePrefix(GOVERNANCE_CONFIRM_PREFIX).trimStart()
        } else {
            rawIntent
        }
        // Only Individual edition with Governance Action set to "CONFIRM" allows user confirmation override;
        // default ("BLOCK") and Enterprise edition always block flagged prompts.
        val userConfirmedKeywordOverride = hasConfirmPrefix && allowGovernanceConfirm
        val existingCtx = TraceContextHolder.getContext()
        val traceId = session.parentTraceId?.takeIf { it.isNotBlank() }
            ?: existingCtx?.traceId?.takeIf { it.isNotBlank() }
            ?: Uuid.randomUuid()
        val rootSpanId = Uuid.randomUuid()
        val parentSpanId = existingCtx?.takeIf { it.traceId == traceId }?.spanId
        val actorId = subject.principals.filterIsInstance<UserPrincipal>().firstOrNull()?.name
            ?: existingCtx?.actorId?.takeIf { it.isNotBlank() }
            ?: "local-user"
        val tenantId = context?.properties?.getProperty("tenant-id", "default-tenant") ?: "default-tenant"

        TraceContextHolder.setContext(
            TraceContextSnapshot(
                traceId = traceId,
                spanId = rootSpanId,
                parentSpanId = parentSpanId,
                actorId = actorId,
                actorType = "USER"
            )
        )
        val dummyPlugin = Plugin(
            sessionId = session.sessionId,
            name = "AgenticFabric",
            tenantId = tenantId,
            traceId = traceId,
            spanId = rootSpanId,
            parentSpanId = parentSpanId,
            actorId = actorId,
            actorType = "USER"
        )
        flightRecorder?.recordCommandEvent(
            plugin = dummyPlugin,
            action = "PROMPT_ISSUED",
            details = intent.take(240),
            actorId = actorId,
            actorType = "USER"
        )

        logger.info("[Fabric] Processing intent (trace: $traceId, actor=$actorId, preferredProvider=${preferredProviderName ?: "default"}): $intent")

        // 1. Subject Principal Authorization
        val principals = subject.principals
        if (principals.isEmpty()) {
            return buildErrorResponse("ERROR: Access Denied. No principals found in subject.")
        }

        var authorized = false
        val allowedRoles = listOf("ui-client", "admin", "system", "autonomous-agent", "manager-agent", "ciso", "developer")
        for (p in principals) {
            if (p is RolePrincipal) {
                if (allowedRoles.any { it.equals(p.name, ignoreCase = true) }) {
                    authorized = true
                    break
                }
            }
        }

        if (!authorized) {
            logger.warning("[Fabric] Access Denied. No authorized role found for principals: $principals")
            recordAuditLog("ACCESS_DENIED", "Unauthorized role for intent: $intent")
            return buildErrorResponse("ERROR: Access Denied. No authorized principals found in subject.")
        }

        // 2. Real-time Prompt Inspection & Guardrail Validation
        val validator = intentValidator
        val promptEvaluation = validator?.evaluatePrompt(intent) ?: governancePolicy.evaluatePrompt(intent)
        flightRecorder?.recordForensicMetadata(
            dummyPlugin,
            mapOf(
                "action" to "PROMPT_GUARDRAIL_INSPECTION",
                "riskScore" to promptEvaluation.riskScore,
                "isBlocked" to promptEvaluation.isBlocked,
                "requiresDualModelAudit" to promptEvaluation.requiresDualModelAudit,
                "matchedKeywords" to promptEvaluation.matchedKeywords,
                "reasoning" to promptEvaluation.reasoning
            )
        )

        fun buildIndividualGovernanceConfirmResponse(reason: String): Map<String, Any?> {
            val kwLabel = if (promptEvaluation.matchedKeywords.isNotEmpty()) {
                " (${promptEvaluation.matchedKeywords.joinToString(", ")})"
            } else {
                ""
            }
            val friendlyMsg = "Governance Policy Notice$kwLabel: $reason\n\nWould you like to continue anyway?"
            recordAuditLog("GOVERNANCE_CONFIRMATION_PROMPTED", friendlyMsg)
            return mutableMapOf(
                STATUS to Constants.AI_STATUS_ESCALATE,
                REASONING to reason,
                RESULT to friendlyMsg,
                CONFIDENCE_SCORE to promptEvaluation.riskScore,
                TOOL_CALL to emptyList<Any?>(),
                "governanceConfirmationRequired" to true,
                "governanceReason" to reason,
                "matchedKeywords" to promptEvaluation.matchedKeywords
            )
        }

        val hasHardThreat = promptEvaluation.detectedInjections.isNotEmpty() ||
            promptEvaluation.detectedCommands.isNotEmpty()

        if (promptEvaluation.isBlocked) {
            if (hasHardThreat || !allowGovernanceConfirm) {
                val breachMsg = "SECURITY_BREACH: Prompt rejected by governance policy - ${promptEvaluation.reasoning}"
                logger.severe("[Fabric] $breachMsg")
                recordAuditLog("SECURITY_BREACH_PROMPT_BLOCKED", breachMsg)
                flightRecorder?.recordStep(dummyPlugin, "prompt_blocked", mapOf("reason" to promptEvaluation.reasoning, "risk" to promptEvaluation.riskScore))
                return buildErrorResponse(breachMsg)
            }
            if (!userConfirmedKeywordOverride) {
                return buildIndividualGovernanceConfirmResponse(promptEvaluation.reasoning)
            }
            recordAuditLog("GOVERNANCE_INDIVIDUAL_OVERRIDE", "User explicitly confirmed prompt despite restricted keywords: ${promptEvaluation.matchedKeywords}")
        }

        // 2a. Secondary Governance LLM Audit (Dual-Model Consensus) when restricted keywords or elevated risk trigger
        if (promptEvaluation.requiresDualModelAudit && validator != null && !userConfirmedKeywordOverride) {
            val (approved, govReason) = validator.auditPromptWithGovernanceModel(intent, promptEvaluation)
            flightRecorder?.recordForensicMetadata(
                dummyPlugin,
                mapOf(
                    "action" to "DUAL_MODEL_PROMPT_AUDIT",
                    "approved" to approved,
                    "matchedKeywords" to promptEvaluation.matchedKeywords,
                    "reasoning" to govReason
                )
            )
            if (!approved) {
                val cleanReason = govReason
                    .removePrefix("Intent validation rejected by secondary governance model:")
                    .trim()
                    .ifBlank { promptEvaluation.reasoning }
                if (!allowGovernanceConfirm) {
                    val breachMsg = "SECURITY_BREACH: Prompt rejected by governance model - $cleanReason"
                    logger.severe("[Fabric] $breachMsg")
                    recordAuditLog("SECURITY_BREACH_GOVERNANCE_LLM_BLOCKED", breachMsg)
                    flightRecorder?.recordStep(dummyPlugin, "governance_llm_blocked", mapOf("reason" to cleanReason, "risk" to promptEvaluation.riskScore))
                    return buildErrorResponse(breachMsg)
                }
                return buildIndividualGovernanceConfirmResponse(cleanReason)
            }
        }

        // If prompt triggers HITL approval threshold immediately
        if (promptEvaluation.requiresHitlApproval && !userConfirmedKeywordOverride) {
            val hitlMsg = "Human approval required for high-risk intent (risk score: ${promptEvaluation.riskScore}): ${promptEvaluation.reasoning}"
            logger.info("[Fabric] $hitlMsg")
            if (allowGovernanceConfirm && !hasHardThreat) {
                return buildIndividualGovernanceConfirmResponse(promptEvaluation.reasoning)
            }
            recordAuditLog("HITL_TRIGGERED_PROMPT", hitlMsg)
            val escalateResponse = mutableMapOf<String, Any?>()
            escalateResponse[STATUS] = Constants.AI_STATUS_ESCALATE
            escalateResponse[REASONING] = hitlMsg
            escalateResponse[RESULT] = "Pending human-in-the-loop authorization."
            escalateResponse[CONFIDENCE_SCORE] = promptEvaluation.riskScore
            escalateResponse[TOOL_CALL] = emptyList<Any?>()
            return escalateResponse
        }

        // 2b. Check if the root agent prompt is requesting creation of a repeating / scheduled background task
        val isAutonomousCaller = principals.any { it is RolePrincipal && it.name.equals("autonomous-agent", ignoreCase = true) }
        if (!isAutonomousCaller) {
            val taskCreatedResponse = tryHandleTaskCreationIntent(session, intent)
            if (taskCreatedResponse != null) {
                return taskCreatedResponse
            }
        }

        // 2c. Resolve Worker & Governance LLM capability against the 6-category taxonomy
        val factory = llmFactory
        val effectivePreferredProvider: String? = if (factory != null) {
            val systemHome = context?.properties?.getProperty("system.home")
            val routingPrompt = resolveRoutingPromptWithSessionContext(session, intent)
            val customCapability = factory.matchCustomCapability(routingPrompt)
            val isExplicitLocal = preferredProviderName.equals("On-Device Model", ignoreCase = true)
            val isExplicitNonLocal = !preferredProviderName.isNullOrBlank() &&
                !preferredProviderName.equals("Auto", ignoreCase = true) &&
                !isExplicitLocal
            val assessment = TaskCapabilityRouter.assessTask(
                intent = "auto",
                prompt = routingPrompt,
                executionTarget = if (isExplicitLocal) "local" else "auto",
                systemHome = systemHome,
                localProvider = if (isExplicitNonLocal || isExplicitLocal) null else factory.getProvider("On-Device Model"),
                allowLocalSlm = !isExplicitNonLocal && !isExplicitLocal
            )
            val effectiveTaskCategory = customCapability ?: assessment.taskCategory

            val govSel = factory.resolveGovernanceProviderForIntent(assessment.taskCategory)
            if (!govSel.isCapable) {
                val alertMsg = "⚠️ ${govSel.errorMessage}"
                recordAuditLog("GOVERNANCE_LLM_INCOMPATIBLE", alertMsg)
                return buildErrorResponse(alertMsg)
            }

            if (!preferredProviderName.isNullOrBlank()) {
                val explicitSel = if (preferredProviderName.equals("Auto", ignoreCase = true)) {
                    factory.resolveWorkerProviderForIntent(effectiveTaskCategory, forceAuto = true)
                } else {
                    factory.resolveExplicitProviderForIntent(preferredProviderName, effectiveTaskCategory)
                }
                if (!explicitSel.isCapable) {
                    val alertMsg = "⚠️ ${explicitSel.errorMessage}"
                    recordAuditLog("ASSISTANT_LLM_UNAVAILABLE", alertMsg)
                    return buildErrorResponse(alertMsg)
                }
                explicitSel.providerName
            } else {
                val defaultMode = if (isAutonomousCaller) {
                    null
                } else {
                    factory.getConfiguredAssistantName()
                }
                val workerSel = when {
                    defaultMode.isNullOrBlank() -> factory.resolveWorkerProviderForIntent(assessment.taskCategory)
                    defaultMode.equals("Auto", ignoreCase = true) -> factory.resolveWorkerProviderForIntent(assessment.taskCategory, forceAuto = true)
                    else -> factory.resolveExplicitProviderForIntent(defaultMode, assessment.taskCategory)
                }
                if (!workerSel.isCapable) {
                    val alertMsg = "⚠️ ${workerSel.errorMessage}"
                    recordAuditLog("WORKER_LLM_INCOMPATIBLE", alertMsg)
                    return buildErrorResponse(alertMsg)
                }
                workerSel.providerName
            }
        } else {
            preferredProviderName
        }

        var intentBuffer = intent
        val activeSafetyRules = getInstructionStore().getActiveSafetyInstructions(
            tenantId = resolveTenantId(session),
            userId = resolveUserId(session, explicitUserId = actorId),
            spaceId = session.spaceId
        )
        val responseValidator = AiResponseValidator(governancePolicy, activeSafetyRules)
        return executeAgenticLoop(
            session = session,
            initialIntentBuffer = intentBuffer,
            effectivePreferredProvider = effectivePreferredProvider,
            traceId = traceId,
            actorId = actorId,
            dummyPlugin = dummyPlugin,
            responseValidator = responseValidator
        )
    }

    private fun executeAgenticLoop(
        session: AgentSession,
        initialIntentBuffer: String,
        effectivePreferredProvider: String?,
        traceId: String,
        actorId: String,
        dummyPlugin: Plugin,
        responseValidator: AiResponseValidator,
        persistInitialUserTurn: Boolean = true
    ): Map<String, Any?> {
        var intentBuffer = initialIntentBuffer
        val browserUpdatedBefore = ToolActivityHub.getSnapshot().browser.updatedAtMs
        var browserUsedInLoop = false
        var nonBrowserToolsUsedInLoop = false
        // 3. The Robust Agentic AI Loop
        enforceSlidingWindow(session, effectivePreferredProvider)
        // If this is a brand-new user message (not a resume from HITL/browser takeover),
        // clear any stale unfinished workflow from a previous abandoned turn so its old goal
        // never bleeds into the new request.
        if (persistInitialUserTurn) {
            val staleRun = toolCoordinator?.workflowPlanStore?.getActiveRun(session.spaceId, session.sessionId)
            if (staleRun != null) {
                toolCoordinator?.workflowPlanStore?.clearPlan(session.spaceId, session.sessionId)
                toolCoordinator?.consumePausedBrowserContinuation()
                ToolActivityHub.clearWorkflowRun()
            }
        }
        var loopCount = 0
        var lastEffectiveLimit = aiLoopLimit
        val loopStartMs = PlatformSystem.currentTimeMillis()
        try {
        while (true) {
            val activeWorkflow = toolCoordinator?.workflowPlanStore?.getActiveRun(session.spaceId, session.sessionId)
            val effectiveLimit = if (activeWorkflow != null) maxOf(aiLoopLimit, 20) else aiLoopLimit
            lastEffectiveLimit = effectiveLimit
            if (loopCount >= effectiveLimit) break
            val elapsedLoopMs = PlatformSystem.currentTimeMillis() - loopStartMs
            val remainingLoopMs = aiLoopTotalTimeoutMs - elapsedLoopMs
            if (remainingLoopMs <= 0L) {
                val secs = ((aiLoopTotalTimeoutMs + 999L) / 1000L).coerceAtLeast(1L)
                val errMsg = "Connection timed out: the AI loop exceeded ${secs}s without completing. Please check your Internet or Reveila Cluster connectivity and retry."
                logger.severe("[Fabric] $errMsg")
                recordAuditLog("AI_LOOP_TIMEOUT", errMsg)
                return buildErrorResponse(errMsg, errorCode = ERROR_CODE_TIMEOUT, retryable = true)
            }
            val turn = loopCount + 1
            loopCount++
            logger.info("[Fabric] Starting Agentic Loop iteration [$turn/$effectiveLimit]")
            ToolActivityHub.updateInferenceStep(
                active = true,
                turnIndex = turn,
                maxTurns = effectiveLimit,
                phase = "REASONING",
                label = if (turn == 1) "Thinking..." else "Planning next action..."
            )

            val promptForTurn = if (activeWorkflow != null && !intentBuffer.contains("[ACTIVE MULTI-STEP WORKFLOW PLAN]")) {
                "${activeWorkflow.formatForPrompt()}\n\n$intentBuffer"
            } else {
                intentBuffer
            }

            val turnBudgetMs = minOf(aiLoopTurnTimeoutMs, remainingLoopMs).coerceAtLeast(1L)
            // Live answer streaming (e.g. hands-free voice): only when a host listens for this Space. The gate
            // forwards final-answer text only, after the same DLP/safety checks as the final response below.
            val liveAnswerListener = LiveAnswerStreamHub.listenerFor(session.spaceId)
            val streamingGate = liveAnswerListener?.let { hubListener ->
                StreamingAnswerGate(responseValidator) { safeText -> hubListener.onSafeAnswerText(safeText) }
            }
            var rawResponse: String?
            try {
                rawResponse = TimeoutExecutor.executeWithTimeout(
                    timeoutMs = turnBudgetMs,
                    operationName = "AI Loop turn $turn"
                ) {
                    askAi(
                        session = session,
                        userPrompt = promptForTurn,
                        preferredProviderName = effectivePreferredProvider,
                        recordUserTurn = (turn == 1 && persistInitialUserTurn),
                        recordAssistantTurn = false,
                        textDeltaListener = streamingGate
                    )
                }
            } catch (e: ExecutionTimeoutException) {
                val mayHaveUsedLocal = effectivePreferredProvider.isNullOrBlank() ||
                    effectivePreferredProvider.equals("Auto", ignoreCase = true) ||
                    effectivePreferredProvider.equals("On-Device Model", ignoreCase = true)
                if (mayHaveUsedLocal) {
                    // Abort native C++ llama_decode immediately so a timed-out turn does not keep
                    // hogging the single native inference thread and RAM.
                    runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
                }
                val secs = ((turnBudgetMs + 999L) / 1000L).coerceAtLeast(1L)
                val errMsg = "Request timed out after ${secs}s while waiting for the AI model. Please check your Internet or Reveila Cluster connectivity and retry."
                logger.severe("[Fabric] AI Loop timeout: ${e.message}")
                recordAuditLog("AI_LOOP_TIMEOUT", e.message ?: errMsg)
                return buildErrorResponse(errMsg, errorCode = ERROR_CODE_TIMEOUT, retryable = true)
            } catch (e: LlmException) {
                val rawErrMsg = "ERROR: Failed to get response from LLM: ${e.message}"
                logger.severe(rawErrMsg)
                recordAuditLog("LLM_INVOCATION_FAILURE", rawErrMsg)
                if (isConnectivityOrTimeoutMessage(e.message)) {
                    val friendlyMsg = buildConnectivityFailureMessage(e.message)
                    return buildErrorResponse(friendlyMsg, errorCode = ERROR_CODE_CONNECTIVITY, retryable = true)
                }
                return buildErrorResponse(rawErrMsg, errorCode = ERROR_CODE_LLM_FAILURE, retryable = true)
            }

            // Real-time Response Guardrail & Output DLP Examination
            val validationResult = responseValidator.validateAndSanitize(rawResponse)
            if (validationResult.isBlocked) {
                val breachMsg = "SECURITY_BREACH: LLM output blocked by DLP policy: ${validationResult.reasoning}"
                logger.severe("[Fabric] $breachMsg")
                recordAuditLog("SECURITY_BREACH_RESPONSE_BLOCKED", breachMsg)
                flightRecorder?.recordStep(dummyPlugin, "response_dlp_blocked", mapOf("reason" to validationResult.reasoning))
                return buildErrorResponse(breachMsg)
            }

            if (validationResult.isRepeating) {
                logger.warning("[Fabric] AI entered repetitive hallucination loop. Feeding correction prompt back to agent.")
                ToolActivityHub.updateInferenceStep(
                    active = true,
                    turnIndex = turn,
                    maxTurns = aiLoopLimit,
                    phase = "RETHINKING",
                    label = "Adjusting approach..."
                )
                intentBuffer = "System Guardrail Warning: You are repeating previous outputs without making progress. Please rethink your reasoning and provide either a valid tool call or final completed answer."
                continue
            }

            val rawSanitized = validationResult.sanitizedContent
            val sanitizedResponse = extractCanonicalAgentJsonObject(rawSanitized)

            // Parse response JSON only when it carries the agentic status/result envelope;
            // plain conversational replies (even if they contain '{...}' snippets) pass through intact.
            val jsonResponse: Map<String, Any?> = try {
                val parsed = JsonUtil.parseJsonStringToMap(sanitizedResponse)
                if (parsed.containsKey(STATUS) || parsed.containsKey(RESULT) ||
                    parsed.containsKey(TOOL_CALL) || parsed.containsKey("tool_call") || parsed.containsKey("toolCall")
                ) {
                    parsed
                } else if (rawSanitized.isNotBlank()) {
                    mapOf(
                        STATUS to Constants.AI_STATUS_COMPLETED,
                        REASONING to "Generated by sovereign neural model",
                        RESULT to rawSanitized,
                        CONFIDENCE_SCORE to 0.95
                    )
                } else {
                    throw IllegalStateException("Empty agentic JSON envelope")
                }
            } catch (e: Exception) {
                val looksLikeBrokenAgentJson = rawSanitized.contains("\"status\"", ignoreCase = true) &&
                    (rawSanitized.contains("\"tool-call\"", ignoreCase = true) ||
                        rawSanitized.contains("\"tool_call\"", ignoreCase = true) ||
                        rawSanitized.contains("TOOL_CALL", ignoreCase = true) ||
                        rawSanitized.contains("TOOL CALL", ignoreCase = true))
                if (looksLikeBrokenAgentJson) {
                    logger.warning("[Fabric] Malformed TOOL_CALL JSON from AI; requesting single clean JSON object.")
                    intentBuffer = "Format error: Your previous reply contained malformed or multiple JSON blocks. Return EXACTLY ONE valid JSON object with single `{ ... }` braces and exact status `TOOL_CALL` or `COMPLETED`."
                    continue
                } else if (rawSanitized.isNotBlank()) {
                    mapOf(
                        STATUS to Constants.AI_STATUS_COMPLETED,
                        REASONING to "Generated by sovereign neural model",
                        RESULT to rawSanitized,
                        CONFIDENCE_SCORE to 0.95
                    )
                } else {
                    logger.warning("[Fabric] Invalid JSON from AI: $sanitizedResponse")
                    intentBuffer = "Invalid JSON response from AI. Please format your reply strictly as a single JSON object containing 'status', 'reasoning', 'result', and 'confidence-score' keys."
                    continue
                }
            }

            val rawStatus = jsonResponse[STATUS]?.toString() ?: ""
            val reasoning = jsonResponse[REASONING]?.toString() ?: ""
            val rawResult = jsonResponse[RESULT]?.toString().orEmpty()
            val rawToolCallObj = jsonResponse[TOOL_CALL] ?: jsonResponse["tool_call"] ?: jsonResponse["toolCall"]
            val hasNonEmptyToolCall = (rawToolCallObj is Map<*, *> && rawToolCallObj.isNotEmpty()) ||
                (rawToolCallObj is List<*> && rawToolCallObj.isNotEmpty())
            val canonicalRawStatus = when (rawStatus.trim().replace(Regex("[\\s-]+"), "_").uppercase()) {
                "TOOL_CALL", "TOOLCALL" -> Constants.AI_STATUS_TOOL_CALL
                "COMPLETED", "COMPLETE", "DONE" -> Constants.AI_STATUS_COMPLETED
                "ESCALATE", "ESCALATED" -> Constants.AI_STATUS_ESCALATE
                "FAILED", "FAIL", "ERROR" -> Constants.AI_STATUS_FAILED
                "INSUFFICIENT_CONTEXT" -> Constants.AI_STATUS_INSUFFICIENT_CONTEXT
                else -> rawStatus.trim()
            }
            val status = if (hasNonEmptyToolCall &&
                (canonicalRawStatus.isBlank() ||
                    canonicalRawStatus.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true) ||
                    canonicalRawStatus.equals(Constants.AI_STATUS_INSUFFICIENT_CONTEXT, ignoreCase = true) ||
                    (canonicalRawStatus.equals(Constants.AI_STATUS_COMPLETED, ignoreCase = true) && rawResult.isBlank()))
            ) {
                Constants.AI_STATUS_TOOL_CALL
            } else {
                canonicalRawStatus
            }
            flightRecorder?.recordReasoning(dummyPlugin, reasoning)

            // Handle terminal loop statuses
            if (status.equals(Constants.AI_STATUS_COMPLETED, ignoreCase = true)) {
                ToolActivityHub.updateInferenceStep(
                    active = true,
                    turnIndex = turn,
                    maxTurns = aiLoopLimit,
                    phase = "SYNTHESIZING",
                    label = "Finalizing response..."
                )
                recordAuditLog("TASK_COMPLETED", reasoning)
                flightRecorder?.recordStep(dummyPlugin, "task_completed", jsonResponse.filterValues { it != null }.mapValues { it.value as Any })
                if (!rawResponse.isNullOrBlank()) {
                    session.addMessage(ReveilaMessage.assistant(rawResponse, spaceId = session.spaceId))
                }
                val browserSnap = ToolActivityHub.getSnapshot().browser
                val enrichedResponse = jsonResponse.toMutableMap()
                if (!nonBrowserToolsUsedInLoop && (browserUsedInLoop || browserSnap.updatedAtMs > browserUpdatedBefore) && browserSnap.url.isNotBlank()) {
                    val isSynthesizedFeed = browserSnap.rawHtml.contains("<!-- reveila-feed-html -->", ignoreCase = true)
                    val attachmentMap = mapOf(
                        "tool" to "virtual_browser",
                        "url" to browserSnap.url,
                        "title" to browserSnap.title,
                        "statusCode" to browserSnap.statusCode,
                        "lastAction" to browserSnap.lastAction,
                        "contentPreview" to browserSnap.contentPreview.take(1500),
                        "rawHtml" to if (isSynthesizedFeed) browserSnap.rawHtml.take(12_000) else ""
                    )
                    enrichedResponse["toolAttachment"] = attachmentMap
                    attachToolMetadataToLastAssistantMessage(session, enrichedResponse, attachmentMap)
                }
                enforceSlidingWindow(session, effectivePreferredProvider)
                sessionManager?.saveSession(session.sessionId, session)
                return enrichedResponse
            } else if (status.equals(Constants.AI_STATUS_INSUFFICIENT_CONTEXT, ignoreCase = true)) {
                recordAuditLog("INSUFFICIENT_CONTEXT", reasoning)
                flightRecorder?.recordStep(dummyPlugin, "insufficient_context", mapOf("reason" to reasoning))
                if (!rawResponse.isNullOrBlank()) {
                    session.addMessage(ReveilaMessage.assistant(rawResponse, spaceId = session.spaceId))
                }
                enforceSlidingWindow(session, effectivePreferredProvider)
                sessionManager?.saveSession(session.sessionId, session)
                return jsonResponse
            } else if (status.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true)) {
                recordAuditLog("ESCALATED", reasoning)
                flightRecorder?.recordStep(dummyPlugin, "escalated_hitl", mapOf("reason" to reasoning))
                if (!rawResponse.isNullOrBlank()) {
                    session.addMessage(ReveilaMessage.assistant(rawResponse, spaceId = session.spaceId))
                }
                enforceSlidingWindow(session, effectivePreferredProvider)
                sessionManager?.saveSession(session.sessionId, session)
                return jsonResponse
            } else if (status.equals(Constants.AI_STATUS_FAILED, ignoreCase = true)) {
                recordAuditLog("TASK_FAILED", reasoning)
                flightRecorder?.recordStep(dummyPlugin, "task_failed", mapOf("reason" to reasoning))
                if (!rawResponse.isNullOrBlank()) {
                    session.addMessage(ReveilaMessage.assistant(rawResponse, spaceId = session.spaceId))
                }
                enforceSlidingWindow(session, effectivePreferredProvider)
                sessionManager?.saveSession(session.sessionId, session)
                return jsonResponse
            } else if (status.equals(Constants.AI_STATUS_TOOL_CALL, ignoreCase = true)) {
                val toolCallObj = jsonResponse[TOOL_CALL] ?: jsonResponse["tool_call"]
                if (toolCallObj == null) {
                    intentBuffer = "The AI indicated a tool call is needed but did not specify the tool or arguments. Reasoning provided: $reasoning | Please clarify the tool to call and its arguments."
                    recordAuditLog("TOOL_CALL_FAILED", "Missing tool/arguments.")
                } else {
                    val toolResults = StringBuilder()
                    val currentResponse = sanitizedResponse ?: ""
                    var approvalRequired = false
                    var approvalMessage = ""

                    try {
                        if (toolCallObj is List<*>) {
                            val callsList = toolCallObj.filterIsInstance<Map<String, Any?>>()
                            for ((idx, singleToolCall) in callsList.withIndex()) {
                                ToolActivityHub.updateInferenceStep(
                                    active = true,
                                    turnIndex = turn,
                                    maxTurns = aiLoopLimit,
                                    phase = "TOOL_CALL",
                                    label = formatToolStepLabel(singleToolCall)
                                )
                                val remaining = if (idx + 1 < callsList.size) callsList.drop(idx + 1) else emptyList()
                                val result = handleGuardedToolCall(
                                    session = session,
                                    toolCallObj = singleToolCall,
                                    intent = currentResponse,
                                    traceId = traceId,
                                    actorId = actorId,
                                    preferredProviderName = effectivePreferredProvider,
                                    remainingCalls = remaining,
                                    accumulatedResults = toolResults.toString(),
                                    originalReasoning = reasoning
                                )
                                val label = singleToolCall["name"]?.toString()
                                    ?: singleToolCall["plugin"]?.toString()
                                    ?: singleToolCall["method"]?.toString()
                                    ?: "tool"
                                val normToolName = toolCoordinator?.normalizeToolName(label) ?: label.lowercase()
                                if (normToolName !in setOf("virtual_browser", "workflow_plan", "get_tools_for")) {
                                    nonBrowserToolsUsedInLoop = true
                                }
                                toolResults.append("\n- Tool: ").append(label)
                                    .append("\n  Result: ").append(result)
                            }
                        } else if (toolCallObj is Map<*, *>) {
                            @Suppress("UNCHECKED_CAST")
                            val singleToolCall = toolCallObj as Map<String, Any?>
                            val singleLabel = toolCoordinator?.extractToolName(singleToolCall).orEmpty()
                            val normSingleTool = toolCoordinator?.normalizeToolName(singleLabel) ?: singleLabel.lowercase()
                            if (normSingleTool.isNotBlank() && normSingleTool !in setOf("virtual_browser", "workflow_plan", "get_tools_for")) {
                                nonBrowserToolsUsedInLoop = true
                            }
                            ToolActivityHub.updateInferenceStep(
                                active = true,
                                turnIndex = turn,
                                maxTurns = aiLoopLimit,
                                phase = "TOOL_CALL",
                                label = formatToolStepLabel(singleToolCall)
                            )
                            val result = handleGuardedToolCall(
                                session = session,
                                toolCallObj = singleToolCall,
                                intent = currentResponse,
                                traceId = traceId,
                                actorId = actorId,
                                preferredProviderName = effectivePreferredProvider,
                                remainingCalls = emptyList(),
                                accumulatedResults = "",
                                originalReasoning = reasoning
                            )
                            toolResults.append(result)
                        }

                        if (ToolActivityHub.getSnapshot().browser.updatedAtMs > browserUpdatedBefore) {
                            browserUsedInLoop = true
                        }
                        if (ToolActivityHub.getSnapshot().browser.waitingForUser) {
                            val waitingSnap = ToolActivityHub.getSnapshot().browser
                            val pauseNote = "Browser paused at ${waitingSnap.url.ifBlank { "the current page" }} waiting for your help (${waitingSnap.takeoverReason.ifBlank { "verification" }}). Open the Live Browser window to complete and return control."
                            session.addMessage(ReveilaMessage.assistant(pauseNote, spaceId = session.spaceId))
                            sessionManager?.saveSession(session.sessionId, session)
                            toolCoordinator?.recordPausedBrowserContinuation(
                                ReveilaToolCoordinator.PausedBrowserContinuation(
                                    sessionId = session.sessionId,
                                    spaceId = session.spaceId,
                                    actorId = actorId,
                                    preferredProviderName = effectivePreferredProvider,
                                    traceId = traceId,
                                    originalReasoning = reasoning,
                                    pausedAtUrl = waitingSnap.url
                                )
                            )
                            return mapOf(
                                STATUS to Constants.AI_STATUS_ESCALATE,
                                REASONING to waitingSnap.takeoverMessage.ifBlank { "Browser requires user takeover (${waitingSnap.takeoverReason})." },
                                RESULT to pauseNote,
                                CONFIDENCE_SCORE to 1.0,
                                TOOL_CALL to toolCallObj
                            )
                        }

                        intentBuffer = "The AI has requested to call tools with details: $toolCallObj | Reasoning provided: $reasoning | Results from tool execution: $toolResults | Analyze this information and provide the next step or final answer."
                        recordAuditLog("TOOL_CALLED", "Executed tools: $toolCallObj")
                    } catch (secEx: SecurityException) {
                        if (secEx.message?.startsWith("APPROVAL_REQUIRED") == true) {
                            approvalRequired = true
                            approvalMessage = secEx.message ?: "Approval required"
                        } else {
                            intentBuffer = "Security Violation: ${secEx.message} | Reasoning: $reasoning | Please rethink your approach adhering to security perimeters."
                        }
                    } catch (e: Exception) {
                        intentBuffer = "The tool execution failed with error: ${e.message} | Reasoning: $reasoning | Please analyze this error, adjust arguments, or try an alternative approach."
                        recordAuditLog("TOOL_EXECUTION_ERROR", e.message)
                    }

                    if (approvalRequired) {
                        val hitlResponse = mutableMapOf<String, Any?>()
                        hitlResponse[STATUS] = Constants.AI_STATUS_ESCALATE
                        hitlResponse[REASONING] = approvalMessage
                        hitlResponse[RESULT] = ToolActivityHub.getSnapshot().pendingAuthorization?.reason
                            ?: "Paused awaiting Human-In-The-Loop authorization."
                        hitlResponse[CONFIDENCE_SCORE] = 1.0
                        hitlResponse[TOOL_CALL] = toolCallObj
                        sessionManager?.saveSession(session.sessionId, session)
                        return hitlResponse
                    }
                }
            } else {
                intentBuffer = "The AI provided an unexpected status: $status | Reasoning: $reasoning | Please provide next steps or complete the task."
            }
        }

        recordAuditLog("AI_LOOP_LIMIT_EXCEEDED", "Terminated after $lastEffectiveLimit iterations.")
        return buildErrorResponse(
            "AI_LOOP_LIMIT_REACHED: The task could not be completed within the execution limit of $lastEffectiveLimit iteration(s)."
        )
        } finally {
            ToolActivityHub.clearInferenceStep()
        }
    }

    private fun formatToolStepLabel(toolCallObj: Map<String, Any?>): String {
        val rawName = toolCoordinator?.extractToolName(toolCallObj).orEmpty()
            .ifBlank {
                toolCallObj["name"]?.toString()
                    ?: toolCallObj["plugin"]?.toString()
                    ?: toolCallObj["method"]?.toString()
                    ?: "tool"
            }
        val args = toolCoordinator?.extractArguments(toolCallObj).orEmpty()
        val action = (args["action"] as? String)?.trim()?.lowercase().orEmpty()
        val lower = rawName.lowercase()
        val friendly = when {
            lower.contains("workflow") || lower.contains("plan") -> when (action) {
                "create_plan", "create", "start" -> "Creating plan..."
                "complete_plan", "complete", "finish" -> "Completing plan..."
                else -> "Updating plan..."
            }
            lower.contains("profile") -> when (action) {
                "ask_user", "prompt_user" -> "Requesting user input..."
                "save_field", "save_fields", "save" -> "Saving profile info..."
                else -> "Checking profile..."
            }
            lower.contains("browser") || lower.contains("web") -> when (action) {
                "navigate", "open", "goto" -> {
                    val host = (args["url"] as? String)?.let { com.reveila.tools.browser.CookieJar.extractDomain(it) }.orEmpty()
                    if (host.isNotBlank()) "Opening $host..." else "Opening webpage..."
                }
                "search", "web_search", "find" -> "Searching the web..."
                "login", "autofill", "signin", "inject_login" -> {
                    val host = (args["domain"] as? String ?: args["url"] as? String)?.let { com.reveila.tools.browser.CookieJar.extractDomain(it) }.orEmpty()
                    if (host.isNotBlank()) "Signing into $host..." else "Signing in..."
                }
                "click" -> "Clicking on page..."
                "type", "fill" -> "Filling form field..."
                "submit" -> "Submitting form..."
                "snapshot", "status", "read" -> "Inspecting webpage..."
                "back" -> "Navigating back..."
                "reload", "refresh" -> "Reloading webpage..."
                else -> "Browsing web..."
            }
            lower.contains("knowledge") || lower.contains("vault") -> "Searching Knowledge Vault..."
            lower.contains("terminal") || lower.contains("shell") || lower.contains("script") -> "Running terminal..."
            lower.contains("download") -> "Downloading file..."
            lower.contains("secret") || lower.contains("password") -> "Checking credentials..."
            else -> "Running ${rawName.replace('_', ' ')}..."
        }
        return friendly
    }

    /**
     * Handles tool execution with Dual-Model consensus verification, secret/permission gating, and security perimeter enforcement.
     */
    private fun handleGuardedToolCall(
        session: AgentSession,
        toolCallObj: Map<String, Any?>,
        intent: String,
        traceId: String,
        actorId: String = TraceContextHolder.getContext()?.actorId.orEmpty().ifBlank { "local-user" },
        preferredProviderName: String? = null,
        remainingCalls: List<Map<String, Any?>> = emptyList(),
        accumulatedResults: String = "",
        originalReasoning: String = ""
    ): String {
        val coordinator = toolCoordinator
        var pluginId = coordinator?.extractToolName(toolCallObj).orEmpty()
        if (pluginId.isEmpty()) {
            pluginId = toolCallObj["plugin"]?.toString()
                ?: toolCallObj["name"]?.toString()
                ?: ""
        }

        @Suppress("UNCHECKED_CAST")
        val argsMap = coordinator?.extractArguments(toolCallObj)
            ?: ((toolCallObj["arguments"] as? Map<String, Any?>)?.toMutableMap() ?: mutableMapOf()).also { m ->
                if (toolCallObj.containsKey("method") && !m.containsKey("method")) {
                    m["method"] = toolCallObj["method"]
                }
            }

        // Dual-Model Governance Audit (Slide 5: If ChatGPT is compromised, Gemini catches it)
        // Built-in read-only Knowledge Vault inspection (listing/searching/reading the user's own
        // configured Reference Documents) does not require a secondary LLM audit round-trip.
        val isReadOnlyVaultInspection = pluginId.equals("knowledge_vault", ignoreCase = true) && run {
            val action = argsMap["action"]?.toString()?.trim()?.lowercase().orEmpty()
            action.isEmpty() || action in setOf(
                "list_files", "list_folders", "search", "read_file", "read", "grep",
                "search_document", "search_file", "find_in_file", "analyze_folder", "recent_changes", "stats"
            )
        }
        val iv = intentValidator
        if (iv != null && governancePolicy.dualModelAuditingEnabled && !isReadOnlyVaultInspection) {
            val auditContext = "Policy: ${governancePolicy.policyName}; User-requested tool execution for $pluginId"
            val safe = iv.performSafetyAudit(pluginId, argsMap.toString(), auditContext)
            if (!safe) {
                logger.warning("[Fabric] Dual-Model safety audit rejected invocation of $pluginId with args: $argsMap")
                recordAuditLog("DUAL_MODEL_AUDIT_REJECTED", "Plugin: $pluginId, Args: $argsMap")
                throw SecurityException("Governance audit rejected tool invocation of $pluginId as unsafe.")
            }
        }

        if (coordinator != null && coordinator.isRegisteredTool(pluginId)) {
            val result = coordinator.authorizeAndExecute(
                toolCallObj = toolCallObj,
                session = session,
                actorId = actorId,
                preferredProviderName = preferredProviderName,
                requireInteractiveAuth = true,
                remainingCalls = remainingCalls,
                accumulatedResults = accumulatedResults,
                originalReasoning = originalReasoning
            )
            val compactToolResult = stripRawBrowserSnapshot(result)
            session.chatMemory.add(ReveilaMessage.tool("Tool [$pluginId] returned: $compactToolResult", spaceId = session.spaceId))
            return result
        }

        return handleToolCall(session, toolCallObj, intent)
    }

    // =========================================================================
    // Live Tool Activity, User Takeover & Interactive Authorization Endpoints
    // =========================================================================

    private fun attachToolMetadataToLastAssistantMessage(
        session: AgentSession,
        responseMap: Map<String, Any?>,
        attachmentMap: Map<String, Any?>
    ) {
        val allMsgs = session.chatMemory.messages().toMutableList()
        val lastAssistantIdx = allMsgs.indexOfLast { it.role == LlmRole.ASSISTANT }
        if (lastAssistantIdx < 0) return
        val existing = allMsgs[lastAssistantIdx]
        val interpreted = interpretAiResponse(responseMap).ifBlank { existing.content }
        val wrapped = JsonUtil.toJsonString(
            mapOf(
                "answer" to interpreted,
                "status" to (responseMap[STATUS] ?: Constants.AI_STATUS_COMPLETED),
                "toolAttachment" to attachmentMap
            )
        )
        allMsgs[lastAssistantIdx] = existing.copy(content = wrapped)
        session.chatMemory.replaceMessages(allMsgs)
    }

    open fun getToolActivitySnapshotJson(): String = ToolActivityHub.getSnapshotJson()

    open fun getBrowserConfigJson(): String {
        return toolCoordinator?.getBrowserConfigJson()
            ?: JsonUtil.toJsonString(mapOf("defaultSearchUrl" to "", "presets" to emptyList<Any>()))
    }

    open fun saveBrowserConfigJson(defaultSearchUrl: String): String {
        return toolCoordinator?.saveBrowserConfigJson(defaultSearchUrl)
            ?: JsonUtil.toJsonString(mapOf("defaultSearchUrl" to defaultSearchUrl.trim()))
    }

    @JvmOverloads
    open fun resolvePendingToolAuthorizationJson(
        requestId: String,
        decision: String,
        username: String = "",
        password: String = "",
        secretKey: String = "",
        secretValue: String = "",
        editedScript: String = ""
    ): String {
        val coordinator = toolCoordinator
            ?: return JsonUtil.toJsonString(mapOf("error" to "Tool coordinator not initialized."))
        val resolution = coordinator.resolvePendingAuthorization(
            requestId = requestId,
            decision = decision,
            approverId = TraceContextHolder.getContext()?.actorId?.takeIf { it.isNotBlank() } ?: "local-user",
            username = username,
            password = password,
            secretKey = secretKey,
            secretValue = secretValue,
            editedScript = editedScript
        )
        if (!resolution.found || resolution.pendingExecution == null) {
            return JsonUtil.toJsonString(
                mapOf(
                    "answer" to resolution.message,
                    "status" to Constants.AI_STATUS_FAILED,
                    "snapshot" to ToolActivityHub.getSnapshotJson()
                )
            )
        }

        val pending = resolution.pendingExecution
        val session = orchestrationService?.getOrCreateSpaceSession(
            spaceId = pending.spaceId,
            spaceName = pending.spaceId,
            preferredSessionId = pending.sessionId
        ) ?: return JsonUtil.toJsonString(
            mapOf(
                "answer" to if (resolution.approved) resolution.toolOutput else resolution.message,
                "status" to if (resolution.approved) Constants.AI_STATUS_COMPLETED else Constants.AI_STATUS_FAILED
            )
        )

        val traceId = pending.view.traceId.ifBlank { Uuid.randomUuid() }
        val dummyPlugin = Plugin(
            sessionId = traceId,
            name = COMPONENT_NAME,
            tenantId = context?.properties?.getProperty("tenant-id", "default-tenant") ?: "default-tenant",
            traceId = traceId,
            actorId = pending.actorId,
            actorType = "USER"
        )

        if (!resolution.approved) {
            session.addMessage(ReveilaMessage.assistant(resolution.message, spaceId = session.spaceId))
            sessionManager?.saveSession(session.sessionId, session)
            return JsonUtil.toJsonString(
                mapOf(
                    "answer" to resolution.message,
                    "status" to Constants.AI_STATUS_FAILED,
                    "sessionId" to session.sessionId,
                    "spaceId" to session.spaceId
                )
            )
        }

        val combinedResults = StringBuilder(pending.accumulatedResults)
        combinedResults.append("\n- Tool: ").append(pending.view.toolName)
            .append("\n  Result: ").append(resolution.toolOutput)

        // Continue any queued subsequent tool calls before resuming the LLM loop
        if (pending.remainingCalls.isNotEmpty()) {
            try {
                for ((idx, nextCall) in pending.remainingCalls.withIndex()) {
                    val tailCalls = pending.remainingCalls.drop(idx + 1)
                    val nextOut = handleGuardedToolCall(
                        session = session,
                        toolCallObj = nextCall,
                        intent = "resumed_after_approval",
                        traceId = traceId,
                        actorId = pending.actorId,
                        preferredProviderName = pending.preferredProviderName,
                        remainingCalls = tailCalls,
                        accumulatedResults = combinedResults.toString(),
                        originalReasoning = pending.originalReasoning
                    )
                    val label = nextCall["name"]?.toString() ?: nextCall["plugin"]?.toString() ?: "tool"
                    combinedResults.append("\n- Tool: ").append(label).append("\n  Result: ").append(nextOut)
                }
            } catch (secEx: SecurityException) {
                if (secEx.message?.startsWith("APPROVAL_REQUIRED") == true) {
                    sessionManager?.saveSession(session.sessionId, session)
                    return JsonUtil.toJsonString(
                        mapOf(
                            "answer" to "Additional tool authorization required.",
                            "status" to Constants.AI_STATUS_ESCALATE,
                            "waitingForUser" to true,
                            "sessionId" to session.sessionId,
                            "spaceId" to session.spaceId
                        )
                    )
                }
            }
        }

        if (ToolActivityHub.getSnapshot().browser.waitingForUser) {
            sessionManager?.saveSession(session.sessionId, session)
            val browserSnap = ToolActivityHub.getSnapshot().browser
            coordinator.recordPausedBrowserContinuation(
                ReveilaToolCoordinator.PausedBrowserContinuation(
                    sessionId = session.sessionId,
                    spaceId = session.spaceId,
                    actorId = pending.actorId,
                    preferredProviderName = pending.preferredProviderName,
                    traceId = traceId,
                    originalReasoning = pending.originalReasoning,
                    pausedAtUrl = browserSnap.url
                )
            )
            return JsonUtil.toJsonString(
                mapOf(
                    "answer" to "Browser requires manual verification at ${browserSnap.url} (${browserSnap.takeoverReason}). Tap the Live Browser preview to complete and return control.",
                    "status" to Constants.AI_STATUS_ESCALATE,
                    "waitingForUser" to true,
                    "sessionId" to session.sessionId,
                    "spaceId" to session.spaceId
                )
            )
        }

        val compactToolMsg = stripRawBrowserSnapshot(combinedResults.toString())
        session.addMessage(ReveilaMessage.tool("Authorized tool execution returned: $compactToolMsg", spaceId = session.spaceId))
        val resumePrompt = "Authorized tool execution finished with results: $combinedResults | Original reasoning: ${pending.originalReasoning} | Continue and provide the next step or final response."
        val resumeSafetyRules = getInstructionStore().getActiveSafetyInstructions(
            tenantId = resolveTenantId(session),
            userId = resolveUserId(session, explicitUserId = pending.actorId),
            spaceId = session.spaceId
        )
        val loopResult = executeAgenticLoop(
            session = session,
            initialIntentBuffer = resumePrompt,
            effectivePreferredProvider = pending.preferredProviderName,
            traceId = traceId,
            actorId = pending.actorId,
            dummyPlugin = dummyPlugin,
            responseValidator = AiResponseValidator(governancePolicy, resumeSafetyRules),
            persistInitialUserTurn = false
        )
        val answer = interpretAiResponse(loopResult)
        return JsonUtil.toJsonString(
            mapOf(
                "answer" to answer,
                "status" to (loopResult[STATUS] ?: Constants.AI_STATUS_COMPLETED),
                "waitingForUser" to ((loopResult[STATUS]?.toString()?.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true) == true) ||
                    ToolActivityHub.getSnapshot().waitingForUserInput),
                "sessionId" to session.sessionId,
                "spaceId" to session.spaceId,
                "toolOutput" to resolution.toolOutput
            )
        )
    }

    /**
     * Resumes a paused multi-step agent loop after the user finishes manual interaction
     * (e.g., signing in on a JS SPA, creating an account, or solving a CAPTCHA) in the Live Browser
     * and clicks "Return Control to Agent".
     */
    @JvmOverloads
    open fun resumeAfterBrowserTakeoverJson(
        userNote: String = ""
    ): String {
        val coordinator = toolCoordinator
            ?: return JsonUtil.toJsonString(mapOf("resumed" to false, "answer" to ""))
        val paused = coordinator.consumePausedBrowserContinuation()
        val (fallbackSpaceId, fallbackSessionId) = coordinator.getActiveSessionContext()
        val (_, fallbackActorId) = coordinator.getActiveIdentityContext()
        val browserSnap = ToolActivityHub.getSnapshot().browser

        val continuation = paused ?: run {
            if (browserSnap.url.isBlank()) {
                return JsonUtil.toJsonString(mapOf("resumed" to false, "answer" to ""))
            }
            ReveilaToolCoordinator.PausedBrowserContinuation(
                sessionId = fallbackSessionId,
                spaceId = fallbackSpaceId,
                actorId = fallbackActorId,
                preferredProviderName = coordinator.getActivePreferredProviderName(),
                traceId = Uuid.randomUuid(),
                originalReasoning = "User manually took over the Live Browser, navigated/verified the page, and returned control to continue the current request.",
                pausedAtUrl = browserSnap.url
            )
        }

        val session = orchestrationService?.getOrCreateSpaceSession(
            spaceId = continuation.spaceId,
            spaceName = AgentSession.displayNameForSpace(continuation.spaceId, null),
            preferredSessionId = continuation.sessionId
        ) ?: return JsonUtil.toJsonString(mapOf("resumed" to false, "answer" to ""))

        coordinator.workflowPlanStore.markResumed(
            spaceId = session.spaceId,
            sessionId = session.sessionId,
            note = "User returned control from Live Browser"
        )?.let { ToolActivityHub.updateWorkflowRun(it) }

        val pageSummary = buildString {
            append("The user has completed manual interaction in the Live Browser and returned control to you.\n")
            if (userNote.isNotBlank()) append("User note: $userNote\n")
            append("Current browser URL: ${browserSnap.url.ifBlank { continuation.pausedAtUrl }}\n")
            if (browserSnap.title.isNotBlank()) append("Page title: ${browserSnap.title}\n")
            if (browserSnap.contentPreview.isNotBlank()) {
                append("Visible page excerpt: ${browserSnap.contentPreview.take(1200)}\n")
            }
            append("Original reasoning before pause: ${continuation.originalReasoning}\n")
            append("Inspect the updated page (use virtual_browser snapshot if needed) and continue executing the remaining workflow steps until verified completion.")
        }

        val dummyPlugin = Plugin(
            sessionId = continuation.traceId,
            name = COMPONENT_NAME,
            tenantId = context?.properties?.getProperty("tenant-id", "default-tenant") ?: "default-tenant",
            traceId = continuation.traceId,
            actorId = continuation.actorId,
            actorType = "USER"
        )
        val resumeSafetyRules = getInstructionStore().getActiveSafetyInstructions(
            tenantId = resolveTenantId(session),
            userId = resolveUserId(session, explicitUserId = continuation.actorId),
            spaceId = session.spaceId
        )
        session.addMessage(ReveilaMessage.tool(pageSummary, spaceId = session.spaceId))
        val loopResult = executeAgenticLoop(
            session = session,
            initialIntentBuffer = pageSummary,
            effectivePreferredProvider = continuation.preferredProviderName,
            traceId = continuation.traceId,
            actorId = continuation.actorId,
            dummyPlugin = dummyPlugin,
            responseValidator = AiResponseValidator(governancePolicy, resumeSafetyRules),
            persistInitialUserTurn = false
        )
        val answer = interpretAiResponse(loopResult)
        return JsonUtil.toJsonString(
            mapOf(
                "resumed" to true,
                "answer" to answer,
                "status" to (loopResult[STATUS] ?: Constants.AI_STATUS_COMPLETED),
                "waitingForUser" to ((loopResult[STATUS]?.toString()?.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true) == true) ||
                    ToolActivityHub.getSnapshot().waitingForUserInput),
                "sessionId" to session.sessionId,
                "spaceId" to session.spaceId
            )
        )
    }

    @JvmOverloads
    open fun cancelActiveWorkflowJson(
        spaceId: String = "",
        sessionId: String = ""
    ): String {
        val coordinator = toolCoordinator ?: return ToolActivityHub.getSnapshotJson()
        return coordinator.cancelActiveWorkflow(spaceId = spaceId, sessionId = sessionId)
    }

    @JvmOverloads
    open fun browserUserActionJson(
        action: String,
        url: String = "",
        target: String = "",
        text: String = "",
        form: String = "",
        cookieHeader: String = "",
        rawHtml: String = ""
    ): String {
        return toolCoordinator?.handleBrowserUserAction(action, url, target, text, form, cookieHeader, rawHtml)
            ?: ToolActivityHub.getSnapshotJson()
    }

    @JvmOverloads
    open fun terminalUserActionJson(
        action: String,
        script: String = "",
        workingDir: String = ""
    ): String {
        return toolCoordinator?.handleTerminalUserAction(action, script, workingDir)
            ?: ToolActivityHub.getSnapshotJson()
    }

    @JvmOverloads
    open fun downloadUserActionJson(
        action: String,
        downloadId: String = ""
    ): String {
        return toolCoordinator?.handleDownloadUserAction(action, downloadId)
            ?: ToolActivityHub.getSnapshotJson()
    }

    @JvmOverloads
    open fun secretVaultUserActionJson(
        action: String,
        key: String = "",
        value: String = "",
        category: String = "GENERAL",
        domain: String = "",
        username: String = ""
    ): String {
        return toolCoordinator?.handleSecretVaultUserAction(action, key, value, category, domain, username)
            ?: JsonUtil.toJsonString(mapOf("error" to "Secret vault coordinator unavailable"))
    }

    /**
     * Sliding context window management: compacts and summarizes older messages
     * for the session's active Space when message limit is exceeded, replacing raw
     * pre-window turns in the database with the latest summary + recent turns.
     */
    private fun isVisibleConversationTurn(msg: ReveilaMessage): Boolean {
        if (msg.role != LlmRole.USER && msg.role != LlmRole.ASSISTANT) return false
        val body = msg.content.trim()
        if (body.startsWith("The AI has requested to call tools") ||
            body.startsWith("Authorized tool execution finished with results:")
        ) {
            return false
        }
        return true
    }

    private fun enforceSlidingWindow(
        session: AgentSession,
        preferredProviderName: String? = null
    ) {
        val preferredWorker = preferredProviderName
            ?.takeIf { it.isNotBlank() }
            ?.let { llmFactory?.getProvider(it) }
        val worker = preferredWorker ?: llmFactory?.getActiveProvider()
        val effectiveName = preferredProviderName?.takeIf { it.isNotBlank() } ?: worker?.getName().orEmpty()
        val isOnDevice = effectiveName.contains("On-Device", ignoreCase = true)
        val maxMsgs = if (isOnDevice) {
            6
        } else {
            (orchestrationService?.getMaxMessages() ?: 50).coerceAtLeast(30)
        }
        val spaceId = session.spaceId
        val messages = session.messagesForSpace(spaceId)
        val visibleTurns = messages.filter { isVisibleConversationTurn(it) }

        if (visibleTurns.size > maxMsgs) {
            val baseKeepCount = if (isOnDevice) {
                (maxMsgs / 2).coerceIn(2, 6)
            } else {
                (maxMsgs / 2).coerceIn(12, 24)
            }
            var keepCount = baseKeepCount.coerceAtMost(visibleTurns.size)
            if (!isOnDevice && keepCount < visibleTurns.size &&
                visibleTurns[visibleTurns.size - keepCount].role == LlmRole.ASSISTANT &&
                visibleTurns[visibleTurns.size - keepCount - 1].role == LlmRole.USER
            ) {
                keepCount += 1
            }
            val toSummarize = visibleTurns.dropLast(keepCount)
            val recentTurns = visibleTurns.takeLast(keepCount)
            val priorSummary = messages.lastOrNull {
                AgentSession.isConversationSummaryMessage(it.role, it.content)
            }?.let { AgentSession.extractConversationSummaryBody(it.content) }
                ?.takeIf { it.isNotBlank() }
                ?: session.summary

            val summary = try {
                if (worker != null) {
                    val historyDump = buildString {
                        if (priorSummary.isNotBlank()) {
                            appendLine("Previous summary: ${sanitizeTextForSummary(priorSummary)}")
                        }
                        toSummarize.forEach { msg ->
                            val cleanBody = sanitizeTextForSummary(msg.content())
                            if (cleanBody.isNotBlank() &&
                                !cleanBody.startsWith("The AI has requested to call tools") &&
                                !cleanBody.startsWith("Authorized tool execution finished with results:")
                            ) {
                                appendLine("${msg.role().name}: $cleanBody")
                            }
                        }
                    }.trim()

                    val summaryReq = LlmRequest.builder()
                        .addMessage(
                            ReveilaMessage.system(
                                "Summarize the conversation into 2-3 concise Markdown bullet points, preserving key facts, decisions, and pending questions. Return ONLY human-readable Markdown bullets — NEVER return JSON, tool call envelopes, or code fences."
                            )
                        )
                        .addMessage(ReveilaMessage.user(historyDump))
                        .build()

                    val rawSummary = worker.invoke(summaryReq).content?.trim()
                    val cleanSummary = rawSummary?.let { sanitizeTextForSummary(it) }?.takeIf { it.isNotBlank() }
                    cleanSummary ?: buildExtractiveSpaceSummary(session.spaceName, toSummarize, priorSummary)
                } else {
                    buildExtractiveSpaceSummary(session.spaceName, toSummarize, priorSummary)
                }
            } catch (e: Exception) {
                logger.warning("[Fabric] LLM summary fallback used while compacting window: ${e.message}")
                buildExtractiveSpaceSummary(session.spaceName, toSummarize, priorSummary)
            }

            val firstRecentTs = recentTurns.firstOrNull()?.timestamp?.takeIf { it > 0L }
                ?: PlatformSystem.currentTimeMillis()
            val summaryTs = (firstRecentTs - 1L).coerceAtLeast(1L)

            session.updateSummary(summary)
            session.chatMemory.clear()
            session.addMessage(
                ReveilaMessage.system(
                    "${AgentSession.CONVERSATION_SUMMARY_PREFIX} $summary",
                    spaceId = spaceId,
                    timestamp = summaryTs
                )
            )
            recentTurns.forEach { session.addMessage(it.withSpace(spaceId)) }
            sessionManager?.saveSession(session.sessionId, session)
            try {
                ChatHistoryArchiveWriter.archiveCompactedTurns(
                    properties = context?.properties,
                    spaceId = spaceId,
                    spaceName = session.spaceName,
                    sessionId = session.sessionId,
                    compactedSummary = summary,
                    compactedTurns = toSummarize
                )
            } catch (archiveEx: Exception) {
                logger.warning("[Fabric] Failed to archive compacted chat turns: ${archiveEx.message}")
            }
            logger.info("[Fabric] Sliding context window activated for space [$spaceId]: compacted ${toSummarize.size} turns into concise summary (kept ${recentTurns.size} recent turns).")
        }
    }

    /**
     * Builds the Space-filtered chat history and Space summary for LLM prompt context.
     * Guarantees messages from unrelated Spaces are excluded before invoking any LLM.
     */
    internal fun resolveRoutingPromptWithSessionContext(
        session: AgentSession?,
        currentPrompt: String
    ): String {
        if (session == null) return currentPrompt
        val recent = try {
            buildSpaceContextMessages(session, maxHistoryMessages = 4)
        } catch (_: Exception) {
            emptyList()
        }
        val lastUser = recent.lastOrNull {
            it.role.toString().equals("user", ignoreCase = true) &&
                !it.content.trim().equals(currentPrompt.trim(), ignoreCase = true)
        }?.content
        val lastAssistant = recent.lastOrNull {
            it.role.toString().equals("assistant", ignoreCase = true)
        }?.content
        return TaskCapabilityRouter.buildContextAwareRoutingPrompt(
            currentPrompt = currentPrompt,
            recentUserPrompt = lastUser,
            recentAssistantReply = lastAssistant
        )
    }

    internal fun buildSpaceContextMessages(session: AgentSession, maxHistoryMessages: Int): List<ReveilaMessage> {
        val targetSpaceId = AgentSession.normalizeSpaceId(session.spaceId)
        val priorSpaceMessages = sessionManager
            ?.getFilteredMessagesForSpace(
                spaceId = targetSpaceId,
                excludeSessionId = session.sessionId,
                maxMessages = 40
            )
            .orEmpty()
        val currentSpaceMessages = session.messagesForSpace(targetSpaceId)

        val resetWatermark = maxOf(
            session.getContextResetAt(),
            sessionManager?.getSpaceContextResetAt(targetSpaceId) ?: 0L
        )
        val allFiltered = (priorSpaceMessages + currentSpaceMessages).filter { msg ->
            (msg.spaceId == null || AgentSession.normalizeSpaceId(msg.spaceId) == targetSpaceId) &&
                !AgentSession.isContextResetMessage(msg.role, msg.content) &&
                (resetWatermark <= 0L || msg.timestamp > resetWatermark)
        }

        val persistedSummary = if (resetWatermark > 0L) {
            // Only use summary if it was updated strictly after the context reset
            session.summary
        } else {
            session.summary.ifBlank {
                sessionManager?.getSpaceSummary(targetSpaceId).orEmpty()
            }
        }

        val conversationTurns = allFiltered.filterNot { msg ->
            AgentSession.isConversationSummaryMessage(msg.role, msg.content)
        }
        val embeddedSummary = allFiltered.lastOrNull { msg ->
            AgentSession.isConversationSummaryMessage(msg.role, msg.content)
        }?.content

        val recentTurns: List<ReveilaMessage>
        val olderTurns: List<ReveilaMessage>
        if (maxHistoryMessages > 0 && conversationTurns.size > maxHistoryMessages) {
            olderTurns = conversationTurns.dropLast(maxHistoryMessages)
            recentTurns = conversationTurns.takeLast(maxHistoryMessages)
        } else {
            olderTurns = emptyList()
            recentTurns = conversationTurns
        }

        val effectiveSummary = when {
            persistedSummary.isNotBlank() -> persistedSummary
            !embeddedSummary.isNullOrBlank() -> AgentSession.extractConversationSummaryBody(embeddedSummary)
            olderTurns.isNotEmpty() -> buildExtractiveSpaceSummary(session.spaceName, olderTurns)
            else -> ""
        }

        val contextMessages = mutableListOf<ReveilaMessage>()
        if (effectiveSummary.isNotBlank()) {
            contextMessages.add(
                ReveilaMessage.system(
                    "Earlier conversation summary for Space '${session.spaceName}': $effectiveSummary",
                    spaceId = targetSpaceId
                )
            )
        }
        contextMessages.addAll(recentTurns.map { sanitizeMessageForLlmContext(it) })
        return contextMessages
    }

    /**
     * Strips persisted UI-only metadata (such as `toolAttachment` / `rawHtml`) from historical
     * assistant messages before sending conversation history back to an LLM provider.
     */
    private fun sanitizeMessageForLlmContext(msg: ReveilaMessage): ReveilaMessage {
        if (msg.role != LlmRole.ASSISTANT) return msg
        val raw = msg.content.trim()
        if (!raw.contains("\"toolAttachment\"") && raw.length <= 4000) return msg
        val clean = sanitizeTextForSummary(raw)
        return if (clean.isNotBlank()) msg.copy(content = clean.take(4000)) else msg.copy(content = raw.take(4000))
    }

    private fun sanitizeTextForSummary(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("```json").removePrefix("```markdown").removePrefix("```")
            .removeSuffix("```").trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                val parsed = JsonUtil.parseJsonStringToMap(trimmed)
                val extracted = (parsed["summary"] as? String)?.takeIf { it.isNotBlank() && it != "null" }
                    ?: (parsed["answer"] as? String)?.takeIf { it.isNotBlank() && it != "null" }
                    ?: (parsed["result"] as? String)?.takeIf { it.isNotBlank() && it != "null" }
                    ?: (parsed["reasoning"] as? String)?.takeIf { it.isNotBlank() && it != "null" }
                if (!extracted.isNullOrBlank()) {
                    return extracted.trim()
                }
            } catch (_: Exception) {
            }
        }
        return trimmed
    }

    private fun buildExtractiveSpaceSummary(
        spaceName: String,
        olderTurns: List<ReveilaMessage>,
        priorSummary: String = ""
    ): String {
        val recentBullets = mutableListOf<String>()
        olderTurns
            .filter { it.role == LlmRole.USER || it.role == LlmRole.ASSISTANT }
            .takeLast(6)
            .forEach { msg ->
                val clean = sanitizeTextForSummary(msg.content)
                if (clean.isNotBlank() &&
                    !clean.startsWith("The AI has requested to call tools") &&
                    !clean.startsWith("Authorized tool execution finished with results:") &&
                    !clean.startsWith("{") &&
                    !clean.startsWith("```")
                ) {
                    val prefix = if (msg.role == LlmRole.USER) "**User:**" else "**Aegis:**"
                    val clipped = clean.replace(Regex("\\s+"), " ").trim().take(160)
                    recentBullets.add("- $prefix $clipped")
                }
            }
        // Keep rolling summary recency-first: only carry up to 2 recent lines from priorSummary
        // when we have fewer than 4 fresh bullets so ancient unrelated topics naturally roll off.
        val combined = mutableListOf<String>()
        if (recentBullets.size < 4) {
            val priorLines = sanitizeTextForSummary(priorSummary)
                .lines()
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.startsWith("{") && !it.startsWith("```") }
                .takeLast((4 - recentBullets.size).coerceAtMost(2))
            combined.addAll(priorLines)
        }
        combined.addAll(recentBullets)
        return combined.takeLast(6).joinToString("\n").ifBlank { "Continued session in $spaceName" }
    }

    open fun delegate(parent: Plugin, targetIntent: String, taskArguments: Map<String, Any?>): Any? {
        val childPluginId = "plugin-" + Uuid.randomUuid().substring(0, 4)
        val child = parent.deriveChild(childPluginId)

        val parentContext = sessionManager?.getContext(parent.traceId) ?: emptyMap()
        sessionManager?.saveContext(child.traceId, parentContext)

        var activePerimeter: SecurityPerimeter? = null
        val manifest = metadataRegistry?.getManifest(childPluginId)
        if (manifest != null) {
            activePerimeter = manifest.defaultPerimeter()
        }

        // Trace Propagation across sub-agent hierarchy
        flightRecorder?.recordStep(
            parent,
            "DELEGATE_TASK",
            mapOf(
                "childPlugin" to childPluginId,
                "childTraceId" to child.traceId,
                "targetIntent" to targetIntent
            )
        )

        val delegateCall = ToolCall()
        delegateCall.functionName = childPluginId
        delegateCall.arguments = taskArguments

        val metaInfo = mutableMapOf<String, Any?>()
        metaInfo["traceId"] = child.traceId
        metaInfo["spanId"] = child.spanId
        metaInfo["parentSpanId"] = child.parentSpanId
        metaInfo["actorId"] = child.actorId
        metaInfo["actorType"] = child.actorType
        metaInfo[AgentSession.ID] = parent.sessionId

        val result = bridge?.invoke(delegateCall, activePerimeter, targetIntent, metaInfo)
            ?: return "DELEGATION_FAILED: Bridge not available"

        if (result.status() == InvocationResult.Status.PENDING_APPROVAL) {
            return "DELEGATION_PAUSED: ${result.message()} Approval required at: ${result.callbackUrl()}"
        }

        return result.data()
    }

    @Throws(Exception::class)
    override fun onStop() {
    }

    private fun tryHandleTaskCreationIntent(session: AgentSession, intent: String): Map<String, Any?>? {
        val lower = intent.lowercase().trim()
        val hasCreateVerb = lower.contains("create ") || lower.contains("schedule ") || lower.contains("add ") || lower.contains("set up ")
        val hasTaskNoun = lower.contains("task") || lower.contains("repeating") || lower.contains("recurring") || lower.contains("daily") || lower.contains("hourly") || lower.contains("weekly")
        if (!hasCreateVerb || !hasTaskNoun || !lower.contains("task")) {
            return null
        }

        val frequency = when {
            lower.contains("hourly") || lower.contains("every hour") -> "hourly"
            lower.contains("weekly") || lower.contains("every week") -> "weekly"
            lower.contains("15 min") || lower.contains("every 15") -> "every 15m"
            else -> "daily"
        }

        // Extract schedule time like "8:00 AM", "08:00", "9pm", etc.
        val timeRegex = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?\b""", RegexOption.IGNORE_CASE)
        var scheduleTime = "08:00"
        val afterAt = lower.substringAfter(" at ", "")
        val timeMatch = (if (afterAt.isNotBlank()) timeRegex.find(afterAt) else null) ?: timeRegex.find(lower)
        if (timeMatch != null) {
            var hour = timeMatch.groupValues[1].toIntOrNull() ?: 8
            val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
            val ampm = timeMatch.groupValues[3].lowercase()
            if (ampm.startsWith("p") && hour in 1..11) hour += 12
            if (ampm.startsWith("a") && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                scheduleTime = hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
            }
        }

        // Extract core action/prompt after "task to ..." or "task: ..."
        var actionPrompt = intent
            .replace(Regex("""^(?:please\s+)?(?:create|schedule|add|set\s+up)\s+(?:a\s+|an\s+)?(?:daily|hourly|weekly|repeating|recurring|\s)*task\s+(?:to\s+|that\s+|for\s+|:\s*)?""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+at\s+\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.m\.|p\.m\.)?\b.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', '!')
        if (actionPrompt.isBlank()) {
            actionPrompt = intent.trim()
        }

        val titleWords = actionPrompt
            .replace(Regex("""^(?:show\s+me\s+(?:the\s+)?|find\s+(?:the\s+)?|check\s+(?:the\s+)?|summarize\s+(?:the\s+)?)""", RegexOption.IGNORE_CASE), "")
            .split(Regex("""\s+"""))
            .take(5)
            .joinToString(" ") { w -> w.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() } }
            .ifBlank { "Scheduled Task" }

        val requiresApproval = lower.contains("approval") || lower.contains("confirm")

        return try {
            val autoProxy = context?.getProxy("AutonomousAgent")
            val autoAgent = (autoProxy?.getInstance() as? AutonomousAgent) ?: autoProxy as? AutonomousAgent
            val createdJson = if (autoAgent != null) {
                autoAgent.createTask(
                    title = titleWords,
                    prompt = actionPrompt,
                    frequency = frequency,
                    scheduleTime = scheduleTime,
                    requiresApproval = requiresApproval
                )
            } else {
                // Direct fallback if AutonomousAgent proxy is not yet resolved
                val fs = PlatformFileSystem()
                val home = context?.properties?.getProperty("system.home") ?: "."
                val tasksDir = fs.resolve(home, "tasks")
                if (!fs.exists(tasksDir)) fs.createDirectories(tasksDir)
                val slug = titleWords.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "scheduled-task" }
                val filePath = fs.resolve(tasksDir, "$slug.json")
                val map = linkedMapOf<String, Any?>(
                    "taskId" to slug,
                    "title" to titleWords,
                    "intent" to "autonomous.task",
                    "prompt" to actionPrompt,
                    "frequency" to frequency,
                    "scheduleTime" to scheduleTime,
                    "enabled" to true,
                    "status" to if (requiresApproval) "WAITING_APPROVAL" else "ACTIVE",
                    "requiresApproval" to requiresApproval,
                    "createdAt" to PlatformSystem.currentTimeMillis(),
                    "lastRunAt" to 0L,
                    "lastResult" to "Scheduled ($frequency at $scheduleTime)."
                )
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(map), append = false)
                JsonUtil.toJsonString(map)
            }

            val createdMap = JsonUtil.parseJsonStringToMap(createdJson)
            val taskId = createdMap["taskId"]?.toString() ?: "scheduled-task"
            val statusStr = createdMap["status"]?.toString() ?: "ACTIVE"

            session.addMessage(ReveilaMessage.user(intent, spaceId = session.spaceId))
            val summaryMsg = buildString {
                appendLine("Created repeating task in \${REVEILA_HOME}/tasks/$taskId.json:")
                appendLine("• Title: $titleWords")
                appendLine("• ID: $taskId")
                appendLine("• Schedule: ${frequency.uppercase()} at $scheduleTime")
                appendLine("• Status: $statusStr")
                appendLine("• Prompt: \"$actionPrompt\"")
                append("Open the Tasks tab to monitor, run, edit, approve, or stop this task.")
            }
            session.addMessage(ReveilaMessage.assistant(summaryMsg, spaceId = session.spaceId))
            sessionManager?.saveSession(session.sessionId, session)
            recordAuditLog("TASK_CREATED_FROM_CHAT", "Task [$taskId] ($titleWords) scheduled $frequency at $scheduleTime")

            mapOf(
                STATUS to Constants.AI_STATUS_COMPLETED,
                REASONING to "Created task definition $taskId.json in tasks folder",
                RESULT to summaryMsg,
                CONFIDENCE_SCORE to 0.99
            )
        } catch (e: Exception) {
            logger.warning("Failed to create task from chat intent: ${e.message}")
            null
        }
    }

    private fun isConnectivityOrTimeoutMessage(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val lower = message.lowercase()
        return lower.contains("unknownhostexception") ||
            lower.contains("sockettimeoutexception") ||
            lower.contains("connectexception") ||
            lower.contains("noroutetohostexception") ||
            lower.contains("socketexception") ||
            lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("unreachable") ||
            lower.contains("connection refused") ||
            lower.contains("connection reset") ||
            lower.contains("failed to connect") ||
            lower.contains("http code 502") ||
            lower.contains("http code 503") ||
            lower.contains("http code 504")
    }

    private fun buildConnectivityFailureMessage(rawMessage: String?): String {
        val lower = rawMessage.orEmpty().lowercase()
        val detail = when {
            lower.contains("unknownhostexception") ->
                "Unable to reach the remote AI server (DNS lookup failed)."
            lower.contains("sockettimeoutexception") || lower.contains("timed out") || lower.contains("timeout") ->
                "The remote AI server or cluster node timed out."
            lower.contains("connection refused") ->
                "Connection was refused by the AI server or cluster node."
            lower.contains("noroutetohostexception") || lower.contains("unreachable") ->
                "The remote AI server or cluster node is unreachable."
            else ->
                "Lost connection while communicating with the AI server or cluster node."
        }
        return "$detail Please check your Internet or Reveila Cluster connectivity and retry."
    }

    private fun buildErrorResponse(
        errorMessage: String,
        errorCode: String? = null,
        retryable: Boolean = false
    ): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>()
        map[STATUS] = Constants.AI_STATUS_FAILED
        map[REASONING] = errorMessage
        map[RESULT] = ""
        map[CONFIDENCE_SCORE] = 0.0
        map[TOOL_CALL] = emptyList<Any?>()
        if (!errorCode.isNullOrBlank()) {
            map["errorCode"] = errorCode
        }
        if (retryable) {
            map["retryable"] = true
        }
        return map
    }

    private fun recordAuditLog(action: String, details: String?) {
        try {
            val traceCtx = TraceContextHolder.getContext()
            val traceId = traceCtx?.traceId ?: Uuid.randomUuid()
            val spanId = Uuid.randomUuid()
            val parentSpanId = traceCtx?.spanId
            val actorId = traceCtx?.actorId.orEmpty()
            val actorType = traceCtx?.actorType ?: "SYSTEM"
            val tenantId = context?.properties?.getProperty("tenant-id", "default-tenant") ?: "default-tenant"

            val fr = flightRecorder
            if (fr != null) {
                val plugin = Plugin(
                    sessionId = traceId,
                    name = "AgenticFabric",
                    tenantId = tenantId,
                    traceId = traceId,
                    spanId = spanId,
                    parentSpanId = parentSpanId,
                    actorId = actorId,
                    actorType = actorType
                )
                fr.recordCommandEvent(plugin, action, details ?: "", actorId, actorType)
                return
            }

            val ds = dataService ?: run {
                val p = context?.getProxy("DataService")
                (p?.getInstance() as? DataService) ?: p as? DataService
            }
            if (ds != null) {
                val ts = PlatformSystem.currentTimeMillis()
                val recordId = Uuid.randomUuid()
                val log = mutableMapOf<String, Any?>()
                log["recordId"] = recordId
                log["traceId"] = traceId
                log["spanId"] = spanId
                if (!parentSpanId.isNullOrBlank()) log["parentSpanId"] = parentSpanId
                log["actorId"] = actorId
                log["actorType"] = actorType
                log["pluginName"] = "AgenticFabric"
                log["tenantId"] = tenantId
                log["action"] = action
                log["details"] = details ?: ""
                log["timestamp"] = ts
                log["prevEventHash"] = ""
                log["eventHash"] = CommandChainAudit.computeEventHash(
                    prevEventHash = "",
                    traceId = traceId,
                    spanId = spanId,
                    parentSpanId = parentSpanId,
                    actorId = actorId,
                    actorType = actorType,
                    action = action,
                    details = details ?: "",
                    timestamp = ts
                )
                ds.save("AuditLog", log)
            }
        } catch (e: Exception) {
            logger.warning("Failed to write AuditLog: ${e.message}")
        }
    }

    @Throws(Exception::class)
    private fun handleToolCall(session: AgentSession, toolCallObj: Map<String, Any?>, intent: String): String {
        val traceCtx = TraceContextHolder.getContext()
        val bridgeArgs = mutableMapOf<String, Any?>()
        bridgeArgs[AgentSession.ID] = session.sessionId
        bridgeArgs[AgentSession.THOUGHT] = toolCallObj
        bridgeArgs["traceId"] = session.parentTraceId ?: traceCtx?.traceId ?: Uuid.randomUuid()
        bridgeArgs["parentSpanId"] = traceCtx?.spanId
        bridgeArgs["actorId"] = traceCtx?.actorId.orEmpty()
        bridgeArgs["actorType"] = traceCtx?.actorType ?: "SYSTEM"

        var pluginId = toolCoordinator?.extractToolName(toolCallObj).orEmpty()
        if (pluginId.isEmpty()) {
            pluginId = toolCallObj["plugin"]?.toString()
                ?: toolCallObj["name"]?.toString()
                ?: ""
        }

        val toolCall = ToolCall()
        toolCall.functionName = pluginId

        @Suppress("UNCHECKED_CAST")
        val argsMap = toolCoordinator?.extractArguments(toolCallObj)
            ?: ((toolCallObj["arguments"] as? Map<String, Any?>)?.toMutableMap() ?: mutableMapOf()).also { m ->
                if (toolCallObj.containsKey("method") && !m.containsKey("method")) {
                    m["method"] = toolCallObj["method"]
                }
            }
        toolCall.arguments = argsMap

        bridgeArgs["arguments"] = toolCall.arguments

        var activePerimeter: SecurityPerimeter? = null
        val manifest = metadataRegistry?.getManifest(pluginId)
        if (manifest != null) {
            activePerimeter = manifest.defaultPerimeter()
        }

        val result = bridge?.invoke(toolCall, activePerimeter, intent, bridgeArgs)
            ?: throw RuntimeException("Bridge is not available")

        if (result.status() == InvocationResult.Status.SUCCESS) {
            val toolResult = if (result.data() != null) result.data().toString() else "Action completed successfully."
            session.chatMemory.add(ReveilaMessage.tool("The tool has returned: $toolResult"))
            return toolResult
        } else if (result.status() == InvocationResult.Status.PENDING_APPROVAL) {
            session.chatMemory.add(ReveilaMessage.assistant("Task requires approval."))
            session.put("pendingApproval", result.callbackUrl())
            val dataStr = if (result.data() != null) result.data().toString() else ""
            throw SecurityException("APPROVAL_REQUIRED|${result.message()}|$dataStr")
        } else {
            throw RuntimeException("Tool execution failed: ${result.message()}")
        }
    }

    private fun unwrapProvider(provider: LlmProvider?): LlmProvider? {
        var current = provider
        while (current is TrackedLlmProvider) {
            current = current.unwrapDelegate()
        }
        return current
    }

    @Throws(LlmException::class)
    private fun askAi(
        session: AgentSession,
        userPrompt: String,
        preferredProviderName: String? = null,
        recordUserTurn: Boolean = true,
        recordAssistantTurn: Boolean = true,
        textDeltaListener: LlmTextDeltaListener? = null
    ): String {
        val worker = if (!preferredProviderName.isNullOrBlank()) {
            llmFactory?.getProvider(preferredProviderName) ?: llmFactory?.getActiveProvider()
        } else {
            llmFactory?.getActiveProvider()
        }
        if (worker == null) {
            val msg = "System Error: No active LLM Provider found."
            logger.severe(msg)
            return msg
        }

        val rawWorker = unwrapProvider(worker)
        val isOnDevice = rawWorker is LocalLlamaProvider || worker.getName().contains("On-Device", ignoreCase = true)
        val activeModel = (rawWorker as? BaseLlmProvider)?.model
            ?.takeIf { it.isNotBlank() }
            ?: if (isOnDevice) {
                context?.properties?.getProperty("ai.llm.model.name")?.takeIf { it.isNotBlank() }
                    ?: LocalLlamaProvider.nativeDelegate?.getLoadedModelPath()
            } else {
                null
            }
        val systemHome = context?.properties?.getProperty("system.home")
        val extraRoutingKeywords = metadataRegistry?.getLocalRoutingKeywords().orEmpty()
        val exposeBuiltinTools = !isOnDevice ||
            !PromptTemplateRegistry.isSmallLocalModel(activeModel, systemHome) ||
            (toolCoordinator?.shouldRouteToAgenticLoop(userPrompt, extraRoutingKeywords) == true)
        val builtinNames = toolCoordinator?.getToolNames() ?: emptySet()

        val discoveredTools = LinkedHashMap<String, LlmTool>()
        val provider = toolProvider
        if (provider != null) {
            provider.provideTools(userPrompt).forEach { t ->
                val toolName = t.name ?: return@forEach
                if (!exposeBuiltinTools && toolName in builtinNames) return@forEach
                val manifest = metadataRegistry?.getManifest(toolName)
                if (manifest != null && toolCoordinator?.isManifestAllowedForTarget(manifest, isOnDevice, activeModel, systemHome) == false) {
                    return@forEach
                }
                discoveredTools[toolName] = t
            }
        } else {
            val mcpData = metadataRegistry?.exportToMCP()
            @Suppress("UNCHECKED_CAST")
            val mcpTools = mcpData?.get("tools") as? List<Map<String, Any?>>
            if (mcpTools != null) {
                for (toolMap in mcpTools) {
                    val toolName = toolMap["name"] as? String ?: continue
                    if (!exposeBuiltinTools && toolName in builtinNames) continue
                    val manifest = metadataRegistry?.getManifest(toolName)
                    if (manifest != null && toolCoordinator?.isManifestAllowedForTarget(manifest, isOnDevice, activeModel, systemHome) == false) {
                        continue
                    }
                    val tool = LlmTool()
                    tool.name = toolName
                    tool.description = toolMap["description"] as? String
                    val inputSchema = toolMap["inputSchema"]
                    if (inputSchema is Map<*, *>) {
                        @Suppress("UNCHECKED_CAST")
                        tool.parameterSchema = inputSchema as Map<String, Any?>
                    }
                    discoveredTools[toolName] = tool
                }
            }
        }
        if (exposeBuiltinTools) {
            val coordinator = toolCoordinator
            coordinator?.getAllLlmTools()?.forEach { t ->
                val toolName = t.name ?: return@forEach
                val manifest = metadataRegistry?.getManifest(toolName)
                if (manifest == null || coordinator.isManifestAllowedForTarget(manifest, isOnDevice, activeModel, systemHome)) {
                    if (!discoveredTools.containsKey(toolName)) {
                        discoveredTools[toolName] = t
                    }
                }
            }
        }
        val rawTools: List<LlmTool> = discoveredTools.values.toList()
        val intentFiltered: List<LlmTool> = toolCoordinator?.filterToolsForIntent(userPrompt, rawTools) ?: rawTools
        val tools: List<LlmTool> = applyTwoTierToolFiltering(intentFiltered, session)

        val promptMode = PromptTemplateRegistry.resolvePromptMode(
            isLocalProvider = isOnDevice,
            modelName = activeModel,
            hasTools = tools.isNotEmpty(),
            hasGrammar = false,
            systemHome = systemHome
        )

        val isSmallLocal = isOnDevice && PromptTemplateRegistry.isSmallLocalModel(activeModel, systemHome)
        val effectiveConstraints = buildEffectiveConstraints(
            baseConstraint = "Always follow governance policy boundaries and preserve confidentiality.",
            session = session,
            isSmallLocal = isSmallLocal,
            isOnDevice = isOnDevice
        )
        val renderedPrompt = Prompt.buildSystemPrompt(
            role = "Aegis (pronounced AY-jis; also responds to EE-jis), your Sovereign AI assistant in the Aegin app (pronounced AY-jin), powered by Reveila (pronounced reh-VAY-la) (Space: ${session.spaceName}). When introducing yourself, say \"I'm Aegis, your assistant in the Aegin app\", and clearly note that advanced capabilities (such as image generation, web browsing, document analysis, or automated tasks) are subject to the configured LLM and enabled tools. Never argue about pronunciation; if asked, state that Aegis is pronounced AY-jis, Aegin is AY-jin, and Reveila is reh-VAY-la",
            spaceName = session.spaceName,
            tools = if (promptMode == PromptMode.AGENTIC_JSON) tools else emptyList(),
            vaultContext = searchKnowledgeVault(userPrompt),
            aiMemoryContext = searchAiMemoryContext(userPrompt, isSmallLocal = isSmallLocal),
            constraints = effectiveConstraints,
            modelName = activeModel,
            systemHome = systemHome,
            mode = promptMode
        )
        val systemInstructions = renderedPrompt.systemPrompt

        val requestBuilder = LlmRequest.builder()
            .tools(if (promptMode == PromptMode.AGENTIC_JSON) tools else emptyList())
            .addMetadata("prompt_mode", promptMode.name)
        if (!systemHome.isNullOrBlank()) {
            requestBuilder.addMetadata("system_home", systemHome)
        }
        if (textDeltaListener != null) {
            requestBuilder.addMetadata(LlmStreaming.TEXT_DELTA_LISTENER_KEY, textDeltaListener)
        }
        requestBuilder.addMessage(ReveilaMessage.system(systemInstructions))

        if (isDebug) {
            logger.info("System Prompt used for request (template=${renderedPrompt.resolvedTemplate.templateId}, mode=$promptMode): $systemInstructions")
        }

        val maxWindow = renderedPrompt.resolvedTemplate.maxHistoryMessages
            ?: if (isOnDevice) 6 else (orchestrationService?.getMaxMessages() ?: 20)
        val filteredSpaceHistory = buildSpaceContextMessages(session, maxHistoryMessages = maxWindow)

        for (msg in filteredSpaceHistory) {
            requestBuilder.addMessage(msg)
        }

        @Suppress("UNCHECKED_CAST")
        val pendingAttachments = (session.get("_pending_attachments") as? List<MediaAttachment>).orEmpty()
        val currentUserMsg = ReveilaMessage.user(
            content = userPrompt,
            spaceId = session.spaceId,
            attachments = if (recordUserTurn) pendingAttachments else emptyList()
        )
        if (recordUserTurn) {
            session.addMessage(currentUserMsg)
        }
        requestBuilder.addMessage(currentUserMsg)

        val request = requestBuilder.build()
        var response: String? = null
        try {
            if (isDebug) {
                logger.info("Invoking LLM provider [${worker.getName()}] with prompt: $request")
            }
            response = worker.invoke(request).content
            if (isDebug) {
                logger.info("Received response from LLM provider [${worker.getName()}]: $response")
            }
        } catch (e: Exception) {
            val ec = ExceptionCollection()
            ec.addException(e)
            var t = e.cause
            while (t != null) {
                ec.addException(t)
                t = t.cause
            }
            throw LlmException("LLM Invocation Failure, caused by: $ec")
        } finally {
            try {
                if (response != null) {
                    val isIntermediateToolCall = try {
                        val parsed = JsonUtil.parseJsonStringToMap(response)
                        val st = parsed[STATUS]?.toString().orEmpty().trim().replace(Regex("\\s+"), "_")
                        st.equals(Constants.AI_STATUS_TOOL_CALL, ignoreCase = true) ||
                            (parsed[TOOL_CALL] != null || parsed["tool_call"] != null)
                    } catch (_: Exception) {
                        response.contains("\"tool-call\"", ignoreCase = true) ||
                            response.contains("\"tool_call\"", ignoreCase = true) ||
                            (response.contains("\"status\"", ignoreCase = true) &&
                                (response.contains("TOOL_CALL", ignoreCase = true) || response.contains("TOOL CALL", ignoreCase = true)))
                    }
                    if (isIntermediateToolCall) {
                        session.addMessage(ReveilaMessage.tool(response, spaceId = session.spaceId))
                        sessionManager?.saveSession(session.sessionId, session)
                    } else if (recordAssistantTurn) {
                        session.addMessage(ReveilaMessage.assistant(response, spaceId = session.spaceId))
                        sessionManager?.saveSession(session.sessionId, session)
                    }
                }
            } catch (e: Exception) {
                logger.severe("Error recording response in chat memory: ${e.message}")
            }
        }

        return response ?: "No response received from LLM."
    }

    private fun searchAiMemoryContext(query: String, isSmallLocal: Boolean = false): String {
        return try {
            val aiDocsRoot = getAiDocsRoot()
            val memoryContext = com.reveila.tools.vault.VaultDocumentTool.buildPromptContext(
                aiDocsRoot = aiDocsRoot,
                query = query,
                isSmallLocal = isSmallLocal
            )
            if (isDebug && memoryContext.isNotBlank()) {
                logger.info("AI Memory live context for [$query]: ${memoryContext.take(300)}")
            }
            memoryContext
        } catch (e: Exception) {
            logger.warning("AI Memory context lookup failed: ${e.message}")
            ""
        }
    }

    private fun searchKnowledgeVault(query: String): String {
        try {
            val p = context?.getProxy("KnowledgeVault")
            if (p != null) {
                val result = p.invoke("search", arrayOf<Any?>(query, 3))
                val snippets = result?.toString() ?: "No relevant internal documents found."
                if (isDebug) {
                    logger.info("Knowledge Vault search result for [$query]: $snippets")
                }
                return snippets
            }
        } catch (e: Exception) {
            logger.warning("Knowledge Vault search failed: ${e.message}")
        }
        return "No relevant internal documents found."
    }

    /**
     * When the user explicitly asks about their Knowledge Vault / local docs during on-device
     * streaming and vector search returned no hits, provide either a compact dossier of indexed
     * files or a truthful empty-vault status so the small on-device model never falsely claims
     * it lacks access to the user's vault.
     */
    private fun resolveStreamingVaultContext(query: String, rawSnippets: String): String {
        val noHits = rawSnippets.isBlank() ||
            rawSnippets.trim().equals("No relevant internal documents found.", ignoreCase = true)
        if (!noHits) return rawSnippets

        val lower = query.lowercase()
        val asksAboutVault = listOf(
            "vault", "my doc", "my file", "my note", "the doc", "the file",
            "local file", "reference doc", "indexed", "folder"
        ).any { lower.contains(it) }
        if (!asksAboutVault) return rawSnippets

        return try {
            val proxy = context?.getProxy("KnowledgeVault") ?: return rawSnippets
            val docCount = (proxy.invoke("getDocumentCount", emptyArray()) as? Number)?.toInt() ?: 0
            if (docCount <= 0) {
                "Knowledge Vault Status: Connected, currently 0 indexed documents. " +
                    "Inform the user truthfully that their Knowledge Vault is connected and currently empty, " +
                    "and they can add or import documents in Settings → Knowledge Vault (or tap + to attach files). " +
                    "Never claim you lack access to their vault."
            } else {
                val dossier = proxy.invoke(
                    "buildFolderDossier",
                    arrayOf<Any?>(emptyList<String>(), 3200, 800)
                )?.toString().orEmpty()
                if (dossier.isNotBlank() && !dossier.startsWith("No indexed files")) {
                    dossier
                } else {
                    "Knowledge Vault Status: Connected with $docCount indexed document(s), but none matched the query."
                }
            }
        } catch (_: Exception) {
            rawSnippets
        }
    }
}
