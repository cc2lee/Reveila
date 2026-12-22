package com.reveila.aegin.diagnostics

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupportDiagnosticsTest {

    @Test
    fun sanitizerRedactsSecretsEmailsHomePathsAndSpokenTranscripts() {
        val raw = """
            12-22 12:44:33.105 I AeginVoice: Piped OS STT result='小米手机是如何下载软件的'
            12-22 12:44:33.200 I AeginVoice: OS STT candidates=[Hey Aegis, Hey Agents] -> chosen='Hey Aegis'
            12-22 12:44:33.300 I AeginVoice: Empty OS STT onResults — promoting partial: 'my private balance is 5000'
            12-22 12:44:34.000 D Auth: Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abc.def
            12-22 12:44:34.100 D Llm: api_key=sk-1234567890abcdef1234567890 model=deepseek-chat
            12-22 12:44:34.200 D Storage: opened C:\Users\CharlesLee\Documents\Reveila\vault.db
            12-22 12:44:34.300 D Storage: mac path /Users/alice/Documents/Reveila/data.json
            12-22 12:44:34.400 D Contact: user=charles@example.com support=support@reveila.com
        """.trimIndent()

        val scrubbed = SupportLogSanitizer.sanitize(raw)

        // Sensitive payloads must be redacted
        assertFalse(scrubbed.contains("小米手机"))
        assertFalse(scrubbed.contains("Hey Aegis"))
        assertFalse(scrubbed.contains("my private balance"))
        assertFalse(scrubbed.contains("eyJhbGci"))
        assertFalse(scrubbed.contains("sk-1234567890"))
        assertFalse(scrubbed.contains("CharlesLee"))
        assertFalse(scrubbed.contains("/Users/alice"))
        assertFalse(scrubbed.contains("charles@example.com"))

        // Diagnostic structure & official support email remain intact
        assertTrue(scrubbed.contains("Piped OS STT result='[REDACTED_TRANSCRIPT len=12]'"))
        assertTrue(scrubbed.contains("OS STT candidates=[REDACTED] -> chosen='[REDACTED_TRANSCRIPT len=9]'"))
        assertTrue(scrubbed.contains("Bearer [REDACTED_TOKEN]"))
        assertTrue(scrubbed.contains("[REDACTED_KEY]") || scrubbed.contains("api_key=[REDACTED]"))
        assertTrue(scrubbed.contains("[USER_HOME]"))
        assertTrue(scrubbed.contains("[REDACTED_EMAIL]"))
        assertTrue(scrubbed.contains("support@reveila.com"))
        assertTrue(scrubbed.contains("model=deepseek-chat"))
    }

    @Test
    fun sanitizerEnforcesMaxLinesAndMaxCharsLimitsKeepingNewestTail() {
        val raw = (1..50).joinToString("\n") { i -> "Line $i: diagnostic event payload #$i" }
        val tailLines = SupportLogSanitizer.sanitize(raw, maxLines = 10, maxChars = 10_000)
        assertFalse(tailLines.contains("Line 40:"))
        assertTrue(tailLines.contains("Line 41:"))
        assertTrue(tailLines.contains("Line 50:"))

        val cappedChars = SupportLogSanitizer.sanitize(raw, maxLines = 50, maxChars = 120)
        assertTrue(cappedChars.contains("truncated"))
        assertTrue(cappedChars.contains("Line 50:"))
    }

    @Test
    fun buildReportIncludesEnvironmentPrivacyNoticeAndSanitizedLogs() {
        val report = SupportDiagnosticsCollector.buildReport(buildVersion = "1.2.3-test")
        assertTrue(report.contains("Aegin Sanitized Diagnostic Report"))
        assertTrue(report.contains("1.2.3-test"))
        assertTrue(report.contains("No Knowledge Vault files"))
    }
}
