package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Thread-safe Android wrapper around Sherpa-ONNX streaming KeywordSpotter (Zipformer 3.3M int8)
 * for the three fixed voice-command wake words (Reveila/Aegin/Aegis Listen | Stop | Resume).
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
    private const val KEYWORDS_BARGE_SENSITIVE_ASSET = "$KWS_ASSET_DIR/keywords_barge_sensitive.txt"

    private val initLock = Any()

    @Volatile
    private var spotter: KeywordSpotter? = null
    @Volatile
    private var bargeSpotter: KeywordSpotter? = null
    @Volatile
    private var bargeSensitiveSpotter: KeywordSpotter? = null
    private val sensitiveStreams: MutableSet<OnlineStream> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    private val bargeSensitiveStreams: MutableSet<OnlineStream> =
        Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    @Volatile
    private var initFailed: Boolean = false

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

    fun warmUpBargeIn(ctx: Context) {
        if (ensureInitialized(ctx)) {
            ensureBargeSpotter(ctx)
            ensureBargeSensitiveSpotter(ctx)
        }
    }

    fun ensureInitialized(ctx: Context): Boolean {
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
                Log.i(TAG, "Sherpa KeywordSpotter initialized successfully (paths=16, score=2.0, threshold=0.20)")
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

    /**
     * Extra-sensitive barge-in spotter used whenever the echo risk is low (TTS silent or ducked, AEC3
     * converged, or the built-in loudspeaker whose platform echo suppression keeps the residual low) —
     * lowers the detection bar so commands still land in a loud cabin or over speaker playback.
     */
    private fun ensureBargeSensitiveSpotter(ctx: Context): KeywordSpotter? {
        bargeSensitiveSpotter?.let { return it }
        synchronized(initLock) {
            bargeSensitiveSpotter?.let { return it }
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
                val entries = runCatching { ctx.assets.list(KWS_ASSET_DIR)?.toSet().orEmpty() }.getOrDefault(emptySet())
                val hasSensitive = "keywords_barge_sensitive.txt" in entries
                val hasBarge = "keywords_barge.txt" in entries
                val keywordsFile = when {
                    hasSensitive -> KEYWORDS_BARGE_SENSITIVE_ASSET
                    hasBarge -> KEYWORDS_BARGE_ASSET
                    else -> KEYWORDS_ASSET
                }
                val cfg = KeywordSpotterConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                    maxActivePaths = 16,
                    // Always pass a valid asset path (Sherpa C++ aborts on empty keywordsFile!).
                    keywordsFile = keywordsFile,
                    keywordsScore = 3.2f,
                    keywordsThreshold = 0.11f,
                    numTrailingBlanks = 1
                )
                KeywordSpotter(ctx.assets, cfg).also {
                    bargeSensitiveSpotter = it
                    Log.i(TAG, "Sherpa sensitive barge-in KeywordSpotter initialized (file=$keywordsFile, paths=16, score=3.2, threshold=0.11)")
                }
            }.onFailure { Log.w(TAG, "Sensitive barge-in KeywordSpotter init failed; using standard barge spotter", it) }.getOrNull()
        }
    }

    /**
     * Creates a decoding stream on the built-in command keywords (`keywords.txt` for standby,
     * `keywords_barge.txt` for the dedicated barge-in spotter when [sensitive] is true).
     */
    fun createStream(ctx: Context, sensitive: Boolean = false): OnlineStream? {
        if (!ensureInitialized(ctx)) return null
        val targetSpotter = if (sensitive) (ensureBargeSpotter(ctx) ?: spotter) else spotter
        val useDedicatedBarge = sensitive && targetSpotter === bargeSpotter && targetSpotter != null
        val stream = runCatching { targetSpotter?.createStream("") }
            .onFailure { Log.e(TAG, "Failed to create KWS stream", it) }
            .getOrNull()
        if (stream != null && useDedicatedBarge) {
            sensitiveStreams.add(stream)
        }
        return stream
    }

    /**
     * Creates a decoding stream on the extra-sensitive barge-in spotter (higher keyword boost, lower
     * threshold, `keywords_barge_sensitive.txt`). Falls back to the standard barge spotter when absent.
     */
    fun createSensitiveBargeStream(ctx: Context): OnlineStream? {
        if (!ensureInitialized(ctx)) return null
        val target = ensureBargeSensitiveSpotter(ctx) ?: ensureBargeSpotter(ctx) ?: spotter
        val stream = runCatching { target?.createStream("") }
            .onFailure { Log.e(TAG, "Failed to create sensitive barge KWS stream", it) }
            .getOrNull() ?: return null
        if (target != null && target === bargeSensitiveSpotter) {
            bargeSensitiveStreams.add(stream)
        } else if (target != null && target === bargeSpotter) {
            sensitiveStreams.add(stream)
        }
        return stream
    }

    @Volatile private var cachedSensitiveKeywords: String? = null

    /**
     * Builds echo-hardened barge-in keywords from `keywords.txt`, applying the responsive barge-in
     * boost/threshold (`:2.2 #0.18`) to every command keyword line.
     */
    private fun sensitiveKeywords(ctx: Context): String {
        cachedSensitiveKeywords?.let { return it }
        val built = runCatching {
            ctx.assets.open(KEYWORDS_ASSET).bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .joinToString("/") { line ->
                    line.replace(Regex(":\\d+(\\.\\d+)?"), ":2.2").replace(Regex("#\\d+(\\.\\d+)?"), "#0.18")
                }
        }.getOrDefault("")
        cachedSensitiveKeywords = built
        return built
    }

    /**
     * Feeds 16kHz mono float PCM samples to the streaming KWS decoder.
     * Returns the matched command label (e.g. "Aegis_Listen", "Aegin_Stop", "Reveila_Resume") when spotted,
     * or null if no wake command was detected in this frame.
     */
    private fun spotterFor(stream: OnlineStream): KeywordSpotter? = when {
        bargeSensitiveStreams.contains(stream) -> bargeSensitiveSpotter ?: bargeSpotter ?: spotter
        sensitiveStreams.contains(stream) -> bargeSpotter ?: spotter
        else -> spotter
    }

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
                VoiceSessionLog.i(TAG, "KWS spotted wake word: $keyword")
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
        bargeSensitiveStreams.remove(stream)
        runCatching { stream.release() }
    }
}
