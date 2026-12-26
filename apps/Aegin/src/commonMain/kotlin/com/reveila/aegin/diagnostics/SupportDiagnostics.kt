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
 * Privacy-first diagnostic log sanitizer for Aegin Support attachments.
 *
 * Strips credentials (API keys, bearer/basic tokens, bare JWTs, private keys, cookies/session ids, credential
 * query parameters), personal data (emails, SSNs, card-like numbers, OS user home paths), and every spoken or
 * typed user payload (OS/Whisper transcripts, partials, prompts) while preserving timestamps, audio/voice state
 * transitions, gate/floor levels, locale tags, model names and error traces.
 */
object SupportLogSanitizer {
    // --- credentials ----------------------------------------------------------------------------------------
    private val secretTokenRegex = Regex(
        """\b(?:sk-[A-Za-z0-9_-]{12,}|gsk_[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}|xai-[A-Za-z0-9_-]{12,}|gh[pousr]_[A-Za-z0-9]{12,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|rvl1_[A-Za-z0-9._-]{12,})\b"""
    )
    private val privateKeyRegex = Regex("""-----BEGIN (?:RSA |EC |DSA |OPENSSH )?PRIVATE KEY-----""")
    private val bearerRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=\-]{10,}""")
    private val basicAuthRegex = Regex("""(?i)\bBasic\s+[A-Za-z0-9+/=]{12,}""")
    /** Bare JWTs (`header.payload.signature`) leak even when the "Bearer" prefix is absent. */
    private val jwtRegex = Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b""")
    private val keyValueSecretRegex = Regex(
        """(?i)\b(api[_-]?key|apikey|x-api-key|secret|client[_-]?secret|password|passwd|access[_-]?token|refresh[_-]?token|id[_-]?token|auth[_-]?token|session[_-]?id|sessionid|csrf|xsrf|authorization|cookie|set-cookie|private[_-]?key|otp|verification[_-]?code|license[_-]?key)\s*([:=])\s*["']?(?!Bearer\b|Basic\b|\[REDACTED)[^\s"',;\}]{6,}["']?"""
    )
    private val urlCredentialQueryRegex = Regex(
        """(?i)([?&](?:token|access_token|id_token|api_?key|key|sig|signature|auth|password|secret|session)=)[^&\s"'<>]+"""
    )
    // --- personal data --------------------------------------------------------------------------------------
    private val emailRegex = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    /** Same shapes the core DLP policy redacts (SSN, Visa/Mastercard/Amex card numbers). */
    private val sensitiveNumberRegex =
        Regex("""\b(?:\d{3}-\d{2}-\d{4}|4\d{12}(?:\d{3})?|5[1-5]\d{14}|3[47]\d{13})\b""")
    private val windowsUserHomeRegex = Regex("""(?i)[A-Z]:\\Users\\[^\\/\s]+""")
    private val unixUserHomeRegex = Regex("""/(?:Users|home)/[^/\s]+""")
    private val tildeHomeRegex = Regex("""(?<![\w.])~/[^\s"'<>]+""")
    // --- spoken / typed user content ------------------------------------------------------------------------
    private val pipedSttResultRegex = Regex("""(Piped OS STT result=)'([^']*)'""")
    private val osSttCandidatesRegex = Regex("""(OS STT candidates=)\[[^\]]*\]\s*->\s*chosen='([^']*)'""")
    private val promotingPartialRegex = Regex("""(promoting partial:\s*)'([^']*)'""")
    private val sttPartialKeyRegex = Regex("""(?i)\b(partial|rescuedpartial|transcript)\s*=\s*'([^']*)'""")
    private val sttPromoteFinalRegex = Regex("""(?i)((?:transcript|partial) to final:\s*)'([^']*)'""")
    private val whisperArtifactRegex = Regex("""(?i)(non-speech artifact:\s*)'([^']*)'""")
    private val quotedPayloadKeyRegex = Regex(
        """(?i)\b(text|prompt|spoken|utterance|heard|reply|draft|sentence|caption|subtitle|content|body|query|answer|summary)\s*=\s*'([^']*)'"""
    )

    private fun transcriptMarker(value: String) = "'[REDACTED_TRANSCRIPT len=${value.length}]'"

    fun sanitizeLine(line: String): String {
        var out = line
        out = out.replace(secretTokenRegex, "[REDACTED_KEY]")
        out = out.replace(privateKeyRegex, "[REDACTED_PRIVATE_KEY]")
        out = out.replace(jwtRegex, "[REDACTED_JWT]")
        out = out.replace(bearerRegex, "Bearer [REDACTED_TOKEN]")
        out = out.replace(basicAuthRegex, "Basic [REDACTED_TOKEN]")
        out = out.replace(keyValueSecretRegex) { m -> "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]" }
        out = out.replace(urlCredentialQueryRegex) { m -> "${m.groupValues[1]}[REDACTED]" }
        out = out.replace(emailRegex) { m ->
            if (m.value.equals("support@reveila.com", ignoreCase = true)) m.value else "[REDACTED_EMAIL]"
        }
        out = out.replace(sensitiveNumberRegex, "[REDACTED_NUMBER]")
        out = out.replace(windowsUserHomeRegex, "[USER_HOME]")
        out = out.replace(unixUserHomeRegex, "[USER_HOME]")
        out = out.replace(tildeHomeRegex, "[USER_HOME]")
        // Spoken/typed content: explicit voice-log shapes first, then key=value payloads.
        out = out.replace(pipedSttResultRegex) { m -> "${m.groupValues[1]}${transcriptMarker(m.groupValues[2])}" }
        out = out.replace(osSttCandidatesRegex) { m ->
            "${m.groupValues[1]}[REDACTED] -> chosen=${transcriptMarker(m.groupValues[2])}"
        }
        out = out.replace(promotingPartialRegex) { m -> "${m.groupValues[1]}${transcriptMarker(m.groupValues[2])}" }
        out = out.replace(sttPromoteFinalRegex) { m -> "${m.groupValues[1]}${transcriptMarker(m.groupValues[2])}" }
        out = out.replace(whisperArtifactRegex) { m -> "${m.groupValues[1]}${transcriptMarker(m.groupValues[2])}" }
        out = out.replace(sttPartialKeyRegex) { m ->
            "${m.groupValues[1]}=${transcriptMarker(m.groupValues[2])}"
        }
        out = out.replace(quotedPayloadKeyRegex) { m ->
            "${m.groupValues[1]}=${transcriptMarker(m.groupValues[2])}"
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

/**
 * Picks the *targeted* slice of a raw log stream for a support attachment.
 *
 * Voice/engine diagnostics (capture state, VAD gate/floor levels, KWS, AEC, hands-free controller decisions)
 * and errors/exceptions are what makes an incident reproducible, but they are easily pushed out of a plain
 * "last N lines" tail by chatty unrelated tags (Compose, OkHttp, chatty SDKs). This keeps every priority line
 * first, then fills the remaining budget with the newest other lines, and emits everything in the original
 * chronological order with omission markers so the timeline stays readable.
 */
object SupportLogSelector {
    /** Log tags that carry voice-capture, VAD/KWS, AEC, hands-free and support diagnostics. */
    val priorityTags: List<String> = listOf(
        "AeginVoice", "AeginVoiceLog", "AeginDiagnostics", "Diag",
        "AeginAec3", "AeginKWS", "AeginOww", "VoiceSessionLog"
    )

    private val errorMarkers = listOf(
        "FATAL EXCEPTION", "AndroidRuntime", "ANR in", "Caused by:", "Exception", "Error:", "at com.reveila"
    )

    fun isPriorityLine(line: String): Boolean {
        for (tag in priorityTags) {
            if (line.contains(" $tag:") || line.contains("/$tag:")) return true
        }
        for (marker in errorMarkers) {
            if (line.contains(marker)) return true
        }
        return line.trimStart().startsWith("at ")
    }

    fun selectTargeted(raw: String, maxLines: Int, priorityShare: Float = 0.75f): String {
        if (raw.isBlank()) return ""
        val lines = raw.lineSequence().map { it.trimEnd() }.filter { it.isNotEmpty() }.toList()
        val budget = maxLines.coerceAtLeast(2)
        if (lines.size <= budget) return lines.joinToString("\n")

        val keep = BooleanArray(lines.size)
        val priorityBudget = (budget * priorityShare.coerceIn(0.1f, 1f)).toInt().coerceAtLeast(1)
        var kept = 0
        for (i in lines.indices.reversed()) {
            if (kept >= priorityBudget) break
            if (isPriorityLine(lines[i])) {
                keep[i] = true
                kept++
            }
        }
        val otherBudget = budget - kept
        var others = 0
        for (i in lines.indices.reversed()) {
            if (others >= otherBudget) break
            if (!keep[i]) {
                keep[i] = true
                others++
            }
        }

        val out = ArrayList<String>(budget + 4)
        var omitted = 0
        for (i in lines.indices) {
            if (keep[i]) {
                if (omitted > 0) {
                    out.add("... [$omitted log lines omitted — voice/engine/diagnostics lines prioritized] ...")
                    omitted = 0
                }
                out.add(lines[i])
            } else {
                omitted++
            }
        }
        return out.joinToString("\n")
    }
}

object SupportDiagnosticsCollector {
    const val SUPPORT_EMAIL = "support@reveila.com"

    private const val PRIVACY_NOTICE =
        "Privacy: No Knowledge Vault files, AI Memory contents, chat messages, API keys or license keys are " +
            "included. Spoken transcripts and dictations are replaced by length markers."

    /**
     * Builds the attachment: environment (device, audio route, voice capabilities), the rolling voice-session
     * diagnostics (the targeted slice for speech issues — it survives logcat rotation), and the targeted app
     * logs (voice/engine/diagnostics + errors first, newest other lines to fill).
     */
    fun buildReport(
        buildVersion: String,
        maxLines: Int = 800,
        maxChars: Int = 60_000,
        maxVoiceLines: Int = 1_200,
        maxVoiceChars: Int = 80_000
    ): String {
        val summary = PlatformSupportDiagnostics.collectDeviceSummary(buildVersion)
        val rawVoiceLog = PlatformSupportDiagnostics.collectVoiceSessionLog(maxVoiceLines)
        val sanitizedVoiceLog =
            SupportLogSanitizer.sanitize(rawVoiceLog, maxLines = maxVoiceLines, maxChars = maxVoiceChars)
        // Request a wider window than the budget and let the selector prefer voice/engine/error lines.
        val rawLogs = PlatformSupportDiagnostics.collectRecentAppLogs(maxLines * 3)
        val targeted = SupportLogSelector.selectTargeted(rawLogs, maxLines)
        val sanitizedLogs = SupportLogSanitizer.sanitize(targeted, maxLines = maxLines, maxChars = maxChars)

        return buildString {
            appendLine("=== Aegin Sanitized Diagnostic Report ===")
            appendLine(PRIVACY_NOTICE)
            appendLine()
            appendLine("--- Environment ---")
            summary.forEach { (k, v) ->
                appendLine("$k: ${SupportLogSanitizer.sanitizeLine(v)}")
            }
            appendLine()
            appendLine("--- Voice Session Diagnostics (Sanitized) ---")
            if (sanitizedVoiceLog.isBlank()) {
                appendLine("(No voice-session diagnostics captured yet.)")
            } else {
                appendLine(sanitizedVoiceLog)
            }
            appendLine()
            appendLine("--- Targeted App Logs (Sanitized) ---")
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
        val voiceLog = SupportLogSanitizer.sanitize(
            PlatformSupportDiagnostics.collectVoiceSessionLog(400),
            maxLines = 400,
            maxChars = 18_000
        )
        val appLogs = SupportLogSanitizer.sanitize(
            SupportLogSelector.selectTargeted(PlatformSupportDiagnostics.collectRecentAppLogs(900), maxLines = 300),
            maxLines = 300,
            maxChars = 16_000
        )
        val combined = buildString {
            if (voiceLog.isNotBlank()) {
                appendLine("--- Voice Session Diagnostics (Sanitized) ---")
                appendLine(voiceLog)
            }
            if (appLogs.isNotBlank()) {
                if (isNotEmpty()) appendLine()
                appendLine("--- Targeted App Logs (Sanitized) ---")
                appendLine(appLogs)
            }
        }.trim()
        return summary to combined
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
                appendLine(
                    "(Sanitized diagnostic logs attached — voice-session log, targeted app logs and device/audio-route " +
                        "info; spoken words appear as length markers only; no Vault files, AI Memory, chat messages, " +
                        "API keys or license keys included.)"
                )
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

    /**
     * Rolling voice-session diagnostics (Android: `VoiceSessionLog`'s in-memory ring, which mirrors the
     * persisted `voice_session_log.txt`). Empty on platforms without a voice session log.
     */
    fun collectVoiceSessionLog(maxLines: Int = 1_200): String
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
