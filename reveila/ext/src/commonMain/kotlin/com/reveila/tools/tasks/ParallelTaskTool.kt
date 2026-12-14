package com.reveila.tools.tasks

import com.reveila.ai.AutonomousAgent
import com.reveila.ai.ReveilaTool
import com.reveila.util.json.JsonUtil

/**
 * Built-in Reveila MCP tool (`parallel_tasks`) enabling the LLM to fan out complex or long-running
 * requests (e.g., generating an image while analyzing a spreadsheet or researching multiple sources)
 * into multiple concurrent background Reveila tasks, return immediately to the user in chat, and
 * automatically aggregate and compose the final response once all sub-tasks complete.
 */
class ParallelTaskTool(
    private val autonomousAgentProvider: () -> AutonomousAgent?
) : ReveilaTool {

    override fun getName(): String = TOOL_NAME

    override fun getDescription(): String =
        "Fan out complex or long-running user requests (such as generating an image, analyzing a spreadsheet, " +
            "or researching multiple independent topics) into multiple parallel background Reveila tasks, " +
            "return immediately so the user is not kept waiting in chat, and automatically aggregate all results " +
            "into a single composed final response delivered back to the user upon completion. " +
            "Actions: dispatch, status, list, cancel. " +
            "For 'dispatch', provide 'goal' (overall summary), 'tasks' (array of {title, prompt, intent?, executionTarget?, requiresApproval?, executionMode?, steps?}), " +
            "and optional 'aggregationPrompt' describing how to combine the sub-task results."

    override fun execute(args: Map<String, Any?>): String {
        val agent = autonomousAgentProvider()
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "AutonomousAgent is not available."))

        val action = (args["action"] as? String)?.trim()?.lowercase()
            ?: when {
                args.containsKey("tasks") || args.containsKey("subtasks") -> "dispatch"
                args.containsKey("batchId") || args.containsKey("id") -> "status"
                else -> "list"
            }

        val tenantId = (args["_authenticatedTenantId"] as? String)?.trim().orEmpty()
        val userId = (args["_authenticatedUserId"] as? String)?.trim().orEmpty()
        val replyChannel = (args["replyChannel"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: (args["_replyChannel"] as? String)?.trim().orEmpty()
        val replyTarget = (args["replyTarget"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: (args["_replyTarget"] as? String)?.trim().orEmpty()
        val preferredProvider = (args["preferredProvider"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: (args["_preferredProviderName"] as? String)?.trim().orEmpty()
        val spaceId = (args["spaceId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: (args["_authenticatedSpaceId"] as? String)?.trim().orEmpty()

        return try {
            when (action) {
                "dispatch", "run", "start", "create", "fan_out", "execute", "parallel", "submit" -> {
                    val specs = parseSubtaskSpecs(args["tasks"] ?: args["subtasks"])
                    if (specs.isEmpty()) {
                        return JsonUtil.toJsonString(
                            mapOf(
                                "ok" to false,
                                "error" to "A non-empty 'tasks' array is required. Each item should include 'title' and 'prompt'."
                            )
                        )
                    }
                    val goal = (args["goal"] ?: args["title"] ?: args["summary"])
                        ?.toString()?.trim().orEmpty()
                        .ifBlank { "Parallel Task Batch (${specs.size} tasks)" }
                    val aggregationPrompt = (args["aggregationPrompt"] ?: args["synthesisPrompt"] ?: args["combineInstructions"])
                        ?.toString()?.trim().orEmpty()

                    val batchJson = agent.dispatchParallelBatch(
                        goal = goal,
                        subtasks = specs,
                        aggregationPrompt = aggregationPrompt,
                        actorId = userId,
                        replyChannel = replyChannel,
                        replyTarget = replyTarget,
                        tenantId = tenantId,
                        userId = userId,
                        preferredProvider = preferredProvider,
                        spaceId = spaceId
                    )
                    val batchMap = JsonUtil.parseJsonStringToMap(batchJson)
                    val batchId = batchMap["batchId"]?.toString().orEmpty()
                    val taskList = (batchMap["tasks"] as? List<*>)
                        ?.mapNotNull { it as? Map<*, *> }
                        ?.map { t ->
                            linkedMapOf(
                                "taskId" to t["taskId"],
                                "title" to t["title"],
                                "status" to t["status"]
                            )
                        }.orEmpty()

                    val titlesPreview = specs.joinToString(", ") { "'${it.title}'" }
                    JsonUtil.toJsonString(
                        linkedMapOf(
                            "ok" to true,
                            "action" to "parallel_batch_dispatched",
                            "batchId" to batchId,
                            "goal" to goal,
                            "status" to (batchMap["status"] ?: ParallelBatchRecord.STATUS_RUNNING),
                            "taskCount" to specs.size,
                            "tasks" to taskList,
                            "nonBlocking" to true,
                            "message" to "Launched ${specs.size} parallel background tasks ($titlesPreview) under batch '$batchId'. " +
                                "Reply immediately to the user summarizing what is running in parallel; the aggregated final response will be posted automatically when all tasks finish."
                        )
                    )
                }

                "status", "get", "check", "inspect" -> {
                    val batchId = (args["batchId"] ?: args["id"])?.toString()?.trim().orEmpty()
                    if (batchId.isEmpty()) {
                        return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'batchId' is required for status."))
                    }
                    val statusJson = agent.getParallelBatchStatusJson(batchId)
                    val parsed = JsonUtil.parseJsonStringToMap(statusJson)
                    if (parsed.containsKey("error")) {
                        JsonUtil.toJsonString(mapOf("ok" to false, "error" to parsed["error"]))
                    } else {
                        JsonUtil.toJsonString(mapOf("ok" to true, "action" to "status", "batch" to parsed))
                    }
                }

                "list", "all", "show" -> {
                    val listJson = agent.listParallelBatchesJson(tenantId = tenantId, userId = userId)
                    val parsed = JsonUtil.parseJsonStringToMap(listJson)
                    JsonUtil.toJsonString(
                        linkedMapOf(
                            "ok" to true,
                            "action" to "list",
                            "count" to (parsed["count"] ?: 0),
                            "batches" to (parsed["batches"] ?: emptyList<Any>())
                        )
                    )
                }

                "cancel", "stop", "kill", "abort" -> {
                    val batchId = (args["batchId"] ?: args["id"])?.toString()?.trim().orEmpty()
                    if (batchId.isEmpty()) {
                        return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'batchId' is required to cancel a parallel batch."))
                    }
                    val cancelJson = agent.cancelParallelBatch(batchId)
                    val parsed = JsonUtil.parseJsonStringToMap(cancelJson)
                    JsonUtil.toJsonString(
                        linkedMapOf(
                            "ok" to !parsed.containsKey("error"),
                            "action" to "cancelled",
                            "batchId" to batchId,
                            "batch" to parsed
                        )
                    )
                }

                else -> JsonUtil.toJsonString(
                    mapOf("ok" to false, "error" to "Unsupported action '$action'. Use dispatch, status, list, or cancel.")
                )
            }
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "Parallel task execution failed.")))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseSubtaskSpecs(rawTasks: Any?): List<ParallelSubtaskSpec> {
        val list: List<Any?> = when (rawTasks) {
            is List<*> -> rawTasks
            is String -> {
                val trimmed = rawTasks.trim()
                if (trimmed.startsWith("[")) {
                    try {
                        val wrapped = JsonUtil.parseJsonStringToMap("""{"items":$trimmed}""")
                        (wrapped["items"] as? List<*>) ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else if (trimmed.isNotEmpty()) {
                    listOf(trimmed)
                } else {
                    emptyList()
                }
            }
            else -> emptyList()
        }

        val specs = mutableListOf<ParallelSubtaskSpec>()
        list.forEachIndexed { idx, item ->
            when (item) {
                is Map<*, *> -> {
                    val prompt = (item["prompt"] ?: item["instruction"] ?: item["description"] ?: item["message"] ?: item["task"])
                        ?.toString()?.trim().orEmpty()
                    val title = (item["title"] ?: item["name"] ?: item["label"])
                        ?.toString()?.trim().orEmpty()
                        .ifBlank { prompt.take(48).ifBlank { "Subtask ${idx + 1}" } }
                    if (prompt.isNotEmpty()) {
                        val steps = (item["steps"] as? List<*>)
                            ?.mapNotNull { it as? Map<String, Any?> }
                            .orEmpty()
                        specs.add(
                            ParallelSubtaskSpec(
                                title = title,
                                prompt = prompt,
                                intent = (item["intent"] as? String)?.trim().orEmpty().ifBlank { "auto" },
                                executionTarget = (item["executionTarget"] as? String)?.trim().orEmpty().ifBlank { "auto" },
                                requiresApproval = (item["requiresApproval"] as? Boolean) == true,
                                executionMode = (item["executionMode"] as? String)?.trim().orEmpty(),
                                steps = steps
                            )
                        )
                    }
                }
                is String -> {
                    val text = item.trim()
                    if (text.isNotEmpty()) {
                        specs.add(
                            ParallelSubtaskSpec(
                                title = text.take(48),
                                prompt = text
                            )
                        )
                    }
                }
            }
        }
        return specs
    }

    companion object {
        const val TOOL_NAME = "parallel_tasks"
    }
}
