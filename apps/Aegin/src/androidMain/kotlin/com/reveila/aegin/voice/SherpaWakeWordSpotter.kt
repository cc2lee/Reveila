package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.reveila.voice.PersonalWakeWordAdapter
import com.reveila.voice.WakeAdaptationOutcome
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Executors

/**
 * Thread-safe Android wrapper around Sherpa-ONNX streaming KeywordSpotter (Zipformer 3.3M int8)
 * with on-device speaker accent adaptation via the same bundled Zipformer model's BPE decoder.
 */
object SherpaWakeWordSpotter {
    private const val TAG = "AeginKWS"
    private const val KWS_ASSET_DIR = "kws"
    private const val ENCODER_ASSET = "$KWS_ASSET_DIR/encoder.int8.onnx"
    private const val DECODER_ASSET = "$KWS_ASSET_DIR/decoder.onnx"
    private const val JOINER_ASSET = "$KWS_ASSET_DIR/joiner.int8.onnx"
    private const val TOKENS_ASSET = "$KWS_ASSET_DIR/tokens.txt"
    private const val KEYWORDS_ASSET = "$KWS_ASSET_DIR/keywords.txt"
    private const val KEYWORDS_BARGE_ASSET = "$KWS_ASSET_DIR/keywords_barge.txt"
    private const val PERSONAL_KEYWORDS_REL = "kws/personal_keywords.txt"

