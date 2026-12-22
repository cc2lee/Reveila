package com.reveila.aegin.diagnostics

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import com.reveila.aegin.voice.PlatformVoiceController
import com.reveila.mail.OutgoingEmailAttachment
import com.reveila.mail.OutgoingEmailConfig
import com.reveila.mail.OutgoingEmailService
import java.io.File
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

actual object PlatformSupportDiagnostics {
    private const val TAG = "AeginDiagnostics"

    @Volatile private var appCtx: Context? = null
    @Volatile private var hostActivityRef: WeakReference<Activity>? = null

    fun attachAndroidHost(activity: Activity) {
        appCtx = activity.applicationContext
        hostActivityRef = WeakReference(activity)
    }

    actual fun collectDeviceSummary(buildVersion: String): Map<String, String> {
        val summary = LinkedHashMap<String, String>()
        summary["Platform"] = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        summary["Device"] = "${Build.MANUFACTURER} ${Build.MODEL}"
        summary["ABIs"] = Build.SUPPORTED_ABIS.joinToString(",")
        summary["App Build"] = buildVersion.ifBlank { "unknown" }
        summary["System Locale"] = Locale.getDefault().toLanguageTag()
        summary["OS Speech Recognizer"] = PlatformVoiceController.isOsSpeechRecognizerAvailable.toString()
        summary["Whisper Local Available"] = PlatformVoiceController.isWhisperLocalAvailable.toString()
        summary["Wake-Word KWS Available"] = PlatformVoiceController.isWakeWordKwsAvailable.toString()
        summary["Headset / BT Connected"] = PlatformVoiceController.isHeadsetConnected.toString()
        summary["Timestamp"] = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        return summary
    }

    actual fun collectRecentAppLogs(maxLines: Int): String {
        val pid = Process.myPid()
        return try {
            val proc = ProcessBuilder(
                "logcat",
                "-d",
                "-v", "threadtime",
                "--pid=$pid",
                "-t", maxLines.coerceIn(50, 2000).toString()
            ).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(3, TimeUnit.SECONDS)
            if (proc.isAlive) proc.destroyForcibly()
            output.trim()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to capture Android process logcat: ${e.message}")
            "Unable to capture logcat: ${e.message}"
        }
    }

    actual fun sendViaConfiguredSmtp(
        toEmail: String,
        replyTo: String?,
        subject: String,
        body: String,
        attachmentText: String?,
        attachmentFileName: String
    ): Pair<Boolean, String> {
        val ctx = hostActivityRef?.get() ?: appCtx
            ?: return false to "Android host context is unavailable."
        val propFile = File(ctx.filesDir, "reveila/configs/reveila.properties")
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
        val ctx = hostActivityRef?.get() ?: appCtx
            ?: return false to "Android host context is unavailable."
        return try {
            var attachmentUri: Uri? = null
            if (!attachmentText.isNullOrBlank()) {
                val supportDir = File(ctx.cacheDir, "support").apply { mkdirs() }
                // Clean up older temporary support bundles
                supportDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach {
                    runCatching { it.delete() }
                }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val safeName = attachmentFileName.ifBlank { "aegin-diagnostics.txt" }
                    .let { if (it.endsWith(".txt")) it.removeSuffix(".txt") + "-$stamp.txt" else "$it-$stamp.txt" }
                val logFile = File(supportDir, safeName)
                logFile.writeText(attachmentText, Charsets.UTF_8)
                attachmentUri = FileProvider.getUriForFile(
                    ctx,
                    "${ctx.packageName}.fileprovider",
                    logFile
                )
            }

            val baseSendIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (attachmentUri != null) "text/plain" else "message/rfc822"
                putExtra(Intent.EXTRA_EMAIL, arrayOf(toEmail))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
                if (attachmentUri != null) {
                    putExtra(Intent.EXTRA_STREAM, attachmentUri)
                    clipData = ClipData.newUri(ctx.contentResolver, attachmentFileName, attachmentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (ctx !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }

            // Target installed email apps with a real ACTION_SEND + text/plain intent (avoiding
            // Intent.setSelector(mailto:), which causes Gmail / Samsung Email to drop EXTRA_STREAM).
            val pm = ctx.packageManager
            val mailtoPackages = pm.queryIntentActivities(
                Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")),
                0
            ).mapNotNull { it.activityInfo?.packageName }.distinct()

            val emailSendIntents = mailtoPackages.mapNotNull { pkg ->
                val targeted = Intent(baseSendIntent).apply { setPackage(pkg) }
                if (pm.resolveActivity(targeted, 0) != null) {
                    if (attachmentUri != null) {
                        runCatching {
                            ctx.grantUriPermission(pkg, attachmentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    targeted
                } else {
                    null
                }
            }

            val launchIntent = when {
                emailSendIntents.size == 1 -> {
                    Log.i(TAG, "Launching support email via ${emailSendIntents.first().`package`} attachment=${attachmentUri != null}")
                    emailSendIntents.first()
                }
                emailSendIntents.size > 1 -> {
                    Log.i(TAG, "Launching email chooser (${emailSendIntents.size} apps) attachment=${attachmentUri != null}")
                    Intent.createChooser(emailSendIntents.first(), "Send support email").apply {
                        putExtra(Intent.EXTRA_INITIAL_INTENTS, emailSendIntents.drop(1).toTypedArray())
                        if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                else -> {
                    if (attachmentUri != null) {
                        pm.queryIntentActivities(baseSendIntent, 0).forEach { ri ->
                            ri.activityInfo?.packageName?.let { pkg ->
                                runCatching {
                                    ctx.grantUriPermission(pkg, attachmentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            }
                        }
                    }
                    Log.i(TAG, "Launching fallback chooser for support email attachment=${attachmentUri != null}")
                    Intent.createChooser(baseSendIntent, "Send support email").apply {
                        if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
            }
            ctx.startActivity(launchIntent)
            val msg = if (attachmentUri != null) {
                "Opened email app with sanitized diagnostic logs attached."
            } else {
                "Opened email app addressed to $toEmail."
            }
            true to msg
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch support email intent", e)
            false to "Could not open an email app: ${e.message ?: "no email app found"}"
        }
    }
}
