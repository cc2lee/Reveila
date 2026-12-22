package com.reveila.aegin.diagnostics

import com.reveila.aegin.marketplace.AeginMarketplaceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SupportDeliveryChannel {
    TICKETING_API,
    INTERNAL_SMTP,
    OS_EMAIL_CLIENT,
    FAILED
}

data class SupportDeliveryResult(
    val ok: Boolean,
    val channel: SupportDeliveryChannel,
    val message: String
)

/**
 * 3-tier support delivery waterfall:
 * 1. Primary: `/v1/support/tickets` HTTPS ticketing endpoint (when reachable).
 * 2. Fallback: Internal SMTP server configured via `outgoing.email.smtp.*` in `reveila.properties`.
 * 3. Backup: Device / OS built-in email client with sanitized diagnostic logs attached.
 */
object SupportDeliveryWaterfall {
    suspend fun deliver(
        tryTicketingApi: suspend () -> Pair<Boolean, String>,
        tryConfiguredSmtp: suspend () -> Pair<Boolean, String>,
        tryOsEmailClient: suspend () -> Pair<Boolean, String>
    ): SupportDeliveryResult {
        val apiResult = runCatching { tryTicketingApi() }.getOrElse { false to (it.message ?: "Ticketing API unreachable") }
        if (apiResult.first) {
            return SupportDeliveryResult(true, SupportDeliveryChannel.TICKETING_API, apiResult.second)
        }
        val smtpResult = runCatching { tryConfiguredSmtp() }.getOrElse { false to (it.message ?: "SMTP error") }
        if (smtpResult.first) {
            return SupportDeliveryResult(true, SupportDeliveryChannel.INTERNAL_SMTP, smtpResult.second)
        }
        val osResult = runCatching { tryOsEmailClient() }.getOrElse { false to (it.message ?: "Email app unavailable") }
        return SupportDeliveryResult(
            ok = osResult.first,
            channel = if (osResult.first) SupportDeliveryChannel.OS_EMAIL_CLIENT else SupportDeliveryChannel.FAILED,
            message = osResult.second
        )
    }
}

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

    suspend fun submitSupportMessage(
        contactEmail: String,
        subject: String,
        message: String,
        includeLogs: Boolean,
        buildVersion: String
    ): SupportDeliveryResult {
        val cleanEmail = contactEmail.trim()
        val verSuffix = buildVersion.takeIf { it.isNotBlank() }?.let { " v$it" }.orEmpty()
        val effectiveSubject = subject.trim().ifBlank { "Aegin$verSuffix Support Request" }
        val effectiveBody = buildString {
            val userMsg = message.trim()
            if (userMsg.isNotEmpty()) {
                appendLine(userMsg)
                appendLine()
            }
            if (cleanEmail.isNotEmpty()) {
                appendLine("Reply-to: $cleanEmail")
            }
            if (buildVersion.isNotBlank()) {
                appendLine("App Build: v$buildVersion")
            }
            if (includeLogs) {
                appendLine("(Sanitized diagnostic logs attached — no Vault files, AI Memory, chat messages, or API keys included.)")
            }
        }
        val attachmentText = if (includeLogs) {
            withContext(Dispatchers.Default) {
                buildReport(buildVersion = buildVersion)
            }
        } else {
            null
        }

        return SupportDeliveryWaterfall.deliver(
            tryTicketingApi = {
                val res = withTimeoutOrNull(4_500L) {
                    val snapshot = AeginMarketplaceClient.getLocalEntitlementSnapshot()
                    AeginMarketplaceClient.submitPrioritySupportTicket(
                        subject = effectiveSubject,
                        message = message.trim().ifBlank { effectiveSubject },
                        category = if (snapshot.hasSupportPriority) "priority_support" else "general",
                        contactEmail = cleanEmail,
                        includeSanitizedDiagnostics = includeLogs,
                        buildVersion = buildVersion
                    )
                }
                if (res != null && res.ok) true to res.message else false to (res?.message ?: "Ticketing endpoint unavailable")
            },
            tryConfiguredSmtp = {
                withContext(Dispatchers.Default) {
                    PlatformSupportDiagnostics.sendViaConfiguredSmtp(
                        toEmail = SUPPORT_EMAIL,
                        replyTo = cleanEmail.ifBlank { null },
                        subject = effectiveSubject,
                        body = effectiveBody,
                        attachmentText = attachmentText,
                        attachmentFileName = "aegin-diagnostics.txt"
                    )
                }
            },
            tryOsEmailClient = {
                PlatformSupportDiagnostics.composeSupportEmailWithLogs(
                    toEmail = SUPPORT_EMAIL,
                    subject = effectiveSubject,
                    body = effectiveBody,
                    attachmentText = attachmentText,
                    attachmentFileName = "aegin-diagnostics.txt"
                )
            }
        )
    }
}

expect object PlatformSupportDiagnostics {
    fun collectDeviceSummary(buildVersion: String): Map<String, String>
    fun collectRecentAppLogs(maxLines: Int = 800): String
    fun sendViaConfiguredSmtp(
        toEmail: String,
        replyTo: String?,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String = "aegin-diagnostics.txt"
    ): Pair<Boolean, String>
    fun composeSupportEmailWithLogs(
        toEmail: String,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String = "aegin-diagnostics.txt"
    ): Pair<Boolean, String>
}
