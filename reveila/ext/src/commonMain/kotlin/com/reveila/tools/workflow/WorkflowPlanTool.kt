package com.reveila.tools.workflow

import com.reveila.ai.ReveilaTool
import com.reveila.tools.ToolActivityHub
import com.reveila.util.json.JsonUtil

/**
 * Tool allowing the AI agent to create, track, update, and complete multi-step interactive
 * workflows (e.g., applying for a job, completing multi-page forms, bookings) with live UI
 * progress visibility and durable pause/resume across HITL prompts and Live Browser takeovers.
 */
class WorkflowPlanTool(
    private val store: WorkflowPlanStore,
    private val sessionContextProvider: () -> Pair<String, String> = { "main-space" to "default-session" }
) : ReveilaTool {

    override fun getName(): String = "workflow_plan"

    override fun getDescription(): String = """
        Manage a persistent multi-step checklist for complex user requests (such as applying for a job, completing multi-page forms, or multi-step web workflows).
        Always call `create_plan` first for multi-step goals so progress is tracked across sign-in prompts, user input cards, and browser takeovers.
        Arguments:
        - action: "create_plan" | "update_step" | "get_plan" | "complete_plan" | "fail_plan"
        - goal: (for create_plan) Short description of the overall user goal.
        - steps: (for create_plan) Ordered list of concise step titles (3-8 steps), e.g. ["Open job posting", "Click Apply and sign in", "Fill application from resume & profile", "Prompt user for missing fields", "Submit and verify confirmation"].
        - stepIndex: (for update_step) 1-based step number matching the numbered list (e.g. 1 for step 1, 2 for step 2).
        - stepId: (for update_step) Optional step id like "step-1" or "step-2".
        - status: (for update_step) "IN_PROGRESS" | "WAITING_FOR_USER" | "COMPLETED" | "FAILED" | "SKIPPED".
        - notes: (optional) Short progress note or confirmation details.
        - summary: (for complete_plan / fail_plan) Final verified outcome to show the user.
    """.trimIndent()

    override fun execute(args: Map<String, Any?>): String {
        val action = (args["action"] as? String)?.trim()?.lowercase().orEmpty().ifBlank { "get_plan" }
        val (defaultSpace, defaultSession) = sessionContextProvider()
        val spaceId = (args["spaceId"] as? String)?.trim()?.takeIf { it.isNotBlank() } ?: defaultSpace
        val sessionId = (args["sessionId"] as? String)?.trim()?.takeIf { it.isNotBlank() } ?: defaultSession

        return when (action) {
            "create_plan", "create", "start" -> {
                val goal = (args["goal"] as? String)?.trim().orEmpty()
                if (goal.isBlank()) return "Error: 'goal' is required for workflow_plan create_plan."
                val rawSteps = args["steps"]
                val stepList = when (rawSteps) {
                    is List<*> -> rawSteps.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }
                    is String -> rawSteps.split("\n", ";").map { it.trim().removePrefix("-").removePrefix("*").trim() }.filter { it.isNotBlank() }
                    else -> emptyList()
                }
                val run = store.createPlan(sessionId = sessionId, spaceId = spaceId, goal = goal, stepTitles = stepList)
                ToolActivityHub.updateWorkflowRun(run)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "runId" to run.runId,
                        "goal" to run.goal,
                        "status" to run.status,
                        "stepCount" to run.steps.size,
                        "currentStep" to (run.steps.firstOrNull()?.title ?: "")
                    )
                )
            }

            "update_step", "update", "advance" -> {
                val stepIdx = when (val raw = args["stepIndex"] ?: args["step"]) {
                    is Number -> raw.toInt()
                    is String -> raw.trim().toIntOrNull()
                    else -> null
                }
                val stepId = (args["stepId"] as? String)?.trim()
                val status = (args["status"] as? String)?.trim().orEmpty().ifBlank { WorkflowStep.STATUS_COMPLETED }
                val notes = (args["notes"] as? String)?.trim().orEmpty()
                val run = store.updateStep(
                    spaceId = spaceId,
                    sessionId = sessionId,
                    stepIndex = stepIdx,
                    stepId = stepId,
                    newStatus = status,
                    notes = notes
                ) ?: return "Error: No active workflow plan found for this session. Call create_plan first."
                ToolActivityHub.updateWorkflowRun(run)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "runId" to run.runId,
                        "status" to run.status,
                        "currentStepIndex" to run.currentStepIndex,
                        "currentStep" to (run.steps.getOrNull(run.currentStepIndex)?.title ?: "")
                    )
                )
            }

            "complete_plan", "complete", "finish" -> {
                val summary = (args["summary"] as? String)?.trim()
                    ?: (args["notes"] as? String)?.trim()
                    ?: "Workflow completed."
                val run = store.finishPlan(spaceId = spaceId, sessionId = sessionId, succeeded = true, summary = summary)
                    ?: return "Error: No workflow plan found to complete."
                ToolActivityHub.updateWorkflowRun(run)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "runId" to run.runId,
                        "status" to run.status,
                        "summary" to run.summary
                    )
                )
            }

            "fail_plan", "fail", "abort" -> {
                val reason = (args["reason"] as? String)?.trim()
                    ?: (args["summary"] as? String)?.trim()
                    ?: "Workflow could not be completed."
                val run = store.finishPlan(spaceId = spaceId, sessionId = sessionId, succeeded = false, summary = reason)
                    ?: return "Error: No workflow plan found."
                ToolActivityHub.updateWorkflowRun(run)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "runId" to run.runId,
                        "status" to run.status,
                        "summary" to run.summary
                    )
                )
            }

            "get_plan", "status", "get" -> {
                val run = store.getRun(spaceId = spaceId, sessionId = sessionId)
                    ?: return JsonUtil.toJsonString(mapOf("ok" to true, "hasActivePlan" to false))
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "hasActivePlan" to run.isActive(),
                        "runId" to run.runId,
                        "goal" to run.goal,
                        "status" to run.status,
                        "currentStepIndex" to run.currentStepIndex,
                        "steps" to run.steps.map {
                            mapOf("id" to it.id, "title" to it.title, "status" to it.status, "notes" to it.notes)
                        }
                    )
                )
            }

            else -> "Error: Unsupported workflow_plan action '$action'."
        }
    }
}
