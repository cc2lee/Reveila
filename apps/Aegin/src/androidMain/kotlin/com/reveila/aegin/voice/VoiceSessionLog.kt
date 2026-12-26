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

    /**
     * Copies the rolling buffer oldest → newest for the support attachment. Reading the in-memory ring (instead
     * of the file, which lags by up to one flush interval) keeps the events from the seconds around a user
     * incident, and unlike logcat the ring is not rotated away during a long hands-free drive.
     *
     * When the ring is shorter than [maxLines] the still-persisted lines of a *previous* session (e.g. the user
     * restarted the app after the incident before contacting support) are prepended under a session marker, so
     * the attachment covers the incident even across a process restart.
     */
    fun snapshot(maxLines: Int = 1_200): String {
        val limit = maxLines.coerceAtLeast(1)
        val memory: List<String> = synchronized(lock) {
            if (lines.size > limit) lines.toList().takeLast(limit) else lines.toList()
        }
        if (memory.size >= limit) return memory.joinToString("\n")
        val previous = readPersistedTail(budget = limit - memory.size, alreadyHave = memory)
        return when {
            previous.isEmpty() -> memory.joinToString("\n")
            memory.isEmpty() -> (previous + "--- current session (still starting) ---").joinToString("\n")
            else -> (previous + "--- current session ---" + memory).joinToString("\n")
        }
    }

    /** Reads the persisted file's newest lines that are not already the tail of [alreadyHave]. */
    private fun readPersistedTail(budget: Int, alreadyHave: List<String>): List<String> {
        if (budget <= 0) return emptyList()
        val target = dir?.let { File(it, FILE_NAME) } ?: return emptyList()
        val all = runCatching { target.readLines(Charsets.UTF_8) }.getOrNull()?.filter { it.isNotBlank() } ?: return emptyList()
        if (all.isEmpty()) return emptyList()
        var end = all.size
        if (alreadyHave.isNotEmpty()) {
            val overlapStart = all.size - alreadyHave.size
            if (overlapStart >= 0 && all.subList(overlapStart, all.size) == alreadyHave) {
                end = overlapStart // file already flushed exactly what the ring holds
            } else if (all.last() == alreadyHave.last()) {
                end = all.size - 1
            }
        }
        if (end <= 0) return emptyList()
        return all.subList(0, end).takeLast(budget)
    }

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
