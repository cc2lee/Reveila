package com.reveila.aegin.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private fun aeginHome(): File = File(System.getProperty("user.home"), ".aegin").apply { mkdirs() }

/**
 * On-device wake-word spotting (Sherpa-ONNX streaming keyword spotter) on the desktop JVM. Uses the same model and
 * keyword list as Android (`kws/` resources, staged from androidMain/assets), extracted once to ~/.aegin/models.
 */
internal object DesktopWakeWordSpotter {
    private const val RES = "/kws/"
    private val files = listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt", "keywords.txt")

    /** Cheap check (no model load): resources present and the Windows x64 native library is bundled. */
    val isAvailable: Boolean by lazy {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        os.contains("win") && (arch == "amd64" || arch == "x86_64") &&
            files.all { DesktopWakeWordSpotter::class.java.getResource(RES + it) != null } &&
            runCatching { Class.forName("com.k2fsa.sherpa.onnx.KeywordSpotter") }.isSuccess
    }

    @Volatile private var spotter: KeywordSpotter? = null
    @Volatile private var failed = false
    private val lock = Any()

    private fun modelDir(): File {
        val dir = File(aeginHome(), "models/kws-1.13.8").apply { mkdirs() }
        for (name in files) {
            val target = File(dir, name)
            val url = DesktopWakeWordSpotter::class.java.getResource(RES + name) ?: continue
            url.openStream().use { input ->
                val bytes = input.readBytes()
                if (!target.exists() || target.length() != bytes.size.toLong()) target.writeBytes(bytes)
            }
        }
        return dir
    }

    /** Loads the model (≈1 s the first time). Safe to call repeatedly / from a background thread. */
    fun ensureLoaded(): Boolean {
        if (spotter != null) return true
        if (failed || !isAvailable) return false
        synchronized(lock) {
            if (spotter != null) return true
            if (failed) return false
            return try {
                val dir = modelDir()
                val transducer = OnlineTransducerModelConfig.builder()
                    .setEncoder(File(dir, "encoder.int8.onnx").absolutePath)
                    .setDecoder(File(dir, "decoder.onnx").absolutePath)
                    .setJoiner(File(dir, "joiner.int8.onnx").absolutePath)
                    .build()
                val model = OnlineModelConfig.builder()
                    .setTransducer(transducer)
                    .setTokens(File(dir, "tokens.txt").absolutePath)
                    .setNumThreads(2)
                    .setProvider("cpu")
                    .setDebug(false)
                    .build()
                val config = KeywordSpotterConfig.builder()
                    .setFeatureConfig(FeatureConfig.builder().setSampleRate(16_000).setFeatureDim(80).build())
                    .setOnlineModelConfig(model)
                    .setMaxActivePaths(4)
                    .setKeywordsFile(File(dir, "keywords.txt").absolutePath)
                    .setKeywordsScore(2.0f)
                    .setKeywordsThreshold(0.20f)
                    .setNumTrailingBlanks(1)
                    .build()
                spotter = KeywordSpotter(config)
                true
            } catch (t: Throwable) {
                failed = true
                System.err.println("Aegin wake-word spotter unavailable: ${t.message}")
                false
            }
        }
    }

    fun createStream(): OnlineStream? = if (ensureLoaded()) runCatching { spotter?.createStream() }.getOrNull() else null

    /** Feeds 16 kHz mono float samples; returns the matched keyword tag ("Aegin", "Hey_Aegin", …) or null. */
    fun feed(stream: OnlineStream, samples: FloatArray): String? {
        val kws = spotter ?: return null
        return runCatching {
            stream.acceptWaveform(samples, 16_000)
            while (kws.isReady(stream)) kws.decode(stream)
            val keyword = kws.getResult(stream).keyword.trim()
            if (keyword.isNotEmpty()) {
                kws.reset(stream)
                keyword
            } else null
        }.getOrNull()
    }

    fun release(stream: OnlineStream?) {
        runCatching { stream?.release() }
    }
}

/** Silero neural voice-activity detector on desktop; the ~0.6 MB MIT-licensed model downloads on first use. */
internal object DesktopSileroVad {
    private const val URL_STR = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
    private const val MIN_VALID = 200_000L
    const val WINDOW = 512
    const val THRESHOLD = 0.5f

    fun modelFile(): File = File(File(aeginHome(), "models/vad").apply { mkdirs() }, "silero_vad.onnx")
    fun isModelReady(): Boolean = modelFile().let { it.exists() && it.length() >= MIN_VALID }

    /** Blocking. Downloads if needed, then verifies the model loads. Returns (ok, errorMessage). */
    fun ensureModel(onStatus: (String) -> Unit): Pair<Boolean, String?> {
        val target = modelFile()
        if (!isModelReady()) {
            onStatus("Downloading neural voice detector…")
            val part = File(target.parentFile, "silero_vad.onnx.part")
            try {
                var url = URL(URL_STR)
                var conn: HttpURLConnection
                var hops = 0
                while (true) {
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        instanceFollowRedirects = true
                    }
                    val code = conn.responseCode
                    if (code in 300..399 && hops < 5) {
                        val loc = conn.getHeaderField("Location") ?: break
                        conn.disconnect()
                        url = URL(url, loc)
                        hops++
                        continue
                    }
                    if (code !in 200..299) {
                        conn.disconnect()
                        return false to "Voice detector download failed (HTTP $code)."
                    }
                    break
                }
                conn.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
                conn.disconnect()
                if (part.length() < MIN_VALID) {
                    part.delete()
                    return false to "Voice detector download was incomplete."
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) return false to "Could not save the voice detector model."
            } catch (e: Exception) {
                part.delete()
                return false to "Voice detector download failed: ${e.message ?: "network error"}"
            }
        }
        val probe = create()
        if (probe == null) {
            target.delete()
            return false to "Neural voice detector could not be loaded."
        }
        runCatching { probe.release() }
        return true to null
    }

    fun create(): Vad? {
        if (!isModelReady()) return null
        return runCatching {
            val silero = SileroVadModelConfig.builder()
                .setModel(modelFile().absolutePath)
                .setThreshold(THRESHOLD)
                .setMinSilenceDuration(0.25f)
                .setMinSpeechDuration(0.25f)
                .setWindowSize(WINDOW)
                .setMaxSpeechDuration(30f)
                .build()
            Vad(VadModelConfig.builder().setSileroVadModelConfig(silero).setSampleRate(16_000).setNumThreads(1).setProvider("cpu").setDebug(false).build())
        }.getOrNull()
    }
}