    private val initLock = Any()
    private val recognizerLock = Any()
    private val adaptExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "aegin-kws-adapt").apply { isDaemon = true }
    }

    @Volatile
    private var spotter: KeywordSpotter? = null
    @Volatile
    private var bargeSpotter: KeywordSpotter? = null
    private val sensitiveStreams: MutableSet<OnlineStream> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    @Volatile
    private var bpeRecognizer: OnlineRecognizer? = null
    @Volatile
    private var initFailed: Boolean = false
    @Volatile
    private var personalLoaded: Boolean = false
    @Volatile
    private var cachedValidTokens: Set<String> = emptySet()
    @Volatile
    private var cachedBuiltInBpeKeys: Set<String> = emptySet()

    fun hasBundledAssets(ctx: Context): Boolean {
        return runCatching {
            val entries = ctx.assets.list(KWS_ASSET_DIR)?.toSet().orEmpty()
            "encoder.int8.onnx" in entries &&
                "decoder.onnx" in entries &&
                "joiner.int8.onnx" in entries &&
                "tokens.txt" in entries &&
                "keywords.txt" in entries
        }.getOrDefault(false)
    }

    private fun personalFile(ctx: Context): File =
        File(ctx.filesDir, PERSONAL_KEYWORDS_REL).apply { parentFile?.mkdirs() }

    private fun ensureVocabAndPersonalLoaded(ctx: Context) {
        if (cachedValidTokens.isEmpty()) {
            cachedValidTokens = runCatching {
                ctx.assets.open(TOKENS_ASSET).bufferedReader(Charsets.UTF_8).use { br ->
                    br.lineSequence()
                        .mapNotNull { it.trim().split(' ').firstOrNull()?.takeIf(String::isNotEmpty) }
                        .toSet()
                }
            }.getOrDefault(emptySet())
        }
        if (cachedBuiltInBpeKeys.isEmpty()) {
            cachedBuiltInBpeKeys = runCatching {
                ctx.assets.open(KEYWORDS_ASSET).bufferedReader(Charsets.UTF_8).use { br ->
                    br.lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .map { line ->
                            line.split(' ')
                                .filter { it.isNotEmpty() && !it.startsWith(":") && !it.startsWith("#") && !it.startsWith("@") }
                                .joinToString(" ")
                        }
                        .filter { it.isNotEmpty() }
                        .toSet()
                }
            }.getOrDefault(emptySet())
        }
        if (!personalLoaded && cachedValidTokens.isNotEmpty()) {
            personalLoaded = true
            val f = personalFile(ctx)
            if (f.exists()) {
                runCatching {
                    PersonalWakeWordAdapter.loadSerialized(f.readText(Charsets.UTF_8), cachedValidTokens)
                    Log.i(TAG, "Loaded ${PersonalWakeWordAdapter.learnedCount()} personal wake-word pronunciation(s)")
                }
            }
        }
    }

    fun warmUpPersonalProfile(ctx: Context) {
        runCatching { ensureVocabAndPersonalLoaded(ctx) }
    }

    fun warmUpBargeIn(ctx: Context) {
        if (ensureInitialized(ctx)) {
            ensureBargeSpotter(ctx)
        }
    }

    private fun persistPersonalProfile(ctx: Context) {
        runCatching {
            val f = personalFile(ctx)
            val data = PersonalWakeWordAdapter.exportSerialized()
            if (data.isBlank()) {
                if (f.exists()) f.delete()
            } else {
                f.writeText(data + "\n", Charsets.UTF_8)
            }
        }.onFailure { Log.w(TAG, "Failed to persist personal wake-word profile", it) }
    }

    fun clearPersonalProfile(ctx: Context) {
        PersonalWakeWordAdapter.clearAll()
        runCatching { personalFile(ctx).delete() }
        Log.i(TAG, "Cleared personal wake-word pronunciations")
    }

    fun ensureInitialized(ctx: Context): Boolean {
        ensureVocabAndPersonalLoaded(ctx)
        if (spotter != null) return true
        if (initFailed) return false
        synchronized(initLock) {
            if (spotter != null) return true
            if (initFailed) return false
            return try {
                val transducer = OnlineTransducerModelConfig(
                    encoder = ENCODER_ASSET,
                    decoder = DECODER_ASSET,
                    joiner = JOINER_ASSET
                )
                val modelConfig = OnlineModelConfig(
                    transducer = transducer,
                    tokens = TOKENS_ASSET,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
                val featConfig = FeatureConfig(
                    sampleRate = 16000,
                    featureDim = 80
                )
                val kwsConfig = KeywordSpotterConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                    maxActivePaths = 16,
                    keywordsFile = KEYWORDS_ASSET,
                    keywordsScore = 2.0f,
                    keywordsThreshold = 0.20f,
                    numTrailingBlanks = 1
                )
                spotter = KeywordSpotter(ctx.assets, kwsConfig)
                Log.i(TAG, "Sherpa KeywordSpotter initialized successfully (paths=16, score=2.0, threshold=0.20, personal=${PersonalWakeWordAdapter.learnedCount()})")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize Sherpa KeywordSpotter", t)
                initFailed = true
                false
            }
        }
    }

    /**
     * Dedicated sensitive barge-in spotter with higher keyword boost and lower threshold on the
     * single clean keyword list (122 lines instead of duplicating 244 competing paths on one beam).
     */
    private fun ensureBargeSpotter(ctx: Context): KeywordSpotter? {
        bargeSpotter?.let { return it }
        synchronized(initLock) {
            bargeSpotter?.let { return it }
            return runCatching {
                val transducer = OnlineTransducerModelConfig(
                    encoder = ENCODER_ASSET,
                    decoder = DECODER_ASSET,
                    joiner = JOINER_ASSET
                )
                val modelConfig = OnlineModelConfig(
                    transducer = transducer,
                    tokens = TOKENS_ASSET,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
                val featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80)
                val hasBargeFile = runCatching {
                    ctx.assets.list(KWS_ASSET_DIR)?.contains("keywords_barge.txt") == true
                }.getOrDefault(false)
                val cfg = KeywordSpotterConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                    maxActivePaths = 16,
                    // Always pass a valid asset path (Sherpa C++ aborts on empty keywordsFile!).
                    keywordsFile = if (hasBargeFile) KEYWORDS_BARGE_ASSET else KEYWORDS_ASSET,
                    keywordsScore = 2.2f,
                    keywordsThreshold = 0.18f,
                    numTrailingBlanks = 1
                )
                KeywordSpotter(ctx.assets, cfg).also {
                    bargeSpotter = it
                    Log.i(TAG, "Sherpa barge-in KeywordSpotter initialized (file=${cfg.keywordsFile}, paths=16)")
                }
            }.onFailure { Log.w(TAG, "Dedicated barge-in KeywordSpotter init failed; using primary spotter", it) }.getOrNull()
        }
    }

    private fun ensureBpeRecognizer(ctx: Context): OnlineRecognizer? {
        bpeRecognizer?.let { return it }
        synchronized(recognizerLock) {
            bpeRecognizer?.let { return it }
            return runCatching {
                val transducer = OnlineTransducerModelConfig(
                    encoder = ENCODER_ASSET,
                    decoder = DECODER_ASSET,
                    joiner = JOINER_ASSET
                )
                val modelConfig = OnlineModelConfig(
                    transducer = transducer,
                    tokens = TOKENS_ASSET,
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                )
                val featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80)
                val recConfig = OnlineRecognizerConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search"
                )
                OnlineRecognizer(ctx.assets, recConfig).also { bpeRecognizer = it }
            }.onFailure { Log.w(TAG, "Failed to initialize Zipformer BPE recognizer for adaptation", it) }.getOrNull()
        }
    }

    /** Decodes a short 16 kHz float PCM clip into raw Zipformer BPE tokens using the bundled KWS model. */
    fun extractBpeTokens(ctx: Context, pcm: FloatArray, sampleRate: Int = 16000): List<String> {
        if (pcm.size < sampleRate / 5) return emptyList()
        val rec = ensureBpeRecognizer(ctx) ?: return emptyList()
        return runCatching {
            val stream = rec.createStream()
            try {
                stream.acceptWaveform(pcm, sampleRate)
                stream.inputFinished()
                while (rec.isReady(stream)) {
                    rec.decode(stream)
                }
                rec.getResult(stream).tokens.toList()
            } finally {
                runCatching { stream.release() }
            }
        }.onFailure { Log.w(TAG, "Zipformer BPE extraction failed", it) }.getOrDefault(emptyList())
    }

    /**
     * Passively observes a confirmed wake-word audio window on a background thread and promotes recurring
     * speaker-specific BPE variants into the persistent personal wake-word list.
     */
    fun observeConfirmedWakeAudio(ctx: Context, pcm: FloatArray, spottedLabel: String) {
        if (pcm.isEmpty()) return
        if (spottedLabel.endsWith("_Stop") || spottedLabel.endsWith("_Listen")) return
        val appCtx = ctx.applicationContext
        val copy = pcm.copyOf()
        adaptExecutor.execute {
            runCatching {
                ensureVocabAndPersonalLoaded(appCtx)
                if (cachedValidTokens.isEmpty()) return@runCatching
                val tokens = extractBpeTokens(appCtx, copy)
                if (tokens.isEmpty()) return@runCatching
                val outcome = PersonalWakeWordAdapter.observeConfirmedWakeTokens(
                    rawTokens = tokens,
                    validTokens = cachedValidTokens,
                    spottedLabel = spottedLabel,
                    builtInBpeKeys = cachedBuiltInBpeKeys
                )
                if (outcome.newlyAdded) {
                    persistPersonalProfile(appCtx)
                    Log.i(TAG, "${outcome.message} [${outcome.bpeSequence}] (total=${outcome.totalLearned})")
                }
            }
        }
    }

    /**
     * Explicitly enrolls a recorded spoken wake-word sample (blocking; call on a worker thread).
     */
    fun enrollWakeWordAudio(ctx: Context, pcm: FloatArray, targetLabel: String): WakeAdaptationOutcome {
        val appCtx = ctx.applicationContext
        ensureVocabAndPersonalLoaded(appCtx)
        if (!hasBundledAssets(appCtx) || cachedValidTokens.isEmpty()) {
            return WakeAdaptationOutcome(false, false, "", "", "Wake-word model assets are unavailable.", 0)
        }
        val tokens = extractBpeTokens(appCtx, pcm)
        val outcome = PersonalWakeWordAdapter.enrollFromRecognizerTokens(
            rawTokens = tokens,
            validTokens = cachedValidTokens,
            targetLabel = targetLabel,
            builtInBpeKeys = cachedBuiltInBpeKeys
        )
        if (outcome.accepted) {
            persistPersonalProfile(appCtx)
            Log.i(TAG, "Enrolled personal wake word: ${outcome.message} [${outcome.bpeSequence}]")
        }
        return outcome
    }

    /**
     * Creates a decoding stream merging built-in `keywords.txt` with any user-learned personal pronunciations.
     * [sensitive] streams (used while Aegis is speaking) run on the dedicated barge-in spotter with higher
     * boost, lower threshold, and wider beam — without duplicating the 122 base keywords.
     */
    fun createStream(ctx: Context, sensitive: Boolean = false): OnlineStream? {
        if (!ensureInitialized(ctx)) return null
        // Keep personal variants at normal sensitivity during barge-in so short learned fragments
        // (like "REVEAL") don't false-trigger on Aegis's own TTS speech.
        val personal = PersonalWakeWordAdapter.buildExtraKwsString(cachedValidTokens, sensitive = false)
        val targetSpotter = if (sensitive) (ensureBargeSpotter(ctx) ?: spotter) else spotter
        val useDedicatedBarge = sensitive && targetSpotter === bargeSpotter && targetSpotter != null
        val extraKeywords = if (sensitive && !useDedicatedBarge) {
            val base = sensitiveKeywords(ctx)
            listOf(base, personal).filter { it.isNotEmpty() }.joinToString("/")
        } else {
            personal
        }
        val stream = runCatching { targetSpotter?.createStream(extraKeywords) }
            .recoverCatching {
                Log.w(TAG, "KWS createStream with personal keywords fell back to defaults")
                targetSpotter?.createStream("")
            }
            .onFailure { Log.e(TAG, "Failed to create KWS stream", it) }
            .getOrNull()
        if (stream != null && useDedicatedBarge) {
            sensitiveStreams.add(stream)
        }
        return stream
    }

    @Volatile private var cachedSensitiveKeywords: String? = null

    /**
     * Builds echo-hardened barge-in keywords:
     * - 3+ syllable distinctive phrases (`Hey_Aegis`, `Hey_Aegin`, `Reveila`, `Hey_Reveila`) get responsive
     *   boost/threshold (`:2.2 #0.18`).
     * - Bare 2-syllable `@Aegis` / `@Aegin` get stricter thresholds (`:1.8 #0.30`) and drop English
     *   homophone traps (`EACHES`, `EACHUS`, `EGES`, `EGY AND`, `AIDEN`) that false-trigger on TTS words
     *   like "reaches", "average", "edges", and "ages".
     */
    private fun sensitiveKeywords(ctx: Context): String {
        cachedSensitiveKeywords?.let { return it }
        val built = runCatching {
            ctx.assets.open(KEYWORDS_ASSET).bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .filterNot { line ->
                    val isBareShort = line.endsWith("@Aegis") || line.endsWith("@Aegin")
                    isBareShort && (
                        line.contains("E A CH") ||
                            line.contains("E G ES") ||
                            line.contains("E G Y") ||
                            line.contains("A ID EN") ||
                            line.contains("I G AN")
                        )
                }
                .joinToString("/") { line ->
                    val isBareShort = line.endsWith("@Aegis") || line.endsWith("@Aegin")
                    val score = if (isBareShort) ":1.8" else ":2.2"
                    val thr = if (isBareShort) "#0.30" else "#0.18"
                    line.replace(Regex(":\\d+(\\.\\d+)?"), score).replace(Regex("#\\d+(\\.\\d+)?"), thr)
                }
        }.getOrDefault("")
        cachedSensitiveKeywords = built
        return built
    }

    /**
     * Feeds 16kHz mono float PCM samples to the streaming KWS decoder.
     * Returns the matched keyword display tag (e.g. "Aegis", "Hey_Aegis", "Reveila") when spotted,
     * or null if no wake word was detected in this frame.
     */
    private fun spotterFor(stream: OnlineStream): KeywordSpotter? =
        if (sensitiveStreams.contains(stream)) (bargeSpotter ?: spotter) else spotter

    fun feedSamples(stream: OnlineStream, samples: FloatArray, sampleRate: Int = 16000): String? {
        val kws = spotterFor(stream) ?: return null
        return runCatching {
            stream.acceptWaveform(samples, sampleRate)
            while (kws.isReady(stream)) {
                kws.decode(stream)
            }
            val keyword = kws.getResult(stream).keyword.trim()
            if (keyword.isNotEmpty()) {
                Log.i(TAG, "KWS spotted wake word: $keyword")
                kws.reset(stream)
                keyword
            } else {
                null
            }
        }.onFailure { Log.e(TAG, "KWS feedSamples failed", it) }.getOrNull()
    }

    fun resetStream(stream: OnlineStream?) {
        if (stream == null) return
        val kws = spotterFor(stream) ?: return
        runCatching { kws.reset(stream) }
    }

    fun releaseStream(stream: OnlineStream?) {
        if (stream == null) return
        sensitiveStreams.remove(stream)
        runCatching { stream.release() }
    }
}
