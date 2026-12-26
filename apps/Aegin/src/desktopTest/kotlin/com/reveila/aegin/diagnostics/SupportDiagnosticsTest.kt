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
    fun sanitizerRedactsEveryTranscriptShapeInTheVoiceLogs() {
        val raw = """
            12-22 12:44:33.500 W AeginVoice: Piped OS STT onError=7 partial='what is my bank balance'
            12-22 12:44:33.600 D AeginVoice: OS-STT barge-in partial='hey aegis stop'
            12-22 12:44:33.700 I AeginVoice: OS-STT barge-in 'Reveila_Listen' suppressed (Aegis's own name being spoken, text='reveila listen now')
            12-22 12:44:33.800 I AeginVoice: Promoting rescued OS STT partial transcript to final: 'my private notes'
            12-22 12:44:33.900 I AeginVoice: Filtered Whisper non-speech artifact: '(applause)'
            12-22 12:44:34.000 W AeginVoice: OS STT onError code=7 autoStop=true rescuedPartial='resume the timer'
        """.trimIndent()

        val scrubbed = SupportLogSanitizer.sanitize(raw)

        assertFalse(scrubbed.contains("bank balance"))
        assertFalse(scrubbed.contains("hey aegis stop"))
        assertFalse(scrubbed.contains("reveila listen now"))
        assertFalse(scrubbed.contains("my private notes"))
        assertFalse(scrubbed.contains("applause"))
        assertFalse(scrubbed.contains("resume the timer"))
        // Only the length markers remain, so support can still see "a 23-char partial arrived".
        assertTrue(scrubbed.contains("partial='[REDACTED_TRANSCRIPT len=23]'"))
        assertTrue(scrubbed.contains("partial='[REDACTED_TRANSCRIPT len=14]'"))
        assertTrue(scrubbed.contains("text='[REDACTED_TRANSCRIPT len=18]'"))
        // Diagnostic scaffolding around the redacted payload survives.
        assertTrue(scrubbed.contains("Piped OS STT onError=7"))
        assertTrue(scrubbed.contains("OS-STT barge-in 'Reveila_Listen' suppressed"))
        assertTrue(scrubbed.contains("autoStop=true"))
    }

    @Test
    fun sanitizerRedactsAdditionalCredentialAndPersonalDataShapes() {
        val raw = """
            12-22 12:44:35.000 D Net: GET https://api.example.com/v1/chat?token=abc123secret&model=fast
            12-22 12:44:35.100 D Auth: id_token=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c
            12-22 12:44:35.200 D Cloud: using AKIAIOSFODNN7EXAMPLE for uploads
            12-22 12:44:35.300 D Http: Cookie: sessionid=a1b2c3d4e5f6; theme=dark
            12-22 12:44:35.400 D Vault: card holder ssn 123-45-6789 matched
            12-22 12:44:35.500 D Files: reading ~/Documents/Reveila/notes.md
        """.trimIndent()

        val scrubbed = SupportLogSanitizer.sanitize(raw)

        assertFalse(scrubbed.contains("abc123secret"))
        assertFalse(scrubbed.contains("SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"))
        assertFalse(scrubbed.contains("AKIAIOSFODNN7EXAMPLE"))
        assertFalse(scrubbed.contains("a1b2c3d4e5f6"))
        assertFalse(scrubbed.contains("123-45-6789"))
        assertFalse(scrubbed.contains("Documents/Reveila/notes.md"))
        assertTrue(scrubbed.contains("?token=[REDACTED]"))
        assertTrue(scrubbed.contains("[REDACTED_JWT]"))
        assertTrue(scrubbed.contains("[REDACTED_KEY]"))
        assertTrue(scrubbed.contains("[REDACTED_NUMBER]"))
        assertTrue(scrubbed.contains("[USER_HOME]"))
        // Unrelated request parameters and diagnostics stay readable.
        assertTrue(scrubbed.contains("model=fast"))
        assertTrue(scrubbed.contains("theme=dark"))
    }

    @Test
    fun sanitizerKeepsVoiceDetectionDiagnosticsIntact() {
        // The lines the voice engine emits for support must survive sanitization verbatim.
        val diagnostic = "12-22 12:44:36.000 I AeginVoiceLog: AeginVoice: Continuous mic level avg=0.0416 " +
            "peak=0.0850 cleanAvg=0.0091 floor=0.0152 gate=0.0274 vadFrames=75 sileroSpeech=7 " +
            "gateBlocked=3(0.0198) inUtterance=false state=FOLLOW_UP_WAIT source=9"
        val onset = "12-22 12:44:36.100 I AeginVoiceLog: AeginVoice: speech onset: state=FOLLOW_UP_WAIT " +
            "cleanRms=0.0912 rawRms=0.1400 floor=0.0152 gate=0.0274 vad=neural(speech=true) gateBlockedFrames=3"
        val ended = "12-22 12:44:38.200 I AeginVoiceLog: AeginVoice: utterance capture ended: reason=speechEnd " +
            "durMs=2140 wakeConfirmed=true discard=false wakeOnlyPause=false samples=34240 floor=0.0152"
        val wake = "12-22 12:44:31.000 I AeginVoiceLog: AeginVoice: Standby command detected: keyword=Reveila_Listen"

        assertEquals(diagnostic, SupportLogSanitizer.sanitizeLine(diagnostic))
        assertEquals(onset, SupportLogSanitizer.sanitizeLine(onset))
        assertEquals(ended, SupportLogSanitizer.sanitizeLine(ended))
        assertEquals(wake, SupportLogSanitizer.sanitizeLine(wake))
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
    fun buildReportIncludesVoiceSessionAndTargetedSections() {
        val report = SupportDiagnosticsCollector.buildReport(buildVersion = "9.9.9-test")
        assertTrue(report.contains("--- Environment ---"))
        assertTrue(report.contains("--- Voice Session Diagnostics (Sanitized) ---"))
        assertTrue(report.contains("--- Targeted App Logs (Sanitized) ---"))
        assertTrue(report.contains("Spoken transcripts"))
    }

    @Test
    fun selectorPrioritizesVoiceAndErrorLinesOverChattyNoise() {
        val raw = buildString {
            for (i in 1..120) {
                appendLine("12-22 12:44:${"%02d".format(i % 60)}.000  1000  1001 D Compose: recomposition frame=$i noise")
                if (i % 20 == 0) {
                    appendLine("12-22 12:44:${"%02d".format(i % 60)}.100  1000  1002 I AeginVoice: Continuous mic level avg=0.0416 state=FOLLOW_UP_WAIT #$i")
                }
                if (i == 77) {
                    appendLine("12-22 12:44:17.000  1000  1003 E AndroidRuntime: FATAL EXCEPTION: main boom")
                }
            }
        }

        val selected = SupportLogSelector.selectTargeted(raw, maxLines = 30)
        val lines = selected.lines()

        assertEquals(6, lines.count { it.contains(" AeginVoice:") }, "every voice line must survive the budget")
        assertTrue(selected.contains("FATAL EXCEPTION"), "errors must survive the budget")
        assertTrue(selected.contains("log lines omitted"), "omissions must be visible")
        assertEquals(30, lines.count { !it.contains("log lines omitted") }, "budget is filled with newest context")
        val voiceIdx = lines.mapIndexedNotNull { idx, l -> if (l.contains(" AeginVoice:")) idx else null }
        assertEquals(voiceIdx.sorted(), voiceIdx, "chronological order must be preserved")

        // Under budget the stream is returned untouched.
        val small = "line A\nline B"
        assertEquals(small, SupportLogSelector.selectTargeted(small, maxLines = 30))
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
