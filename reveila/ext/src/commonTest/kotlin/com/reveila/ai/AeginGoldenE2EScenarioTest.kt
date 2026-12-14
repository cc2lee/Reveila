package com.reveila.ai

import com.reveila.crypto.Cryptographer
import com.reveila.safety.GovernancePolicy
import com.reveila.system.Constants
import com.reveila.system.Context
import com.reveila.system.PlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Proxy
import com.reveila.system.logging.PlatformLogger
import com.reveila.tools.browser.HtmlParser
import com.reveila.tools.browser.TakeoverReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tier 1 — Deterministic Golden E2E Scenario Suite for Aegin / Reveila.
 *
 * Captures high-impact regressions discovered in real-life testing (protocol JSON leaks,
 * legacy config upgrades, browser Request Blocked detection, governance approval levels,
 * and multi-turn chat history preservation under heavy tool usage) with zero API cost.
 */
class AeginGoldenE2EScenarioTest {

    @Test
    fun testProtocolEnvelopeStrippingPreservesCleanProseAndRemovesJsonLeak() {
        val fabric = AgenticFabric()

        // Case 1: DeepSeek returns clean prose followed by a duplicate fenced JSON envelope
        val mixedReply = """
            Earth has **1 moon** — the Moon (Luna).

            - It's the fifth-largest moon in the solar system.
            - It's unusually large relative to Earth (~1/4 of Earth's diameter).

            ```json
            {
              "status": "COMPLETED",
              "reasoning": "Simple factual astronomy question answered directly from general knowledge.",
              "result": "Earth has 1 moon — the Moon (Luna).",
              "confidence-score": 0.99
            }
            ```
        """.trimIndent()

        val cleanedMixed = fabric.stripInternalProtocolEnvelopes(mixedReply)
        assertTrue(cleanedMixed.contains("Earth has **1 moon**"), "Clean prose must be preserved")
        assertFalse(cleanedMixed.contains("\"confidence-score\""), "Internal confidence-score JSON must be stripped")
        assertFalse(cleanedMixed.contains("\"reasoning\""), "Internal reasoning JSON must be stripped")

        // Case 2: Pure fenced protocol JSON envelope with result field
        val pureJsonReply = """
            ```json
            {
              "status": "COMPLETED",
              "reasoning": "The user's message is unintelligible keyboard input.",
              "result": "That looks like keyboard mash — try sending it again as text or an image.",
              "confidence-score": 0.9
            }
            ```
        """.trimIndent()

        val cleanedPure = fabric.stripInternalProtocolEnvelopes(pureJsonReply)
        assertTrue(
            cleanedPure.contains("That looks like keyboard mash"),
            "Result payload should be extracted cleanly, got: $cleanedPure"
        )
        assertFalse(cleanedPure.contains("\"status\""), "Raw status key must not leak to UI")
        assertFalse(cleanedPure.contains("\"confidence-score\""), "Raw confidence-score key must not leak to UI")
    }

    @Test
    fun testLegacyPinnedToolsConfigAutoMergesCoreGenericTools() {
        val props = Properties()
        // Simulate an upgraded device with lazy discovery enabled and an old reveila.properties missing new generic tools
        props.setProperty(Constants.AI_TOOLS_LAZY_DISCOVERY_ENABLED, "true")
        props.setProperty(Constants.AI_TOOLS_CORE_PINNED, "virtual_browser, knowledge_vault, get_tools_for")
        val fabric = AgenticFabric().apply {
            context = object : Context {
                override fun getLogger(): PlatformLogger? = null
                override fun getProxy(name: String): Proxy = throw IllegalArgumentException("Unused proxy: $name")
                override val properties: Properties = props
                override val platformAdapter: PlatformAdapter? = null
                override val cryptographer: Cryptographer? = null
            }
        }

        val allTools = listOf(
            "virtual_browser",
            "knowledge_vault",
            "get_tools_for",
            "parallel_tasks",
            "http_client",
            "data_analyzer",
            "tool_connector",
            "multimodal_specialist",
            "some_rare_unpinned_tool",
            "extra_tool_1",
            "extra_tool_2",
            "extra_tool_3",
            "extra_tool_4"
        ).map { toolName ->
            LlmTool().apply {
                name = toolName
                description = "Tool $toolName"
                parameterSchema = emptyMap()
            }
        }

        val session = AgentSession("test-upgrade-session", null, 20, "main-space", "Assistant")
        val filtered = fabric.applyTwoTierToolFiltering(allTools, session).mapNotNull { it.name }.toSet()

        for (required in listOf(
            "virtual_browser",
            "knowledge_vault",
            "get_tools_for",
            "parallel_tasks",
            "http_client",
            "data_analyzer",
            "tool_connector",
            "multimodal_specialist"
        )) {
            assertTrue(
                required in filtered,
                "Core tool '$required' must remain pinned after upgrading legacy config, got: $filtered"
            )
        }
        assertFalse("some_rare_unpinned_tool" in filtered, "Non-core tool should stay gated behind get_tools_for")
    }

