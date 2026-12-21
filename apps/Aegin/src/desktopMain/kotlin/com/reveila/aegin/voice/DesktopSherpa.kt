package com.reveila.aegin.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.reveila.voice.PersonalWakeWordAdapter
import com.reveila.voice.WakeAdaptationOutcome
import java.io.File
import java.util.concurrent.Executors

private fun aeginHome(): File = File(System.getProperty("user.home"), ".aegin").apply { mkdirs() }

/**
 * On-device wake-word spotting (Sherpa-ONNX streaming keyword spotter) on the desktop JVM,
 * with on-device speaker accent adaptation via the same bundled Zipformer model's BPE decoder.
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
    @Volatile private var bpeRecognizer: OnlineRecognizer? = null
    @Volatile private var failed = false
    @Volatile private var personalLoaded = false
    @Volatile private var validTokens: Set<String> = emptySet()
    @Volatile private var builtInBpeKeys: Set<String> = emptySet()
    private val lock = Any()
    private val recLock = Any()
    private val adaptExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aegin-desktop-kws-adapt").apply { isDaemon = true }
    }

    private fun modelDir(): File {
        val dir = File(aeginHome(), "models/kws-1.13.8").apply { mkdirs() }
        for (name in files) {
            val target = File(dir, name)
            val url = DesktopWakeWordSpotter::class.java.getResource(RES + name) ?: continue
            url.openStream().use { input ->
                val bytes = input.readBytes()
                val needsWrite = !target.exists() ||
                    target.length() != bytes.size.toLong() ||
                    (bytes.size < 65_536 && !target.readBytes().contentEquals(bytes))
                if (needsWrite) target.writeBytes(bytes)
            }
        }
        return dir
    }

    private fun personalFile(): File = File(File(aeginHome(), "models/kws-1.13.8").apply { mkdirs() }, "personal_keywords.txt")

    private fun ensureVocabAndPersonalLoaded(dir: File = modelDir()) {
        if (validTokens.isEmpty()) {
            val tf = File(dir, "tokens.txt")
            if (tf.exists()) {
                validTokens = runCatching {
                    tf.readLines(Charsets.UTF_8)
                        .mapNotNull { it.trim().split(' ').firstOrNull()?.takeIf(String::isNotEmpty) }
                        .toSet()
                }.getOrDefault(emptySet())
            }
        }
        if (builtInBpeKeys.isEmpty()) {
            val kf = File(dir, "keywords.txt")
            if (kf.exists()) {
                builtInBpeKeys = runCatching {
                    kf.readLines(Charsets.UTF_8)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .map { line ->
                            line.split(' ')
                                .filter { it.isNotEmpty() && !it.startsWith(":") && !it.startsWith("#") && !it.startsWith("@") }
                                .joinToString(" ")
                        }
                        .filter { it.isNotEmpty() }
                        .toSet()
                }.getOrDefault(emptySet())
            }
        }
        if (!personalLoaded && validTokens.isNotEmpty()) {
            personalLoaded = true
            val pf = personalFile()
            if (pf.exists()) {
                runCatching {
                    PersonalWakeWordAdapter.loadSerialized(pf.readText(Charsets.UTF_8), validTokens)
                }
            }
        }
    }

    fun warmUpPersonalProfile() {
        if (!isAvailable) return
        runCatching { ensureVocabAndPersonalLoaded() }
    }

    private fun persistPersonalProfile() {
        runCatching {
            val pf = personalFile()
            val data = PersonalWakeWordAdapter.exportSerialized()
            if (data.isBlank()) {
                if (pf.exists()) pf.delete()
            } else {
                pf.writeText(data + "\n", Charsets.UTF_8)
            }
        }
    }

    fun clearPersonalProfile() {
        PersonalWakeWordAdapter.clearAll()
        runCatching { personalFile().delete() }
    }

    /** Loads the model (≈1 s the first time). Safe to call repeatedly / from a background thread. */
    fun ensureLoaded(): Boolean {
        if (spotter != null) {
            ensureVocabAndPersonalLoaded()
            return true
        }
        if (failed || !isAvailable) return false
        synchronized(lock) {
            if (spotter != null) return true
            if (failed) return false
            return try {
                val dir = modelDir()
                ensureVocabAndPersonalLoaded(dir)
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

    private fun ensureBpeRecognizer(): OnlineRecognizer? {
        bpeRecognizer?.let { return it }
        if (!isAvailable) return null
        synchronized(recLock) {
            bpeRecognizer?.let { return it }
            return runCatching {
                val dir = modelDir()
                ensureVocabAndPersonalLoaded(dir)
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
                OnlineRecognizer(
                    OnlineRecognizerConfig.builder()
                        .setFeatureConfig(FeatureConfig.builder().setSampleRate(16_000).setFeatureDim(80).build())
                        .setOnlineModelConfig(model)
                        .setDecodingMethod("greedy_search")
                        .build()
                ).also { bpeRecognizer = it }
            }.getOrNull()
        }
    }

    fun extractBpeTokens(pcm: FloatArray, sampleRate: Int = 16_000): List<String> {
        if (pcm.size < sampleRate / 5) return emptyList()
        val rec = ensureBpeRecognizer() ?: return emptyList()
        return runCatching {
            val stream = rec.createStream()
            try {
                stream.acceptWaveform(pcm, sampleRate)
                stream.inputFinished()
                while (rec.isReady(stream)) rec.decode(stream)
                rec.getResult(stream).tokens.toList()
            } finally {
                runCatching { stream.release() }
            }
        }.getOrDefault(emptyList())
    }

    fun observeConfirmedWakeAudio(pcm: FloatArray, spottedLabel: String) {
        if (pcm.isEmpty() || !isAvailable) return
        val copy = pcm.copyOf()
        adaptExecutor.execute {
            runCatching {
                ensureVocabAndPersonalLoaded()
                if (validTokens.isEmpty()) return@runCatching
                val tokens = extractBpeTokens(copy)
                if (tokens.isEmpty()) return@runCatching
                val outcome = PersonalWakeWordAdapter.observeConfirmedWakeTokens(
                    rawTokens = tokens,
                    validTokens = validTokens,
                    spottedLabel = spottedLabel,
                    builtInBpeKeys = builtInBpeKeys
                )
                if (outcome.newlyAdded) persistPersonalProfile()
            }
        }
    }

    fun enrollWakeWordAudio(pcm: FloatArray, targetLabel: String): WakeAdaptationOutcome {
        if (!isAvailable) {
            return WakeAdaptationOutcome(false, false, "", "", "Wake-word adaptation requires Windows x64 on desktop.", 0)
        }
        ensureVocabAndPersonalLoaded()
        val tokens = extractBpeTokens(pcm)
        val outcome = PersonalWakeWordAdapter.enrollFromRecognizerTokens(
            rawTokens = tokens,
            validTokens = validTokens,
            targetLabel = targetLabel,
            builtInBpeKeys = builtInBpeKeys
        )
        if (outcome.accepted) persistPersonalProfile()
        return outcome
    }

    fun createStream(): OnlineStream? {
        if (!ensureLoaded()) return null
        val extra = PersonalWakeWordAdapter.buildExtraKwsString(validTokens, sensitive = false)
        return runCatching {
            if (extra.isEmpty()) spotter?.createStream() else spotter?.createStream(extra)
        }.recoverCatching { spotter?.createStream() }.getOrNull()
    }

    /** Feeds 16 kHz mono float samples; returns the matched keyword tag ("Aegis", "Hey_Aegis", …) or null. */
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

    fun reset(stream: OnlineStream?) {
        val kws = spotter ?: return
        if (stream == null) return
        runCatching { kws.reset(stream) }
    }

    fun release(stream: OnlineStream?) {
        runCatching { stream?.release() }
    }
}

/**
 * Silero neural voice-activity detector on desktop. The ~0.6 MB MIT-licensed model is bundled directly in the app
 * resources (`/vad/silero_vad.onnx`, sourced from shared repo-root `assets/vad/`), extracted once to `~/.aegin/models/vad`,
 * and runs 100% offline with zero network downloads.
 */
internal object DesktopSileroVad {
    private const val RES = "/vad/silero_vad.onnx"
    private const val MIN_VALID = 200_000L
    const val WINDOW = 512
    const val THRESHOLD = 0.5f

    fun modelFile(): File = File(File(aeginHome(), "models/vad").apply { mkdirs() }, "silero_vad.onnx")
    fun isModelReady(): Boolean = modelFile().let { it.exists() && it.length() >= MIN_VALID }

    private fun extractBundledModel(): Boolean {
        val url = DesktopSileroVad::class.java.getResource(RES) ?: return false
        val target = modelFile()
        return runCatching {
            url.openStream().use { input ->
                val bytes = input.readBytes()
                if (bytes.size < MIN_VALID) return false
                if (!target.exists() || target.length() != bytes.size.toLong()) {
                    target.writeBytes(bytes)
                }
            }
            true
        }.getOrDefault(false)
    }

    /** Blocking. Extracts the bundled model if needed, then verifies it loads cleanly (100% offline). */
    fun ensureModel(onStatus: (String) -> Unit): Pair<Boolean, String?> {
        if (!extractBundledModel() && !isModelReady()) {
            return false to "Bundled neural voice detector ($RES) is missing from this build."
        }
        val probe = create()
        if (probe == null) {
            return false to "Neural voice detector could not be loaded."
        }
        runCatching { probe.release() }
        return true to null
    }

    fun create(): Vad? {
        if (!isModelReady() && !extractBundledModel()) return null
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
