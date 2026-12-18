package com.reveila.aegin.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Thread-safe Android wrapper around Sherpa-ONNX streaming KeywordSpotter (Zipformer 3.3M int8).
 * Spots custom phonetic wake words ("Aegin", "Aegi", "Hey Aegin", "Hey Aegi") directly on
 * 16kHz PCM audio frames in ~200ms at <2% CPU without requiring network access or general STT.
 */
object SherpaWakeWordSpotter {
    private const val TAG = "AeginKWS"
    private const val KWS_ASSET_DIR = "kws"
    private const val ENCODER_ASSET = "$KWS_ASSET_DIR/encoder.int8.onnx"
    private const val DECODER_ASSET = "$KWS_ASSET_DIR/decoder.onnx"
    private const val JOINER_ASSET = "$KWS_ASSET_DIR/joiner.int8.onnx"
    private const val TOKENS_ASSET = "$KWS_ASSET_DIR/tokens.txt"
    private const val KEYWORDS_ASSET = "$KWS_ASSET_DIR/keywords.txt"

    private val initLock = Any()
    @Volatile
    private var spotter: KeywordSpotter? = null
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
                    maxActivePaths = 4,
                    keywordsFile = KEYWORDS_ASSET,
                    keywordsScore = 2.0f,
                    keywordsThreshold = 0.20f,
                    numTrailingBlanks = 1
                )
                spotter = KeywordSpotter(ctx.assets, kwsConfig)
                Log.i(TAG, "Sherpa KeywordSpotter initialized successfully (score=2.0, threshold=0.20)")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to initialize Sherpa KeywordSpotter", t)
                initFailed = true
                false
            }
        }
    }

    /**
     * Creates a decoding stream. [sensitive] streams (used while Aegin is speaking, where the user's voice competes
     * with echo-cancelled loudspeaker audio) use a higher keyword boost and lower trigger threshold than idle
     * listening; self-triggers are separately guarded against by the caller.
     */
    fun createStream(ctx: Context, sensitive: Boolean = false): OnlineStream? {
        if (!ensureInitialized(ctx)) return null
        val keywords = if (sensitive) sensitiveKeywords(ctx) else ""
        return runCatching { spotter?.createStream(keywords) }
            .recoverCatching { spotter?.createStream("") }
            .onFailure { Log.e(TAG, "Failed to create KWS stream", it) }
            .getOrNull()
    }

    @Volatile private var cachedSensitiveKeywords: String? = null

    private fun sensitiveKeywords(ctx: Context): String {
        cachedSensitiveKeywords?.let { return it }
        val built = runCatching {
            ctx.assets.open(KEYWORDS_ASSET).bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .joinToString("/") { line ->
                    line.replace(Regex(":\\d+(\\.\\d+)?"), ":2.8").replace(Regex("#\\d+(\\.\\d+)?"), "#0.12")
                }
        }.getOrDefault("")
        cachedSensitiveKeywords = built
        return built
    }

    /**
     * Feeds 16kHz mono float PCM samples to the streaming KWS decoder.
     * Returns the matched keyword display tag (e.g. "Aegin", "Hey_Aegin", "Aegi") when spotted,
     * or null if no wake word was detected in this frame.
     */
    fun feedSamples(stream: OnlineStream, samples: FloatArray, sampleRate: Int = 16000): String? {
        val kws = spotter ?: return null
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

    fun releaseStream(stream: OnlineStream?) {
        if (stream == null) return
        runCatching { stream.release() }
    }
}