    @Test
    fun testBrowserRequestBlockedAndAccessDeniedTriggerTakeover() {
        val blockedHtml = """
            <html><head><title>Request Blocked</title></head>
            <body><h1>Request Blocked</h1><p>Your request was blocked by security rules.</p></body></html>
        """.trimIndent()

        val blockedPage = HtmlParser.parse(
            url = "https://www.indeed.com/jobs?q=Enterprise+AI+Architect",
            statusCode = 403,
            rawHtml = blockedHtml,
            headers = emptyMap()
        )
        assertTrue(blockedPage.isSecurityChallenge, "Short 'Request Blocked' 403 page must trigger human takeover")
        assertEquals(TakeoverReason.CAPTCHA_DETECTED, blockedPage.detectedChallengeType)

        val accessDeniedHtml = """
            <html><head><title>Access Denied</title></head>
            <body><p>Access Denied. You don't have permission to access this server.</p></body></html>
        """.trimIndent()
        val deniedPage = HtmlParser.parse(
            url = "https://example.com/protected",
            statusCode = 200,
            rawHtml = accessDeniedHtml,
            headers = emptyMap()
        )
        assertTrue(deniedPage.isSecurityChallenge, "Short 'Access Denied' interstitial must trigger human takeover")

        val normalHtml = """
            <html><head><title>Enterprise AI Architect Jobs</title></head>
            <body>
              <h1>5 Open Enterprise AI Architect Roles</h1>
              <p>Senior Enterprise AI Architect at Acme Corp — Remote, leading multi-agent platform architecture.</p>
              <p>Principal AI Architect at Globex — Hybrid, designing sovereign LLM pipelines and enterprise RAG systems.</p>
            </body></html>
        """.trimIndent()
        val normalPage = HtmlParser.parse(
            url = "https://example.com/jobs",
            statusCode = 200,
            rawHtml = normalHtml,
            headers = emptyMap()
        )
        assertFalse(normalPage.isSecurityChallenge, "Normal content page must NOT falsely trigger human takeover")
    }

    @Test
    fun testGovernanceApprovalLevelNormalizationAndDefaults() {
        assertEquals(
            GovernancePolicy.TOOL_APPROVAL_STRICT,
            GovernancePolicy.normalizeToolApprovalLevel("strict")
        )
        assertEquals(
            GovernancePolicy.TOOL_APPROVAL_BALANCED,
            GovernancePolicy.normalizeToolApprovalLevel("balanced")
        )
        assertEquals(
            GovernancePolicy.TOOL_APPROVAL_HIGH_RISK_ONLY,
            GovernancePolicy.normalizeToolApprovalLevel("high_risk_only")
        )
        assertEquals(
            GovernancePolicy.TOOL_APPROVAL_AUTONOMOUS,
            GovernancePolicy.normalizeToolApprovalLevel("autonomous")
        )
        assertEquals(
            GovernancePolicy.TOOL_APPROVAL_STRICT,
            GovernancePolicy.normalizeToolApprovalLevel("unknown_garbage_value")
        )
    }

    @Test
    fun testAgentSessionChatMemoryCapacityDoesNotSilentlyEvictDuringToolCalls() {
        // Even when constructed with a small cost-mode window (10), chatMemory must hold
        // enough messages so multi-step tool executions do not silently evict earlier chat turns.
        val session = AgentSession("cost-mode-session", null, windowSize = 10, spaceId = "main-space", spaceName = "Assistant")
        for (turn in 1..6) {
            session.addMessage(LlmRole.USER, "Question $turn", timestamp = turn * 1000L)
            session.addMessage(LlmRole.TOOL, "{\"status\":\"TOOL CALL\"}", timestamp = turn * 1000L + 10)
            session.addMessage(LlmRole.TOOL, "Tool result $turn", timestamp = turn * 1000L + 20)
            session.addMessage(LlmRole.ASSISTANT, "Answer $turn", timestamp = turn * 1000L + 30)
        }
        val visibleUsers = session.messagesForSpace("main-space").filter { it.role == LlmRole.USER }
        val visibleAssistants = session.messagesForSpace("main-space").filter { it.role == LlmRole.ASSISTANT }
        assertEquals(6, visibleUsers.size, "All 6 user messages must remain intact")
        assertEquals(6, visibleAssistants.size, "All 6 assistant messages must remain intact")
        assertEquals("Question 1", visibleUsers.first().content)
        assertEquals("Answer 6", visibleAssistants.last().content)
    }
}
