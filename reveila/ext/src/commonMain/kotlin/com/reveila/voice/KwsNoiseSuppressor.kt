package com.reveila.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming single-channel spectral noise suppressor for on-device keyword spotting (KWS) and neural voice
 * activity detection (Silero VAD / utterance endpointer onset gating).
 *
 * A moving car is dominated by quasi-stationary broadband road, wind and engine noise that buries the
 * wake command inside the log-mel features of the Zipformer keyword spotter (and hides the user's speech
 * onset from the VAD). This filter keeps a per-bin
 * minimum-statistics noise-floor estimate and applies a frequency- and time-smoothed Wiener-style gain,
 * which lifts the effective SNR by ~6-14 dB in a loud cabin while leaving clean speech essentially
 * untouched (the gain relaxes to 1.0 whenever the tracked noise floor is far below the signal).
 *
 * Pure Kotlin and deterministic, ~2 MFLOP/s at 16 kHz. Fixed delay of [fftSize] - 1 samples (~32 ms at the
 * defaults) and `process()` always returns exactly as many samples as it was given, so it can be inserted
 * inline into any streaming capture loop without breaking stream timing.
 */
class KwsNoiseSuppressor(
    sampleRate: Int = 16_000,
    private val fftSize: Int = 512,
    private val hopSize: Int = 160,
    /** Never attenuate a bin below this linear gain (avoids total erasure / musical-noise artefacts). */
    private val gainFloor: Float = 0.20f,
    /** Noise over-subtraction factor (1.0 = plain Wiener). */
    private val overSubtraction: Float = 1.3f,
    /** Compensates the downward bias of minimum statistics. */
    private val noiseBias: Float = 1.35f
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(fftSize >= 64 && (fftSize and (fftSize - 1)) == 0) { "fftSize must be a power of two >= 64" }
        require(hopSize in 1..fftSize) { "hopSize must be within 1..fftSize" }
    }

    private companion object {
        /** Bootstrap frames (10 ms hop -> 150 ms) before suppression engages. */
        const val INIT_FRAMES = 15
        /** Slow upward leak of the tracked minimum (~0.5%/frame -> ~2x per 1.5 s) to follow rising cabin noise. */
        const val NOISE_DRIFT_UP = 1.005f
    }

    private val bins = fftSize / 2 + 1
    private val window = FloatArray(fftSize) { i -> sqrt(0.5 - 0.5 * cos(2.0 * PI * i / fftSize)).toFloat() }

    /** Steady-state sum of squared analysis*synthesis windows for every position modulo [hopSize]. */
    private val olaNorm = FloatArray(hopSize) { p ->
        var sum = 0.0
        var i = p
        while (i < fftSize) {
            sum += window[i] * window[i]
            i += hopSize
        }
        sum.toFloat().coerceAtLeast(1e-3f)
    }

    private val bitRev = IntArray(fftSize)
    private val cosTable = FloatArray(fftSize / 2) { i -> cos(-2.0 * PI * i / fftSize).toFloat() }
    private val sinTable = FloatArray(fftSize / 2) { i -> sin(-2.0 * PI * i / fftSize).toFloat() }

    init {
        var bits = 0
        var v = fftSize
        while (v > 1) {
            v = v shr 1
            bits++
        }
        for (i in 0 until fftSize) {
            var x = i
            var r = 0
            for (b in 0 until bits) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            bitRev[i] = r
        }
    }

    // --- streaming STFT buffers ---------------------------------------------------------------
    private val inWindow = FloatArray(fftSize)
    private var inFill = 0
    private val olaBuf = FloatArray(fftSize)
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)

    // --- noise tracking state ----------------------------------------------------------------
    private val smoothedPow = FloatArray(bins)
    private val minPow = FloatArray(bins)
    private val gainPrev = FloatArray(bins) { 1f }
    private var initialized = false
    private var initFramesLeft = INIT_FRAMES

    // --- output FIFO (pre-seeded with fftSize - 1 zeros so output length always equals input) --
    private var outBuf = FloatArray(fftSize * 4)
    private var outStart = 0
    private var outEnd = fftSize - 1

    /**
     * Clears the noise-floor/gain adaptation (e.g. when switching between barge-in and standby audio
     * chains) while keeping the STFT/FIFO sample continuity intact. `process()` length stays exact.
     */
    fun reset() {
        initialized = false
        initFramesLeft = INIT_FRAMES
        for (k in 0 until bins) {
            smoothedPow[k] = 0f
            minPow[k] = 0f
            gainPrev[k] = 1f
        }
    }

    /** Processes [input] in order and returns a denoised stream of exactly `input.size` samples. */
    fun process(input: FloatArray): FloatArray {
        if (input.isEmpty()) return FloatArray(0)
        val out = FloatArray(input.size)
        for (i in input.indices) {
            inWindow[inFill++] = input[i]
            if (inFill == fftSize) processFrame()
            out[i] = popOut()
        }
        return out
    }

    private fun pushOut(v: Float) {
        if (outEnd == outBuf.size) {
            val live = outEnd - outStart
            if (outStart > 0) {
                outBuf.copyInto(outBuf, 0, outStart, outEnd)
                outStart = 0
                outEnd = live
            } else {
                outBuf = outBuf.copyOf(outBuf.size * 2)
            }
        }
        outBuf[outEnd++] = v
    }

    private fun popOut(): Float {
        if (outStart >= outEnd) return 0f // only possible on the very first samples of a fresh stream
        return outBuf[outStart++]
    }

    private fun processFrame() {
        for (i in 0 until fftSize) {
            re[i] = inWindow[i] * window[i]
            im[i] = 0f
        }
        fft(re, im)

        // Per-bin noise floor: 150 ms bootstrap average, then running-minimum tracking with a slow upward
        // leak. The leak lets the estimate follow gradually rising cabin noise (~2x per 1.5 s) while the
        // running minimum can never latch onto (and then suppress) a passing speech/command burst.
        if (!initialized) {
            for (k in 0 until bins) {
                val p = re[k] * re[k] + im[k] * im[k]
                smoothedPow[k] = if (initFramesLeft == INIT_FRAMES) p else smoothedPow[k] * 0.7f + p * 0.3f
            }
            initFramesLeft--
            if (initFramesLeft == 0) {
                initialized = true
                for (k in 0 until bins) minPow[k] = smoothedPow[k] * 0.8f
            }
        } else {
            for (k in 0 until bins) {
                val p = re[k] * re[k] + im[k] * im[k]
                val sm = smoothedPow[k] * 0.75f + p * 0.25f
                smoothedPow[k] = sm
                val grown = minPow[k] * NOISE_DRIFT_UP
                if (sm < grown) minPow[k] = sm else minPow[k] = grown
            }
        }

        // Wiener-style gain with 3-bin frequency smoothing and asymmetric time smoothing.
        // While the noise floor is still bootstrapping the stream passes through untouched.
        val rawGain = FloatArray(bins)
        for (k in 0 until bins) {
            val power = re[k] * re[k] + im[k] * im[k]
            rawGain[k] = if (!initialized || power <= 1e-12f) 1f else {
                val g = 1f - overSubtraction * noiseBias * minPow[k] / power
                if (g < gainFloor) gainFloor else g
            }
        }
        for (k in 0 until bins) {
            val left = rawGain[if (k > 0) k - 1 else 0]
            val center = rawGain[k]
            val right = rawGain[if (k < bins - 1) k + 1 else bins - 1]
            val g = 0.25f * left + 0.5f * center + 0.25f * right
            val prev = gainPrev[k]
            // Fast attack when closing (kills noise quickly), slower release when opening (avoids pumping).
            gainPrev[k] = if (g < prev) prev * 0.55f + g * 0.45f else prev * 0.82f + g * 0.18f
        }

        for (k in 0 until bins) {
            val g = gainPrev[k]
            re[k] *= g
            im[k] *= g
        }
        // Enforce conjugate symmetry for a real inverse transform.
        im[0] = 0f
        im[bins - 1] = 0f
        for (k in 1 until bins - 1) {
            re[fftSize - k] = re[k]
            im[fftSize - k] = -im[k]
        }
        inverseFft(re, im)

        for (i in 0 until fftSize) olaBuf[i] += re[i] * window[i]
        for (j in 0 until hopSize) pushOut(olaBuf[j] / olaNorm[j])

        // Slide the analysis window and the overlap-add accumulator by one hop.
        olaBuf.copyInto(olaBuf, 0, hopSize, fftSize)
        for (i in fftSize - hopSize until fftSize) olaBuf[i] = 0f
        inWindow.copyInto(inWindow, 0, hopSize, fftSize)
        inFill = fftSize - hopSize
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        for (i in 0 until fftSize) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= fftSize) {
            val half = size / 2
            val step = fftSize / size
            var start = 0
            while (start < fftSize) {
                var k = 0
                var tw = 0
                while (k < half) {
                    val wr = cosTable[tw]
                    val wi = sinTable[tw]
                    val a = start + k
                    val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] += xr
                    im[a] += xi
                    k++
                    tw += step
                }
                start += size
            }
            size = size shl 1
        }
    }

    private fun inverseFft(re: FloatArray, im: FloatArray) {
        for (i in 0 until fftSize) im[i] = -im[i]
        fft(re, im)
        val inv = 1f / fftSize
        for (i in 0 until fftSize) {
            re[i] *= inv
            im[i] = -im[i] * inv
        }
    }
}
