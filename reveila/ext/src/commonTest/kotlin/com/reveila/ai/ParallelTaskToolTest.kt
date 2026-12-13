package com.reveila.ai

import com.reveila.channels.ProactiveAlertMessage
import com.reveila.crypto.Cryptographer
import com.reveila.safety.ManagedInvocation
import com.reveila.safety.MetadataRegistry
import com.reveila.service.DataService
import com.reveila.system.Context
import com.reveila.system.PlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Proxy
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.logging.PlatformLogger
import com.reveila.system.platform.PlatformSystem
import com.reveila.tools.tasks.ParallelBatchRecord
import com.reveila.tools.tasks.ParallelTaskTool
import com.reveila.util.json.JsonUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ParallelTaskToolTest {

    private class SimpleProxy(
        private val componentName: String,
        private val target: Any
    ) : Proxy {
        override fun getName(): String = componentName
        override fun getRequiredRoles(): List<String> = emptyList()
        override fun invoke(methodName: String, args: Array<out Any?>?): Any? = null
        override fun getInstance(): Any = target
    }

    private fun freshTestDir(tag: String): String {
        val dir = "./build/tmp/parallel-tasks-$tag-${PlatformSystem.currentTimeMillis()}"
        val fs = PlatformFileSystem()
        if (fs.exists(dir)) {
            fs.delete(dir, recursive = true)
        }
        fs.createDirectories(dir)
        return dir
    }

    private fun buildAutonomousAgent(dir: String): AutonomousAgent {
        val props = Properties().apply {
            setProperty("data.dir", dir)
            setProperty("system.home", dir)
        }
        val proxies = mutableMapOf<String, Proxy>()
        val ctx = object : Context {
            override fun getLogger(): PlatformLogger? = null
            override val properties: Properties = props
            override val cryptographer: Cryptographer? = null
            override val platformAdapter: PlatformAdapter? = null
            override fun getProxy(name: String): Proxy {
                return proxies[name] ?: throw IllegalArgumentException("Missing test proxy: $name")
            }
        }
        val dataService = DataService().apply { context = ctx; start() }
        proxies["DataService"] = SimpleProxy("DataService", dataService)
        val sessionManager = AgentSessionManager().apply { context = ctx; start() }
        proxies["AgentSessionManager"] = SimpleProxy("AgentSessionManager", sessionManager)
        val orchestration = OrchestrationService().apply { context = ctx; start() }
        proxies["OrchestrationService"] = SimpleProxy("OrchestrationService", orchestration)
        val metadataRegistry = MetadataRegistry().apply { context = ctx; start() }
        proxies["MetadataRegistry"] = SimpleProxy("MetadataRegistry", metadataRegistry)
        val managedInvocation = object : ManagedInvocation() {
            override fun onStart() {}
        }.apply { context = ctx; start() }
        proxies["ManagedInvocation"] = SimpleProxy("ManagedInvocation", managedInvocation)

        return AutonomousAgent().apply {
            context = ctx
            start()
        }
    }

    private suspend fun awaitAlert(
        alerts: List<ProactiveAlertMessage>,
        taskId: String,
        timeoutMs: Long = 8000L
    ): ProactiveAlertMessage? {
        val deadline = PlatformSystem.currentTimeMillis() + timeoutMs
        while (PlatformSystem.currentTimeMillis() < deadline) {
            alerts.firstOrNull { it.taskId == taskId }?.let { return it }
            delay(50)
        }
        return null
    }

    @Test
    fun dispatchParallelBatchRunsConcurrentlyAndAggregatesIntoSingleResponse() = runBlocking {
        val dir = freshTestDir("fanout-fanin")
        val agent = buildAutonomousAgent(dir)
        val deliveredAlerts = mutableListOf<ProactiveAlertMessage>()
        agent.proactiveAlertListener = { alert, _ -> deliveredAlerts.add(alert) }

        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { null },
            downloadManagerProvider = { null },
            autonomousAgentProvider = { agent }
        )
        val session = AgentSession(sessionId = "chat-parallel-1", parentTraceId = "trace-parallel-1").apply {
            put("_tenant_id", "acme")
            put("_user_id", "alice")
        }

        // Dispatch via natural alias "parallel_processing"
        val dispatchRaw = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "parallel_processing",
                "arguments" to mapOf(
                    "action" to "dispatch",
                    "goal" to "Q4 Report Visual & Spreadsheet Analysis",
                    "aggregationPrompt" to "Combine the spreadsheet metrics and visual summary into an executive brief.",
                    "tasks" to listOf(
                        mapOf(
                            "title" to "Analyze Q4 Spreadsheet",
                            "prompt" to "Compute Q4 revenue growth from spreadsheet",
                            "executionMode" to "DECLARATIVE",
                            "steps" to listOf(
                                mapOf("op" to "math", "fn" to "add", "a" to "125000", "b" to "45000", "output" to "total"),
                                mapOf("op" to "template", "template" to "Q4 Total Revenue: {{total}} USD", "output" to "msg")
                            )
                        ),
                        mapOf(
                            "title" to "Generate Executive Chart Summary",
                            "prompt" to "Prepare executive visual brief",
                            "executionMode" to "DECLARATIVE",
                            "steps" to listOf(
                                mapOf("op" to "template", "template" to "Generated chart image: q4_growth_chart.png", "output" to "msg")
                            )
                        )
                    )
                )
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )

        val dispatchRes = JsonUtil.parseJsonStringToMap(dispatchRaw)
        assertEquals(true, dispatchRes["ok"])
        assertEquals(true, dispatchRes["nonBlocking"])
        assertEquals(2, (dispatchRes["taskCount"] as? Number)?.toInt())
        val batchId = dispatchRes["batchId"]?.toString().orEmpty()
        assertTrue(batchId.startsWith("batch-"), "Expected batchId starting with 'batch-', got '$batchId'")

        // Wait for the single aggregated completion notification
        val finalAlert = awaitAlert(deliveredAlerts, batchId)
        assertNotNull(finalAlert, "Aggregated completion alert should be delivered for batch [$batchId]")
        assertEquals("COMPLETED", finalAlert.status)
        assertEquals("Q4 Report Visual & Spreadsheet Analysis", finalAlert.title)
        assertTrue(finalAlert.summary.contains("170000"), "Aggregated summary should contain spreadsheet result: ${finalAlert.summary}")
        assertTrue(finalAlert.summary.contains("q4_growth_chart.png"), "Aggregated summary should contain chart result: ${finalAlert.summary}")

        // Individual subtasks should NOT have spammed separate COMPLETED notifications
        val subtaskAlerts = deliveredAlerts.filter { it.taskId != batchId }
        assertTrue(subtaskAlerts.isEmpty(), "Expected no individual subtask notifications, got: $subtaskAlerts")

        // Verify status action returns full completed batch state
        val statusRaw = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to ParallelTaskTool.TOOL_NAME,
                "arguments" to mapOf("action" to "status", "batchId" to batchId)
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )
        val statusRes = JsonUtil.parseJsonStringToMap(statusRaw)
        assertEquals(true, statusRes["ok"])
        @Suppress("UNCHECKED_CAST")
        val batchMap = statusRes["batch"] as Map<String, Any?>
        assertEquals(ParallelBatchRecord.STATUS_COMPLETED, batchMap["status"])
        assertEquals(2, (batchMap["completedCount"] as? Number)?.toInt())
        assertTrue(batchMap["aggregatedResult"].toString().contains("170000"))

        // Verify list action includes the batch
        val listRaw = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to ParallelTaskTool.TOOL_NAME,
                "arguments" to mapOf("action" to "list")
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )
        val listRes = JsonUtil.parseJsonStringToMap(listRaw)
        assertEquals(true, listRes["ok"])
        assertEquals(1, (listRes["count"] as? Number)?.toInt())

        agent.stop()
    }

    @Test
    fun partialFailureStillAggregatesAndDeliversResults() = runBlocking {
        val dir = freshTestDir("partial-fail")
        val agent = buildAutonomousAgent(dir)
        val deliveredAlerts = mutableListOf<ProactiveAlertMessage>()
        agent.proactiveAlertListener = { alert, _ -> deliveredAlerts.add(alert) }

        val tool = ParallelTaskTool { agent }
        val raw = tool.execute(
            mapOf(
                "action" to "dispatch",
                "goal" to "Mixed Parallel Batch",
                "tasks" to listOf(
                    mapOf(
                        "title" to "Healthy Calculation",
                        "prompt" to "Compute sum",
                        "executionMode" to "DECLARATIVE",
                        "steps" to listOf(
                            mapOf("op" to "math", "fn" to "mul", "a" to "21", "b" to "2", "output" to "ans"),
                            mapOf("op" to "template", "template" to "Answer is {{ans}}", "output" to "msg")
                        )
                    ),
                    mapOf(
                        "title" to "Failing Tool Step",
                        "prompt" to "Call missing tool",
                        "executionMode" to "DECLARATIVE",
                        "steps" to listOf(
                            mapOf("op" to "tool", "name" to "non_existent_tool_xyz", "args" to emptyMap<String, Any?>())
                        )
                    )
                )
            )
        )
        val parsed = JsonUtil.parseJsonStringToMap(raw)
        assertEquals(true, parsed["ok"])
        val batchId = parsed["batchId"].toString()

        val alert = awaitAlert(deliveredAlerts, batchId)
        assertNotNull(alert, "Partial failure batch should still deliver aggregated notification")
        assertEquals("COMPLETED", alert.status)
        assertTrue(alert.summary.contains("Answer is 42"), "Expected successful subtask output in summary: ${alert.summary}")

        val status = JsonUtil.parseJsonStringToMap(agent.getParallelBatchStatusJson(batchId))
        assertEquals(ParallelBatchRecord.STATUS_PARTIAL_FAILURE, status["status"])
        assertEquals(1, (status["completedCount"] as? Number)?.toInt())
        assertEquals(1, (status["failedCount"] as? Number)?.toInt())

        agent.stop()
    }

    @Test
    fun cancelParallelBatchTerminatesPendingSubtasks() = runBlocking {
        val dir = freshTestDir("cancel")
        val agent = buildAutonomousAgent(dir)
        val deliveredAlerts = mutableListOf<ProactiveAlertMessage>()
        agent.proactiveAlertListener = { alert, _ -> deliveredAlerts.add(alert) }

        val tool = ParallelTaskTool { agent }
        val raw = tool.execute(
            mapOf(
                "action" to "dispatch",
                "goal" to "Guarded Parallel Job",
                "tasks" to listOf(
                    mapOf(
                        "title" to "Approval Gated Task",
                        "prompt" to "Publish quarterly report externally",
                        "requiresApproval" to true
                    )
                )
            )
        )
        val parsed = JsonUtil.parseJsonStringToMap(raw)
        assertEquals(true, parsed["ok"])
        val batchId = parsed["batchId"].toString()

        val cancelRaw = tool.execute(mapOf("action" to "cancel", "batchId" to batchId))
        val cancelRes = JsonUtil.parseJsonStringToMap(cancelRaw)
        assertEquals(true, cancelRes["ok"])

        val status = JsonUtil.parseJsonStringToMap(agent.getParallelBatchStatusJson(batchId))
        assertEquals(ParallelBatchRecord.STATUS_KILLED, status["status"])
        assertTrue(deliveredAlerts.any { it.taskId == batchId && it.status == "KILLED" })

        agent.stop()
    }

    @Test
    fun coordinatorRegistersNormalizesAndRoutesParallelTasksTool() {
        val dir = freshTestDir("coordinator")
        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { null },
            downloadManagerProvider = { null }
        )

        assertTrue(coordinator.isRegisteredTool("parallel_tasks"))
        assertTrue(coordinator.isRegisteredTool("parallel_processing"))
        assertEquals("parallel_tasks", coordinator.normalizeToolName("parallel_processing"))
        assertEquals("parallel_tasks", coordinator.normalizeToolName("fan_out"))

        val llmTool = coordinator.getAllLlmTools().firstOrNull { it.name == "parallel_tasks" }
        assertNotNull(llmTool, "parallel_tasks must be exposed in getAllLlmTools()")
        val props = llmTool.parameterSchema?.get("properties") as? Map<*, *>
        assertNotNull(props?.get("tasks"), "parallel_tasks schema must define 'tasks'")
        assertNotNull(props?.get("aggregationPrompt"), "parallel_tasks schema must define 'aggregationPrompt'")

        assertTrue(coordinator.shouldRouteToAgenticLoop("Generate an image and analyze spreadsheet in parallel"))
        assertFalse(coordinator.getTool("parallel_tasks")?.getDescription().isNullOrBlank())

        // Complex multi-part prompt mentioning news + image + spreadsheet must NOT strip parallel_tasks
        val complexPrompt = "Search the latest AI news, analyze our Q4 expenses spreadsheet, and generate an executive cover image in parallel"
        val filtered = coordinator.filterToolsForIntent(complexPrompt, coordinator.getAllLlmTools())
        assertTrue(filtered.any { it.name == "parallel_tasks" }, "filterToolsForIntent must preserve parallel_tasks on complex prompts")
        assertTrue(filtered.any { it.name == "data_analyzer" }, "filterToolsForIntent must preserve data_analyzer on complex prompts")
        assertTrue(filtered.any { it.name == "multimodal_specialist" }, "filterToolsForIntent must preserve multimodal_specialist on complex prompts")
    }
}
