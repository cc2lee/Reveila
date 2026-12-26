package com.reveila.aegin.diagnostics

import com.reveila.mail.OutgoingEmailAttachment
import com.reveila.mail.OutgoingEmailConfig
import com.reveila.mail.OutgoingEmailService
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual object PlatformSupportDiagnostics {

    actual fun collectDeviceSummary(buildVersion: String): Map<String, String> {
        val summary = LinkedHashMap<String, String>()
        summary["Platform"] = "Desktop (${System.getProperty("os.name")} ${System.getProperty("os.version")} / ${System.getProperty("os.arch")})"
        summary["JVM"] = "${System.getProperty("java.vendor")} ${System.getProperty("java.version")}"
        summary["App Build"] = buildVersion.ifBlank { "unknown" }
        summary["System Locale"] = Locale.getDefault().toLanguageTag()
        summary["OS Speech Recognizer"] = com.reveila.aegin.voice.PlatformVoiceController.isOsSpeechRecognizerAvailable.toString()
        summary["Whisper Local Available"] = com.reveila.aegin.voice.PlatformVoiceController.isWhisperLocalAvailable.toString()
        summary["Wake-Word KWS Available"] = com.reveila.aegin.voice.PlatformVoiceController.isWakeWordKwsAvailable.toString()
        summary["Neural VAD Supported"] = com.reveila.aegin.voice.PlatformVoiceController.isNeuralVadSupported.toString()
        summary["Headset Connected"] = com.reveila.aegin.voice.PlatformVoiceController.isHeadsetConnected.toString()
        summary["Timestamp"] = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        return summary
    }

    /** Desktop has no rolling voice ring buffer: its voice lines already land in the app log files below. */
    actual fun collectVoiceSessionLog(maxLines: Int): String = ""

    actual fun collectRecentAppLogs(maxLines: Int): String {
        val userHome = System.getProperty("user.home").orEmpty()
        val candidateDirs = listOf(
            File(userHome, ".reveila/aegin-home/logs"),
            File(userHome, ".reveila/logs"),
            File(userHome, ".aegin/logs")
        )
        val logFiles = candidateDirs
            .filter { it.isDirectory }
            .flatMap { dir ->
                dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".log") || it.name.endsWith(".txt")) }.orEmpty()
            }
            .sortedByDescending { it.lastModified() }
            .take(3)

        if (logFiles.isEmpty()) {
            return "No desktop log files found in ~/.reveila/aegin-home/logs yet."
        }
        val lines = ArrayList<String>()
        for (file in logFiles.reversed()) {
            lines.add("=== ${file.name} ===")
            runCatching {
                val fileLines = file.readLines(Charsets.UTF_8)
                lines.addAll(if (fileLines.size > maxLines) fileLines.takeLast(maxLines) else fileLines)
            }
        }
        return if (lines.size > maxLines) lines.takeLast(maxLines).joinToString("\n") else lines.joinToString("\n")
    }

    actual fun sendViaConfiguredSmtp(
        toEmail: String,
        replyTo: String?,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String
    ): Pair<Boolean, String> {
        val userHome = System.getProperty("user.home").orEmpty()
        val propFile = listOf(
            File(userHome, ".reveila/aegin-home/configs/reveila.properties"),
            File("system-home/standard/configs/reveila.properties")
        ).firstOrNull { it.isFile }
            ?: return false to "Outgoing SMTP properties not found."
        val config = OutgoingEmailConfig.loadFromFile(propFile)
            ?: return false to "Outgoing SMTP properties not found."
        if (!config.isConfigured) {
            return false to "Outgoing SMTP is not configured."
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeName = attachmentFileName.ifBlank { "aegin-diagnostics.txt" }
            .let { if (it.endsWith(".txt")) it.removeSuffix(".txt") + "-$stamp.txt" else "$it-$stamp.txt" }
        val attachments = if (!attachmentText.isNullOrBlank()) {
            listOf(OutgoingEmailAttachment(fileName = safeName, bytes = attachmentText.toByteArray(Charsets.UTF_8)))
        } else {
            emptyList()
        }
        return OutgoingEmailService.sendEmail(
            config = config,
            to = toEmail,
            subject = subject,
            body = body,
            replyTo = replyTo,
            attachments = attachments
        )
    }

    actual fun composeSupportEmailWithLogs(
        toEmail: String,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String
    ): Pair<Boolean, String> {
        return try {
            var savedFile: File? = null
            if (!attachmentText.isNullOrBlank()) {
                val userHome = System.getProperty("user.home").orEmpty()
                val downloadsDir = File(userHome, "Downloads").takeIf { it.isDirectory }
                    ?: File(userHome).takeIf { it.isDirectory }
                    ?: File(System.getProperty("java.io.tmpdir"))
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val safeName = attachmentFileName.ifBlank { "aegin-diagnostics.txt" }
                    .let { if (it.endsWith(".txt")) it.removeSuffix(".txt") + "-$stamp.txt" else "$it-$stamp.txt" }
                val target = File(downloadsDir, safeName)
                target.writeText(attachmentText, Charsets.UTF_8)
                savedFile = target
                revealInFileManager(target)
            }

            val finalBody = if (savedFile != null) {
                "$body\n\n[Please attach the saved diagnostic file: ${savedFile.name}]"
            } else {
                body
            }
            val encSubject = URLEncoder.encode(subject, "UTF-8").replace("+", "%20")
            val encBody = URLEncoder.encode(finalBody, "UTF-8").replace("+", "%20")
            val mailto = URI("mailto:$toEmail?subject=$encSubject&body=$encBody")
            val openedMail = runCatching {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MAIL)) {
                    Desktop.getDesktop().mail(mailto)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)

            val msg = when {
                savedFile != null && openedMail ->
                    "Saved sanitized logs to ${savedFile.absolutePath} and opened your email app — please drag the file into the email."
                savedFile != null ->
                    "Saved sanitized logs to ${savedFile.absolutePath}. Please attach it to your email to $toEmail."
                openedMail ->
                    "Opened your email app addressed to $toEmail."
                else ->
                    "Please email $toEmail directly."
            }
            true to msg
        } catch (e: Exception) {
            false to "Could not prepare support email: ${e.message}"
        }
    }

    private fun revealInFileManager(file: File) {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        runCatching {
            when {
                os.contains("win") -> ProcessBuilder("explorer.exe", "/select,${file.absolutePath}").start()
                os.contains("mac") -> ProcessBuilder("open", "-R", file.absolutePath).start()
                Desktop.isDesktopSupported() -> Desktop.getDesktop().open(file.parentFile)
            }
        }
    }
}
