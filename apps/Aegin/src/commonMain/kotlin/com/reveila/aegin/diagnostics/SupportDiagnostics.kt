package com.reveila.aegin.diagnostics

/**
 * Privacy-first diagnostic log sanitizer and report builder for Aegin Support.
 *
 * Strips secrets, API tokens, personal emails, OS user home names, and spoken user transcripts
 * while preserving timestamps, audio/voice state transitions, locale tags, and error traces.
 */
object SupportLogSanitizer {
    private val secretTokenRegex = Regex(
        """\b(?:sk-[A-Za-z0-9_-]{12,}|gsk_[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}|xai-[A-Za-z0-9_-]{12,}|ghp_[A-Za-z0-9]{12,}|rvl1_[A-Za-z0-9._-]{12,})\b"""
    )
    private val bearerRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._\-]{10,}""")
    private val keyValueSecretRegex = Regex(
        """(?i)\b(api[_-]?key|secret|password|passwd|access[_-]?token|refresh[_-]?token|authorization)\s*([:=])\s*["']?(?!Bearer\b|\[REDACTED)[^\s"',;\}]{6,}["']?"""
    )
    private val emailRegex = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    private val windowsUserHomeRegex = Regex("""(?i)[A-Z]:\\Users\\[^\\/\s]+""")
    private val unixUserHomeRegex = Regex("""/(?:Users|home)/[^/\s]+""")
    private val pipedSttResultRegex = Regex("""(Piped OS STT result=)'([^']*)'""")
    private val osSttCandidatesRegex = Regex("""(OS STT candidates=)\[[^\]]*\]\s*->\s*chosen='([^']*)'""")
    private val promotingPartialRegex = Regex("""(promoting partial:\s*)'([^']*)'""")

    fun sanitizeLine(line: String): String {
        var out = line
        out = out.replace(secretTokenRegex, "[REDACTED_KEY]")
        out = out.replace(bearerRegex, "Bearer [REDACTED_TOKEN]")
        out = out.replace(keyValueSecretRegex) { m -> "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]" }
        out = out.replace(emailRegex) { m ->
            if (m.value.equals("support@reveila.com", ignoreCase = true)) m.value else "[REDACTED_EMAIL]"
        }
        out = out.replace(windowsUserHomeRegex, "[USER_HOME]")
        out = out.replace(unixUserHomeRegex, "[USER_HOME]")
        out = out.replace(pipedSttResultRegex) { m ->
            val len = m.groupValues[2].length
            "${m.groupValues[1]}'[REDACTED_TRANSCRIPT len=$len]'"
        }
        out = out.replace(osSttCandidatesRegex) { m ->
            val len = m.groupValues[2].length
            "${m.groupValues[1]}[REDACTED] -> chosen='[REDACTED_TRANSCRIPT len=$len]'"
        }
        out = out.replace(promotingPartialRegex) { m ->
            val len = m.groupValues[2].length
            "${m.groupValues[1]}'[REDACTED_TRANSCRIPT len=$len]'"
        }
        return out
    }

    fun sanitize(raw: String, maxLines: Int = 800, maxChars: Int = 150_000): String {
        if (raw.isBlank()) return ""
        val lines = raw.lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotEmpty() }
            .toList()
        val tail = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
        val scrubbed = tail.map(::sanitizeLine)
        val joined = scrubbed.joinToString("\n")
        if (joined.length <= maxChars) return joined
        val sliced = joined.takeLast(maxChars)
        val newlineIdx = sliced.indexOf('\n')
        val cleanTail = if (newlineIdx in 0 until (sliced.length - 1)) sliced.substring(newlineIdx + 1) else sliced
        return "... [earlier log lines truncated to fit size limit] ...\n$cleanTail"
    }
}

object SupportDiagnosticsCollector {
    const val SUPPORT_EMAIL = "support@reveila.com"

    fun buildReport(
        buildVersion: String,
        maxLines: Int = 800,
        maxChars: Int = 150_000
    ): String {
        val summary = PlatformSupportDiagnostics.collectDeviceSummary(buildVersion)
        val rawLogs = PlatformSupportDiagnostics.collectRecentAppLogs(maxLines)
        val sanitizedLogs = SupportLogSanitizer.sanitize(rawLogs, maxLines = maxLines, maxChars = maxChars)

        return buildString {
            appendLine("=== Aegin Sanitized Diagnostic Report ===")
            appendLine("Privacy: No Knowledge Vault files, AI Memory contents, chat messages, or API keys are included.")
            appendLine()
            appendLine("--- Environment ---")
            summary.forEach { (k, v) ->
                appendLine("$k: ${SupportLogSanitizer.sanitizeLine(v)}")
            }
            appendLine()
            appendLine("--- Recent App Logs (Sanitized) ---")
            if (sanitizedLogs.isBlank()) {
                appendLine("(No recent runtime log entries captured yet.)")
            } else {
                appendLine(sanitizedLogs)
            }
        }
    }

    fun buildTicketDiagnostics(buildVersion: String): Pair<Map<String, String>, String> {
        val summary = PlatformSupportDiagnostics.collectDeviceSummary(buildVersion)
            .mapValues { (_, v) -> SupportLogSanitizer.sanitizeLine(v) }
        val rawLogs = PlatformSupportDiagnostics.collectRecentAppLogs(maxLines = 300)
        val scrubbedLogs = SupportLogSanitizer.sanitize(rawLogs, maxLines = 300, maxChars = 36_000)
        return summary to scrubbedLogs
    }
}

expect object PlatformSupportDiagnostics {
    fun collectDeviceSummary(buildVersion: String): Map<String, String>
    fun collectRecentAppLogs(maxLines: Int = 800): String
    fun composeSupportEmailWithLogs(
        toEmail: String,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String = "aegin-diagnostics.txt"
    ): Pair<Boolean, String>
}
