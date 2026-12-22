package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * JNI bridge to on-device whisper.cpp (`libwhisper_jni.so`) with automatic on-demand
 * download of the MIT-licensed `ggml-tiny.en.bin` model (~75 MB) into noBackupFilesDir.
 */
object WhisperJniBridge {
    const val DEFAULT_MODEL_FILENAME = "ggml-tiny.en.bin"
    const val DEFAULT_MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin"
    private const val MIN_VALID_MODEL_BYTES = 10_000_000L

    val isNativeAvailable: Boolean = try {
        System.loadLibrary("whisper_jni")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: Throwable) {
        false
    }

    private external fun nativeLoadModel(modelPath: String): Boolean
    private external fun nativeIsLoaded(): Boolean
    private external fun nativeReleaseModel()
    private external fun nativeTranscribePcm(samples: FloatArray, numThreads: Int, initialPrompt: String, language: String): String

    const val MULTILINGUAL_MODEL_FILENAME = "ggml-base.bin"
    const val MULTILINGUAL_MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin"

    fun resolveModelFile(context: Context, multilingual: Boolean = false): File {
        val dir = File(context.noBackupFilesDir, "models/whisper")
        if (!dir.exists()) dir.mkdirs()
        val fileName = if (multilingual) MULTILINGUAL_MODEL_FILENAME else DEFAULT_MODEL_FILENAME
        return File(dir, fileName)
    }

    fun isModelDownloaded(context: Context, multilingual: Boolean = false): Boolean {
        val f = resolveModelFile(context, multilingual)
        return f.exists() && f.length() >= MIN_VALID_MODEL_BYTES
    }

    fun ensureModelReady(
        context: Context,
        multilingual: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): Pair<Boolean, String> {
        if (!isNativeAvailable) {
            return false to "Native whisper_jni library is not available in this build."
        }
        val target = resolveModelFile(context, multilingual)
        val modelUrl = if (multilingual) MULTILINGUAL_MODEL_URL else DEFAULT_MODEL_URL
        val sizeHint = if (multilingual) "~142 MB" else "~75 MB"
        if (!isModelDownloaded(context, multilingual)) {
            onStatus("Downloading offline Whisper model ($sizeHint)...")
            val partFile = File(target.parentFile, "${target.name}.part")
            try {
                val conn = (URL(modelUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "Aegin-Android/1.0")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    return false to "Whisper model download failed (HTTP $code)."
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { out ->
                        val buf = ByteArray(32_768)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            if (total > 0L) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct && pct % 5 == 0) {
                                    lastPct = pct
                                    onStatus("Downloading offline Whisper model ($pct%)...")
                                }
                            }
                        }
                    }
                }
                if (partFile.length() < MIN_VALID_MODEL_BYTES) {
                    partFile.delete()
                    return false to "Downloaded Whisper model was incomplete."
                }
                if (target.exists()) target.delete()
                if (!partFile.renameTo(target)) {
                    partFile.copyTo(target, overwrite = true)
                    partFile.delete()
                }
            } catch (e: Exception) {
                partFile.delete()
                return false to "Whisper model download error: ${e.message}"
            }
        }

        if (!nativeLoadModel(target.absolutePath)) {
            return false to "Failed to load Whisper model at ${target.name}."
        }
        return true to target.absolutePath
    }

    fun transcribePcm(
        context: Context,
        samples: FloatArray,
        language: com.reveila.voice.VoiceLanguage = com.reveila.voice.VoiceLanguage.ENGLISH,
        onStatus: (String) -> Unit = {}
    ): Pair<Boolean, String> {
        val multilingual = language != com.reveila.voice.VoiceLanguage.ENGLISH
        val (ready, msg) = ensureModelReady(context, multilingual = multilingual, onStatus = onStatus)
        if (!ready) return false to msg
        onStatus("Transcribing locally with whisper.cpp...")

        // Remove DC offset and measure peak/RMS so quiet mics get clean gain before whisper.cpp
        var mean = 0.0
        for (s in samples) mean += s
        mean /= samples.size.coerceAtLeast(1)

        var peak = 0f
        var sumSq = 0.0
        val processed = FloatArray(samples.size)
        for (i in samples.indices) {
            val v = (samples[i] - mean).toFloat()
            processed[i] = v
            val a = abs(v)
            if (a > peak) peak = a
            sumSq += (v * v).toDouble()
        }
        val rms = sqrt(sumSq / samples.size.coerceAtLeast(1)).toFloat()

        if (peak < 0.0005f) {
            Log.w("WhisperJni", "Captured silence: samples=${samples.size} peak=$peak rms=$rms")
            return false to "Microphone captured silence (check mic permission or emulator host audio input)."
        }

        // Auto-normalize quiet recordings (common on Android emulators & raw MIC HAL) up to 0.85 peak
        if (peak < 0.65f) {
            val gain = (0.85f / peak).coerceAtMost(25f)
            for (i in processed.indices) {
                processed[i] = (processed[i] * gain).coerceIn(-1f, 1f)
            }
        }

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val initialPrompt = if (language == com.reveila.voice.VoiceLanguage.MANDARIN) {
            "你好，Aegis，Aegin，Reveila，普通话语音对话。"
        } else {
            com.reveila.voice.VoiceVocabulary.WHISPER_INITIAL_PROMPT
        }
        val raw = nativeTranscribePcm(processed, threads, initialPrompt, language.whisperCode).trim()
        Log.i("WhisperJni", "Transcribed ${samples.size} samples (${samples.size / 16000f}s) peak=$peak rms=$rms raw='$raw'")
        val cleaned = raw
            .replace(Regex("\\[BLANK_AUDIO]|\\(BLANK_AUDIO\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.isNotEmpty()) {
            true to cleaned
        } else {
            false to "No speech detected in recording. Please speak closer to the microphone and try again."
        }
    }

    fun release() {
        if (isNativeAvailable) {
            runCatching { nativeReleaseModel() }
        }
    }
}
