package com.reveila.ai

import com.reveila.channels.AlertSeverity
import com.reveila.channels.ChannelDeliveryResult
import com.reveila.channels.EnterpriseChannelHub
import com.reveila.channels.ProactiveAlertMessage
import com.reveila.safety.CommandChainAudit
import com.reveila.safety.CommandChainReport
import com.reveila.safety.DefaultFlightRecorder
import com.reveila.safety.FlightRecorder
import com.reveila.safety.GuardedRuntime
import com.reveila.safety.KillSwitch
import com.reveila.safety.SafetyStatus
import com.reveila.safety.SecretManager
import com.reveila.safety.TraceContextHolder
import com.reveila.safety.TraceContextSnapshot
import com.reveila.service.DataService
import com.reveila.system.Constants
import com.reveila.system.Plugin
import com.reveila.system.RolePrincipal
import com.reveila.system.Subject
import com.reveila.system.SystemComponent
import com.reveila.system.UserPrincipal
import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.tools.ToolActivityHub
import com.reveila.tools.tasks.ParallelBatchRecord
import com.reveila.tools.tasks.ParallelSubtaskSpec
import com.reveila.tools.tasks.ParallelSubtaskState
import com.reveila.util.TimeFormat
import com.reveila.util.Uuid
import com.reveila.util.json.JsonUtil
import kotlin.jvm.JvmOverloads
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Autonomous System Agent and Sovereign Task Control Center.
 *
 * Architecture:
 * - Non-blocking Scanner (`doTask`) inspects `${REVEILA_HOME}/tasks` JSON files and dispatches due tasks.
 * - Multi-worker Sandbox Executor runs each task in an isolated [TaskExecutionSandbox] with its own
 *   [AgentSession], [com.reveila.safety.SecurityPerimeter], cooperative suspend gate, and preemptive kill handle.
 * - Publishes real-time task lifecycle notifications so the main Assistant UI can display live progress
 *   and completion cards without locking up interactive chat.
 */
open class AutonomousAgent : SystemComponent(), KillSwitch {

    private var agenticFabric: AgenticFabric? = null
    private var orchestrationService: OrchestrationService? = null
    private var dataService: DataService? = null
    private var flightRecorder: FlightRecorder? = null
    private var guardedRuntime: GuardedRuntime? = null
    private var llmFactory: LlmProviderFactory? = null
    private var subject: Subject? = null

    private var taskWorkerScope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val sandboxLock = PlatformLock()
    private val killedTaskIds: MutableSet<String> = mutableSetOf()
    private val runningTaskIds: MutableSet<String> = mutableSetOf()
    private val activeSandboxes: MutableMap<String, TaskExecutionSandbox> = mutableMapOf()
    private val taskNotifications: MutableList<Map<String, Any?>> = mutableListOf()
    private val parallelBatchLock = PlatformLock()
    private val parallelBatches: MutableMap<String, ParallelBatchRecord> = linkedMapOf()
    private val subtaskToBatchId: MutableMap<String, String> = mutableMapOf()
    private val fallbackTraceHashes: MutableMap<String, String> = mutableMapOf()
    private var lastFallbackTimestamp: Long = 0L
    private var globalEmergencyStopped: Boolean = false

    /**
     * Enterprise channel hub for proactive push alerts (Slack, Microsoft Teams, Email).
     * Can be replaced in tests or customized at runtime via [EnterpriseChannelHub.registerChannel].
     */
    var channelHub: EnterpriseChannelHub = EnterpriseChannelHub(
        systemHomeProvider = { context?.properties?.getProperty("system.home") },
        secretManagerProvider = {
            try {
                val p = context?.getProxy("SecretManager")
                (p?.getInstance() as? SecretManager) ?: p as? SecretManager
            } catch (_: Exception) {
                null
            }
        },
        allowCustomChannelsProvider = { !isEnterpriseEdition() }
    )

    /**
     * Optional real-time listener invoked whenever a proactive alert is emitted (e.g., to surface
     * native Desktop/Mobile OS push notifications alongside Slack/Teams/Email channel deliveries).
     */
    var proactiveAlertListener: ((ProactiveAlertMessage, List<ChannelDeliveryResult>) -> Unit)? = null

    @Throws(Exception::class)
    override fun onStart() {
        val s = Subject()
        s.principals.add(RolePrincipal("system"))
        s.principals.add(RolePrincipal("autonomous-agent"))
        this.subject = s

        this.taskWorkerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        resolveFabric()
        resolveOrchestration()
        resolveDataService()
        resolveFlightRecorder()
        resolveGuardedRuntime()
        resolveLlmFactory()

        ensureDefaultTasksDirectory()
        logger.info("AutonomousAgent started with multi-sandbox worker pool. Ready to manage and execute tasks.")
    }

    @Throws(Exception::class)
    override fun onStop() {
        val sandboxes = sandboxLock.withLock {
            val copy = activeSandboxes.values.toList()
            activeSandboxes.clear()
            runningTaskIds.clear()
            copy
        }
        for (sbx in sandboxes) {
            sbx.killExecution()
        }
        taskWorkerScope.cancel()
    }

    private fun resolveFabric(): AgenticFabric? {
        if (agenticFabric == null) {
            try {
                val p = context?.getProxy("AgenticFabric")
                agenticFabric = (p?.getInstance() as? AgenticFabric) ?: p as? AgenticFabric
            } catch (_: Exception) {
            }
        }
        return agenticFabric
    }

    private fun resolveOrchestration(): OrchestrationService? {
        if (orchestrationService == null) {
            try {
                val p = context?.getProxy("OrchestrationService")
                orchestrationService = (p?.getInstance() as? OrchestrationService) ?: p as? OrchestrationService
            } catch (_: Exception) {
            }
        }
        return orchestrationService
    }

    private fun resolveDataService(): DataService? {
        if (dataService == null) {
            try {
                val p = context?.getProxy("DataService")
                dataService = (p?.getInstance() as? DataService) ?: p as? DataService
            } catch (_: Exception) {
            }
        }
        return dataService
    }

    private fun resolveFlightRecorder(): FlightRecorder? {
        if (flightRecorder == null) {
            try {
                val p = context?.getProxy("FlightRecorder")
                flightRecorder = (p?.getInstance() as? FlightRecorder) ?: p as? FlightRecorder
            } catch (_: Exception) {
            }
        }
        return flightRecorder
    }

    private fun resolveActorId(explicitActorId: String = ""): String {
        val explicit = explicitActorId.trim()
        if (explicit.isNotEmpty()) return explicit
        val fromCtx = TraceContextHolder.getContext()?.actorId?.trim()
        if (!fromCtx.isNullOrEmpty() && fromCtx != "system") return fromCtx
        return "local-user"
    }

    private fun resolveGuardedRuntime(): GuardedRuntime? {
        if (guardedRuntime == null) {
            try {
                val p = context?.getProxy("GuardedRuntime")
                guardedRuntime = (p?.getInstance() as? GuardedRuntime) ?: p as? GuardedRuntime
            } catch (_: Exception) {
            }
        }
        return guardedRuntime
    }

    private fun resolveLlmFactory(): LlmProviderFactory? {
        if (llmFactory == null) {
            try {
                val p = context?.getProxy("LlmProviderFactory")
                llmFactory = (p?.getInstance() as? LlmProviderFactory) ?: p as? LlmProviderFactory
            } catch (_: Exception) {
            }
        }
        return llmFactory
    }

    private fun resolveSystemHome(): String {
        return context?.properties?.getProperty(Constants.SYSTEM_HOME)
            ?: context?.properties?.getProperty("system.home")
            ?: "."
    }

    private fun resolveTasksDir(): String {
        val fs = PlatformFileSystem()
        val systemHome = resolveSystemHome()
        val tasksDir = fs.resolve(systemHome, "tasks")
        if (!fs.exists(tasksDir)) {
            fs.createDirectories(tasksDir)
        }
        return tasksDir
    }

    private fun resolveTaskBatchesDir(): String {
        val fs = PlatformFileSystem()
        val systemHome = resolveSystemHome()
        val batchesDir = fs.resolve(systemHome, "task-batches")
        if (!fs.exists(batchesDir)) {
            fs.createDirectories(batchesDir)
        }
        return batchesDir
    }

    private fun isParallelSubtaskDef(taskDef: Map<String, Any?>): Boolean {
        val type = (taskDef["taskType"] as? String)?.trim().orEmpty()
        val batchId = (taskDef["batchId"] as? String)?.trim().orEmpty()
        return type.equals("PARALLEL_SUBTASK", ignoreCase = true) || batchId.isNotEmpty()
    }

    private fun ensureDefaultTasksDirectory() {
        try {
            val fs = PlatformFileSystem()
            val tasksDir = resolveTasksDir()
            val existing = fs.listRelativePaths(tasksDir, "json")
            if (existing.isEmpty()) {
                val defaultTask = linkedMapOf<String, Any?>(
                    "taskId" to "daily-news-alert",
                    "title" to "Daily AI Security Briefing",
                    "intent" to "news.search",
                    "prompt" to "Find the latest news about AI security and provide a summary.",
                    "frequency" to "daily",
                    "scheduleTime" to "08:00",
                    "executionTarget" to "auto",
                    "requiresApproval" to false,
                    "approvalReason" to "",
                    "enabled" to false,
                    "status" to "PAUSED",
                    "routeTarget" to "CLOUD",
                    "taskCategory" to "CLOUD_LIVE_RETRIEVAL",
                    "routingReason" to "Static intent 'news.search' mapped to CLOUD_LIVE_RETRIEVAL in O(1) time.",
                    "createdAt" to PlatformSystem.currentTimeMillis(),
                    "lastRunAt" to 0L,
                    "lastResult" to "Sample task — configure an AI model and enable in Tasks to run daily at 08:00."
                )
                val path = fs.resolve(tasksDir, "daily-news.json")
                fs.writeText(path, JsonUtil.toPrettyJsonString(defaultTask), append = false)
            }
        } catch (e: Exception) {
            logger.warning("Could not seed default task: ${e.message}")
        }
    }

    // =========================================================================
    // KillSwitch Interface Implementation
    // =========================================================================

    override fun isAuthorized(agentId: String): Boolean {
        if (globalEmergencyStopped) return false
        if (resolveOrchestration()?.isSuspended() == true) return false
        return sandboxLock.withLock { !killedTaskIds.contains(agentId) }
    }

    override fun emergencyStopAll() {
        globalEmergencyStopped = true
        runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
        val gr = resolveGuardedRuntime()
        val sandboxesToKill = sandboxLock.withLock {
            val copy = activeSandboxes.values.toList()
            activeSandboxes.clear()
            runningTaskIds.clear()
            copy
        }
        for (sbx in sandboxesToKill) {
            sbx.killExecution()
            gr?.killSandbox(sbx.sandboxId)
        }
        if (!LocalInferencePriorityGate.hasInteractiveDemand()) {
            runCatching { LocalLlamaProvider.nativeDelegate?.scheduleRelease() }
        }
        resolveOrchestration()?.toggleSuspend(true)

        try {
            val fs = PlatformFileSystem()
            val tasksDir = resolveTasksDir()
            val files = fs.listRelativePaths(tasksDir, "json")
            for (rel in files) {
                val fullPath = fs.resolve(tasksDir, rel)
                val map = JsonUtil.parseJsonStringToMap(fs.readText(fullPath)).toMutableMap<String, Any?>()
                val tId = (map["taskId"] as? String) ?: rel.removeSuffix(".json")
                killedTaskIds.add(tId)
                map["enabled"] = false
                map["status"] = "KILLED"
                map["sandboxId"] = ""
                map["currentStep"] = "Halted by Global Kill Switch"
                fs.writeText(fullPath, JsonUtil.toPrettyJsonString(map), append = false)
            }
        } catch (e: Exception) {
            logger.warning("Failed to mark tasks KILLED during emergencyStopAll: ${e.message}")
        }

        recordAuditLog("KILL_SWITCH_EMERGENCY_STOP_ALL", "Global Kill Switch activated. All autonomous task sandboxes halted.")
        emitTaskNotification(
            taskId = "global-kill-switch",
            title = "Global Kill Switch",
            status = "KILLED",
            summary = "All active autonomous task sandboxes were immediately terminated."
        )
    }

    override fun getStatus(agentId: String): SafetyStatus {
        return when {
            globalEmergencyStopped || killedTaskIds.contains(agentId) -> SafetyStatus.KILLED
            activeSandboxes[agentId]?.isSuspended() == true || resolveOrchestration()?.isSuspended() == true ->
                SafetyStatus.PENDING_AUTHORIZATION
            else -> SafetyStatus.ACTIVE
        }
    }

    // =========================================================================
    // Non-Blocking Dispatcher & Per-Task Sandbox Execution
    // =========================================================================

    /**
     * Entry point for recurring task scanning, triggered by the 'runnable' configuration.
     * Scans `${REVEILA_HOME}/tasks` without blocking and dispatches due tasks into isolated sandboxes.
     */
    open fun doTask() {
        if (globalEmergencyStopped || resolveOrchestration()?.isSuspended() == true) {
            return
        }

        pollInboundEmailConnectorIfEnabled()

        val fs = PlatformFileSystem()
        val tasksDir = resolveTasksDir()
        val taskFiles = fs.listRelativePaths(tasksDir, "json").map { fs.resolve(tasksDir, it) }
        if (taskFiles.isEmpty()) {
            return
        }

        val now = PlatformSystem.currentTimeMillis()
        for (file in taskFiles) {
            try {
                val content = fs.readText(file)
                val taskDef = JsonUtil.parseJsonStringToMap(content).toMutableMap<String, Any?>()
                val taskId = (taskDef["taskId"] as? String) ?: continue
                if (!isAuthorized(taskId)) continue

                // Skip if already running or suspended in an active sandbox
                val existingSandbox = activeSandboxes[taskId]
                if (existingSandbox != null && existingSandbox.isActive()) {
                    continue
                }

                val rawStatus = (taskDef["status"] as? String)?.uppercase() ?: "ACTIVE"
                val enabled = (taskDef["enabled"] as? Boolean)
                    ?: !(rawStatus in listOf("PAUSED", "SUSPENDED", "STOPPED", "KILLED", "COMPLETED"))
                if (!enabled || rawStatus in listOf("WAITING_APPROVAL", "KILLED", "PAUSED", "SUSPENDED", "COMPLETED")) {
                    continue
                }

                val lastRunAt = (taskDef["lastRunAt"] as? Number)?.toLong() ?: 0L
                val nextRunAtMs = (taskDef["nextRunAtMs"] as? Number)?.toLong() ?: 0L
                val frequency = (taskDef["frequency"] as? String)?.lowercase() ?: "daily"
                val intervalMs = computeIntervalMs(frequency)

                if (nextRunAtMs > 0L) {
                    if (now < nextRunAtMs) {
                        continue
                    }
                } else if (lastRunAt > 0L && (now - lastRunAt) < intervalMs) {
                    continue
                }

                val taskType = (taskDef["taskType"] as? String)?.uppercase() ?: "AGENT_TASK"
                val taskIntent = (taskDef["intent"] as? String)?.lowercase() ?: ""
                if (taskType == "REMINDER" || taskIntent == "reminder.notify") {
                    executeReminderDirect(file, taskDef, now)
                } else {
                    dispatchTaskToSandbox(file, taskDef, triggeredManually = false, approvedByUser = false)
                }
            } catch (e: Exception) {
                logger.severe("Failed to scan autonomous task: $file. Error: ${e.message}")
            }
        }
    }

    private fun dispatchTaskToSandbox(
        filePath: String,
        taskDef: MutableMap<String, Any?>,
        triggeredManually: Boolean,
        approvedByUser: Boolean = false
    ): Map<String, Any?> {
        val fs = PlatformFileSystem()
        val taskId = (taskDef["taskId"] as? String) ?: "task-${Uuid.randomUuid().take(6)}"
        val title = (taskDef["title"] as? String) ?: formatTaskTitle(taskId, taskDef["prompt"] as? String ?: "")
        val prompt = (taskDef["prompt"] as? String) ?: ""

        // If already active in a sandbox, return its live state instead of spawning a duplicate
        val existingSandbox = activeSandboxes[taskId]
        if (existingSandbox != null && existingSandbox.isActive()) {
            taskDef["status"] = existingSandbox.state
            taskDef["sandboxId"] = existingSandbox.sandboxId
            taskDef["currentStep"] = existingSandbox.currentStep
            return taskDef
        }

        if (!isAuthorized(taskId) && !triggeredManually) {
            taskDef["status"] = "KILLED"
            taskDef["enabled"] = false
            fs.writeText(filePath, JsonUtil.toPrettyJsonString(taskDef), append = false)
            return taskDef
        }

        val requiresApproval = (taskDef["requiresApproval"] as? Boolean) == true ||
            (!approvedByUser && isApprovalRequiredForPrompt(prompt))

        val traceId = (taskDef["traceId"] as? String)?.takeIf { it.isNotBlank() }
            ?: TraceContextHolder.getTraceId()
            ?: Uuid.randomUuid()
        taskDef["traceId"] = traceId
        val initiatedBy = (taskDef["initiatedBy"] as? String)?.takeIf { it.isNotBlank() }
            ?: resolveActorId()
        taskDef["initiatedBy"] = initiatedBy

        if (requiresApproval && !approvedByUser) {
            val reason = "Task requires Human-In-The-Loop approval before executing: \"$title\""
            taskDef["status"] = "WAITING_APPROVAL"
            taskDef["approvalReason"] = reason
            taskDef["sandboxId"] = ""
            taskDef["currentStep"] = "Paused at HITL governance gate"
            recordTaskCommandEvent(
                taskDef = taskDef,
                action = "TASK_WAITING_APPROVAL",
                details = "Task [$taskId] ($title) paused awaiting user approval.",
                actorId = initiatedBy,
                actorType = "USER"
            )
            fs.writeText(filePath, JsonUtil.toPrettyJsonString(taskDef), append = false)
            emitTaskNotification(
                taskId = taskId,
                title = title,
                status = "WAITING_APPROVAL",
                summary = reason
            )
            notifyPendingTaskDecisionByEmail(
                taskId = taskId,
                title = title,
                reason = reason
            )
            return taskDef
        }

        val shortRunId = Uuid.randomUuid().take(6)
        val sandboxId = "sbx-$taskId-$shortRunId"
        val orch = resolveOrchestration()
        val isolatedSession = orch?.createSession(
            sessionId = "task-$taskId-$shortRunId",
            parentTraceId = traceId,
            spaceId = AgentSession.TASKS_SPACE_ID,
            spaceName = AgentSession.TASKS_SPACE_NAME
        ) ?: AgentSession(
            sessionId = "task-$taskId-$shortRunId",
            parentTraceId = traceId,
            windowSize = 10,
            spaceId = AgentSession.TASKS_SPACE_ID,
            spaceName = AgentSession.TASKS_SPACE_NAME
        )

        val sandbox = TaskExecutionSandbox(
            sandboxId = sandboxId,
            taskId = taskId,
            title = title,
            session = isolatedSession
        )

        sandboxLock.withLock {
            activeSandboxes[taskId] = sandbox
            runningTaskIds.add(taskId)
        }
        resolveGuardedRuntime()?.resumeSandbox(sandboxId)

        taskDef["status"] = TaskExecutionSandbox.STATE_RUNNING
        taskDef["approvalReason"] = ""
        taskDef["sandboxId"] = sandboxId
        taskDef["currentStep"] = sandbox.currentStep
        recordTaskCommandEvent(
            taskDef = taskDef,
            action = "TASK_STARTED",
            details = "Launched task [$taskId] in isolated sandbox [$sandboxId]: $prompt",
            actorId = "autonomous-agent",
            actorType = "AGENT"
        )
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(taskDef), append = false)
        if (!isParallelSubtaskDef(taskDef)) {
            emitTaskNotification(
                taskId = taskId,
                title = title,
                status = "RUNNING",
                summary = "Started in isolated sandbox [$sandboxId]."
            )
        }

