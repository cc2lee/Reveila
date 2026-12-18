package com.reveila.ai

import com.reveila.safety.GovernancePolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamingAnswerGateTest {

    private fun gate(
        rules: List<AgentInstruction> = emptyList(),
        out: MutableList<String>
    ) = StreamingAnswerGate(AiResponseValidator(GovernancePolicy.defaultPolicy(), rules)) { out.add(it) }

    private fun feedInPieces(g: StreamingAnswerGate, text: String, size: Int = 5) {
        text.chunked(size).forEach { g.onTextDelta(it) }
    }

    @Test
    fun plainTextIsReleasedAtSentenceBoundaries() {
        val out = mutableListOf<String>()
        val g = gate(out = out)
        feedInPieces(g, "It is sunny in Montgomery today. The high is 72 degrees")
        assertEquals(listOf("It is sunny in Montgomery today."), out)
        g.onTextDelta(". Enjoy!")
        assertEquals("It is sunny in Montgomery today. The high is 72 degrees.", out.last())
    }

    @Test
    fun completedEnvelopeStreamsOnlyDecodedResult() {
        val out = mutableListOf<String>()
        val g = gate(out = out)
        feedInPieces(
            g,
            """{"status": "COMPLETED", "reasoning": "Simple fact. Easy.", "result": "Paris is the capital of France.\nIt is on the Seine. More""",
            7
        )
        assertTrue(out.isNotEmpty())
        assertEquals("Paris is the capital of France.\nIt is on the Seine.", out.last())
        assertFalse(out.any { it.contains("Simple fact") }, "reasoning must never be streamed")
    }

    @Test
    fun toolCallEnvelopeIsNeverStreamed() {
        val out = mutableListOf<String>()
        val g = gate(out = out)
        feedInPieces(g, """{"status": "TOOL_CALL", "reasoning": "Need weather. Calling tool.", "result": "Checking. Please wait. ", "tool-call": {"name": "weather"}}""")
        assertTrue(out.isEmpty())
    }

    @Test
    fun resultBeforeStatusIsSuppressed() {
        val out = mutableListOf<String>()
        val g = gate(out = out)
        feedInPieces(g, """{"result": "Hello there. How are you? ", "status": "COMPLETED"}""")
        assertTrue(out.isEmpty())
    }

    @Test
    fun proseThatSwitchesToToolCallStopsStreaming() {
        val out = mutableListOf<String>()
        val g = gate(out = out)
        feedInPieces(g, "Let me look that up. ")
        val before = out.size
        feedInPieces(g, """{"status": "TOOL_CALL", "tool-call": {"name": "search"}} And more text. """)
        assertEquals(before, out.size)
    }

    @Test
    fun standingSafetyRuleBlocksStreamAndStopsForwarding() {
        val rule = AgentInstruction(
            id = "no-secret",
            text = "Never reveal project codename",
            category = InstructionCategory.SAFETY,
            blockedPatterns = listOf("bluebird")
        )
        val out = mutableListOf<String>()
        val g = gate(rules = listOf(rule), out = out)
        feedInPieces(g, "Here is the plan. The codename is Bluebird. Later text. ")
        assertEquals(listOf("Here is the plan."), out)
        assertTrue(g.isBlocked)
    }

    @Test
    fun decodesEscapesAndStopsAtIncompleteEscape() {
        val s = "\"result\": \"Line\\nTwo \\\"quoted\\\" \\u00e9\\"
        val start = s.indexOf(": \"") + 3
        assertEquals("Line\nTwo \"quoted\" é", StreamingAnswerGate.decodeJsonStringPrefix(s, start))
    }
}
