package com.reveila.aegin.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Cross-platform (Android + Desktop JVM) offline wake-word engine built on the Apache-2.0
 * `openWakeWord` v0.5.1 backbone (`melspectrogram.onnx` + `embedding_model.onnx`) paired with
 * Aegin's custom multi-label ONNX classifier (`aegin_wakeword.onnx`).
 *
 * Unlike generic ASR keyword spotters, this classifier is trained specifically on Aegin's wake
 * phrases (`Hey_Aegis`, `Reveila`, `Aegis_Stop`, `Aegis_Listen`, `Aegin`) across diverse accents
 * and simulated loudspeaker double-talk, running in ~2 ms per 80 ms hop on CPU.
 */
internal class OpenWakeWordModel private constructor(
    private val env: OrtEnvironment,
    private val melSession: OrtSession,
    private val embSession: OrtSession,
    private val clfSession: OrtSession,
    val labels: List<String>
) : AutoCloseable {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val STEP_SAMPLES = 1_280           // 80 ms hop
        const val OVERLAP_SAMPLES = 352          // 352 + 1280 = 1632 -> exact 8 mel frames (matches batch extraction to 2e-6)
        const val MEL_CHUNK_SAMPLES = STEP_SAMPLES + OVERLAP_SAMPLES // 1632
        const val MEL_BINS = 32
        const val MEL_NEW_FRAMES = 8
        const val MEL_WINDOW_FRAMES = 76
        const val EMB_DIM = 96
        const val EMB_WINDOW_FRAMES = 16

        val DEFAULT_LABELS = listOf("Hey_Aegis", "Reveila", "Aegis_Stop", "Aegis_Listen", "Aegin")

        fun load(
            melModelBytes: ByteArray,
            embModelBytes: ByteArray,
            clfModelBytes: ByteArray,
            labels: List<String> = DEFAULT_LABELS,
            intraOpThreads: Int = 2
        ): OpenWakeWordModel {
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(intraOpThreads)
                setInterOpNumThreads(1)
            }
            var melSess: OrtSession? = null
            var embSess: OrtSession? = null
            var clfSess: OrtSession? = null
            try {
                melSess = env.createSession(melModelBytes, opts)
                embSess = env.createSession(embModelBytes, opts)
                clfSess = env.createSession(clfModelBytes, opts)
                return OpenWakeWordModel(env, melSess, embSess, clfSess, labels)
            } catch (t: Throwable) {
                runCatching { clfSess?.close() }
                runCatching { embSess?.close() }
                runCatching { melSess?.close() }
                throw t
            } finally {
                runCatching { opts.close() }
            }
        }
    }

    private val melInputName: String = melSession.inputNames.first()
    private val embInputName: String = embSession.inputNames.first()
    private val clfInputName: String = clfSession.inputNames.first()
    private val runLock = Any()

    // Precomputed silence mel frame (32) and silence embedding (96) so reset() initializes
    // the rolling buffers to true silence (enabling instant detection without a 2-second cold warmup).
    internal val silenceMelFrame: FloatArray
    internal val silenceEmbedding: FloatArray

    init {
        val zeroAudio = FloatArray(MEL_CHUNK_SAMPLES)
        val zeroMels = computeMel8Frames(zeroAudio)
        silenceMelFrame = FloatArray(MEL_BINS) { b -> zeroMels[b] }

        val fullZeroMel = FloatArray(MEL_WINDOW_FRAMES * MEL_BINS)
        for (f in 0 until MEL_WINDOW_FRAMES) {
            silenceMelFrame.copyInto(fullZeroMel, f * MEL_BINS)
        }
        silenceEmbedding = computeEmbedding(fullZeroMel)
    }

    fun createStream(
        threshold: Float = 0.60f,
        instantThreshold: Float = 0.84f,
        requiredConsecutiveFrames: Int = 2,
        cooldownChunks: Int = 15
    ): OpenWakeWordStream = OpenWakeWordStream(
        model = this,
        threshold = threshold,
        instantThreshold = instantThreshold,
        requiredConsecutiveFrames = requiredConsecutiveFrames,
        cooldownChunks = cooldownChunks
    )

    internal fun computeMel8Frames(pcm16Scale1632: FloatArray): FloatArray {
        val shape = longArrayOf(1L, pcm16Scale1632.size.toLong())
        synchronized(runLock) {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm16Scale1632), shape).use { input ->
                melSession.run(mapOf(melInputName to input)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val fb = outTensor.floatBuffer
                    val count = fb.remaining()
                    val raw = FloatArray(count)
                    fb.get(raw)
                    // Expected 8 * 32 = 256 floats; apply official openWakeWord scaling (x / 10 + 2).
                    val need = MEL_NEW_FRAMES * MEL_BINS
                    val out = FloatArray(need)
                    val srcStart = max(0, count - need)
                    val copyLen = minOf(need, count)
                    for (i in 0 until copyLen) {
                        out[i] = raw[srcStart + i] / 10.0f + 2.0f
                    }
                    return out
                }
            }
        }
    }

    internal fun computeEmbedding(melWindow76x32: FloatArray): FloatArray {
        val shape = longArrayOf(1L, MEL_WINDOW_FRAMES.toLong(), MEL_BINS.toLong(), 1L)
        synchronized(runLock) {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(melWindow76x32), shape).use { input ->
                embSession.run(mapOf(embInputName to input)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val fb = outTensor.floatBuffer
                    val out = FloatArray(EMB_DIM)
                    val copyLen = minOf(EMB_DIM, fb.remaining())
                    fb.get(out, 0, copyLen)
                    return out
                }
            }
        }
    }

    internal fun computeProbabilities(embWindow16x96: FloatArray): FloatArray {
        val shape = longArrayOf(1L, EMB_WINDOW_FRAMES.toLong(), EMB_DIM.toLong())
        synchronized(runLock) {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(embWindow16x96), shape).use { input ->
                clfSession.run(mapOf(clfInputName to input)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val fb = outTensor.floatBuffer
                    val out = FloatArray(fb.remaining())
                    fb.get(out)
                    return out
                }
            }
        }
    }

    override fun close() {
        runCatching { clfSession.close() }
        runCatching { embSession.close() }
        runCatching { melSession.close() }
    }
}