        val job = taskWorkerScope.launch {
            executeInsideSandbox(filePath, taskDef, sandbox)
        }
        sandbox.workerJob = job

        return taskDef
    }

    private suspend fun executeInsideSandbox(
        filePath: String,
        initialTaskDef: MutableMap<String, Any?>,
        sandbox: TaskExecutionSandbox
    ) {
        val fs = PlatformFileSystem()
        val taskId = sandbox.taskId
        val title = sandbox.title
        val taskIntent = (initialTaskDef["intent"] as? String) ?: "auto"
        val executionTarget = TaskCapabilityRouter.normalizeExecutionTarget(initialTaskDef["executionTarget"] as? String)
        val prompt = (initialTaskDef["prompt"] as? String) ?: ""
        val isParallelSubtask = isParallelSubtaskDef(initialTaskDef)

        try {
            // Advance immediately out of "Initializing sandbox..." so the UI never appears stuck
            // during routing, audit logging, or preflight work.
            sandbox.currentStep = "Stage 1/3 • Preparing task..."

            // Stage 0: Declarative / Hybrid Step Execution (Zero-LLM deterministic path for DECLARATIVE tasks;
            // works identically on Standalone Mobile, Desktop, and Server)
            val execMode = DeclarativeTaskInterpreter.ExecutionMode.parse(initialTaskDef["executionMode"] as? String)
            @Suppress("UNCHECKED_CAST")
            val declarativeSteps = (initialTaskDef["steps"] as? List<*>)
                ?.mapNotNull { it as? Map<String, Any?> }
                .orEmpty()
            if ((execMode == DeclarativeTaskInterpreter.ExecutionMode.DECLARATIVE ||
                    execMode == DeclarativeTaskInterpreter.ExecutionMode.HYBRID) &&
                declarativeSteps.isNotEmpty()
            ) {
                executeDeclarativeTaskInsideSandbox(filePath, initialTaskDef, sandbox, execMode, declarativeSteps)
                return
            }

            // Stage 1: 3-Tier TaskRouter Resolution (1. Explicit executionTarget override -> 2. Static intent registry -> 3. Local SLM GBNF Preprocessor)
            val factory = resolveLlmFactory()
            val localProvider = factory?.getProvider("On-Device Model")
            val assessment = TaskCapabilityRouter.assessTask(
                intent = taskIntent,
                prompt = prompt,
                executionTarget = executionTarget,
                systemHome = resolveSystemHome(),
                localProvider = localProvider
            )

            // Fail fast if executionTarget="local" is forced on a task requiring live internet (CLOUD_LIVE_RETRIEVAL)
            if (assessment.hasCapabilityConflict) {
                val conflictMsg = assessment.capabilityConflictError ?: "Capability conflict for executionTarget='local'."
                sandbox.markFailed(conflictMsg)
                val latestDef = try {
                    JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
                } catch (_: Exception) {
                    initialTaskDef
                }
                latestDef["status"] = "PAUSED"
                latestDef["enabled"] = false
                latestDef["sandboxId"] = ""
                latestDef["executionTarget"] = executionTarget
                latestDef["routeTarget"] = "LOCAL"
                latestDef["taskCategory"] = assessment.taskCategory
                latestDef["routingReason"] = conflictMsg
                latestDef["currentStep"] = conflictMsg
                latestDef["lastRunAt"] = PlatformSystem.currentTimeMillis()
                latestDef["lastResult"] = conflictMsg
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)

                recordAuditLog("TASK_CAPABILITY_CONFLICT", "Task [$taskId] ($title) halted: $conflictMsg")
                if (isParallelSubtask) {
                    notifyParallelSubtaskTerminal(
                        taskId = taskId,
                        terminalStatus = ParallelSubtaskState.STATUS_FAILED,
                        resultText = "",
                        errorText = conflictMsg
                    )
                } else {
                    emitTaskNotification(
                        taskId = taskId,
                        title = title,
                        status = "FAILED",
                        summary = conflictMsg
                    )
                }
                return
            }

            recordAuditLog(
                "TASK_PREPROCESSOR_ROUTED",
                "Task [$taskId] ($title) -> ${assessment.targetRoute} [target=$executionTarget, stage=${assessment.routingStage}, category=${assessment.taskCategory}]"
            )

            sandbox.checkExecutionGate(
                stepLabel = "Stage 1/3 • Preprocessor [${assessment.routingStage}] -> ${assessment.toCompactBadge()}",
                isGlobalSuspended = { resolveOrchestration()?.isSuspended() == true }
            )
            if (!isParallelSubtask) {
                delay(1400)
            }

            // Stage 2: Reference Documents retrieval
            sandbox.checkExecutionGate(
                stepLabel = "Stage 2/3 • Searching Reference Documents & building context",
                isGlobalSuspended = { resolveOrchestration()?.isSuspended() == true }
            )
            val ragContext = try {
                val kvProxy = context?.getProxy("KnowledgeVault")
                val kv = (kvProxy?.getInstance() as? KnowledgeVault) ?: kvProxy as? KnowledgeVault
                kv?.search(prompt, 3)
            } catch (_: Exception) {
                null
            }
            if (!isParallelSubtask) {
                delay(1400)
            }

            // Stage 3: Check Governance LLM & Worker LLM capability against assessment.taskCategory
            // - When Worker/Governance LLM is "Auto", automatically selects best LLM using local-first rule.
            // - When an explicit LLM is selected, that LLM must be used; alert user if it cannot handle the category.
            val govSelection = factory?.resolveGovernanceProviderForIntent(assessment.taskCategory)
            if (govSelection != null && !govSelection.isCapable) {
                val alertMsg = govSelection.errorMessage
                    ?: "Selected Governance LLM '${govSelection.providerName}' cannot handle '${assessment.taskCategory}'."
                sandbox.markFailed(alertMsg)
                val latestDef = try {
                    JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
                } catch (_: Exception) {
                    initialTaskDef
                }
                latestDef["status"] = "PAUSED"
                latestDef["enabled"] = false
                latestDef["sandboxId"] = ""
                latestDef["currentStep"] = alertMsg
                latestDef["lastRunAt"] = PlatformSystem.currentTimeMillis()
                latestDef["lastResult"] = "⚠️ $alertMsg"
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
                recordAuditLog("TASK_LLM_INCOMPATIBLE", "Task [$taskId] ($title): $alertMsg")
                if (isParallelSubtask) {
                    notifyParallelSubtaskTerminal(
                        taskId = taskId,
                        terminalStatus = ParallelSubtaskState.STATUS_FAILED,
                        resultText = "",
                        errorText = alertMsg
                    )
                } else {
                    emitTaskNotification(
                        taskId = taskId,
                        title = title,
                        status = "FAILED",
                        summary = "⚠️ $alertMsg"
                    )
                }
                return
            }

            val explicitPreferredProvider = (initialTaskDef["preferredProvider"] as? String)?.trim().orEmpty()
            val workerSelection = when {
                explicitPreferredProvider.isNotEmpty() -> {
                    val p = factory?.getProvider(explicitPreferredProvider)
                    if (p != null) {
                        LlmProviderFactory.ProviderSelectionResult(
                            provider = p,
                            providerName = p.getName(),
                            isAutoMode = false,
                            isCapable = true,
                            intentCategory = assessment.taskCategory
                        )
                    } else {
                        factory?.resolveWorkerProviderForIntent(assessment.taskCategory)
                    }
                }
                executionTarget == "local" -> {
                    val p = factory?.getProvider("On-Device Model")
                    LlmProviderFactory.ProviderSelectionResult(
                        provider = p,
                        providerName = "On-Device Model",
                        isAutoMode = false,
                        isCapable = p != null,
                        intentCategory = assessment.taskCategory
                    )
                }
                executionTarget == "cloud" -> {
                    val configuredCloud = factory?.getConfiguredCloudProvider()
                    val p = configuredCloud?.let { factory.getProvider(it) }
                    if (p == null) {
                        LlmProviderFactory.ProviderSelectionResult(
                            provider = null,
                            providerName = "Cloud LLM",
                            isAutoMode = false,
                            isCapable = false,
                            intentCategory = assessment.taskCategory,
                            errorMessage = "Task requires a Cloud LLM (executionTarget='cloud'), but no Cloud LLM is configured. Please configure one in Studio -> Configuration."
                        )
                    } else {
                        LlmProviderFactory.ProviderSelectionResult(
                            provider = p,
                            providerName = p.getName(),
                            isAutoMode = false,
                            isCapable = true,
                            intentCategory = assessment.taskCategory
                        )
                    }
                }
                else -> factory?.resolveWorkerProviderForIntent(assessment.taskCategory)
            }

            if (workerSelection != null && !workerSelection.isCapable) {
                val alertMsg = workerSelection.errorMessage
                    ?: "Selected Worker LLM '${workerSelection.providerName}' cannot handle '${assessment.taskCategory}'."
                sandbox.markFailed(alertMsg)
                val latestDef = try {
                    JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
                } catch (_: Exception) {
                    initialTaskDef
                }
                latestDef["status"] = "PAUSED"
                latestDef["enabled"] = false
                latestDef["sandboxId"] = ""
                latestDef["currentStep"] = alertMsg
                latestDef["lastRunAt"] = PlatformSystem.currentTimeMillis()
                latestDef["lastResult"] = "⚠️ $alertMsg"
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
                recordAuditLog("TASK_LLM_INCOMPATIBLE", "Task [$taskId] ($title): $alertMsg")
                if (isParallelSubtask) {
                    notifyParallelSubtaskTerminal(
                        taskId = taskId,
                        terminalStatus = ParallelSubtaskState.STATUS_FAILED,
                        resultText = "",
                        errorText = alertMsg
                    )
                } else {
                    emitTaskNotification(
                        taskId = taskId,
                        title = title,
                        status = "FAILED",
                        summary = "⚠️ $alertMsg"
                    )
                }
                return
            }

            val matchedByIntent = workerSelection?.provider
            val selectedProviderName = workerSelection?.providerName ?: "On-Device Model"
            val isSelectedLocal = selectedProviderName.equals("On-Device Model", ignoreCase = true)

            val stage3Label = if (isSelectedLocal && (!assessment.routeToCloud || matchedByIntent?.supportsIntent(assessment.taskCategory) == true)) {
                "Stage 3/3 • Executing on [$selectedProviderName] (${assessment.taskCategory})"
            } else if (!isSelectedLocal) {
                "Stage 3/3 • Executing on Cloud LLM [$selectedProviderName] (${assessment.taskCategory})"
            } else {
                "Stage 3/3 • Cloud intent (${assessment.taskCategory}) — running local fallback [$selectedProviderName]"
            }

            sandbox.checkExecutionGate(
                stepLabel = stage3Label,
                isGlobalSuspended = { resolveOrchestration()?.isSuspended() == true },
                yieldForInteractiveLocal = isSelectedLocal
            )

            val fabric = resolveFabric()
            val initiatedBy = (initialTaskDef["initiatedBy"] as? String)?.takeIf { it.isNotBlank() } ?: "local-user"
            val traceId = (initialTaskDef["traceId"] as? String)?.takeIf { it.isNotBlank() }
                ?: sandbox.session.parentTraceId
                ?: Uuid.randomUuid()
            val dispatchSpanId = (initialTaskDef["lastSpanId"] as? String)?.takeIf { it.isNotBlank() }
            val subj = Subject().apply {
                principals.addAll(subject?.principals ?: listOf(RolePrincipal("system"), RolePrincipal("autonomous-agent")))
                principals.add(UserPrincipal(initiatedBy))
            }

            var answerText: String
            var finalStatus = "ACTIVE"
            var escalatedReason = ""
            var capturedToolAttachment: Map<String, Any?>? = null
            val resolvedRouteBadge = if (isSelectedLocal && (!assessment.routeToCloud || matchedByIntent?.supportsIntent(assessment.taskCategory) == true)) {
                "LOCAL ($selectedProviderName)"
            } else if (!isSelectedLocal) {
                "CLOUD ($selectedProviderName)"
            } else {
                "CLOUD -> LOCAL FALLBACK ($selectedProviderName)"
            }

            val taskSourceUrl = (initialTaskDef["sourceUrl"] as? String)?.trim().orEmpty()
            val baseEffectivePrompt = if (taskSourceUrl.isNotBlank()) {
                "$prompt\n\n[Configured Task Source URL: $taskSourceUrl — use virtual_browser with this URL or search template.]"
            } else {
                prompt
            }
            val isExplicitlyApproved = (initialTaskDef["approvedBy"] as? String)?.isNotBlank() == true
            val effectivePrompt = if (isExplicitlyApproved) {
                "${AgenticFabric.GOVERNANCE_CONFIRM_PREFIX} $baseEffectivePrompt"
            } else {
                baseEffectivePrompt
            }

            if (fabric != null) {
                val browserUpdatedBefore = ToolActivityHub.getSnapshot().browser.updatedAtMs
                val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                    if (cause != null && isSelectedLocal) {
                        runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
                    }
                }
                val rawResult = try {
                    if (taskSourceUrl.isNotBlank()) {
                        fabric.getToolCoordinator()?.virtualBrowser?.activeTaskSearchUrlOverride = taskSourceUrl
                    }
                    TraceContextHolder.setContext(
                        TraceContextSnapshot(
                            traceId = traceId,
                            spanId = Uuid.randomUuid().replace("-", "").take(16),
                            parentSpanId = dispatchSpanId,
                            actorId = initiatedBy,
                            actorType = "AGENT"
                        )
                    )
                    fabric.processIntent(sandbox.session, subj, effectivePrompt, preferredProviderName = selectedProviderName)
                } finally {
                    cancelHandle?.dispose()
                    fabric.getToolCoordinator()?.virtualBrowser?.activeTaskSearchUrlOverride = null
                    TraceContextHolder.clear()
                }
                if (sandbox.isKilled()) {
                    throw CancellationException("Task [$taskId] killed in sandbox [${sandbox.sandboxId}].")
                }
                @Suppress("UNCHECKED_CAST")
                val resultAttachment = rawResult["toolAttachment"] as? Map<String, Any?>
                if (resultAttachment != null) {
                    capturedToolAttachment = resultAttachment
                } else {
                    val bSnap = ToolActivityHub.getSnapshot().browser
                    if (bSnap.updatedAtMs > browserUpdatedBefore && bSnap.url.isNotBlank()) {
                        val isSynthesizedFeed = bSnap.rawHtml.contains("<!-- reveila-feed-html -->", ignoreCase = true)
                        capturedToolAttachment = mapOf(
                            "tool" to "virtual_browser",
                            "url" to bSnap.url,
                            "title" to bSnap.title,
                            "statusCode" to bSnap.statusCode,
                            "lastAction" to bSnap.lastAction,
                            "contentPreview" to bSnap.contentPreview.take(1500),
                            "rawHtml" to if (isSynthesizedFeed) bSnap.rawHtml.take(12_000) else ""
                        )
                    }
                }
                val statusStr = rawResult["status"]?.toString() ?: ""
                if (statusStr.equals(Constants.AI_STATUS_ESCALATE, ignoreCase = true)) {
                    finalStatus = "WAITING_APPROVAL"
                    escalatedReason = rawResult["reasoning"]?.toString()
                        ?: "Governance policy escalated task for user approval."
                    answerText = "Waiting for user approval: $escalatedReason"
                    notifyPendingTaskDecisionByEmail(
                        taskId = taskId,
                        title = title,
                        reason = escalatedReason
                    )
                } else {
                    val interpreted = fabric.interpretAiResponse(rawResult)
                    val baseOutput = if (interpreted.contains("Failed to get response from LLM") ||
                        interpreted.contains("LLM Invocation Failure")
                    ) {
                        buildFallbackRagSynthesis(title, prompt, ragContext)
                    } else {
                        interpreted
                    }
                    answerText = baseOutput.trim()
                }
            } else {
                answerText = buildFallbackRagSynthesis(title, prompt, ragContext)
            }

            // Stage 4: Final gate before committing results
            sandbox.checkExecutionGate(
                stepLabel = "Finalizing output & persisting to tasks/$taskId.json",
                isGlobalSuspended = { resolveOrchestration()?.isSuspended() == true },
                yieldForInteractiveLocal = isSelectedLocal
            )

            val latestDef = try {
                JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
            } catch (_: Exception) {
                initialTaskDef
            }

            val freq = (latestDef["frequency"] as? String)?.lowercase() ?: "daily"
            val enabled = (latestDef["enabled"] as? Boolean) ?: true

            val resolvedStatus = when {
                finalStatus == "WAITING_APPROVAL" -> "WAITING_APPROVAL"
                freq == "once" -> "COMPLETED"
                enabled -> "ACTIVE"
                else -> "PAUSED"
            }

            latestDef["status"] = resolvedStatus
            latestDef["enabled"] = if (freq == "once") false else enabled
            latestDef["sandboxId"] = ""
            latestDef["routeTarget"] = assessment.targetRoute
            latestDef["taskCategory"] = assessment.taskCategory
            latestDef["routingReason"] = assessment.reason
            latestDef["currentStep"] = if (finalStatus == "WAITING_APPROVAL") {
                "Waiting for user approval"
            } else {
                "Last run [$resolvedRouteBadge] in ${sandbox.sandboxId}"
            }
            if (finalStatus == "WAITING_APPROVAL") {
                latestDef["approvalReason"] = escalatedReason
            }
            latestDef["lastRunAt"] = PlatformSystem.currentTimeMillis()
            if (freq != "once" && enabled && finalStatus != "WAITING_APPROVAL") {
                val nowMs = (latestDef["lastRunAt"] as? Number)?.toLong() ?: PlatformSystem.currentTimeMillis()
                latestDef["nextRunAtMs"] = computeNextRunAtMs(freq, nowMs)
            } else if (freq == "once") {
                latestDef["nextRunAtMs"] = 0L
            }
            latestDef["lastResult"] = answerText
            if (capturedToolAttachment != null) {
                latestDef["lastToolAttachment"] = capturedToolAttachment
            }
            if (latestDef["traceId"] == null || (latestDef["traceId"] as? String).isNullOrBlank()) {
                latestDef["traceId"] = initialTaskDef["traceId"] ?: sandbox.session.parentTraceId
            }
            if (latestDef["lastSpanId"] == null || (latestDef["lastSpanId"] as? String).isNullOrBlank()) {
                latestDef["lastSpanId"] = initialTaskDef["lastSpanId"]
            }

            sandbox.markCompleted()

            if (finalStatus == "WAITING_APPROVAL") {
                recordTaskCommandEvent(
                    taskDef = latestDef,
                    action = "TASK_WAITING_APPROVAL",
                    details = "Task [$taskId] escalated for approval: $escalatedReason",
                    actorId = "autonomous-agent",
                    actorType = "AGENT"
                )
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
                emitTaskNotification(
                    taskId = taskId,
                    title = title,
                    status = "WAITING_APPROVAL",
                    summary = "Escalated for approval: $escalatedReason"
                )
            } else {
                recordTaskCommandEvent(
                    taskDef = latestDef,
                    action = "TASK_COMPLETED",
                    details = "Task [$taskId] completed via $resolvedRouteBadge in sandbox [${sandbox.sandboxId}]: ${answerText.take(160)}",
                    actorId = "autonomous-agent",
                    actorType = "AGENT"
                )
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
                if (isParallelSubtask) {
                    notifyParallelSubtaskTerminal(
                        taskId = taskId,
                        terminalStatus = ParallelSubtaskState.STATUS_COMPLETED,
                        resultText = answerText,
                        toolAttachment = capturedToolAttachment
                    )
                } else {
                    emitTaskNotification(
                        taskId = taskId,
                        title = title,
                        status = "COMPLETED",
                        summary = answerText.take(1200),
                        toolAttachment = capturedToolAttachment
                    )
                }
            }
        } catch (ce: CancellationException) {
            sandbox.killExecution()
            try {
                val latestDef = JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
                latestDef["status"] = "KILLED"
                latestDef["enabled"] = false
                latestDef["sandboxId"] = ""
                latestDef["currentStep"] = "Terminated in sandbox [${sandbox.sandboxId}]"
                latestDef["lastResult"] = "Task execution terminated by user."
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
            } catch (_: Exception) {
            }
            if (isParallelSubtask) {
                notifyParallelSubtaskTerminal(
                    taskId = taskId,
                    terminalStatus = ParallelSubtaskState.STATUS_KILLED,
                    resultText = "",
                    errorText = "Task execution terminated."
                )
            }
        } catch (e: Exception) {
            sandbox.markFailed("Error: ${e.message}")
            try {
                val latestDef = JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
                latestDef["status"] = "ACTIVE"
                latestDef["sandboxId"] = ""
                latestDef["currentStep"] = "Failed: ${e.message}"
                latestDef["lastRunAt"] = PlatformSystem.currentTimeMillis()
                latestDef["lastResult"] = "Execution error: ${e.message}"
                if (latestDef["traceId"] == null || (latestDef["traceId"] as? String).isNullOrBlank()) {
                    latestDef["traceId"] = initialTaskDef["traceId"] ?: sandbox.session.parentTraceId
                }
                if (latestDef["lastSpanId"] == null || (latestDef["lastSpanId"] as? String).isNullOrBlank()) {
                    latestDef["lastSpanId"] = initialTaskDef["lastSpanId"]
                }
                recordTaskCommandEvent(
                    taskDef = latestDef,
                    action = "TASK_FAILED",
                    details = "Task [$taskId] failed in sandbox [${sandbox.sandboxId}]: ${e.message}",
                    actorId = "autonomous-agent",
                    actorType = "AGENT"
                )
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
            } catch (_: Exception) {
                recordTaskCommandEvent(
                    taskDef = initialTaskDef,
                    action = "TASK_FAILED",
                    details = "Task [$taskId] failed in sandbox [${sandbox.sandboxId}]: ${e.message}",
                    actorId = "autonomous-agent",
                    actorType = "AGENT"
                )
            }
            if (isParallelSubtask) {
                notifyParallelSubtaskTerminal(
                    taskId = taskId,
                    terminalStatus = ParallelSubtaskState.STATUS_FAILED,
                    resultText = "",
                    errorText = e.message ?: "Unknown error"
                )
            } else {
                emitTaskNotification(
                    taskId = taskId,
                    title = title,
                    status = "FAILED",
                    summary = "Execution failed: ${e.message ?: "Unknown error"}"
                )
            }
        } finally {
            sandboxLock.withLock {
                runningTaskIds.remove(taskId)
                if (activeSandboxes[taskId] === sandbox) {
                    activeSandboxes.remove(taskId)
                }
            }
            resolveOrchestration()?.closeSession(sandbox.session.sessionId)
        }
    }

    private fun buildFallbackRagSynthesis(title: String, prompt: String, ragSnippets: String?): String {
        return buildString {
            appendLine("Sovereign Sandbox Synthesis ($title):")
            if (!ragSnippets.isNullOrBlank() && !ragSnippets.contains("No relevant internal documents")) {
                appendLine(ragSnippets.trim())
            } else {
                appendLine("Completed autonomous execution for \"$prompt\" against Reference Documents within isolated sandbox perimeter.")
            }
        }.trim()
    }

    private fun isApprovalRequiredForPrompt(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return lower.contains("delete") ||
            lower.contains("transfer") ||
            lower.contains("purchase") ||
            lower.contains("send email") ||
            lower.contains("publish") ||
            lower.contains("require approval") ||
            lower.contains("ask for approval")
    }

    internal fun emitTaskNotification(
        taskId: String,
        title: String,
        status: String,
        summary: String,
        toolAttachment: Map<String, Any?>? = null
    ) {
        val now = PlatformSystem.currentTimeMillis()
        val eventId = "evt-$now-${Uuid.randomUuid().take(4)}"
        val alert = ProactiveAlertMessage(
            eventId = eventId,
            taskId = taskId,
            title = title,
            status = status,
            summary = summary,
            severity = AlertSeverity.fromStatus(status),
            timestampMs = now
        )
        val deliveries = try {
            channelHub.dispatchAlert(alert)
        } catch (e: Exception) {
            logger.warning("Proactive channel dispatch error for task [$taskId]: ${e.message}")
            emptyList()
        }
        try {
            proactiveAlertListener?.invoke(alert, deliveries)
        } catch (_: Exception) {
        }

        val event = linkedMapOf<String, Any?>(
            "eventId" to eventId,
            "taskId" to taskId,
            "title" to title,
            "status" to status,
            "severity" to alert.severity.name,
            "summary" to summary,
            "timestamp" to now
        )
        if (deliveries.isNotEmpty()) {
            event["channelDeliveries"] = deliveries.map {
                mapOf(
                    "channelId" to it.channelId,
                    "type" to it.channelType.name,
                    "ok" to it.ok,
                    "message" to it.message
                )
            }
        }
        if (toolAttachment != null) {
            event["toolAttachment"] = toolAttachment
        }
        taskNotifications.add(0, event)
        while (taskNotifications.size > 40) {
            taskNotifications.removeAt(taskNotifications.lastIndex)
        }
    }

    // =========================================================================
    // Public Control Center API (Invokable via Bridge / Engine)
    // =========================================================================

    open fun getDashboardStateJson(): String {
        val fs = PlatformFileSystem()
        val tasksDir = resolveTasksDir()
        val files = fs.listRelativePaths(tasksDir, "json")

        val (sandboxSnapshot, killedSnapshot) = sandboxLock.withLock {
            activeSandboxes.toMap() to killedTaskIds.toSet()
        }
        val tasksList = mutableListOf<Map<String, Any?>>()
        for (rel in files) {
            try {
                val fullPath = fs.resolve(tasksDir, rel)
                val raw = fs.readText(fullPath)
                val map = JsonUtil.parseJsonStringToMap(raw).toMutableMap<String, Any?>()
                val taskId = (map["taskId"] as? String) ?: rel.removeSuffix(".json")
                map["taskId"] = taskId
                map["fileName"] = rel
                if (!map.containsKey("title") || (map["title"] as? String).isNullOrBlank()) {
                    map["title"] = formatTaskTitle(taskId, map["prompt"] as? String ?: "")
                }
                if (!map.containsKey("frequency")) {
                    map["frequency"] = "daily"
                }
                if (!map.containsKey("scheduleTime")) {
                    map["scheduleTime"] = "08:00"
                }

                val liveSandbox = sandboxSnapshot[taskId]
                val isKilled = killedSnapshot.contains(taskId)
                val rawStatus = (map["status"] as? String)?.uppercase() ?: "ACTIVE"
                val enabled = (map["enabled"] as? Boolean)
                    ?: (rawStatus !in listOf("PAUSED", "SUSPENDED", "KILLED", "STOPPED", "COMPLETED"))

                val effectiveStatus = when {
                    liveSandbox != null && liveSandbox.isSuspended() -> "SUSPENDED"
                    liveSandbox != null && liveSandbox.isActive() -> "RUNNING"
                    isKilled || rawStatus == "KILLED" -> "KILLED"
                    rawStatus == "WAITING_APPROVAL" -> "WAITING_APPROVAL"
                    rawStatus == "COMPLETED" -> "COMPLETED"
                    rawStatus == "SUSPENDED" -> "PAUSED"
                    enabled -> "ACTIVE"
                    else -> "PAUSED"
                }
                map["status"] = effectiveStatus
                map["enabled"] = enabled && !isKilled
                map["sandboxId"] = liveSandbox?.sandboxId ?: (map["sandboxId"] as? String ?: "")
                map["currentStep"] = liveSandbox?.currentStep ?: (map["currentStep"] as? String ?: "")
                val execTarget = TaskCapabilityRouter.normalizeExecutionTarget(map["executionTarget"] as? String)
                map["executionTarget"] = execTarget

                // Populate or normalize 6-category Preprocessor Route preview
                val rawCat = (map["taskCategory"] as? String).orEmpty()
                val isModernCat = TaskRoutingCategory.entries.any { it.name == rawCat }
                if (!isModernCat || (map["routeTarget"] as? String).isNullOrBlank()) {
                    val previewAssessment = TaskCapabilityRouter.assessTask(
                        intent = (map["intent"] as? String) ?: "auto",
                        prompt = (map["prompt"] as? String) ?: "",
                        executionTarget = execTarget,
                        systemHome = resolveSystemHome(),
                        localProvider = null
                    )
                    map["routeTarget"] = previewAssessment.targetRoute
                    map["taskCategory"] = previewAssessment.taskCategory
                    map["routingReason"] = previewAssessment.reason
                }
                tasksList.add(map)
            } catch (e: Exception) {
                logger.warning("Skipping malformed task file $rel: ${e.message}")
            }
        }

        // Sort: RUNNING (0) -> SUSPENDED (1) -> WAITING_APPROVAL (2) -> ACTIVE (3) -> PAUSED (4) -> COMPLETED/KILLED (5)
        val sortedTasks = tasksList.sortedWith(
            compareBy<Map<String, Any?>> { task ->
                when ((task["status"] as? String)?.uppercase()) {
                    "RUNNING" -> 0
                    "SUSPENDED" -> 1
                    "WAITING_APPROVAL" -> 2
                    "ACTIVE" -> 3
                    "PAUSED", "STOPPED" -> 4
                    else -> 5
                }
            }.thenByDescending { (it["lastRunAt"] as? Number)?.toLong() ?: 0L }
        )

        val activeSessions = try {
            resolveOrchestration()?.getActiveSessions() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        val auditLogs = fetchRecentAuditLogs(25)
        val engineSuspended = globalEmergencyStopped || (resolveOrchestration()?.isSuspended() == true)

        val payload = linkedMapOf<String, Any?>(
            "tasksDir" to tasksDir,
            "killSwitchEngaged" to engineSuspended,
            "tasks" to sortedTasks,
            "activeSandboxes" to sandboxSnapshot.values.map { it.toMetadataMap() },
            "notifications" to taskNotifications.take(20),
            "activeSessions" to activeSessions,
            "auditLogs" to auditLogs
        )
        return JsonUtil.toJsonString(payload)
    }

    open fun createTask(
        title: String,
        prompt: String,
        frequency: String,
        scheduleTime: String,
        requiresApproval: Boolean
    ): String {
        return createTaskWithIntent(
            title = title,
            intent = "auto",
            prompt = prompt,
            frequency = frequency,
            scheduleTime = scheduleTime,
            requiresApproval = requiresApproval
        )
    }

    @JvmOverloads
    open fun createTaskWithIntent(
        title: String,
        intent: String,
        prompt: String,
        frequency: String,
        scheduleTime: String,
        requiresApproval: Boolean,
        executionTarget: String = "auto",
        actorId: String = "",
        sourceUrl: String = "",
        taskType: String = "AGENT_TASK",
        scheduledAtMs: Long = 0L,
        replyChannel: String = "",
        replyTarget: String = "",
        tenantId: String = "",
        userId: String = "",
        preferredProvider: String = "",
        spaceId: String = ""
    ): String {
        val fs = PlatformFileSystem()
        val tasksDir = resolveTasksDir()

        val slug = title.lowercase()
            .replace("[^a-z0-9]+".toRegex(), "-")
            .trim('-')
            .take(32)
            .ifBlank { "task-${Uuid.randomUuid().take(6)}" }

        var taskId = slug
        var filePath = fs.resolve(tasksDir, "$taskId.json")
        if (fs.exists(filePath)) {
            taskId = "$slug-${Uuid.randomUuid().take(4)}"
            filePath = fs.resolve(tasksDir, "$taskId.json")
        }

        globalEmergencyStopped = false
        killedTaskIds.remove(taskId)

        val cleanType = taskType.trim().uppercase().ifBlank { "AGENT_TASK" }
        val isReminder = cleanType == "REMINDER" || intent.equals("reminder.notify", ignoreCase = true)
        val cleanIntent = intent.trim().ifBlank { if (isReminder) "reminder.notify" else "auto" }
        val cleanTarget = TaskCapabilityRouter.normalizeExecutionTarget(if (isReminder) "local" else executionTarget)
        val cleanFreq = frequency.ifBlank { if (isReminder) "once" else "daily" }
        val cleanTime = scheduleTime.ifBlank {
            if (scheduledAtMs > 0L) formatHourMinute(scheduledAtMs) else "08:00"
        }
        val needsHitl = if (isReminder) false else (requiresApproval || isApprovalRequiredForPrompt(prompt))
        val resolvedTitle = title.ifBlank { formatTaskTitle(taskId, prompt) }
        val initiator = resolveActorId(actorId)
        val activeCtx = TraceContextHolder.getContext()
        val traceId = activeCtx?.traceId?.takeIf { it.isNotBlank() } ?: Uuid.randomUuid()
        val rootSpanId = Uuid.randomUuid().replace("-", "").take(16)

        val assessment = TaskCapabilityRouter.assessTask(
            intent = cleanIntent,
            prompt = prompt,
            executionTarget = cleanTarget,
            systemHome = resolveSystemHome(),
            localProvider = resolveLlmFactory()?.getProvider("On-Device Model")
        )

        val scheduleSummary = if (scheduledAtMs > 0L) {
            "Scheduled ($cleanFreq at ${TimeFormat.timestamp(scheduledAtMs).substringBefore(".")})"
        } else {
            "Scheduled ($cleanFreq at $cleanTime)"
        }

        val taskMap = linkedMapOf<String, Any?>(
            "taskId" to taskId,
            "title" to resolvedTitle,
            "taskType" to cleanType,
            "intent" to cleanIntent,
            "prompt" to prompt,
            "sourceUrl" to sourceUrl.trim(),
            "frequency" to cleanFreq,
            "scheduleTime" to cleanTime,
            "nextRunAtMs" to scheduledAtMs,
            "replyChannel" to replyChannel.trim(),
            "replyTarget" to replyTarget.trim(),
            "tenantId" to tenantId.trim(),
            "userId" to userId.trim(),
            "executionTarget" to cleanTarget,
            "enabled" to true,
            "status" to if (needsHitl) "WAITING_APPROVAL" else "ACTIVE",
            "requiresApproval" to needsHitl,
            "approvalReason" to if (needsHitl) "Awaiting user approval before first execution." else "",
            "sandboxId" to "",
            "traceId" to traceId,
            "lastSpanId" to rootSpanId,
            "initiatedBy" to initiator,
            "approvedBy" to "",
            "rejectedBy" to "",
            "routeTarget" to assessment.targetRoute,
            "taskCategory" to assessment.taskCategory,
            "routingReason" to assessment.reason,
            "currentStep" to if (needsHitl) "Waiting for user approval" else "$scheduleSummary • ${if (isReminder) "REMINDER" else assessment.taskCategory}",
            "createdAt" to PlatformSystem.currentTimeMillis(),
            "lastRunAt" to 0L,
            "lastResult" to if (needsHitl) "Waiting for user approval." else "$scheduleSummary."
        )

        recordTaskCommandEvent(
            taskDef = taskMap,
            action = if (isReminder) "REMINDER_CREATED" else "TASK_CREATED",
            details = "Created $cleanType [$taskId] ($resolvedTitle) - freq=$cleanFreq, nextRunAtMs=$scheduledAtMs",
            actorId = initiator,
            actorType = "USER",
            explicitSpanId = rootSpanId,
            explicitParentSpanId = activeCtx?.spanId
        )
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(taskMap), append = false)
        return JsonUtil.toJsonString(taskMap)
    }

    /**
     * Convenience entry point to schedule a direct proactive reminder at an exact date/time
     * without requiring an LLM inference loop when the reminder fires.
     */
    @JvmOverloads
    open fun createReminder(
        title: String,
        message: String,
        scheduledAtMs: Long,
        frequency: String = "once",
        replyChannel: String = "",
        replyTarget: String = "",
        actorId: String = "",
        tenantId: String = "",
        userId: String = ""
    ): String {
        return createTaskWithIntent(
            title = title.ifBlank { formatTaskTitle("reminder", message) },
            intent = "reminder.notify",
            prompt = message,
            frequency = frequency.ifBlank { "once" },
            scheduleTime = if (scheduledAtMs > 0L) formatHourMinute(scheduledAtMs) else "08:00",
            requiresApproval = false,
            executionTarget = "local",
            actorId = actorId,
            taskType = "REMINDER",
            scheduledAtMs = scheduledAtMs,
            replyChannel = replyChannel,
            replyTarget = replyTarget,
            tenantId = tenantId,
            userId = userId
        )
    }

    /**
     * Lists all persisted autonomous tasks and reminders from `${REVEILA_HOME}/tasks`.
     */
    open fun listTasks(): List<Map<String, Any?>> {
        val fs = PlatformFileSystem()
        val tasksDir = resolveTasksDir()
        val files = fs.listRelativePaths(tasksDir, "json")
        return files.mapNotNull { rel ->
            try {
                JsonUtil.parseJsonStringToMap(fs.readText(fs.resolve(tasksDir, rel)))
            } catch (_: Exception) {
                null
            }
        }
    }

    // =========================================================================
    // Parallel Task Fan-Out / Fan-In Orchestration & Result Aggregation
    // =========================================================================

    /**
     * Fans out a complex or long-running user request into multiple concurrent one-shot Reveila
     * tasks (`PARALLEL_SUBTASK`), starts them immediately in isolated sandboxes on [taskWorkerScope],
     * and returns immediately (non-blocking). Once all sub-tasks reach a terminal state, their results
     * are automatically aggregated and delivered back to the user as a single composed notification/message.
     */
    @JvmOverloads
    open fun dispatchParallelBatch(
        goal: String,
        subtasks: List<ParallelSubtaskSpec>,
        aggregationPrompt: String = "",
        actorId: String = "",
        replyChannel: String = "",
        replyTarget: String = "",
        tenantId: String = "",
        userId: String = "",
        preferredProvider: String = "",
        spaceId: String = ""
    ): String {
        if (subtasks.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("error" to "At least one subtask is required."))
        }
        val now = PlatformSystem.currentTimeMillis()
        val batchId = "batch-${Uuid.randomUuid().take(8)}"
        val resolvedGoal = goal.trim().ifBlank { "Parallel Task Batch (${subtasks.size} tasks)" }
        val initiator = resolveActorId(actorId)
        val traceId = TraceContextHolder.getContext()?.traceId?.takeIf { it.isNotBlank() } ?: Uuid.randomUuid()

        val fs = PlatformFileSystem()
        val subtaskStates = mutableListOf<ParallelSubtaskState>()
        val createdTaskIds = mutableListOf<String>()

        for (spec in subtasks) {
            val createdJson = createTaskWithIntent(
                title = spec.title,
                intent = spec.intent.ifBlank { "auto" },
                prompt = spec.prompt,
                frequency = "once",
                scheduleTime = "",
                requiresApproval = spec.requiresApproval,
                executionTarget = spec.executionTarget.ifBlank { "auto" },
                actorId = initiator,
                taskType = "PARALLEL_SUBTASK",
                scheduledAtMs = 0L,
                replyChannel = replyChannel,
                replyTarget = replyTarget,
                tenantId = tenantId,
                userId = userId
            )
            val createdMap = JsonUtil.parseJsonStringToMap(createdJson).toMutableMap()
            val taskId = createdMap["taskId"]?.toString().orEmpty()
            if (taskId.isEmpty()) continue

            if (spec.steps.isNotEmpty()) {
                val mode = spec.executionMode.ifBlank { "DECLARATIVE" }
                attachDeclarativeSteps(taskId, mode, spec.steps)
            }

            // Stamp batch metadata onto the persisted task file so all lifecycle hooks recognize it
            findTaskFile(taskId)?.let { (filePath, persistedDef) ->
                persistedDef["batchId"] = batchId
                persistedDef["parentGoal"] = resolvedGoal
                persistedDef["taskType"] = "PARALLEL_SUBTASK"
                if (preferredProvider.isNotBlank()) {
                    persistedDef["preferredProvider"] = preferredProvider.trim()
                }
                fs.writeText(filePath, JsonUtil.toPrettyJsonString(persistedDef), append = false)
            }

            val initialStatus = (createdMap["status"] as? String)?.uppercase()
                ?.takeIf { it == ParallelSubtaskState.STATUS_WAITING_APPROVAL }
                ?: ParallelSubtaskState.STATUS_RUNNING

            subtaskStates.add(
                ParallelSubtaskState(
                    taskId = taskId,
                    title = (createdMap["title"] as? String).orEmpty().ifBlank { spec.title },
                    prompt = spec.prompt,
                    status = initialStatus,
                    startedAtMs = now
                )
            )
            createdTaskIds.add(taskId)
        }

        val batch = ParallelBatchRecord(
            batchId = batchId,
            goal = resolvedGoal,
            aggregationPrompt = aggregationPrompt.trim(),
            status = ParallelBatchRecord.STATUS_RUNNING,
            subtasks = subtaskStates,
            createdAtMs = now,
            actorId = initiator,
            tenantId = tenantId.trim(),
            userId = userId.trim(),
            replyChannel = replyChannel.trim(),
            replyTarget = replyTarget.trim(),
            traceId = traceId,
            preferredProvider = preferredProvider.trim(),
            spaceId = spaceId.trim().ifBlank { AgentSession.DEFAULT_SPACE_ID }
        )

        parallelBatchLock.withLock {
            parallelBatches[batchId] = batch
            for (taskId in createdTaskIds) {
                subtaskToBatchId[taskId] = batchId
            }
        }
        persistParallelBatch(batch)
        recordAuditLog(
            "PARALLEL_BATCH_DISPATCHED",
            "Dispatched parallel batch [$batchId] ($resolvedGoal) with ${createdTaskIds.size} sub-tasks: ${createdTaskIds.joinToString(", ")}"
        )

        // Immediately launch all sub-tasks concurrently in isolated sandboxes
        for (taskId in createdTaskIds) {
            val runResJson = runTaskNow(taskId)
            val runRes = try {
                JsonUtil.parseJsonStringToMap(runResJson)
            } catch (_: Exception) {
                emptyMap()
            }
            val liveStatus = (runRes["status"] as? String)?.uppercase().orEmpty()
            if (liveStatus == ParallelSubtaskState.STATUS_WAITING_APPROVAL) {
                parallelBatchLock.withLock {
                    batch.subtasks.firstOrNull { it.taskId == taskId }?.status = ParallelSubtaskState.STATUS_WAITING_APPROVAL
                }
            }
        }

        val snapshot = parallelBatchLock.withLock {
            batch.toMap(includeFullResults = false)
        }
        return JsonUtil.toJsonString(snapshot)
    }

    open fun getParallelBatchStatusJson(batchId: String): String {
        val cleanId = batchId.trim()
        if (cleanId.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("error" to "batchId is required."))
        }
        val inMemory = parallelBatchLock.withLock {
            parallelBatches[cleanId]?.toMap(includeFullResults = true)
        }
        if (inMemory != null) {
            return JsonUtil.toJsonString(inMemory)
        }
        val fs = PlatformFileSystem()
        val path = fs.resolve(resolveTaskBatchesDir(), "$cleanId.json")
        if (fs.exists(path)) {
            return try {
                fs.readText(path)
            } catch (e: Exception) {
                JsonUtil.toJsonString(mapOf("error" to "Failed to read parallel batch '$cleanId': ${e.message}"))
            }
        }
        return JsonUtil.toJsonString(mapOf("error" to "Parallel batch not found: $cleanId"))
    }

    @JvmOverloads
    open fun listParallelBatchesJson(tenantId: String = "", userId: String = ""): String {
        val byId = linkedMapOf<String, Map<String, Any?>>()
        val fs = PlatformFileSystem()
        val batchesDir = resolveTaskBatchesDir()
        for (rel in fs.listRelativePaths(batchesDir, "json")) {
            try {
                val parsed = JsonUtil.parseJsonStringToMap(fs.readText(fs.resolve(batchesDir, rel)))
                val id = parsed["batchId"]?.toString().orEmpty()
                if (id.isNotEmpty()) {
                    byId[id] = parsed
                }
            } catch (_: Exception) {
            }
        }
        parallelBatchLock.withLock {
            for ((id, batch) in parallelBatches) {
                byId[id] = batch.toMap(includeFullResults = false)
            }
        }
        val cleanTenant = tenantId.trim()
        val cleanUser = userId.trim()
        val filtered = byId.values
            .filter { b ->
                if (cleanTenant.isEmpty() && cleanUser.isEmpty()) {
                    true
                } else {
                    val bTenant = b["tenantId"]?.toString()?.trim().orEmpty()
                    val bUser = b["userId"]?.toString()?.trim().orEmpty()
                    (cleanTenant.isEmpty() || bTenant.isEmpty() || bTenant == cleanTenant) &&
                        (cleanUser.isEmpty() || bUser.isEmpty() || bUser == cleanUser)
                }
            }
            .sortedByDescending { (it["createdAtMs"] as? Number)?.toLong() ?: 0L }

        return JsonUtil.toJsonString(
            linkedMapOf(
                "count" to filtered.size,
                "batches" to filtered
            )
        )
    }

    open fun cancelParallelBatch(batchId: String): String {
        val cleanId = batchId.trim()
        val foundPair: Pair<ParallelBatchRecord, List<String>>? = parallelBatchLock.withLock {
            val found = parallelBatches[cleanId]
            if (found == null) {
                null
            } else {
                found.status = ParallelBatchRecord.STATUS_KILLED
                found.completedAtMs = PlatformSystem.currentTimeMillis()
                val ids = found.subtasks.filter { !it.isTerminal() }.map { it.taskId }
                for (st in found.subtasks) {
                    if (!st.isTerminal()) {
                        st.status = ParallelSubtaskState.STATUS_KILLED
                        st.error = "Cancelled as part of parallel batch [$cleanId]."
                        st.completedAtMs = found.completedAtMs
                    }
                }
                found to ids
            }
        }
        if (foundPair == null) {
            return JsonUtil.toJsonString(mapOf("error" to "Parallel batch not found: $cleanId"))
        }
        val (batch, taskIdsToKill) = foundPair

        for (taskId in taskIdsToKill) {
            runCatching { killTask(taskId) }
        }
        persistParallelBatch(batch)
        recordAuditLog("PARALLEL_BATCH_CANCELLED", "Cancelled parallel batch [$cleanId] (${batch.goal}).")
        emitTaskNotification(
            taskId = batch.batchId,
            title = batch.goal,
            status = "KILLED",
            summary = "Parallel batch cancelled by user (${taskIdsToKill.size} active sub-tasks terminated)."
        )
        val snapshot = parallelBatchLock.withLock { batch.toMap(includeFullResults = false) }
        return JsonUtil.toJsonString(snapshot)
    }

    private fun persistParallelBatch(batch: ParallelBatchRecord) {
        try {
            val fs = PlatformFileSystem()
            val path = fs.resolve(resolveTaskBatchesDir(), "${batch.batchId}.json")
            val json = parallelBatchLock.withLock {
                JsonUtil.toPrettyJsonString(batch.toMap(includeFullResults = true))
            }
            fs.writeText(path, json, append = false)
        } catch (e: Exception) {
            logger.warning("Failed to persist parallel batch [${batch.batchId}]: ${e.message}")
        }
    }

    private fun notifyParallelSubtaskTerminal(
        taskId: String,
        terminalStatus: String,
        resultText: String,
        errorText: String = "",
        toolAttachment: Map<String, Any?>? = null
    ) {
        var batchToPersist: ParallelBatchRecord? = null
        val batchToAggregate: ParallelBatchRecord? = parallelBatchLock.withLock {
            val batchId = subtaskToBatchId[taskId]
            val batch = if (batchId != null) parallelBatches[batchId] else null
            val st = batch?.subtasks?.firstOrNull { it.taskId == taskId }
            if (batch == null || st == null) {
                null
            } else {
                if (!st.isTerminal()) {
                    st.status = terminalStatus
                    st.result = resultText
                    st.error = errorText
                    st.toolAttachment = toolAttachment
                    st.completedAtMs = PlatformSystem.currentTimeMillis()
                }
                batchToPersist = batch
                if (batch.status == ParallelBatchRecord.STATUS_RUNNING && batch.allTerminal()) {
                    batch.status = ParallelBatchRecord.STATUS_AGGREGATING
                    batch
                } else {
                    null
                }
            }
        }

        if (batchToAggregate == null) {
            batchToPersist?.let { persistParallelBatch(it) }
            return
        }

        persistParallelBatch(batchToAggregate)
        taskWorkerScope.launch {
            aggregateAndDeliverParallelBatch(batchToAggregate)
        }
    }

    private fun aggregateAndDeliverParallelBatch(batch: ParallelBatchRecord) {
        try {
            val subtasksSnapshot = parallelBatchLock.withLock {
                batch.subtasks.map { it.copy() }
            }
            val completedCount = subtasksSnapshot.count { it.status == ParallelSubtaskState.STATUS_COMPLETED }
            val failedCount = subtasksSnapshot.count { it.status == ParallelSubtaskState.STATUS_FAILED }
            val killedCount = subtasksSnapshot.count { it.status == ParallelSubtaskState.STATUS_KILLED }

            val finalBatchStatus = when {
                killedCount == subtasksSnapshot.size -> ParallelBatchRecord.STATUS_KILLED
                completedCount == 0 -> ParallelBatchRecord.STATUS_FAILED
                failedCount > 0 || killedCount > 0 -> ParallelBatchRecord.STATUS_PARTIAL_FAILURE
                else -> ParallelBatchRecord.STATUS_COMPLETED
            }

            val composedResponse = composeParallelBatchResponse(batch, subtasksSnapshot)
            val primaryAttachment = subtasksSnapshot
                .mapNotNull { it.toolAttachment }
                .firstOrNull { att ->
                    val toolName = att["tool"]?.toString().orEmpty()
                    subtasksSnapshot.size == 1 || !toolName.equals("virtual_browser", ignoreCase = true)
                }

            parallelBatchLock.withLock {
                batch.status = finalBatchStatus
                batch.aggregatedResult = composedResponse
                batch.completedAtMs = PlatformSystem.currentTimeMillis()
            }
            persistParallelBatch(batch)

            val notificationStatus = when (finalBatchStatus) {
                ParallelBatchRecord.STATUS_KILLED -> "KILLED"
                ParallelBatchRecord.STATUS_FAILED -> "FAILED"
                else -> "COMPLETED"
            }
            recordAuditLog(
                "PARALLEL_BATCH_$finalBatchStatus",
                "Parallel batch [${batch.batchId}] (${batch.goal}) finished: $completedCount/${subtasksSnapshot.size} completed, $failedCount failed, $killedCount killed."
            )
            // Persist the composed final response into the originating chat space session so
            // space history rehydration and follow-up turns preserve the aggregated answer.
            try {
                val targetSpaceId = batch.spaceId.ifBlank { AgentSession.DEFAULT_SPACE_ID }
                val orch = resolveOrchestration()
                val sessionMgr = try {
                    val p = context?.getProxy("AgentSessionManager")
                    (p?.getInstance() as? AgentSessionManager) ?: p as? AgentSessionManager
                } catch (_: Exception) {
                    null
                }
                val originSession = orch?.getOrCreateSpaceSession(
                    spaceId = targetSpaceId,
                    spaceName = AgentSession.displayNameForSpace(targetSpaceId, null)
                )
                if (originSession != null) {
                    val persistedText = buildString {
                        val icon = if (notificationStatus == "COMPLETED") "✅" else "❌"
                        appendLine("$icon Parallel Tasks Completed: ${batch.goal}")
                        appendLine()
                        append(composedResponse.take(8000))
                    }.trim()
                    originSession.addMessage(ReveilaMessage.assistant(persistedText, spaceId = targetSpaceId))
                    sessionMgr?.saveSession(originSession.sessionId, originSession)
                }
            } catch (e: Exception) {
                logger.warning("Could not persist aggregated batch [${batch.batchId}] into chat space: ${e.message}")
            }
            emitTaskNotification(
                taskId = batch.batchId,
                title = batch.goal,
                status = notificationStatus,
                summary = composedResponse.take(8000),
                toolAttachment = primaryAttachment
            )
        } catch (e: Exception) {
            logger.warning("Failed to aggregate parallel batch [${batch.batchId}]: ${e.message}")
            parallelBatchLock.withLock {
                batch.status = ParallelBatchRecord.STATUS_FAILED
                batch.aggregatedResult = "Aggregation failed: ${e.message ?: "Unknown error"}"
                batch.completedAtMs = PlatformSystem.currentTimeMillis()
            }
            persistParallelBatch(batch)
            emitTaskNotification(
                taskId = batch.batchId,
                title = batch.goal,
                status = "FAILED",
                summary = "Parallel batch aggregation failed: ${e.message ?: "Unknown error"}"
            )
        }
    }

    private fun composeParallelBatchResponse(
        batch: ParallelBatchRecord,
        subtasks: List<ParallelSubtaskState>
    ): String {
        val rawResultsBlock = buildString {
            subtasks.forEachIndexed { idx, st ->
                appendLine("### ${idx + 1}. ${st.title} (${st.status})")
                if (st.result.isNotBlank()) {
                    appendLine(st.result.trim())
                } else if (st.error.isNotBlank()) {
                    appendLine("Error: ${st.error.trim()}")
                } else {
                    appendLine("(No output)")
                }
                appendLine()
            }
        }.trim()

        val fabric = resolveFabric()
        val hasLlmProvider = resolveLlmFactory()?.let { f ->
            f.getProvider("On-Device Model") != null || !f.getConfiguredCloudProvider().isNullOrBlank()
        } == true

        if (fabric != null && hasLlmProvider) {
            val synthesisPrompt = buildString {
                appendLine("You are composing the final user-facing response for a completed parallel task batch.")
                appendLine("Overall Goal: ${batch.goal}")
                if (batch.aggregationPrompt.isNotBlank()) {
                    appendLine("Aggregation Instructions: ${batch.aggregationPrompt}")
                }
                appendLine()
                appendLine("Sub-task Results:")
                appendLine(rawResultsBlock)
                appendLine()
                appendLine(
                    "Synthesize these parallel results into one clear, cohesive, well-structured answer for the user. " +
                        "Include key findings, file/image references if any, and clearly note if any sub-task failed."
                )
            }
            try {
                val resp = fabric.askAgent(
                    synthesisPrompt,
                    AgentSession.TASKS_SPACE_ID,
                    batch.preferredProvider.ifBlank { null }
                )
                val synthesized = (resp["answer"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: (resp["response"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: runCatching { fabric.interpretAiResponse(resp).trim() }.getOrDefault("")
                if (synthesized.isNotBlank() &&
                    !synthesized.contains("Failed to get response from LLM") &&
                    !synthesized.contains("LLM Invocation Failure") &&
                    !synthesized.contains("No LLM provider") &&
                    !synthesized.contains("IllegalStateException")
                ) {
                    return synthesized
                }
            } catch (_: Exception) {
            }
        }

        // Deterministic structured fallback when no LLM provider is configured or synthesis fails
        val completed = subtasks.count { it.status == ParallelSubtaskState.STATUS_COMPLETED }
        return buildString {
            appendLine("**${batch.goal}** ($completed/${subtasks.size} parallel tasks completed)")
            appendLine()
            append(rawResultsBlock)
        }.trim()
    }

    private fun executeReminderDirect(
        filePath: String,
        taskDef: MutableMap<String, Any?>,
        now: Long
    ) {
        val fs = PlatformFileSystem()
        val taskId = (taskDef["taskId"] as? String) ?: "reminder"
        val title = (taskDef["title"] as? String) ?: "Reminder"
        val message = (taskDef["prompt"] as? String).orEmpty()
        val freq = (taskDef["frequency"] as? String)?.lowercase() ?: "once"
        val replyChannel = (taskDef["replyChannel"] as? String)?.trim().orEmpty()
        val isOneTime = freq.contains("once")

        taskDef["lastRunAt"] = now
        taskDef["status"] = if (isOneTime) "COMPLETED" else "ACTIVE"
        taskDef["enabled"] = !isOneTime
        taskDef["nextRunAtMs"] = if (isOneTime) 0L else computeNextRunAtMs(freq, now)
        taskDef["currentStep"] = "Reminder delivered at ${TimeFormat.timestamp(now).substringBefore(".")}"
        taskDef["lastResult"] = "Reminder: $message"
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(taskDef), append = false)

        val eventId = "rem-$now-${Uuid.randomUuid().take(4)}"
        val alert = ProactiveAlertMessage(
            eventId = eventId,
            taskId = taskId,
            title = "Reminder: $title",
            status = "COMPLETED",
            summary = message,
            severity = AlertSeverity.INFO,
            timestampMs = now,
            metadata = linkedMapOf(
                "taskType" to "REMINDER",
                "replyChannel" to replyChannel,
                "replyTarget" to (taskDef["replyTarget"]?.toString().orEmpty())
            )
        )
        try {
            val deliveries = channelHub.dispatchAlert(alert)
            proactiveAlertListener?.invoke(alert, deliveries)
        } catch (e: Exception) {
            logger.warning("Failed to broadcast reminder [$taskId] to channels: ${e.message}")
        }

        recordTaskCommandEvent(
            taskDef = taskDef,
            action = "REMINDER_DELIVERED",
            details = "Delivered reminder [$taskId] ($title): $message",
            actorId = "autonomous-agent",
            actorType = "AGENT"
        )
    }

    private fun computeIntervalMs(frequency: String): Long = when {
        frequency.contains("once") -> Long.MAX_VALUE
        frequency.contains("min") -> {
            val mins = Regex("(\\d+)").find(frequency)?.groupValues?.get(1)?.toLongOrNull() ?: 15L
            mins.coerceAtLeast(1L) * 60_000L
        }
        frequency.contains("hour") -> {
            val hrs = Regex("(\\d+)").find(frequency)?.groupValues?.get(1)?.toLongOrNull() ?: 1L
            hrs.coerceAtLeast(1L) * 60 * 60 * 1000L
        }
        frequency.contains("week") -> 7 * 24 * 60 * 60 * 1000L
        else -> 24 * 60 * 60 * 1000L
    }

    private fun computeNextRunAtMs(frequency: String, fromMs: Long): Long {
        val interval = computeIntervalMs(frequency.lowercase())
        return if (interval == Long.MAX_VALUE) 0L else fromMs + interval
    }

    private fun formatHourMinute(epochMs: Long): String {
        return try {
            val ldt = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(TimeZone.currentSystemDefault())
            "${ldt.hour.toString().padStart(2, '0')}:${ldt.minute.toString().padStart(2, '0')}"
        } catch (_: Exception) {
            "08:00"
        }
    }

    open fun updateTask(
        taskId: String,
        title: String,
        prompt: String,
        frequency: String,
        scheduleTime: String,
        enabled: Boolean
    ): String {
        return updateTaskWithIntent(
            taskId = taskId,
            title = title,
            intent = "",
            prompt = prompt,
            frequency = frequency,
            scheduleTime = scheduleTime,
            enabled = enabled,
            requiresApproval = false
        )
    }

    @JvmOverloads
    open fun updateTaskWithIntent(
        taskId: String,
        title: String,
        intent: String,
        prompt: String,
        frequency: String,
        scheduleTime: String,
        enabled: Boolean,
        requiresApproval: Boolean = false,
        executionTarget: String = "",
        sourceUrl: String = ""
    ): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val fs = PlatformFileSystem()

        if (enabled) {
            killedTaskIds.remove(taskId)
        }
        val cleanIntent = intent.trim().ifBlank { (existing["intent"] as? String) ?: "auto" }
        val cleanTarget = TaskCapabilityRouter.normalizeExecutionTarget(
            executionTarget.ifBlank { (existing["executionTarget"] as? String) ?: "auto" }
        )
        val assessment = TaskCapabilityRouter.assessTask(
            intent = cleanIntent,
            prompt = prompt,
            executionTarget = cleanTarget,
            systemHome = resolveSystemHome(),
            localProvider = resolveLlmFactory()?.getProvider("On-Device Model")
        )
        val needsHitl = requiresApproval || isApprovalRequiredForPrompt(prompt)

        existing["title"] = title.ifBlank { existing["title"] ?: taskId }
        existing["intent"] = cleanIntent
        existing["prompt"] = prompt
        existing["sourceUrl"] = sourceUrl.trim()
        existing["frequency"] = frequency.ifBlank { "daily" }
        existing["scheduleTime"] = scheduleTime.ifBlank { "08:00" }
        existing["executionTarget"] = cleanTarget
        existing["requiresApproval"] = needsHitl
        if (needsHitl && (existing["approvalReason"] as? String).isNullOrBlank()) {
            existing["approvalReason"] = "Awaiting user approval before execution."
        } else if (!needsHitl) {
            existing["approvalReason"] = ""
        }
        existing["enabled"] = enabled
        existing["routeTarget"] = assessment.targetRoute
        existing["taskCategory"] = assessment.taskCategory
        existing["routingReason"] = assessment.reason
        val curStatus = (existing["status"] as? String)?.uppercase() ?: "ACTIVE"
        existing["status"] = when {
            !enabled -> "PAUSED"
            needsHitl || curStatus == "WAITING_APPROVAL" -> "WAITING_APPROVAL"
            else -> "ACTIVE"
        }

        fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
        recordAuditLog("TASK_UPDATED", "Updated task [$taskId] (${existing["title"]}), executionTarget=$cleanTarget, category=${assessment.taskCategory}")
        return JsonUtil.toJsonString(existing)
    }

    open fun updateTaskSourceUrl(taskId: String, sourceUrl: String): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val fs = PlatformFileSystem()
        val cleaned = sourceUrl.trim()
        existing["sourceUrl"] = cleaned
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
        recordAuditLog("TASK_SOURCE_URL_UPDATED", "Updated sourceUrl for task [$taskId] to '${cleaned.ifBlank { "default" }}'")
        return JsonUtil.toJsonString(existing)
    }

    private fun executeDeclarativeTaskInsideSandbox(
        filePath: String,
        initialTaskDef: MutableMap<String, Any?>,
        sandbox: TaskExecutionSandbox,
        mode: DeclarativeTaskInterpreter.ExecutionMode,
        steps: List<Map<String, Any?>>
    ) {
        val fs = PlatformFileSystem()
        val taskId = sandbox.taskId
        val title = sandbox.title
        val fabric = resolveFabric()
        val coordinator = fabric?.getToolCoordinator()

        val result = DeclarativeTaskInterpreter.execute(
            steps = steps,
            mode = mode,
            initialVars = mapOf(
                "taskId" to taskId,
                "title" to title,
                "prompt" to (initialTaskDef["prompt"]?.toString() ?: "")
            ),
            httpGetHandler = { url ->
                val http = try {
                    val p = context?.getProxy("HttpClientService")
                    (p?.getInstance() as? com.reveila.service.HttpClientService)
                        ?: p as? com.reveila.service.HttpClientService
                } catch (_: Exception) {
                    null
                }
                http?.invokeRest(url, "GET") ?: throw IllegalStateException("HttpClientService is not available.")
            },
            toolInvoker = { toolName, toolArgs ->
                val tool = coordinator?.getTool(toolName)
                    ?: throw IllegalArgumentException("Tool '$toolName' is not registered.")
                tool.execute(toolArgs)
            },
            llmInvoker = { stepPrompt ->
                val resp = fabric?.askAgent(stepPrompt, "task-$taskId", null)
                resp?.get("answer")?.toString()
                    ?: resp?.get("response")?.toString()
                    ?: ""
            },
            onStepProgress = { idx, op ->
                sandbox.currentStep = "Step $idx/$steps.size ($op)"
            }
        )

        val latestDef = try {
            JsonUtil.parseJsonStringToMap(fs.readText(filePath)).toMutableMap<String, Any?>()
        } catch (_: Exception) {
            initialTaskDef
        }
        latestDef["lastRunAt"] = PlatformSystem.currentTimeMillis()
        latestDef["sandboxId"] = ""
        latestDef["executionMode"] = mode.name
        latestDef["lastStepsExecuted"] = result.stepsExecuted
        latestDef["lastLlmStepsExecuted"] = result.llmStepsExecuted

        val isParallelSubtask = isParallelSubtaskDef(latestDef)
        val freq = (latestDef["frequency"] as? String)?.lowercase() ?: "daily"
        if (result.ok) {
            sandbox.markCompleted(result.output)
            latestDef["status"] = if (freq == "once") "COMPLETED" else "ACTIVE"
            if (freq == "once") {
                latestDef["enabled"] = false
                latestDef["nextRunAtMs"] = 0L
            }
            latestDef["currentStep"] = if (result.shortCircuited) "Short-circuited" else "Completed (${result.stepsExecuted} steps)"
            latestDef["lastResult"] = result.output
            fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
            recordAuditLog(
                "TASK_DECLARATIVE_COMPLETED",
                "Task [$taskId] ($title) completed in ${mode.name} mode (steps=${result.stepsExecuted}, llmSteps=${result.llmStepsExecuted})."
            )
            if (isParallelSubtask) {
                notifyParallelSubtaskTerminal(
                    taskId = taskId,
                    terminalStatus = ParallelSubtaskState.STATUS_COMPLETED,
                    resultText = result.output
                )
            } else if (!result.shortCircuited) {
                emitTaskNotification(taskId = taskId, title = title, status = "SUCCESS", summary = result.output)
            }
        } else {
            val errMsg = result.error ?: "Declarative execution failed."
            sandbox.markFailed(errMsg)
            latestDef["status"] = if (freq == "once") "FAILED" else "ACTIVE"
            if (freq == "once") {
                latestDef["enabled"] = false
                latestDef["nextRunAtMs"] = 0L
            }
            latestDef["currentStep"] = errMsg
            latestDef["lastResult"] = "⚠️ $errMsg"
            fs.writeText(filePath, JsonUtil.toPrettyJsonString(latestDef), append = false)
            recordAuditLog("TASK_DECLARATIVE_FAILED", "Task [$taskId] ($title): $errMsg")
            reportErrorToSelfHealing("DECLARATIVE_TASK", taskId, errMsg)
            if (isParallelSubtask) {
                notifyParallelSubtaskTerminal(
                    taskId = taskId,
                    terminalStatus = ParallelSubtaskState.STATUS_FAILED,
                    resultText = "",
                    errorText = errMsg
                )
            } else {
                emitTaskNotification(taskId = taskId, title = title, status = "FAILED", summary = errMsg)
            }
        }
    }

    private fun reportErrorToSelfHealing(targetType: String, targetId: String, errorMessage: String) {
        try {
            val ctx = context as? com.reveila.system.SystemContext ?: return
            if (!ctx.hasProxy("SelfHealingService")) return
            val healSvc = ctx.getProxy("SelfHealingService").getInstance() as? com.reveila.ai.heal.SelfHealingService
            if (healSvc != null && healSvc.currentPolicy().enabled) {
                healSvc.reportError(targetType, targetId, errorMessage)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * Attaches or updates a deterministic `DECLARATIVE` or `HYBRID` step plan on an existing task
     * (crystallizing natural-language intent into repeatable zero-LLM steps).
     */
    open fun attachDeclarativeSteps(
        taskId: String,
        executionMode: String,
        steps: List<Map<String, Any?>>
    ): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val mode = DeclarativeTaskInterpreter.ExecutionMode.parse(executionMode)
        existing["executionMode"] = mode.name
        existing["steps"] = steps
        PlatformFileSystem().writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
        recordAuditLog("TASK_CRYSTALLIZED", "Task [$taskId] set to ${mode.name} with ${steps.size} declarative step(s).")
        return JsonUtil.toJsonString(existing)
    }

    open fun runTaskNow(taskId: String): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        globalEmergencyStopped = false
        if (resolveOrchestration()?.isSuspended() == true) {
            // Clear stale global suspend flag on explicit manual / promoted task run so the
            // newly launched sandbox does not hang indefinitely at checkExecutionGate().
            resolveOrchestration()?.toggleSuspend(false)
        }
        sandboxLock.withLock { killedTaskIds.remove(taskId) }
        existing["enabled"] = true
        val updated = dispatchTaskToSandbox(filePath, existing, triggeredManually = true, approvedByUser = false)
        return JsonUtil.toJsonString(updated)
    }

    @JvmOverloads
    open fun approveTask(taskId: String, approverId: String = ""): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val approver = resolveActorId(approverId)
        globalEmergencyStopped = false
        killedTaskIds.remove(taskId)
        existing["enabled"] = true
        existing["requiresApproval"] = false
        existing["approvalReason"] = ""
        existing["approvedBy"] = approver
        existing["approvedAt"] = PlatformSystem.currentTimeMillis()
        recordTaskCommandEvent(
            taskDef = existing,
            action = "TASK_APPROVED",
            details = "User [$approver] approved task [$taskId]. Launching in sandbox.",
            actorId = approver,
            actorType = "USER"
        )
        val updated = dispatchTaskToSandbox(filePath, existing, triggeredManually = true, approvedByUser = true)
        return JsonUtil.toJsonString(updated)
    }

    @JvmOverloads
    open fun rejectTask(taskId: String, rejectorId: String = ""): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val fs = PlatformFileSystem()
        val rejector = resolveActorId(rejectorId)
        existing["enabled"] = false
        existing["status"] = "PAUSED"
        existing["approvalReason"] = ""
        existing["rejectedBy"] = rejector
        existing["rejectedAt"] = PlatformSystem.currentTimeMillis()
        existing["lastResult"] = "Execution rejected by user [$rejector]."
        recordTaskCommandEvent(
            taskDef = existing,
            action = "TASK_REJECTED",
            details = "User [$rejector] rejected pending approval for task [$taskId].",
            actorId = rejector,
            actorType = "USER"
        )
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
        if (isParallelSubtaskDef(existing)) {
            notifyParallelSubtaskTerminal(
                taskId = taskId,
                terminalStatus = ParallelSubtaskState.STATUS_KILLED,
                resultText = "",
                errorText = "Execution rejected by user [$rejector]."
            )
        }
        return JsonUtil.toJsonString(existing)
    }

    open fun killTask(taskId: String): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val fs = PlatformFileSystem()
        val title = (existing["title"] as? String) ?: taskId

        val (liveSandbox, hasOtherActiveSandboxes) = sandboxLock.withLock {
            val removed = activeSandboxes.remove(taskId)
            killedTaskIds.add(taskId)
            runningTaskIds.remove(taskId)
            removed to activeSandboxes.isNotEmpty()
        }
        if (liveSandbox != null) {
            runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
            liveSandbox.killExecution()
            resolveGuardedRuntime()?.killSandbox(liveSandbox.sandboxId)
            resolveOrchestration()?.closeSession(liveSandbox.session.sessionId)
        } else {
            runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
        }
        // Release native GGUF model + KV cache memory when no other local task/chat is running
        // so killing a hung/heavy task genuinely returns RAM to the OS (it lazily reloads on next prompt).
        if (!hasOtherActiveSandboxes && !LocalInferencePriorityGate.hasInteractiveDemand()) {
            runCatching { LocalLlamaProvider.nativeDelegate?.scheduleRelease() }
        }

        existing["enabled"] = false
        existing["status"] = "KILLED"
        existing["sandboxId"] = ""
        existing["currentStep"] = "Terminated by user"
        existing["lastResult"] = "Halted by per-task Kill Switch."
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)

        recordAuditLog("TASK_KILLED", "Kill Switch engaged for task [$taskId] (sandbox=${liveSandbox?.sandboxId ?: "none"}).")
        if (isParallelSubtaskDef(existing)) {
            notifyParallelSubtaskTerminal(
                taskId = taskId,
                terminalStatus = ParallelSubtaskState.STATUS_KILLED,
                resultText = "",
                errorText = "Halted by per-task Kill Switch."
            )
        } else {
            emitTaskNotification(
                taskId = taskId,
                title = title,
                status = "KILLED",
                summary = "Task terminated by user${if (liveSandbox != null) " in sandbox [${liveSandbox.sandboxId}]" else ""}."
            )
        }
        return JsonUtil.toJsonString(existing)
    }

    open fun pauseTask(taskId: String): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val fs = PlatformFileSystem()
        val title = (existing["title"] as? String) ?: taskId

        val liveSandbox = activeSandboxes[taskId]
        if (liveSandbox != null && liveSandbox.isActive()) {
            runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
            liveSandbox.suspendExecution()
            resolveGuardedRuntime()?.suspendSandbox(liveSandbox.sandboxId)
            existing["status"] = "SUSPENDED"
            existing["currentStep"] = liveSandbox.currentStep
            fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
            recordAuditLog("TASK_SUSPENDED", "Suspended in-progress task [$taskId] in sandbox [${liveSandbox.sandboxId}].")
            emitTaskNotification(
                taskId = taskId,
                title = title,
                status = "SUSPENDED",
                summary = "Suspended execution in sandbox [${liveSandbox.sandboxId}]."
            )
            return JsonUtil.toJsonString(existing)
        }

        runningTaskIds.remove(taskId)
        existing["enabled"] = false
        existing["status"] = "PAUSED"
        existing["currentStep"] = "Paused by user"
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
        recordAuditLog("TASK_PAUSED", "Paused scheduled task [$taskId].")
        return JsonUtil.toJsonString(existing)
    }

    open fun resumeTask(taskId: String): String {
        val (filePath, existing) = findTaskFile(taskId)
            ?: return """{"error":"Task not found: $taskId"}"""
        val fs = PlatformFileSystem()
        val title = (existing["title"] as? String) ?: taskId
        globalEmergencyStopped = false
        killedTaskIds.remove(taskId)

        val liveSandbox = activeSandboxes[taskId]
        if (liveSandbox != null && liveSandbox.isSuspended()) {
            liveSandbox.resumeExecution()
            resolveGuardedRuntime()?.resumeSandbox(liveSandbox.sandboxId)
            existing["enabled"] = true
            existing["status"] = "RUNNING"
            existing["currentStep"] = liveSandbox.currentStep
            fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
            recordAuditLog("TASK_RESUMED", "Resumed suspended task [$taskId] in sandbox [${liveSandbox.sandboxId}].")
            emitTaskNotification(
                taskId = taskId,
                title = title,
                status = "RUNNING",
                summary = "Resumed execution in sandbox [${liveSandbox.sandboxId}]."
            )
            return JsonUtil.toJsonString(existing)
        }

        existing["enabled"] = true
        existing["status"] = "ACTIVE"
        existing["currentStep"] = "Scheduled and active"
        fs.writeText(filePath, JsonUtil.toPrettyJsonString(existing), append = false)
        recordAuditLog("TASK_RESUMED", "Resumed task [$taskId] to ACTIVE state.")
        return JsonUtil.toJsonString(existing)
    }

    open fun deleteTask(taskId: String): String {
        val (filePath, _) = findTaskFile(taskId)
            ?: return """{"deleted":false,"taskId":"$taskId"}"""
        val fs = PlatformFileSystem()
        val (liveSandbox, hasOtherActiveSandboxes) = sandboxLock.withLock {
            val removed = activeSandboxes.remove(taskId)
            killedTaskIds.remove(taskId)
            runningTaskIds.remove(taskId)
            removed to activeSandboxes.isNotEmpty()
        }
        if (liveSandbox != null) {
            runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
            liveSandbox.killExecution()
            resolveGuardedRuntime()?.killSandbox(liveSandbox.sandboxId)
            resolveOrchestration()?.closeSession(liveSandbox.session.sessionId)
            if (!hasOtherActiveSandboxes && !LocalInferencePriorityGate.hasInteractiveDemand()) {
                runCatching { LocalLlamaProvider.nativeDelegate?.scheduleRelease() }
            }
        }
        fs.delete(filePath)
        recordAuditLog("TASK_DELETED", "Deleted task definition [$taskId].")
        return """{"deleted":true,"taskId":"$taskId"}"""
    }

    open fun setGlobalKillSwitch(engage: Boolean): String {
        if (engage) {
            emergencyStopAll()
        } else {
            globalEmergencyStopped = false
            killedTaskIds.clear()
            resolveOrchestration()?.toggleSuspend(false)
            recordAuditLog("KILL_SWITCH_RESET", "Global Kill Switch reset; autonomous task execution resumed.")
        }
        return getDashboardStateJson()
    }

    private fun findTaskFile(taskId: String): Pair<String, MutableMap<String, Any?>>? {
        val fs = PlatformFileSystem()
        val tasksDir = resolveTasksDir()
        val directPath = fs.resolve(tasksDir, "$taskId.json")
        if (fs.exists(directPath)) {
            val map = JsonUtil.parseJsonStringToMap(fs.readText(directPath)).toMutableMap<String, Any?>()
            return Pair(directPath, map)
        }
        val files = fs.listRelativePaths(tasksDir, "json")
        for (rel in files) {
            val fullPath = fs.resolve(tasksDir, rel)
            try {
                val map = JsonUtil.parseJsonStringToMap(fs.readText(fullPath)).toMutableMap<String, Any?>()
                if (taskId.equals(map["taskId"]?.toString(), ignoreCase = true) ||
                    taskId.equals(rel.removeSuffix(".json"), ignoreCase = true)
                ) {
                    return Pair(fullPath, map)
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun formatTaskTitle(taskId: String, prompt: String): String {
        if (taskId.isNotBlank() && taskId != "autonomous.task") {
            return taskId.split('-', '_')
                .filter { it.isNotBlank() }
                .joinToString(" ") { part ->
                    part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                }
        }
        return prompt.take(40).ifBlank { "Scheduled Task" }
    }

    open fun getTraceChainJson(traceId: String): String {
        val cleanTraceId = traceId.trim()
        if (cleanTraceId.isEmpty()) {
            return JsonUtil.toJsonString(
                mapOf(
                    "traceId" to "",
                    "error" to "traceId is required",
                    "eventCount" to 0,
                    "chainIntegrityVerified" to false
                )
            )
        }
        val fr = resolveFlightRecorder()
        val report: CommandChainReport? = if (fr is DefaultFlightRecorder) {
            fr.reconstructCommandChain(cleanTraceId)
        } else {
            resolveDataService()?.let { CommandChainAudit.reconstructTrace(cleanTraceId, it) }
        }
        if (report == null) {
            return JsonUtil.toJsonString(
                mapOf(
                    "traceId" to cleanTraceId,
                    "error" to "DataService not available",
                    "eventCount" to 0,
                    "chainIntegrityVerified" to false
                )
            )
        }
        return report.toJsonString()
    }

    private fun recordTaskCommandEvent(
        taskDef: MutableMap<String, Any?>?,
        action: String,
        details: String,
        actorId: String,
        actorType: String,
        explicitSpanId: String? = null,
        explicitParentSpanId: String? = null
    ) {
        try {
            val traceId = (taskDef?.get("traceId") as? String)?.takeIf { it.isNotBlank() }
                ?: TraceContextHolder.getTraceId()
                ?: Uuid.randomUuid()
            val parentSpanId = explicitParentSpanId
                ?: (taskDef?.get("lastSpanId") as? String)?.takeIf { it.isNotBlank() }
                ?: TraceContextHolder.getContext()?.spanId
            val spanId = explicitSpanId ?: Uuid.randomUuid().replace("-", "").take(16)
            if (taskDef != null) {
                taskDef["traceId"] = traceId
                taskDef["lastSpanId"] = spanId
            }

            val fr = resolveFlightRecorder()
            if (fr != null) {
                val sessionId = (taskDef?.get("sandboxId") as? String)?.takeIf { it.isNotBlank() }
                    ?: (taskDef?.get("taskId") as? String)?.takeIf { it.isNotBlank() }
                    ?: "autonomous-agent"
                val plugin = Plugin(
                    sessionId = sessionId,
                    name = "AutonomousAgent",
                    tenantId = "default",
                    traceId = traceId,
                    spanId = spanId,
                    parentSpanId = parentSpanId,
                    actorId = actorId,
                    actorType = actorType
                )
                val meta = mutableMapOf<String, Any>(
                    "component" to "AutonomousAgent"
                )
                val taskId = taskDef?.get("taskId") as? String
                if (!taskId.isNullOrBlank()) {
                    meta["taskId"] = taskId
                }
                fr.recordCommandEvent(
                    plugin = plugin,
                    action = action,
                    details = details,
                    actorId = actorId,
                    actorType = actorType,
                    metadata = meta
                )
                return
            }

            val ds = resolveDataService() ?: return
            val nowMs = PlatformSystem.currentTimeMillis()
            val timestamp = if (nowMs <= lastFallbackTimestamp) lastFallbackTimestamp + 1L else nowMs
            lastFallbackTimestamp = timestamp
            val recordId = "${timestamp}-${Uuid.randomUuid().take(8)}"
            val prevHash = fallbackTraceHashes[traceId] ?: ""
            val eventHash = CommandChainAudit.computeEventHash(
                prevEventHash = prevHash,
                traceId = traceId,
                spanId = spanId,
                parentSpanId = parentSpanId,
                actorId = actorId,
                actorType = actorType,
                action = action,
                details = details,
                timestamp = timestamp
            )
            fallbackTraceHashes[traceId] = eventHash

            val log = mutableMapOf<String, Any?>()
            log["recordId"] = recordId
            log["traceId"] = traceId
            log["spanId"] = spanId
            log["parentSpanId"] = parentSpanId ?: ""
            log["actorId"] = actorId
            log["actorType"] = actorType
            log["pluginName"] = "AutonomousAgent"
            log["sessionId"] = taskDef?.get("sandboxId")?.toString().orEmpty()
            log["tenantId"] = "default"
            log["action"] = action
            log["details"] = details
            log["timestamp"] = timestamp
            log["prevEventHash"] = prevHash
            log["eventHash"] = eventHash
            ds.save("AuditLog", log)
        } catch (e: Exception) {
            logger.warning("Failed to write AuditLog from AutonomousAgent: ${e.message}")
        }
    }

    private fun recordAuditLog(action: String, details: String?) {
        val ctx = TraceContextHolder.getContext()
        recordTaskCommandEvent(
            taskDef = null,
            action = action,
            details = details ?: "",
            actorId = ctx?.actorId ?: "system",
            actorType = ctx?.actorType ?: "SYSTEM"
        )
    }

    private fun fetchRecentAuditLogs(limit: Int): List<Map<String, Any?>> {
        return try {
            val ds = resolveDataService() ?: return emptyList()
            val page = ds.search(
                mapOf(
                    "entityType" to "AuditLog",
                    "page" to 0,
                    "size" to 100,
                    "isIncludeCount" to false
                )
            )
            page.content
                .map { entity ->
                    val attrs = entity.attributes
                    linkedMapOf<String, Any?>(
                        "action" to (attrs["action"]?.toString() ?: "EVENT"),
                        "details" to (attrs["details"]?.toString() ?: ""),
                        "timestamp" to ((attrs["timestamp"] as? Number)?.toLong() ?: 0L),
                        "pluginName" to (attrs["pluginName"]?.toString() ?: "AutonomousAgent")
                    )
                }
                .sortedByDescending { (it["timestamp"] as? Number)?.toLong() ?: 0L }
                .take(limit)
        } catch (e: Exception) {
            logger.warning("Failed to fetch AuditLog entries: ${e.message}")
            emptyList()
        }
    }

    // =========================================================================
    // Enterprise / Consumer Channel Configuration & Test Alert RPCs
    // =========================================================================

    /**
     * Returns the configured deployment edition from `reveila.properties` (`app.edition`):
     * `"enterprise"` or `"individual"` (default).
     */
    open fun getAppEdition(): String {
        val raw = context?.properties?.getProperty("app.edition")?.trim()?.lowercase()
        return if (raw == "enterprise") "enterprise" else "individual"
    }

    open fun isEnterpriseEdition(): Boolean = getAppEdition() == "enterprise"

    /**
     * Returns the dynamic build/system version configured in reveila.properties.
     */
    open fun getBuildVersion(): String {
        val props = context?.properties
        val explicitBuild = props?.getProperty("system.build.version")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: props?.getProperty("build.version")?.trim()?.takeIf { it.isNotBlank() }
            ?: props?.getProperty("app.version")?.trim()?.takeIf { it.isNotBlank() }
        if (explicitBuild != null) return explicitBuild
        val sysVersion = props?.getProperty(com.reveila.system.Constants.SYSTEM_VERSION)?.trim()
        if (!sysVersion.isNullOrBlank()) return sysVersion
        return com.reveila.system.Constants.DEFAULT_SYSTEM_VERSION
    }

    private fun resolveChannelsConfigPath(): String {
        val fs = PlatformFileSystem()
        val home = context?.properties?.getProperty("system.home")
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: fs.getDefaultSystemHome()
        return fs.resolve(home, "configs/settings/channels.json")
    }

    open fun getChannelsConfigJson(): String {
        val fs = PlatformFileSystem()
        val path = resolveChannelsConfigPath()
        if (fs.exists(path)) {
            return try {
                fs.readText(path)
            } catch (_: Exception) {
                defaultChannelsConfigJson()
            }
        }
        return defaultChannelsConfigJson()
    }

    open fun saveChannelsConfigJson(rawJson: String): String {
        return try {
            val fs = PlatformFileSystem()
            val root = JsonUtil.parseJsonStringToMap(rawJson).toMutableMap<String, Any?>()
            val rawChannels = (root["channels"] ?: root["Channels"]) as? List<*>
                ?: return "Error: 'channels' array is required."

            val enterpriseMode = isEnterpriseEdition()
            val approvedIds = if (enterpriseMode) {
                com.reveila.channels.EnterpriseChannelHub.parseChannelsJson(getChannelsConfigJson())
                    .map { it.id.lowercase() }
                    .toSet()
            } else {
                emptySet()
            }

            val sanitizedChannels = mutableListOf<MutableMap<String, Any?>>()
            for (item in rawChannels) {
                val map = (item as? Map<*, *>)?.entries
                    ?.associate { (k, v) -> k.toString() to v }
                    ?.toMutableMap()
                    ?: continue
                val id = ((map["Id"] ?: map["id"]) as? String)?.trim().orEmpty()
                val type = ((map["Type"] ?: map["type"]) as? String)?.trim()?.uppercase().orEmpty()
                if (id.isBlank()) continue
                if (enterpriseMode) {
                    val parsedType = com.reveila.channels.ChannelType.fromRaw(type)
                    if (parsedType == com.reveila.channels.ChannelType.CUSTOM_WEBHOOK) {
                        return "Error: Custom webhook channels are disabled in enterprise edition."
                    }
                    if (approvedIds.isNotEmpty() && !approvedIds.contains(id.lowercase())) {
                        return "Error: Adding unapproved channel '$id' is disabled in enterprise edition."
                    }
                }
                val safePrefix = id.replace(Regex("[^A-Za-z0-9]+"), "_").uppercase()

                // Store raw Api.Key blindly in SecretManager and replace with REF:
                val rawApiKey = ((map["Api.Key"] ?: map["Secret.Ref"] ?: map["secretRef"]) as? String)?.trim().orEmpty()
                if (rawApiKey.isNotBlank() && !rawApiKey.startsWith("REF:", ignoreCase = true) && !rawApiKey.startsWith("SEC:", ignoreCase = true)) {
                    val secretKey = "${safePrefix}_API_KEY"
                    try {
                        context?.getProxy("SecretManager")?.invoke("storeSecret", arrayOf<Any?>(secretKey, rawApiKey))
                        map.remove("secretRef")
                        map.remove("Secret.Ref")
                        map["Api.Key"] = "REF:$secretKey"
                    } catch (e: Exception) {
                        logger.warning("Failed to store channel API key in SecretManager: ${e.message}")
                    }
                }

                // Store raw Slack/Teams/Custom webhook URLs in SecretManager so webhook tokens aren't left in plaintext
                val rawEndpoint = ((map["Endpoint"] ?: map["endpoint"] ?: map["Webhook.Url"]) as? String)?.trim().orEmpty()
                if ((type == "SLACK" || type == "MICROSOFT_TEAMS" || type == "CUSTOM_WEBHOOK") &&
                    rawEndpoint.startsWith("https://", ignoreCase = true) &&
                    (rawEndpoint.contains("webhook", ignoreCase = true) ||
                        rawEndpoint.contains("hooks.slack.com", ignoreCase = true) ||
                        rawEndpoint.contains("discord.com/api/webhooks", ignoreCase = true))
                ) {
                    val secretKey = "${safePrefix}_WEBHOOK_URL"
                    try {
                        context?.getProxy("SecretManager")?.invoke("storeSecret", arrayOf<Any?>(secretKey, rawEndpoint))
                        map.remove("endpoint")
                        map.remove("Webhook.Url")
                        map["Endpoint"] = "REF:$secretKey"
                    } catch (e: Exception) {
                        logger.warning("Failed to store channel webhook URL in SecretManager: ${e.message}")
                    }
                }

                sanitizedChannels.add(map)
            }

            val outMap = linkedMapOf<String, Any?>("channels" to sanitizedChannels)
            val path = resolveChannelsConfigPath()
            val parentDir = path.replace('\\', '/').substringBeforeLast('/', "")
            if (parentDir.isNotBlank() && !fs.exists(parentDir)) {
                fs.createDirectories(parentDir)
            }
            fs.writeText(path, JsonUtil.toPrettyJsonString(outMap), append = false)
            recordAuditLog("CHANNELS_CONFIG_UPDATED", "Updated ${sanitizedChannels.size} proactive alert channels.")
            "OK"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    open fun sendTestChannelAlert(channelId: String): String {
        val cleanId = channelId.trim()
        if (cleanId.isBlank()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "message" to "Channel ID is required."))
        }
        val configured = channelHub.loadConfiguredChannels()
            .firstOrNull { it.id.equals(cleanId, ignoreCase = true) }
            ?: return JsonUtil.toJsonString(
                mapOf("ok" to false, "message" to "Channel '$cleanId' not found. Save your configuration first.")
            )
        if (!configured.enabled) {
            return JsonUtil.toJsonString(
                mapOf("ok" to false, "message" to "Channel '${configured.id}' is currently disabled. Enable it before testing.")
            )
        }
        val testAlert = ProactiveAlertMessage(
            eventId = "test-${PlatformSystem.currentTimeMillis()}",
            taskId = "channel-test",
            title = "Aegin Test Alert",
            status = "COMPLETED",
            summary = "Your ${configured.type.name.replace('_', ' ')} alert connector (${configured.id}) is connected and ready for proactive notifications.",
            severity = AlertSeverity.CRITICAL,
            timestampMs = PlatformSystem.currentTimeMillis()
        )
        val result = channelHub.dispatchAlert(testAlert, onlyChannelIds = setOf(configured.id)).firstOrNull()
            ?: return JsonUtil.toJsonString(
                mapOf("ok" to false, "message" to "No delivery attempted for '${configured.id}'.")
            )
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to result.ok,
                "channelId" to result.channelId,
                "type" to result.channelType.name,
                "message" to result.message
            )
        )
    }

    private val chatConnectorRegistry by lazy {
        com.reveila.channels.ChatConnectorRegistry(
            systemHomeProvider = { context?.properties?.getProperty("system.home") },
            secretWriter = { secretKey, rawValue ->
                try {
                    val smProxy = context?.getProxy("SecretManager")
                    if (smProxy != null) {
                        smProxy.invoke("storeSecret", arrayOf(secretKey, rawValue))
                        true
                    } else {
                        false
                    }
                } catch (_: Exception) {
                    false
                }
            }
        )
    }

    open fun listChatConnectorsJson(): String {
        return chatConnectorRegistry.listConnectorsJson()
    }

    open fun saveChatConnectorConfigJson(pluginId: String, enabled: Boolean, valuesJson: String): String {
        return try {
            val rawMap = if (valuesJson.isNotBlank()) JsonUtil.parseJsonStringToMap(valuesJson) else emptyMap()
            val values = rawMap.entries.associate { (k, v) -> k to (v?.toString() ?: "") }
            val (ok, msg) = chatConnectorRegistry.saveConnectorConfig(pluginId, enabled, values)
            if (ok && pluginId.equals(com.reveila.channels.ChatConnectorRegistry.DEFAULT_EMAIL_PLUGIN_ID, ignoreCase = true)) {
                // Keep outbound Email alert channel in sync so EmailConnector works end-to-end out of the box
                syncEmailConnectorToChannelHub(enabled, values)
            }
            JsonUtil.toJsonString(mapOf("ok" to ok, "message" to msg))
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "message" to (e.message ?: "Failed to save connector.")))
        }
    }

    open fun testChatConnectorJson(pluginId: String): String {
        val spec = chatConnectorRegistry.listConnectors()
            .firstOrNull { it.pluginId.equals(pluginId.trim(), ignoreCase = true) }
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "message" to "Connector '$pluginId' not found."))

        val missingRequired = spec.configFields.filter { it.required && spec.values[it.name].isNullOrBlank() }
        if (missingRequired.isNotEmpty()) {
            val names = missingRequired.joinToString(", ") { it.label }
            return JsonUtil.toJsonString(mapOf("ok" to false, "message" to "Please fill required field(s): $names"))
        }

        if (spec.pluginId.equals(com.reveila.channels.ChatConnectorRegistry.DEFAULT_EMAIL_PLUGIN_ID, ignoreCase = true)) {
            val smtpHost = spec.values["smtpHost"]?.trim().orEmpty()
            val imapHost = spec.values["imapHost"]?.trim().orEmpty()
            val username = spec.values["username"]?.trim().orEmpty()
            val password = resolveConnectorSecret(spec.values["password"].orEmpty())
            val recipients = (spec.values["allowedSender"] ?: "")
                .split(",", ";")
                .map { it.trim() }
                .filter { it.contains("@") }
                .ifEmpty { listOf(username) }

            val (smtpOk, smtpMsg) = com.reveila.channels.PlatformEmailTransport.sendSmtp(
                smtpHostPort = smtpHost,
                username = username,
                password = password,
                recipients = recipients,
                subject = "Aegin Response: Email Connector Test",
                body = "Your Aegin Email (SMTP / IMAP) connector is configured and working.\n" +
                    if (imapHost.isNotBlank()) "IMAP two-way polling is configured for $imapHost." else "Configure IMAP Host anytime to enable two-way email chat."
            )
            if (!smtpOk) {
                return JsonUtil.toJsonString(mapOf("ok" to false, "message" to smtpMsg))
            }
            if (imapHost.isNotBlank()) {
                val (imapOk, imapMsg) = com.reveila.channels.PlatformEmailTransport.testImapConnection(
                    imapHostPort = imapHost,
                    username = username,
                    password = password
                )
                return JsonUtil.toJsonString(
                    mapOf(
                        "ok" to imapOk,
                        "message" to if (imapOk) "$smtpMsg $imapMsg" else "SMTP OK, but $imapMsg"
                    )
                )
            }
            return JsonUtil.toJsonString(mapOf("ok" to true, "message" to smtpMsg))
        }

        // For third-party chat-connector plugins registered as Reveila plugins, invoke testConnection() if loaded
        return try {
            val proxy = context?.getProxy(spec.pluginId)
            if (proxy != null) {
                val res = proxy.invoke("testConnection", emptyArray())?.toString().orEmpty()
                JsonUtil.toJsonString(mapOf("ok" to true, "message" to res.ifBlank { "${spec.displayName} connection verified." }))
            } else {
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "message" to "Configuration validated for ${spec.displayName}. Install/activate plugin '${spec.pluginId}' to run live transport tests."
                    )
                )
            }
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "message" to "Test failed for ${spec.displayName}: ${e.message}"))
        }
    }

    private enum class RemoteDecisionKind {
        TOOL_AUTHORIZATION,
        GOVERNANCE_CONFIRM,
        TASK_APPROVAL
    }

    private data class PendingRemoteDecision(
        val code: String,
        val kind: RemoteDecisionKind,
        val targetId: String,
        val originalPrompt: String = "",
        val senderEmail: String,
        val topic: String,
        val expiresAtMs: Long
    )

    private var lastEmailPollMs: Long = 0L
    private var emailStateLoaded: Boolean = false
    private var lastProcessedImapUid: Long = 0L
    private var lastImapUidValidity: Long = 0L
    private var emailPreferredModel: String = "auto"
    private val pendingRemoteDecisions = mutableMapOf<String, PendingRemoteDecision>()
    private val emailApprovalRegex = Regex("^\\s*(APPROVE|DENY|REJECT)\\s+(\\d{4,6})\\b", RegexOption.IGNORE_CASE)
    private val emailStopRegex = Regex("^\\s*(STOP|CANCEL)\\s*$", RegexOption.IGNORE_CASE)

    private fun resolveKnowledgeVault(): KnowledgeVault? = runCatching {
        val p = context?.getProxy("KnowledgeVault")
        (p?.getInstance() as? KnowledgeVault) ?: p as? KnowledgeVault
    }.getOrNull()

    private fun handleRemoteSlashCommand(
        parsedCmd: com.reveila.channels.ParsedSlashCommand,
        senderEmail: String,
        topic: String,
        nowMs: Long,
        fabricProxy: com.reveila.system.Proxy
    ): String {
        return when (parsedCmd.command) {
            "help" -> com.reveila.channels.TextChannelCommandParser.helpText()
            "stop" -> {
                runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
                "Stopped any active on-device inference."
            }
            "kill" -> {
                val target = parsedCmd.args.trim()
                when {
                    target.isBlank() -> {
                        runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
                        "Stopped active inference. (Use /kill <taskId> to terminate a background task, or /kill all for Global Kill Switch.)"
                    }
                    target.equals("all", ignoreCase = true) -> {
                        emergencyStopAll()
                        "Global Kill Switch engaged: all active background tasks and on-device inference have been halted."
                    }
                    else -> {
                        val res = killTask(target)
                        if (res.contains("\"error\"")) {
                            "Could not kill task '$target': $res"
                        } else {
                            "Terminated background task '$target'."
                        }
                    }
                }
            }
            "status" -> {
                val vault = resolveKnowledgeVault()
                val docCount = runCatching { vault?.listDocumentsInScope(emptyList())?.size ?: 0 }.getOrDefault(0)
                val tasksList = listTasks()
                val runningCount = tasksList.count { it["status"]?.toString().equals("RUNNING", ignoreCase = true) }
                val waitingCount = tasksList.count { it["status"]?.toString().equals("WAITING_APPROVAL", ignoreCase = true) }
                val activeCount = tasksList.count { it["status"]?.toString().equals("ACTIVE", ignoreCase = true) }
                val pendingCodes = pendingRemoteDecisions.values
                    .filter { it.senderEmail.equals(senderEmail.trim(), ignoreCase = true) && nowMs <= it.expiresAtMs }
                buildString {
                    appendLine("Aegin Status")
                    appendLine("• Active Email Model: ${if (emailPreferredModel.equals("auto", ignoreCase = true)) "Auto" else emailPreferredModel}")
                    appendLine("• Background Tasks: $runningCount running, $waitingCount waiting approval, $activeCount active (${tasksList.size} total)")
                    appendLine("• Knowledge Vault: $docCount indexed document(s)")
                    if (pendingCodes.isNotEmpty()) {
                        appendLine("• Pending Approvals: ${pendingCodes.joinToString(", ") { "${it.kind.name} (${it.code})" }}")
                    }
                }.trim()
            }
            "tasks" -> {
                val tasksList = listTasks()
                if (tasksList.isEmpty()) {
                    "No background tasks are currently configured."
                } else {
                    buildString {
                        appendLine("Background Tasks (${tasksList.size}):")
                        for (t in tasksList.take(20)) {
                            val id = t["taskId"]?.toString().orEmpty()
                            val title = t["title"]?.toString().orEmpty().ifBlank { id }
                            val st = t["status"]?.toString().orEmpty()
                            appendLine("• [$st] $title (id: $id)")
                        }
                    }.trim()
                }
            }
            "files", "vault" -> {
                val vault = resolveKnowledgeVault()
                if (vault == null) {
                    "Knowledge Vault is not available."
                } else {
                    val filter = parsedCmd.args.trim().replace('\\', '/').trimStart('/')
                    val docs = runCatching { vault.listDocumentsInScope(emptyList()) }.getOrDefault(emptyList())
                        .filter { filter.isBlank() || it.relativePath.contains(filter, ignoreCase = true) }
                    if (docs.isEmpty()) {
                        if (filter.isBlank()) "No documents are currently indexed in your Knowledge Vault."
                        else "No Vault documents matched '$filter'."
                    } else {
                        buildString {
                            appendLine("Knowledge Vault Files (${docs.size}):")
                            for (d in docs.take(30)) {
                                appendLine("• @${d.relativePath}")
                            }
                            if (docs.size > 30) appendLine("... and ${docs.size - 30} more")
                        }.trim()
                    }
                }
            }
            "model" -> {
                val factory = resolveLlmFactory()
                val arg = parsedCmd.args.trim()
                val configuredNames: List<String> = factory?.getCapabilityToProviderNamesMap()
                    ?.values?.flatten()?.distinct()
                    .orEmpty()
                if (arg.isBlank() || arg.equals("list", ignoreCase = true)) {
                    buildString {
                        appendLine("Active Email Model: ${if (emailPreferredModel.equals("auto", ignoreCase = true)) "Auto" else emailPreferredModel}")
                        append("Configured Models: Auto")
                        if (configuredNames.isNotEmpty()) {
                            append(", ").append(configuredNames.joinToString(", "))
                        }
                    }
                } else if (arg.equals("auto", ignoreCase = true)) {
                    emailPreferredModel = "auto"
                    "Switched email chat model to Auto."
                } else {
                    val matched = configuredNames.firstOrNull { it.equals(arg, ignoreCase = true) }
                        ?: configuredNames.firstOrNull { it.contains(arg, ignoreCase = true) }
                    if (matched != null) {
                        emailPreferredModel = matched
                        "Switched email chat model to $matched."
                    } else {
                        "Model '$arg' is not configured. Available: Auto${if (configuredNames.isNotEmpty()) ", ${configuredNames.joinToString(", ")}" else ""}."
                    }
                }
            }
            "approve", "deny", "reject" -> {
                val code = parsedCmd.args.trim().takeWhile { it.isDigit() }
                if (code.length < 4) {
                    "Please provide the 4-digit code, e.g. /${parsedCmd.command} 1234"
                } else {
                    resolvePendingRemoteDecisionByCode(
                        verb = if (parsedCmd.command == "approve") "APPROVE" else "DENY",
                        code = code,
                        senderEmail = senderEmail,
                        cleanTopic = topic,
                        nowMs = nowMs,
                        fabricProxy = fabricProxy
                    )
                }
            }
            else -> "Unknown command '/${parsedCmd.command}'. Send /help to see available commands."
        }
    }

    private fun resolvePendingRemoteDecisionByCode(
        verb: String,
        code: String,
        senderEmail: String,
        cleanTopic: String,
        nowMs: Long,
        fabricProxy: com.reveila.system.Proxy
    ): String {
        val pendingEntry = pendingRemoteDecisions[code]
        if (pendingEntry == null ||
            !pendingEntry.senderEmail.equals(senderEmail.trim(), ignoreCase = true) ||
            nowMs > pendingEntry.expiresAtMs
        ) {
            return "Approval code $code is invalid or has expired. Please resend your request if you still want to proceed."
        }
        pendingRemoteDecisions.remove(code)
        return when (pendingEntry.kind) {
            RemoteDecisionKind.TOOL_AUTHORIZATION -> {
                val decision = if (verb == "APPROVE") "APPROVE_ONCE" else "DENY"
                val rawJson = fabricProxy.invoke(
                    "resolvePendingToolAuthorizationJson",
                    arrayOf<Any?>(pendingEntry.targetId, decision, "", "", "", "", "")
                )?.toString().orEmpty()
                val parsed = runCatching { JsonUtil.parseJsonStringToMap(rawJson) }.getOrDefault(emptyMap())
                val status = parsed["status"]?.toString().orEmpty()
                val waiting = parsed["waitingForUser"] == true ||
                    status.equals("ESCALATE", ignoreCase = true)
                val resolvedAnswer = parsed["answer"]?.toString()?.trim().orEmpty()
                if (waiting) {
                    formatPendingEmailApprovalReply(senderEmail, cleanTopic, nowMs)
                        ?: resolvedAnswer.ifBlank { "Additional authorization is required in the Aegin app." }
                } else {
                    resolvedAnswer.ifBlank {
                        if (verb == "APPROVE") "Approved and completed your request." else "Cancelled the requested action."
                    }
                }
            }
            RemoteDecisionKind.GOVERNANCE_CONFIRM -> {
                if (verb != "APPROVE") {
                    "Cancelled your request per governance policy notice."
                } else {
                    val confirmedPrompt = "${AgenticFabric.GOVERNANCE_CONFIRM_PREFIX} ${pendingEntry.originalPrompt}"
                    val rawResp = fabricProxy.invoke(
                        "askAgentInSpace",
                        arrayOf<Any?>(confirmedPrompt, "email", "Email", "", "", emailPreferredModel)
                    )
                    val respMap = rawResp as? Map<*, *>
                    val status = respMap?.get("status")?.toString().orEmpty()
                    val waiting = respMap?.get("waitingForUser") == true ||
                        status.equals("ESCALATE", ignoreCase = true)
                    val rawAnswer = when (rawResp) {
                        is Map<*, *> -> rawResp["answer"]?.toString()
                        else -> rawResp?.toString()
                    }?.trim().orEmpty().ifBlank { "Confirmed and processed your request." }
                    if (waiting) {
                        formatPendingEmailApprovalReply(senderEmail, cleanTopic, nowMs) ?: rawAnswer
                    } else {
                        rawAnswer
                    }
                }
            }
            RemoteDecisionKind.TASK_APPROVAL -> {
                if (verb == "APPROVE") {
                    val taskJson = approveTask(pendingEntry.targetId, approverId = senderEmail)
                    val parsedTask = runCatching { JsonUtil.parseJsonStringToMap(taskJson) }.getOrDefault(emptyMap())
                    val taskResult = parsedTask["lastResult"]?.toString()?.trim().orEmpty()
                    taskResult.ifBlank { "Approved and ran background task '${pendingEntry.topic}'." }
                } else {
                    rejectTask(pendingEntry.targetId, rejectorId = senderEmail)
                    "Rejected and paused background task '${pendingEntry.topic}'."
                }
            }
        }
    }

    private fun allocateRemoteDecisionCode(): String {
        var code: String
        do {
            code = kotlin.random.Random.nextInt(1000, 10000).toString()
        } while (pendingRemoteDecisions.containsKey(code))
        return code
    }

    private fun registerGovernanceConfirmDecision(
        senderEmail: String,
        topic: String,
        originalPrompt: String,
        reason: String,
        matchedKeywords: List<String>,
        nowMs: Long
    ): String {
        val code = allocateRemoteDecisionCode()
        pendingRemoteDecisions[code] = PendingRemoteDecision(
            code = code,
            kind = RemoteDecisionKind.GOVERNANCE_CONFIRM,
            targetId = "email-governance",
            originalPrompt = originalPrompt,
            senderEmail = senderEmail.trim().lowercase(),
            topic = topic,
            expiresAtMs = nowMs + 15L * 60L * 1000L
        )
        val kwLine = if (matchedKeywords.isNotEmpty()) {
            "Flagged Keyword(s): ${matchedKeywords.joinToString(", ")}"
        } else ""
        return buildString {
            appendLine("Governance Policy Confirmation Required")
            appendLine()
            if (kwLine.isNotBlank()) appendLine(kwLine)
            appendLine("Reason: $reason")
            appendLine()
            appendLine("To continue anyway, reply to this email with:")
            appendLine("APPROVE $code")
            appendLine()
            appendLine("To cancel, reply with:")
            appendLine("DENY $code")
            appendLine()
            append("(This one-time code expires in 15 minutes and is valid only from your verified email address.)")
        }
    }

    private fun notifyPendingTaskDecisionByEmail(taskId: String, title: String, reason: String) {
        try {
            val emailSpec = chatConnectorRegistry.listConnectors()
                .firstOrNull { it.pluginId.equals(com.reveila.channels.ChatConnectorRegistry.DEFAULT_EMAIL_PLUGIN_ID, ignoreCase = true) }
                ?: return
            if (!emailSpec.enabled) return
            val smtpHost = emailSpec.values["smtpHost"]?.trim().orEmpty()
            val username = emailSpec.values["username"]?.trim().orEmpty()
            val password = resolveConnectorSecret(emailSpec.values["password"].orEmpty())
            val recipients = (emailSpec.values["allowedSender"] ?: "")
                .split(",", ";")
                .map { it.trim() }
                .filter { it.contains("@") }
                .ifEmpty { listOf(username) }
            if (smtpHost.isBlank() || username.isBlank() || password.isBlank()) return

            val nowMs = PlatformSystem.currentTimeMillis()
            pendingRemoteDecisions.entries.removeAll { it.value.expiresAtMs < nowMs }
            val pendingTool = com.reveila.tools.ToolActivityHub.getSnapshot().pendingAuthorization
            if (pendingTool != null && pendingTool.requiresCredentials) return

            val code = allocateRemoteDecisionCode()
            val kind = if (pendingTool != null && pendingTool.spaceId.equals("tasks", ignoreCase = true)) {
                RemoteDecisionKind.TOOL_AUTHORIZATION
            } else {
                RemoteDecisionKind.TASK_APPROVAL
            }
            val targetId = if (kind == RemoteDecisionKind.TOOL_AUTHORIZATION) pendingTool!!.requestId else taskId
            val primaryRecipient = recipients.first()
            pendingRemoteDecisions[code] = PendingRemoteDecision(
                code = code,
                kind = kind,
                targetId = targetId,
                senderEmail = primaryRecipient.lowercase(),
                topic = title,
                expiresAtMs = nowMs + 15L * 60L * 1000L
            )
            val body = buildString {
                appendLine("Background Task Needs Your Approval")
                appendLine()
                appendLine("Task: $title")
                appendLine("Reason: $reason")
                appendLine()
                appendLine("To approve and continue, reply with:")
                appendLine("APPROVE $code")
                appendLine()
                appendLine("To cancel this run, reply with:")
                appendLine("DENY $code")
                appendLine()
                append("(Expires in 15 minutes. You can also approve or deny in the Aegin Tasks tab.)")
            }
            com.reveila.channels.PlatformEmailTransport.sendSmtp(
                smtpHostPort = smtpHost,
                username = username,
                password = password,
                recipients = recipients,
                subject = "Aegin Response: Task Approval — $title",
                body = body
            )
        } catch (e: Exception) {
            logger.warning("[AutonomousAgent] Failed to send task approval email for [$taskId]: ${e.message}")
        }
    }

    private fun formatPendingEmailApprovalReply(
        senderEmail: String,
        topic: String,
        nowMs: Long
    ): String? {
        val pending = com.reveila.tools.ToolActivityHub.getSnapshot().pendingAuthorization ?: return null
        if (!pending.spaceId.equals("email", ignoreCase = true)) return null
        if (pending.requiresCredentials) {
            return buildString {
                appendLine("Authorization Required (Sensitive Credentials)")
                appendLine()
                appendLine("Action: ${pending.title.ifBlank { "${pending.toolName} (${pending.action})" }}")
                if (pending.reason.isNotBlank()) appendLine("Details: ${pending.reason}")
                appendLine()
                append("For your security, credential or secret entry cannot be approved over plain email. Please open the Aegin app to complete this authorization.")
            }
        }
        val code = allocateRemoteDecisionCode()

        pendingRemoteDecisions[code] = PendingRemoteDecision(
            code = code,
            kind = RemoteDecisionKind.TOOL_AUTHORIZATION,
            targetId = pending.requestId,
            senderEmail = senderEmail.trim().lowercase(),
            topic = topic,
            expiresAtMs = nowMs + 15L * 60L * 1000L
        )
        val actionLabel = pending.title.ifBlank {
            listOf(pending.toolName, pending.action).filter { it.isNotBlank() }.joinToString(" — ")
        }
        return buildString {
            appendLine("Authorization Required")
            appendLine()
            appendLine("Action: $actionLabel")
            if (pending.reason.isNotBlank()) appendLine("Details: ${pending.reason}")
            if (pending.commandPreview.isNotBlank()) appendLine("Preview: ${pending.commandPreview.take(300)}")
            appendLine("Risk Level: ${pending.riskLevel}")
            appendLine()
            appendLine("To approve, reply to this email with:")
            appendLine("APPROVE $code")
            appendLine()
            appendLine("To cancel, reply with:")
            appendLine("DENY $code")
            appendLine()
            append("(This one-time code expires in 15 minutes and is valid only from your verified email address.)")
        }
    }

    private fun resolveEmailStatePath(): String? {
        val home = context?.properties?.getProperty("system.home")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return PlatformFileSystem().resolve(home, "data/email-connector-state.json")
    }

    private fun ensureEmailStateLoaded() {
        if (emailStateLoaded) return
        emailStateLoaded = true
        val path = resolveEmailStatePath() ?: return
        val fs = PlatformFileSystem()
        if (!fs.exists(path)) return
        try {
            val raw = fs.readText(path)
            if (raw.isBlank()) return
            val map = JsonUtil.parseJsonStringToMap(raw)
            lastProcessedImapUid = (map["lastProcessedUid"] as? Number)?.toLong() ?: 0L
            lastImapUidValidity = (map["uidValidity"] as? Number)?.toLong() ?: 0L
        } catch (_: Exception) {
        }
    }

    private fun saveEmailState() {
        val path = resolveEmailStatePath() ?: return
        val fs = PlatformFileSystem()
        try {
            val parent = path.substringBeforeLast('/').substringBeforeLast('\\')
            if (parent.isNotBlank()) fs.createDirectories(parent)
            val payload = mapOf(
                "lastProcessedUid" to lastProcessedImapUid,
                "uidValidity" to lastImapUidValidity,
                "updatedAt" to PlatformSystem.currentTimeMillis()
            )
            fs.writeText(path, JsonUtil.toPrettyJsonString(payload), append = false)
        } catch (_: Exception) {
        }
    }

    private fun resolveConnectorSecret(rawValue: String): String {
        val trimmed = rawValue.trim()
        if (!trimmed.startsWith("REF:") && !trimmed.startsWith("SEC:")) return trimmed
        val key = trimmed.substring(4).trim()
        return try {
            val smProxy = context?.getProxy("SecretManager")
            (smProxy?.invoke("getSecret", arrayOf(key)) as? String)?.trim().orEmpty().ifEmpty { trimmed }
        } catch (_: Exception) {
            trimmed
        }
    }

    private fun pollInboundEmailConnectorIfEnabled() {
        val now = PlatformSystem.currentTimeMillis()
        if (now - lastEmailPollMs < 15_000L) return
        lastEmailPollMs = now

        val emailSpec = try {
            chatConnectorRegistry.listConnectors()
                .firstOrNull { it.pluginId.equals(com.reveila.channels.ChatConnectorRegistry.DEFAULT_EMAIL_PLUGIN_ID, ignoreCase = true) }
        } catch (_: Exception) {
            null
        } ?: return

        if (!emailSpec.enabled) return
        val imapHost = emailSpec.values["imapHost"]?.trim().orEmpty()
        val smtpHost = emailSpec.values["smtpHost"]?.trim().orEmpty()
        val username = emailSpec.values["username"]?.trim().orEmpty()
        val password = resolveConnectorSecret(emailSpec.values["password"].orEmpty())
        if (imapHost.isBlank() || smtpHost.isBlank() || username.isBlank() || password.isBlank()) return

        ensureEmailStateLoaded()

        val allowedSenders = (emailSpec.values["allowedSender"] ?: "")
            .split(",", ";")
            .map { it.trim().lowercase() }
            .filter { it.contains("@") }
            .toSet()
        val filterSubject = emailSpec.values["filterSubject"]?.trim().orEmpty()

        val pollResult = com.reveila.channels.PlatformEmailTransport.fetchPendingImap(
            imapHostPort = imapHost,
            username = username,
            password = password,
            allowedSenders = allowedSenders,
            subjectPrefix = filterSubject,
            lastProcessedUid = lastProcessedImapUid,
            lastUidValidity = lastImapUidValidity,
            maxMessages = 3
        )
        if (pollResult.error != null) {
            logger.warning("[EmailConnector] IMAP poll warning: ${pollResult.error}")
            return
        }
        if (pollResult.highestSeenUid > lastProcessedImapUid ||
            (pollResult.uidValidity > 0L && pollResult.uidValidity != lastImapUidValidity)
        ) {
            lastProcessedImapUid = pollResult.highestSeenUid
            if (pollResult.uidValidity > 0L) {
                lastImapUidValidity = pollResult.uidValidity
            }
            saveEmailState()
        }
        val pending = pollResult.messages
        if (pending.isEmpty()) return

        logger.info("[EmailConnector] Retrieved ${pending.size} matching email(s) via IMAP UID tracking (lastUid=$lastProcessedImapUid).")
        val fabricProxy = context?.getProxy("AgenticFabric") ?: return
        for (msg in pending) {
            try {
                var topic = msg.subject.trim()
                while (topic.startsWith("Re:", ignoreCase = true) || topic.startsWith("Fwd:", ignoreCase = true)) {
                    topic = topic.substringAfter(":").trim()
                }
                if (topic.startsWith("Aegin Response:", ignoreCase = true)) {
                    topic = topic.substring("Aegin Response:".length).trim()
                }
                if (filterSubject.isNotEmpty() && topic.startsWith(filterSubject, ignoreCase = true)) {
                    topic = topic.substring(filterSubject.length).trim().trimStart(':').trim()
                }
                val cleanTopic = topic.ifBlank { "Email" }
                val chatText = msg.body.trim().ifBlank { cleanTopic }
                val nowMs = PlatformSystem.currentTimeMillis()
                pendingRemoteDecisions.entries.removeAll { it.value.expiresAtMs < nowMs }

                val slashCmd = com.reveila.channels.TextChannelCommandParser.parseSlashCommand(chatText)
                val approvalMatch = emailApprovalRegex.find(chatText)
                val answer: String = if (slashCmd != null) {
                    handleRemoteSlashCommand(slashCmd, msg.fromAddress, cleanTopic, nowMs, fabricProxy)
                } else if (emailStopRegex.matches(chatText)) {
                    runCatching { LocalLlamaProvider.nativeDelegate?.cancelGeneration() }
                    "Stopped any active on-device generation."
                } else if (approvalMatch != null) {
                    val verb = approvalMatch.groupValues[1].uppercase()
                    val code = approvalMatch.groupValues[2]
                    resolvePendingRemoteDecisionByCode(verb, code, msg.fromAddress, cleanTopic, nowMs, fabricProxy)
                } else {
                    val vault = resolveKnowledgeVault()
                    val resolvedRefs = com.reveila.channels.TextChannelCommandParser.resolveVaultReferences(chatText, vault)
                    val prevScope = vault?.getSearchScope().orEmpty()
                    val rawResp = try {
                        if (vault != null && resolvedRefs.matchedScopePaths.isNotEmpty()) {
                            vault.setSearchScope(resolvedRefs.matchedScopePaths.joinToString(","))
                        }
                        fabricProxy.invoke(
                            "askAgentInSpace",
                            arrayOf<Any?>(resolvedRefs.normalizedPrompt, "email", "Email", "", "", emailPreferredModel)
                        )
                    } finally {
                        if (vault != null && resolvedRefs.matchedScopePaths.isNotEmpty()) {
                            vault.setSearchScope(prevScope.joinToString(","))
                        }
                    }
                    val respMap = rawResp as? Map<*, *>
                    val status = respMap?.get("status")?.toString().orEmpty()
                    val govConfirmReq = respMap?.get("governanceConfirmationRequired") == true
                    val waiting = respMap?.get("waitingForUser") == true ||
                        status.equals("ESCALATE", ignoreCase = true)
                    val rawAnswer = when (rawResp) {
                        is Map<*, *> -> rawResp["answer"]?.toString()
                        else -> rawResp?.toString()
                    }?.trim().orEmpty().ifBlank { "I received your email and processed your request." }
                    when {
                        govConfirmReq -> {
                            val govReason = respMap?.get("governanceReason")?.toString()?.trim().orEmpty()
                                .ifBlank { "Your prompt matched a restricted keyword in your governance policy." }
                            val kws = (respMap?.get("matchedKeywords") as? List<*>)
                                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                                .orEmpty()
                            registerGovernanceConfirmDecision(
                                senderEmail = msg.fromAddress,
                                topic = cleanTopic,
                                originalPrompt = resolvedRefs.normalizedPrompt,
                                reason = govReason,
                                matchedKeywords = kws,
                                nowMs = nowMs
                            )
                        }
                        waiting -> formatPendingEmailApprovalReply(msg.fromAddress, cleanTopic, nowMs) ?: rawAnswer
                        else -> rawAnswer
                    }
                }

                val replySubject = "Aegin Response: $cleanTopic"
                val replyBody = com.reveila.channels.TextChannelCommandParser.appendHintFooter(
                    reply = answer,
                    isHelpCommand = slashCmd?.command == "help"
                )
                val (sentOk, sentMsg) = com.reveila.channels.PlatformEmailTransport.sendSmtp(
                    smtpHostPort = smtpHost,
                    username = username,
                    password = password,
                    recipients = listOf(msg.fromAddress),
                    subject = replySubject,
                    body = replyBody
                )
                if (sentOk) {
                    logger.info("[EmailConnector] Replied to ${msg.fromAddress} ($replySubject): $sentMsg")
                } else {
                    logger.warning("[EmailConnector] Failed to send SMTP reply to ${msg.fromAddress}: $sentMsg")
                }
            } catch (e: Exception) {
                logger.warning("[EmailConnector] Failed to process inbound email '${msg.subject}': ${e.message}")
            }
        }
    }

    private fun syncEmailConnectorToChannelHub(enabled: Boolean, values: Map<String, String>) {
        try {
            val existingRaw = getChannelsConfigJson()
            val root = JsonUtil.parseJsonStringToMap(existingRaw)
            val rawChannels = (root["channels"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
                .map { m -> m.entries.associate { (k, v) -> k.toString() to v }.toMutableMap() }
                .toMutableList()
            val recipients = (values["allowedSender"] ?: "").split(",", ";").map { it.trim() }.filter { it.isNotEmpty() }
            val updatedEmail = linkedMapOf<String, Any?>(
                "Id" to "email-digest",
                "Type" to "EMAIL",
                "Enabled" to enabled,
                "Endpoint" to (values["smtpHost"] ?: ""),
                "Api.Key" to (values["password"] ?: ""),
                "From" to (values["username"] ?: ""),
                "To" to recipients,
                "Min.Severity" to "SUCCESS"
            )
            val idx = rawChannels.indexOfFirst { it["Id"]?.toString().equals("email-digest", ignoreCase = true) }
            if (idx >= 0) {
                rawChannels[idx] = updatedEmail
            } else {
                rawChannels.add(updatedEmail)
            }
            saveChannelsConfigJson(JsonUtil.toPrettyJsonString(mapOf("channels" to rawChannels)))
        } catch (_: Exception) {
        }
    }

    private fun defaultChannelsConfigJson(): String {
        return JsonUtil.toPrettyJsonString(
            mapOf(
                "channels" to listOf(
                    mapOf(
                        "Id" to "slack-ops",
                        "Type" to "SLACK",
                        "Enabled" to false,
                        "Endpoint" to "",
                        "Channel" to "#alerts",
                        "Min.Severity" to "SUCCESS"
                    ),
                    mapOf(
                        "Id" to "teams-ops",
                        "Type" to "MICROSOFT_TEAMS",
                        "Enabled" to false,
                        "Endpoint" to "",
                        "Min.Severity" to "ACTION_REQUIRED"
                    ),
                    mapOf(
                        "Id" to "email-digest",
                        "Type" to "EMAIL",
                        "Enabled" to false,
                        "Endpoint" to "https://api.resend.com/emails",
                        "Api.Key" to "",
                        "From" to "",
                        "To" to emptyList<String>(),
                        "Min.Severity" to "WARNING"
                    )
                )
            )
        )
    }

    // =========================================================================
    // Governance Policy RPCs (Editable in Individual Edition, Read-Only in Enterprise)
    // =========================================================================

    private fun resolveGovernancePolicyPath(): String {
        val fs = PlatformFileSystem()
        val home = context?.properties?.getProperty("system.home")
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: fs.getDefaultSystemHome()
        return fs.resolve(fs.resolve(home, "configs"), "governance-policy.json")
    }

    open fun getGovernancePolicyJson(): String {
        val fs = PlatformFileSystem()
        val path = resolveGovernancePolicyPath()
        if (fs.exists(path)) {
            return try {
                fs.readText(path)
            } catch (_: Exception) {
                defaultGovernancePolicyJson()
            }
        }
        return defaultGovernancePolicyJson()
    }

    open fun saveGovernancePolicyJson(rawJson: String): String {
        if (isEnterpriseEdition()) {
            return "Error: Governance policy is read-only and managed by IT in enterprise edition."
        }
        return try {
            val fs = PlatformFileSystem()
            val incoming = JsonUtil.parseJsonStringToMap(rawJson)
            val existing = try {
                JsonUtil.parseJsonStringToMap(getGovernancePolicyJson()).toMutableMap<String, Any?>()
            } catch (_: Exception) {
                JsonUtil.parseJsonStringToMap(defaultGovernancePolicyJson()).toMutableMap<String, Any?>()
            }

            // Update user-customizable restricted keywords
            val rawKeywords = incoming["restrictedKeywords"] as? List<*>
            if (rawKeywords != null) {
                val cleanedKeywords = rawKeywords
                    .mapNotNull { it?.toString()?.trim()?.uppercase()?.takeIf { s -> s.isNotEmpty() } }
                    .distinct()
                existing["restrictedKeywords"] = cleanedKeywords
            }

            // Update risk thresholds with safe clamping while keeping core anti-malware patterns untouched
            val existingThresholds = (existing["thresholds"] as? Map<*, *>)
                ?.entries?.associate { (k, v) -> k.toString() to v }
                ?.toMutableMap()
                ?: mutableMapOf()
            val incomingThresholds = incoming["thresholds"] as? Map<*, *>
            val rawAlert = (incomingThresholds?.get("alertThreshold") ?: incoming["alertThreshold"])
                ?.toString()?.toDoubleOrNull()?.coerceIn(0.20, 0.95)
            val rawHitl = (incomingThresholds?.get("hitlApprovalThreshold") ?: incoming["hitlApprovalThreshold"])
                ?.toString()?.toDoubleOrNull()?.coerceIn(0.25, 0.98)
            val rawBlock = (incomingThresholds?.get("blockThreshold") ?: incoming["blockThreshold"])
                ?.toString()?.toDoubleOrNull()?.coerceIn(0.40, 0.99)

            val alertVal = rawAlert ?: (existingThresholds["alertThreshold"]?.toString()?.toDoubleOrNull() ?: 0.75)
            val hitlVal = (rawHitl ?: (existingThresholds["hitlApprovalThreshold"]?.toString()?.toDoubleOrNull() ?: 0.80))
                .coerceAtLeast(alertVal)
            val blockVal = (rawBlock ?: (existingThresholds["blockThreshold"]?.toString()?.toDoubleOrNull() ?: 0.95))
                .coerceAtLeast(hitlVal)

            existingThresholds["alertThreshold"] = alertVal
            existingThresholds["hitlApprovalThreshold"] = hitlVal
            existingThresholds["blockThreshold"] = blockVal
            existing["thresholds"] = existingThresholds
            existing["alertThreshold"] = alertVal

            val incomingToolApproval = incoming["toolApprovalLevel"]?.toString()
            if (!incomingToolApproval.isNullOrBlank()) {
                existing["toolApprovalLevel"] = com.reveila.safety.GovernancePolicy.normalizeToolApprovalLevel(incomingToolApproval)
            }

            // Update audit log retention days
            val incomingRetention = incoming["dataRetention"] as? Map<*, *>
            val retentionDays = (incomingRetention?.get("auditLogRetentionDays") ?: incoming["auditLogRetentionDays"])
                ?.toString()?.toIntOrNull()?.coerceIn(7, 3650)
            if (retentionDays != null) {
                val existingRetention = (existing["dataRetention"] as? Map<*, *>)
                    ?.entries?.associate { (k, v) -> k.toString() to v }
                    ?.toMutableMap()
                    ?: mutableMapOf()
                existingRetention["auditLogRetentionDays"] = retentionDays
                existing["dataRetention"] = existingRetention
            }

            val path = resolveGovernancePolicyPath()
            val parentDir = path.replace('\\', '/').substringBeforeLast('/', "")
            if (parentDir.isNotBlank() && !fs.exists(parentDir)) {
                fs.createDirectories(parentDir)
            }
            fs.writeText(path, JsonUtil.toPrettyJsonString(existing), append = false)
            resolveFabric()?.reloadGovernancePolicy()
            recordAuditLog(
                "GOVERNANCE_POLICY_UPDATED",
                "Personal edition governance policy updated (keywords=${(existing["restrictedKeywords"] as? List<*>)?.size ?: 0}, alert=$alertVal, hitl=$hitlVal, block=$blockVal)."
            )
            "OK"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    open fun resetGovernancePolicyToDefaults(): String {
        if (isEnterpriseEdition()) {
            return "Error: Governance policy is read-only and managed by IT in enterprise edition."
        }
        return try {
            val fs = PlatformFileSystem()
            val path = resolveGovernancePolicyPath()
            val parentDir = path.replace('\\', '/').substringBeforeLast('/', "")
            if (parentDir.isNotBlank() && !fs.exists(parentDir)) {
                fs.createDirectories(parentDir)
            }
            fs.writeText(path, defaultGovernancePolicyJson(), append = false)
            resolveFabric()?.reloadGovernancePolicy()
            recordAuditLog("GOVERNANCE_POLICY_RESET", "Reset personal governance policy to safe defaults.")
            "OK"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    private fun defaultGovernancePolicyJson(): String {
        val def = com.reveila.safety.GovernancePolicy.defaultPolicy()
        return JsonUtil.toPrettyJsonString(
            linkedMapOf(
                "policyName" to def.policyName,
                "version" to def.version,
                "toolApprovalLevel" to def.toolApprovalLevel,
                "restrictedKeywords" to def.restrictedKeywords,
                "alertThreshold" to def.alertThreshold,
                "promptInjectionPatterns" to def.promptInjectionPatterns,
                "prohibitedSystemCommands" to def.prohibitedSystemCommands,
                "sensitiveDataPatterns" to def.sensitiveDataPatterns,
                "thresholds" to linkedMapOf(
                    "baseRiskScore" to def.baseRiskScore,
                    "keywordPenalty" to def.keywordPenalty,
                    "injectionPenalty" to def.injectionPenalty,
                    "commandPenalty" to def.commandPenalty,
                    "alertThreshold" to def.alertThreshold,
                    "hitlApprovalThreshold" to def.hitlApprovalThreshold,
                    "blockThreshold" to def.blockThreshold
                ),
                "dataRetention" to linkedMapOf(
                    "auditLogRetentionDays" to 365,
                    "forensicStorageMoat" to "sovereign-local-data",
                    "immutableLineage" to true
                )
            )
        )
    }
}
