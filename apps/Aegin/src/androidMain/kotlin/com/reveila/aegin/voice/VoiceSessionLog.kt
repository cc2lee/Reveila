package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Persistent rolling voice-session diagnostics for Android.
 *
 * Android's logcat ring buffer rotates away long voice sessions (e.g. an hour of hands-free driving),
 * which makes a "stuck on Listening…" incident impossible to analyse afterwards. This keeps the last
 * [MAX_LINES] voice-capture / controller diagnostics lines in
 * `<external files>/voice_session_log.txt` (pullable with `adb pull`) and rewrites the file at most
 * once per second, only when new lines arrived. Every line is mirrored to logcat as well.
 */
internal object VoiceSessionLog {
    private const val LOGCAT_TAG = "AeginVoiceLog"
    private const val FILE_NAME = "voice_session_log.txt"
    private const val MAX_LINES = 2000

    private val lock = Any()
    private val lines = ArrayDeque<String>(MAX_LINES + 1)
    private var dirty = false
    private var installed = false
    private var dir: File? = null

    /** Call once from the platform controller init (idempotent). */
    fun install(ctx: Context) {
        synchronized(lock) {
            if (installed) return
            val app = ctx.applicationContext ?: ctx
            dir = app.getExternalFilesDir(null) ?: app.filesDir
            installed = true
        }
        thread(name = "aegin-voice-diag", isDaemon = true) {
            while (true) {
                try {
                    Thread.sleep(1000L)
                } catch (_: InterruptedException) {
                    return@thread
                }
                flushIfDirty()
            }
        }
    }

    fun i(tag: String, message: String) = append("I", tag, message)

    fun w(tag: String, message: String) = append("W", tag, message)

    private fun append(level: String, tag: String, message: String) {
        if (level == "I") Log.i(LOGCAT_TAG, "$tag: $message") else Log.w(LOGCAT_TAG, "$tag: $message")
        if (!installed) return
        val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(lock) {
            if (lines.size >= MAX_LINES) lines.removeFirst()
            lines.addLast("$ts $level/$tag: $message")
            dirty = true
        }
    }

    private fun flushIfDirty() {
        val target: File
        val text: String
        synchronized(lock) {
            if (!dirty || dir == null) return
            dirty = false
            target = File(dir, FILE_NAME)
            text = lines.joinToString("\n") + "\n"
        }
        runCatching {
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
        }
    }
}
