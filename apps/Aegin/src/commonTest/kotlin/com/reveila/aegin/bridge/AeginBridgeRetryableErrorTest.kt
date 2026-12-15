package com.reveila.aegin.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AeginBridgeRetryableErrorTest {

    @Test
    fun `parseAgentReplyWithAttachment parses retryable timeout payload`() {
        val raw = """
            {
              "answer": "Request timed out after 60s while waiting for the AI model. Please check your Internet or Reveila Cluster connectivity and retry.",
              "status": "FAILED",
              "errorCode": "AI_LOOP_TIMEOUT",
              "retryable": true,
              "sessionId": "space-urgent-tasks"
            }
        """.trimIndent()

        val parsed = AeginBridge.parseAgentReplyWithAttachment(raw)
        assertTrue(parsed.retryable)
        assertEquals("AI_LOOP_TIMEOUT", parsed.errorCode)
        assertEquals("space-urgent-tasks", parsed.sessionId)
        assertTrue(parsed.text.contains("check your Internet", ignoreCase = true))
    }

    @Test
    fun `parseAgentReplyWithAttachment marks normal completed replies as non-retryable`() {
        val raw = """
            {
              "answer": "Found 2 urgent tasks in your docs folder.",
              "status": "COMPLETED",
              "sessionId": "space-urgent-tasks"
            }
        """.trimIndent()

        val parsed = AeginBridge.parseAgentReplyWithAttachment(raw)
        assertFalse(parsed.retryable)
        assertEquals("Found 2 urgent tasks in your docs folder.", parsed.text)
    }

    @Test
    fun `looksLikeConnectivityError detects DNS and timeout failures`() {
        assertTrue(AeginBridge.looksLikeConnectivityError("java.net.UnknownHostException: api.deepseek.com"))
        assertTrue(AeginBridge.looksLikeConnectivityError("Request timed out after 60s"))
        assertFalse(AeginBridge.looksLikeConnectivityError("Here is the summary of your documents."))
    }

    @Test
    fun `parseAgentReplyWithAttachment unwraps malformed protocol envelope with unescaped internal quotes`() {
        // Exact failure mode: LLM outputs unescaped quotes ("school assembly headlines") inside "result"
        val malformed = """{"status":"COMPLETED","reasoning":"The search returned Google News RSS results.","result":"Here's a quick scan of headlines:\n\n**US**\n- Crash in north Denver\n\n**Caveat:** This feed skewed toward "school assembly headlines" and local roundups.","confidence-score":0.72}"""

        val parsed = AeginBridge.parseAgentReplyWithAttachment(malformed)
        assertFalse(parsed.text.startsWith("{"), "Raw JSON envelope must never escape to user")
        assertFalse(parsed.text.contains("\"confidence-score\""), "Protocol metadata must be stripped")
        assertTrue(parsed.text.contains("Here's a quick scan of headlines:"))
        assertTrue(parsed.text.contains("\"school assembly headlines\""))
        assertTrue(parsed.text.contains("\n\n**US**\n- Crash in north Denver"))
    }
}
