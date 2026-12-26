package com.reveila.aegin.diagnostics

actual object PlatformSupportDiagnostics {
    actual fun collectDeviceSummary(buildVersion: String): Map<String, String> = mapOf(
        "Platform" to "iOS",
        "App Build" to buildVersion.ifBlank { "unknown" }
    )

    actual fun collectRecentAppLogs(maxLines: Int): String = ""

    actual fun collectVoiceSessionLog(maxLines: Int): String = ""

    actual fun sendViaConfiguredSmtp(
        toEmail: String,
        replyTo: String?,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String
    ): Pair<Boolean, String> = false to "Outgoing SMTP is not configured."

    actual fun composeSupportEmailWithLogs(
        toEmail: String,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String
    ): Pair<Boolean, String> = false to "Please email $toEmail from your Mail app."
}
