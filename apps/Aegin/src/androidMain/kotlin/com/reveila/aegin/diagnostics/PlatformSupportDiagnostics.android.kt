package com.reveila.aegin.diagnostics

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import com.reveila.aegin.voice.PlatformVoiceController
import com.reveila.aegin.voice.VoiceSessionLog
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
        summary["Neural VAD Supported"] = PlatformVoiceController.isNeuralVadSupported.toString()
        summary["Voice Barge-In Supported"] = PlatformVoiceController.isVoiceBargeInSupported.toString()
        summary["Headset / BT Connected"] = PlatformVoiceController.isHeadsetConnected.toString()
        appendAudioRouteSummary(summary)
        summary["Timestamp"] = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        return summary
    }

    /**
     * Voice incidents are overwhelmingly audio-route dependent (Bluetooth car stereo, SCO, voice-communication
     * mode, raw UNPROCESSED capture), so the attachment records the live route, mode and mixer properties.
     */
    @Suppress("DEPRECATION")
    private fun appendAudioRouteSummary(summary: LinkedHashMap<String, String>) {
        val am = appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .map { audioDeviceName(it.type) }
                .distinct()
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .map { audioDeviceName(it.type) }
                .distinct()
            summary["Audio Outputs"] = outputs.joinToString(",").ifBlank { "none" }
            summary["Audio Inputs"] = inputs.joinToString(",").ifBlank { "none" }
            summary["Audio Mode"] = audioModeName(am.mode)
            summary["Speakerphone On"] = am.isSpeakerphoneOn.toString()
            summary["Bluetooth SCO On"] = am.isBluetoothScoOn.toString()
            summary["Output Sample Rate"] = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "unset"
            summary["Output Frames/Buffer"] = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "unset"
            summary["AudioSource UNPROCESSED"] =
                am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) ?: "unset"
        }.onFailure { Log.d(TAG, "Audio route summary unavailable: ${it.message}") }
    }

    private fun audioModeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "normal"
        AudioManager.MODE_RINGTONE -> "ringtone"
        AudioManager.MODE_IN_CALL -> "in-call"
        AudioManager.MODE_IN_COMMUNICATION -> "in-communication"
        AudioManager.MODE_INVALID -> "invalid"
        else -> "mode$mode"
    }

    private fun audioDeviceName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin-mic"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bt-a2dp"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt-sco"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired-headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired-headphones"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb-headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "usb-device"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "line-analog"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "line-digital"
        AudioDeviceInfo.TYPE_AUX_LINE -> "aux-line"
        AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        else -> "type$type"
    }

    actual fun collectRecentAppLogs(maxLines: Int): String {
        val pid = Process.myPid()
        // Fetch a wider window than the attachment budget: SupportLogSelector then prefers voice / engine /
        // diagnostics / error lines over chatty unrelated tags instead of blindly keeping the last N lines.
        val requested = maxLines.coerceIn(50, 4_000)
        return try {
            val proc = ProcessBuilder(
                "logcat",
                "-d",
                "-v", "threadtime",
                "--pid=$pid",
                "-t", requested.toString()
            ).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor(4, TimeUnit.SECONDS)
            if (proc.isAlive) proc.destroyForcibly()
            output.trim()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to capture Android process logcat: ${e.message}")
            "Unable to capture logcat: ${e.message}"
        }
    }

    actual fun collectVoiceSessionLog(maxLines: Int): String =
        runCatching { VoiceSessionLog.snapshot(maxLines) }.getOrDefault("")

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