/**
 * Stateful streaming wake-word detector backed by a shared [OpenWakeWordModel].
 *
 * Accepts arbitrary-length 16 kHz mono float PCM frames in `[-1.0f, 1.0f]`, steps internally
 * every 1280 samples (80 ms) with exact 352-sample STFT overlap, and returns the matched
 * wake-word label (`Hey_Aegis`, `Reveila`, `Aegis_Stop`, `Aegis_Listen`, `Aegin`) on trigger.
 */
internal class OpenWakeWordStream(
    private val model: OpenWakeWordModel,
    var threshold: Float = 0.60f,
    var instantThreshold: Float = 0.84f,
    var requiredConsecutiveFrames: Int = 2,
    var cooldownChunks: Int = 15
) {
    private val pending = FloatArray(OpenWakeWordModel.STEP_SAMPLES)
    private var pendingFill = 0
    private val overlapTail = FloatArray(OpenWakeWordModel.OVERLAP_SAMPLES)
    private val melInputBuf = FloatArray(OpenWakeWordModel.MEL_CHUNK_SAMPLES)
    private val melRing = FloatArray(OpenWakeWordModel.MEL_WINDOW_FRAMES * OpenWakeWordModel.MEL_BINS)
    private val embRing = FloatArray(OpenWakeWordModel.EMB_WINDOW_FRAMES * OpenWakeWordModel.EMB_DIM)
    private val consecutiveHits = IntArray(model.labels.size)
    private var cooldownRemaining = 0

    @Volatile var lastMaxProb: Float = 0f
        private set
    @Volatile var lastTopLabel: String = ""
        private set

    init {
        reset()
    }

    fun reset() {
        pendingFill = 0
        overlapTail.fill(0f)
        for (f in 0 until OpenWakeWordModel.MEL_WINDOW_FRAMES) {
            model.silenceMelFrame.copyInto(melRing, f * OpenWakeWordModel.MEL_BINS)
        }
        for (f in 0 until OpenWakeWordModel.EMB_WINDOW_FRAMES) {
            model.silenceEmbedding.copyInto(embRing, f * OpenWakeWordModel.EMB_DIM)
        }
        consecutiveHits.fill(0)
        cooldownRemaining = 0
        lastMaxProb = 0f
        lastTopLabel = ""
    }

    /**
     * Feeds 16 kHz mono float samples in `[-1f, 1f]`.
     * Returns the detected wake-word label if triggered on this block, or null otherwise.
     */
    fun acceptSamples(samples: FloatArray, length: Int = samples.size): String? {
        var offset = 0
        var detected: String? = null
        while (offset < length) {
            val take = minOf(length - offset, OpenWakeWordModel.STEP_SAMPLES - pendingFill)
            for (i in 0 until take) {
                pending[pendingFill + i] = (samples[offset + i] * 32767f).coerceIn(-32767f, 32767f)
            }
            pendingFill += take
            offset += take

            if (pendingFill == OpenWakeWordModel.STEP_SAMPLES) {
                val hit = processStep()
                if (hit != null && detected == null) {
                    detected = hit
                }
                pendingFill = 0
            }
        }
        return detected
    }

    private fun processStep(): String? {
        // Assemble [352 overlap samples | 1280 new samples]
        overlapTail.copyInto(melInputBuf, 0)
        pending.copyInto(melInputBuf, OpenWakeWordModel.OVERLAP_SAMPLES)
        // Update overlap tail with the trailing 352 samples of this step
        pending.copyInto(
            overlapTail,
            destinationOffset = 0,
            startIndex = OpenWakeWordModel.STEP_SAMPLES - OpenWakeWordModel.OVERLAP_SAMPLES,
            endIndex = OpenWakeWordModel.STEP_SAMPLES
        )

        // 1. Mel spectrogram (8 new frames x 32 bins)
        val newMels = model.computeMel8Frames(melInputBuf)
        val shiftMel = OpenWakeWordModel.MEL_NEW_FRAMES * OpenWakeWordModel.MEL_BINS
        val keepMel = melRing.size - shiftMel
        System.arraycopy(melRing, shiftMel, melRing, 0, keepMel)
        System.arraycopy(newMels, 0, melRing, keepMel, shiftMel)

        // 2. Speech embedding (1 new 96-dim vector)
        val newEmb = model.computeEmbedding(melRing)
        val shiftEmb = OpenWakeWordModel.EMB_DIM
        val keepEmb = embRing.size - shiftEmb
        System.arraycopy(embRing, shiftEmb, embRing, 0, keepEmb)
        System.arraycopy(newEmb, 0, embRing, keepEmb, shiftEmb)

        // 3. Custom wake-word classifier probabilities
        val probs = model.computeProbabilities(embRing)
        val n = minOf(probs.size, model.labels.size)
        var bestIdx = -1
        var bestProb = 0f
        for (i in 0 until n) {
            if (probs[i] > bestProb) {
                bestProb = probs[i]
                bestIdx = i
            }
        }
        lastMaxProb = bestProb
        lastTopLabel = if (bestIdx >= 0) model.labels[bestIdx] else ""

        if (cooldownRemaining > 0) {
            cooldownRemaining--
            consecutiveHits.fill(0)
            return null
        }

        var winnerIdx = -1
        var winnerProb = 0f
        for (i in 0 until n) {
            val p = probs[i]
            if (p >= instantThreshold) {
                if (p > winnerProb) {
                    winnerProb = p
                    winnerIdx = i
                }
            } else if (p >= threshold) {
                consecutiveHits[i]++
                if (consecutiveHits[i] >= requiredConsecutiveFrames && p > winnerProb) {
                    winnerProb = p
                    winnerIdx = i
                }
            } else {
                consecutiveHits[i] = 0
            }
        }

        if (winnerIdx >= 0) {
            consecutiveHits.fill(0)
            cooldownRemaining = cooldownChunks
            return model.labels[winnerIdx]
        }
        return null
    }
}
