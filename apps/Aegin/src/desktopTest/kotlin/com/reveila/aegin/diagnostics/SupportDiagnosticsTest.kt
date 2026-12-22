package com.reveila.aegin.diagnostics

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun supportDeliveryWaterfallFollowsApiThenSmtpThenOsEmailOrder() = runBlocking {
        // 1. Ticketing API succeeds -> stops immediately without calling SMTP or OS email
        val order1 = mutableListOf<String>()
        val r1 = SupportDeliveryWaterfall.deliver(
            tryTicketingApi = { order1.add("api"); true to "Ticket #42 created." },
            tryConfiguredSmtp = { order1.add("smtp"); true to "Sent via SMTP" },
            tryOsEmailClient = { order1.add("os"); true to "Opened mail app" }
        )
        assertTrue(r1.ok)
        assertEquals(SupportDeliveryChannel.TICKETING_API, r1.channel)
        assertEquals(listOf("api"), order1)

        // 2. Ticketing API unreachable -> falls back to internal SMTP
        val order2 = mutableListOf<String>()
        val r2 = SupportDeliveryWaterfall.deliver(
            tryTicketingApi = { order2.add("api"); false to "404" },
            tryConfiguredSmtp = { order2.add("smtp"); true to "Sent via SMTP" },
            tryOsEmailClient = { order2.add("os"); true to "Opened mail app" }
        )
        assertTrue(r2.ok)
        assertEquals(SupportDeliveryChannel.INTERNAL_SMTP, r2.channel)
        assertEquals(listOf("api", "smtp"), order2)

        // 3. Both API & SMTP unavailable -> falls back to OS email client
        val order3 = mutableListOf<String>()
        val r3 = SupportDeliveryWaterfall.deliver(
            tryTicketingApi = { order3.add("api"); false to "timeout" },
            tryConfiguredSmtp = { order3.add("smtp"); false to "not configured" },
            tryOsEmailClient = { order3.add("os"); true to "Opened Gmail with logs attached." }
        )
        assertTrue(r3.ok)
        assertEquals(SupportDeliveryChannel.OS_EMAIL_CLIENT, r3.channel)
        assertEquals(listOf("api", "smtp", "os"), order3)
    }
}
