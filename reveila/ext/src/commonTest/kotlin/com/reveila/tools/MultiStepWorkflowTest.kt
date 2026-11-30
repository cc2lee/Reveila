package com.reveila.tools

import com.reveila.ai.AgentSession
import com.reveila.ai.ReveilaToolCoordinator
import com.reveila.error.SecurityException
import com.reveila.safety.SecretManager
import com.reveila.service.PlatformHttpResponse
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.tools.workflow.WorkflowRun
import com.reveila.tools.workflow.WorkflowStep
import com.reveila.util.json.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MultiStepWorkflowTest {

    private val fs = PlatformFileSystem()

    private fun freshDir(prefix: String): String {
        val dir = "./build/tmp/reveila-$prefix-${PlatformSystem.currentTimeMillis()}"
        if (fs.exists(dir)) fs.delete(dir, recursive = true)
        fs.createDirectories(dir)
        return dir
    }

    @Test
    fun endToEndJobApplicationWorkflowTracksStepsPromptsUserAndReusesSavedProfile() {
        val dir = freshDir("job-workflow")
        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { null },
            downloadManagerProvider = { null }
        )

        // Stub weather.com career portal login + confirmation page
        coordinator.virtualBrowser.httpRequestOverride = { url, method, _, _, _ ->
            val html = if (method == "POST") {
                """<html><head><title>Application Confirmed</title></head><body><h1>Thank you! Your application has been submitted.</h1></body></html>"""
            } else {
                """<html><head><title>Weather.com Careers Sign In</title></head><body><form id="loginForm" action="/apply"><input type="email" name="email"/><input type="password" name="password"/><button type="submit">Sign In</button></form></body></html>"""
            }
            PlatformHttpResponse(statusCode = 200, headers = emptyMap(), body = html)
        }

        val session = AgentSession("sess-job-1", "trace-job-1", spaceId = "careers-space")

        // Step 1: Agent creates a 5-step workflow plan
        val createJson = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "workflow_plan",
                "arguments" to mapOf(
                    "action" to "create_plan",
                    "goal" to "Apply for Senior Engineer on weather.com",
                    "steps" to listOf(
                        "Open job posting",
                        "Sign into weather.com",
                        "Fill form from resume & profile",
                        "Prompt user for missing fields",
                        "Submit and verify confirmation"
                    )
                )
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null,
            requireInteractiveAuth = true
        )
        assertTrue(JsonUtil.parseJsonStringToMap(createJson)["ok"] == true)
        val snap1 = ToolActivityHub.getSnapshot().workflow
        assertTrue(snap1.isVisible)
        assertEquals(5, snap1.steps.size)
        assertEquals(WorkflowStep.STATUS_IN_PROGRESS, snap1.steps[0].status)

        // Step 2: Agent saves facts parsed from resume; forbidden secret keys must be ignored
        coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "user_profile",
                "arguments" to mapOf(
                    "action" to "save_fields",
                    "fields" to mapOf(
                        "full_name" to "Alice Rivera",
                        "email" to "alice@example.com",
                        "password" to "MUST_NOT_SAVE_IN_PROFILE"
                    )
                )
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null,
            requireInteractiveAuth = true
        )
        assertEquals("Alice Rivera", coordinator.userProfileStore.getField("full_name", userId = "alice"))
        assertNull(coordinator.userProfileStore.getField("password", userId = "alice"))

        // Step 3: Agent prompts user for missing 'work_authorization' -> pauses with USER_INPUT card
        var inputRequestId = ""
        try {
            coordinator.authorizeAndExecute(
                toolCallObj = mapOf(
                    "name" to "user_profile",
                    "arguments" to mapOf(
                        "action" to "ask_user",
                        "fieldKey" to "work_authorization",
                        "question" to "Are you legally authorized to work in the United States?"
                    )
                ),
                session = session,
                actorId = "alice",
                preferredProviderName = null,
                requireInteractiveAuth = true
            )
        } catch (sec: SecurityException) {
            val msg = sec.message.orEmpty()
            assertTrue(msg.startsWith("APPROVAL_REQUIRED|"))
            inputRequestId = msg.split("|")[1]
        }
        assertTrue(inputRequestId.isNotBlank())
        val pendingInput = ToolActivityHub.getSnapshot().pendingAuthorization
        assertNotNull(pendingInput)
        assertEquals("USER_INPUT", pendingInput.credentialType)
        assertEquals("work_authorization", pendingInput.credentialKey)
        assertEquals(WorkflowRun.STATUS_WAITING_FOR_USER, ToolActivityHub.getSnapshot().workflow.status)

        // User submits answer -> saved to UserProfileStore and workflow resumes
        val inputResolution = coordinator.resolvePendingAuthorization(
            requestId = inputRequestId,
            decision = "APPROVE_ONCE",
            approverId = "alice",
            secretKey = "work_authorization",
            secretValue = "Authorized (US Citizen)"
        )
        assertTrue(inputResolution.approved)
        assertEquals("Authorized (US Citizen)", coordinator.userProfileStore.getField("work_authorization", userId = "alice"))
        assertEquals(WorkflowRun.STATUS_RUNNING, ToolActivityHub.getSnapshot().workflow.status)

        // Step 4: Asking for 'work_authorization' again in a later application reuses saved profile without pausing!
        val reusedJson = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "user_profile",
                "arguments" to mapOf(
                    "action" to "ask_user",
                    "fieldKey" to "work_authorization",
                    "question" to "Are you legally authorized to work in the United States?"
                )
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null,
            requireInteractiveAuth = true
        )
        val reusedMap = JsonUtil.parseJsonStringToMap(reusedJson)
        assertEquals("Authorized (US Citizen)", reusedMap["value"])
        assertEquals("saved_profile", reusedMap["source"])

        // Step 5: Complete plan after verifying confirmation
        val completeJson = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "workflow_plan",
                "arguments" to mapOf(
                    "action" to "complete_plan",
                    "summary" to "Application submitted on weather.com and confirmation verified."
                )
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null,
            requireInteractiveAuth = true
        )
        assertTrue(JsonUtil.parseJsonStringToMap(completeJson)["ok"] == true)
        val finalSnap = ToolActivityHub.getSnapshot().workflow
        assertEquals(WorkflowRun.STATUS_COMPLETED, finalSnap.status)
        assertFalse(finalSnap.summary.isBlank())
    }

    @Test
    fun canonicalJsonExtractorUnwrapsDoubleBracesAndSplitsConcatenatedBlocks() {
        val fabric = com.reveila.ai.AgenticFabric()
        val doubleBraced = """{{ "status": "TOOL CALL", "reasoning": "open", "tool-call": {"name": "virtual_browser"} }}"""
        val unwrapped = fabric.extractCanonicalAgentJsonObject(doubleBraced)
        val parsed1 = JsonUtil.parseJsonStringToMap(unwrapped)
        assertEquals("TOOL CALL", parsed1["status"])

        val twoBlocks = """
            {"status": "TOOL_CALL", "reasoning": "step 1", "tool-call": {"name": "virtual_browser", "arguments": {"action": "snapshot"}}}

            {"status": "COMPLETED", "reasoning": "premature", "result": "ignored"}
        """.trimIndent()
        val firstOnly = fabric.extractCanonicalAgentJsonObject(twoBlocks)
        val parsed2 = JsonUtil.parseJsonStringToMap(firstOnly)
        assertEquals("TOOL_CALL", parsed2["status"])
        assertEquals("step 1", parsed2["reasoning"])
    }
}
