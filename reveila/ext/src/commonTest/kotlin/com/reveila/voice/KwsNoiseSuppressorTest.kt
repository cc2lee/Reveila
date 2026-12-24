package com.reveila.voice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KwsNoiseSuppressorTest {

    private val sr = 16_000

    /** Deterministic pseudo-random noise (xorshift) so tests are reproducible across platforms. */
    private class Lcg(private var state: Int = 0x1234567) {
        fun nextFloat(): Float {
            state = state xor (state shl 13)
            state = state xor (state ushr 17)
            state = state xor (state shl 5)
            return ((state and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat()) * 2f - 1f
        }
    }

    /** Voice-like signal: harmonic stack with syllable-rate amplitude envelope. */
    private fun speechLike(ms: Int, f0: Double = 140.0, startAtMs: Int = 0, endAtMs: Int = ms): FloatArray {
        val n = sr * ms / 1000
        val out = FloatArray(n)
        val from = sr * startAtMs / 1000
        val to = sr * endAtMs / 1000
        for (i in from until minOf(to, n)) {
            val t = i.toDouble() / sr
            val syllable = 0.55 + 0.45 * sin(2.0 * PI * 3.5 * t)
            var v = 0.0
            for (h in 1..6) {
                v += sin(2.0 * PI * f0 * h * t + h) / h
            }
            out[i] = (0.28 * v * syllable).toFloat()
        }
        return out
    }

    private fun addNoise(signal: FloatArray, amplitude: Float, seed: Int = 0x1234567): FloatArray {
        val rng = Lcg(seed)
        return FloatArray(signal.size) { signal[it] + amplitude * rng.nextFloat() }
    }

    private fun rms(a: FloatArray, from: Int = 0, to: Int = a.size): Double {
        var sum = 0.0
        for (i in from until to) sum += a[i].toDouble() * a[i]
        return sqrt(sum / maxOf(1, to - from))
    }

    @Test
    fun outputLengthAlwaysMatchesInputForArbitraryChunking() {
        val sup = KwsNoiseSuppressor()
        val total = sr // 1 s
        val source = speechLike(1000)
        var consumed = 0
        for (chunk in intArrayOf(1, 7, 160, 333, 640, 1000, 1280, 63, 2000)) {
            if (consumed >= total) break
            val size = minOf(chunk, total - consumed)
            val input = source.copyOfRange(consumed, consumed + size)
            val output = sup.process(input)
            assertEquals(size, output.size, "chunk=$chunk output must be the same length as input")
            consumed += size
        }
        // Any remainder processed in one final odd chunk.
        if (consumed < total) {
            val output = sup.process(source.copyOfRange(consumed, total))
            assertEquals(total - consumed, output.size)
        }
    }

    @Test
    fun suppressesSteadyNoiseInLoudCabinWhileKeepingSpeech() {
        // 0.6 s of road-like noise only, then 0.8 s of speech-like bursts buried in the same noise at ~0 dB SNR.
        val noiseAmp = 0.05f
        val noiseOnly = addNoise(FloatArray(sr * 600 / 1000), noiseAmp)
        val speech = speechLike(800, f0 = 180.0)
        val speechInNoise = addNoise(speech, noiseAmp, seed = 0x2468ACE)
        val sup = KwsNoiseSuppressor()
        val outNoise = sup.process(noiseOnly)
        val outSpeech = sup.process(speechInNoise)

        // Steady noise (after bootstrap + filter delay) must be clearly attenuated.
        val inNoiseRms = rms(noiseOnly, sr * 300 / 1000, noiseOnly.size)
        val outNoiseRms = rms(outNoise, sr * 300 / 1000, outNoise.size)
        val noiseAttenDb = 20.0 * kotlin.math.log10(inNoiseRms / outNoiseRms)
        assertTrue(noiseAttenDb >= 6.0, "expected >= 6 dB steady-noise attenuation, got %.1f dB".format(noiseAttenDb))

        // Speech energy (high-energy bins of the noisy mix) must survive: output speech RMS close to input speech RMS.
        val speechInRms = rms(speech, 0, speech.size)
        val speechOutRms = rms(outSpeech, sr * 300 / 1000, outSpeech.size)
        assertTrue(
            speechOutRms >= speechInRms * 0.45,
            "speech energy must be preserved (in=%.4f out=%.4f)".format(speechInRms, speechOutRms)
        )
    }

    @Test
    fun cleanSpeechInQuietRoomPassesThroughAlmostUnchanged() {
        val quietLead = FloatArray(sr * 400 / 1000)
        val speech = speechLike(800, f0 = 150.0)
        val sup = KwsNoiseSuppressor()
        sup.process(quietLead)
        val out = sup.process(speech)
        // Skip the 32 ms filter delay and compare after the noise floor has settled.
        val from = sr * 120 / 1000
        val inRms = rms(speech, from, speech.size)
        val outRms = rms(out, from, out.size)
        val ratio = outRms / inRms
        assertTrue(ratio in 0.85..1.15, "clean speech should pass through nearly unchanged (ratio=%.3f)".format(ratio))
    }

    @Test
    fun adaptsWhenNoiseFloorRisesGradually() {
        val sup = KwsNoiseSuppressor()
        // Car picks up speed: background noise triples (e.g. windows open / highway merge).
        val lowerNoise = addNoise(FloatArray(sr * 600 / 1000), 0.02f, seed = 0x1111)
        sup.process(lowerNoise)
        val louderNoise = addNoise(FloatArray(sr * 4000 / 1000), 0.06f, seed = 0x2222)
        val out = sup.process(louderNoise)
        val tailFrom = out.size - sr * 400 / 1000
        val tailInRms = rms(louderNoise, tailFrom, louderNoise.size)
        val tailOutRms = rms(out, tailFrom, out.size)
        val attenDb = 20.0 * kotlin.math.log10(tailInRms / tailOutRms)
        assertTrue(attenDb >= 5.0, "expected the noise floor to follow a tripled cabin noise, got %.1f dB".format(attenDb))
        assertTrue(out.all { it.isFinite() && abs(it) < 2.0f }, "output must stay finite and bounded")
    }
}
