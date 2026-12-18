package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Silero neural voice-activity detector (via the bundled sherpa-onnx runtime). The ~0.6 MB MIT-licensed model is
 * downloaded on first use into noBackupFilesDir, validated by loading it once, and then used by
 * [ContinuousVoiceCapture] to segment utterances by speech probability instead of loudness.
 */
internal object SileroVadSupport {
    private const val TAG = "AeginVoice"
    private const val MODEL_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
    private const val MODEL_FILE = "silero_vad.onnx"
    private const val MIN_VALID_BYTES = 200_000L
    const val WINDOW_SIZE = 512
    const val SPEECH_THRESHOLD = 0.5f

    fun modelFile(ctx: Context): File = File(File(ctx.noBackupFilesDir, "models/vad").apply { mkdirs() }, MODEL_FILE)

    fun isModelReady(ctx: Context): Boolean = modelFile(ctx).let { it.exists() && it.length() >= MIN_VALID_BYTES }

    /** Blocking: downloads (if needed) and validates the model. Returns (ok, errorMessage). */
    fun ensureModel(ctx: Context, onStatus: (String) -> Unit): Pair<Boolean, String?> {
        val target = modelFile(ctx)
        if (!isModelReady(ctx)) {
            onStatus("Downloading neural voice detector…")
            val part = File(target.parentFile, "$MODEL_FILE.part")
            try {
                var url = URL(MODEL_URL)
                var conn: HttpURLConnection
                var redirects = 0
                while (true) {
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        instanceFollowRedirects = true
                    }
                    val code = conn.responseCode
                    if (code in 300..399 && redirects < 5) {
                        val loc = conn.getHeaderField("Location") ?: break
                        conn.disconnect()
                        url = URL(url, loc)
                        redirects++
                        continue
                    }
                    if (code !in 200..299) {
                        conn.disconnect()
                        return false to "Voice detector download failed (HTTP $code)."
                    }
                    break
                }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct >= lastPct + 20) {
                                    lastPct = pct
                                    onStatus("Downloading neural voice detector ($pct%)…")
                                }
                            }
                        }
                    }
                }
                conn.disconnect()
                if (part.length() < MIN_VALID_BYTES) {
                    part.delete()
                    return false to "Voice detector download was incomplete."
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) return false to "Could not save the voice detector model."
            } catch (e: Exception) {
                part.delete()
                Log.w(TAG, "Silero VAD download failed", e)
                return false to "Voice detector download failed: ${e.message ?: "network error"}"
            }
        }
        val probe = create(ctx)
        if (probe == null) {
            target.delete()
            return false to "Neural voice detector could not be loaded."
        }
        runCatching { probe.release() }
        Log.i(TAG, "Silero VAD ready (${target.length()} bytes)")
        return true to null
    }

    /** Creates a VAD instance, or null if the model is missing/invalid. */
    fun create(ctx: Context): Vad? {
        if (!isModelReady(ctx)) return null
        return runCatching {
            val silero = SileroVadModelConfig(
                modelFile(ctx).absolutePath,
                SPEECH_THRESHOLD,
                0.25f,
                0.25f,
                WINDOW_SIZE,
                30f
            )
            Vad(null, VadModelConfig(silero, TenVadModelConfig(), 16_000, 1, "cpu", false))
        }.onFailure { Log.e(TAG, "Silero VAD init failed", it) }.getOrNull()
    }
}
