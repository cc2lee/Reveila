package com.reveila.voice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin, platform-independent audio earcon synthesizer for [VoiceCue] turn-taking cues.
 *
 * Produces a soft felt-mallet "kalimba / marimba" motif (warm detuned twin fundamentals, gently decaying
 * upper partials, a short low-passed room tail) — deliberately mellow rather than a bright "ding".
 *
 * Every cue is loudness-normalized to the same gentle level (well below the TTS voice) with a hard peak
 * ceiling, so the chime sits naturally inside the phone's media volume at any slider position and never
 * clips or spikes above Aegis's speech. All Reveila apps (Android, Desktop, iOS, Web) therefore share
 * identical, balanced non-verbal audio feedback.
 */
object VoiceCueSynthesizer {

    /** Loudness every cue is normalized to (active RMS, dBFS). About 3-6 dB under typical TTS speech. */
    internal const val TARGET_RMS_DB = -23.0

    /** Hard ceiling (peak, dBFS) so a cue can never clip or jump out above the voice. */
    internal const val PEAK_CEILING_DB = -6.0

    /** Renders [cue] as 16-bit mono signed PCM samples at [sampleRate] Hz. */
    fun synthesizePcm16(
        cue: VoiceCue,
        sampleRate: Int = 48_000,
        leadMs: Int = 25
    ): ShortArray {
        fun mixSoftMalletNote(
            buf: DoubleArray,
            startMs: Int,
            durationMs: Int,
            freqHz: Double,
            amp: Double,
            decayMs: Double
        ) {
            val startIdx = (sampleRate * startMs) / 1000
            val count = (sampleRate * durationMs) / 1000
            // Soft felt-mallet attack (4 ms) removes the click/"beep" edge of the old bright bell.
            val attackSamples = maxOf(1, (sampleRate * 4) / 1000)
            val releaseSamples = maxOf(1, (sampleRate * 40) / 1000)
            val twoPi = 2.0 * PI
            for (i in 0 until count) {
                val idx = startIdx + i
                if (idx >= buf.size) break
                val tSec = i.toDouble() / sampleRate
                val tMs = tSec * 1000.0
                val attack = if (i < attackSamples) 0.5 - 0.5 * cos(PI * i / attackSamples) else 1.0
                val tailFade = if (i >= count - releaseSamples) {
                    0.5 - 0.5 * cos(PI * (count - 1 - i) / releaseSamples)
                } else 1.0
                val envFund = exp(-tMs / decayMs)
                // Upper partials die faster than the fundamental -> warm, wooden, never shrill.
                val envHarm = exp(-tMs / (decayMs * 0.55))
                val envBody = exp(-tMs / (decayMs * 0.30))
                val w = freqHz * twoPi * tSec
                // Twin gently detuned voices on the fundamental give a soft natural bloom (no chorus wobble).
                val fund = (sin(w * 0.9988) + sin(w * 1.0013)) * 0.5
                val second = (sin(w * 2.0) + sin(w * 2.0016)) * 0.5
                val third = sin(w * 3.0)
                // Half-octave resonator body (marimba tube) adds warmth without mud.
                val body = sin(w * 0.5)
                val sample = (
                    fund * 0.74 * envFund +
                        second * 0.20 * envHarm +
                        third * 0.05 * envHarm +
                        body * 0.11 * envBody
                    ) * amp * attack * tailFade
                buf[idx] += sample
            }
        }

        val totalMs = when (cue) {
            VoiceCue.READY -> 680
            VoiceCue.CAPTURED -> 540
            VoiceCue.BUSY -> 420
        }
        val dry = DoubleArray((sampleRate * totalMs) / 1000)
        when (cue) {
            VoiceCue.READY -> {
                // Warm rising perfect fifth (A4 -> E5): "I'm listening / your turn".
                mixSoftMalletNote(dry, startMs = leadMs, durationMs = 340, freqHz = 440.00, amp = 0.85, decayMs = 140.0)
                mixSoftMalletNote(dry, startMs = leadMs + 92, durationMs = 470, freqHz = 659.25, amp = 1.00, decayMs = 205.0)
            }
            VoiceCue.CAPTURED -> {
                // Gentle falling major third (E5 -> C5): "got it — processing".
                mixSoftMalletNote(dry, startMs = leadMs, durationMs = 300, freqHz = 659.25, amp = 0.95, decayMs = 130.0)
                mixSoftMalletNote(dry, startMs = leadMs + 86, durationMs = 380, freqHz = 523.25, amp = 0.90, decayMs = 165.0)
            }
            VoiceCue.BUSY -> {
                // Quiet soft double-tap on one note (C5 -> C5): "hold on a moment" — neutral, never scolding.
                mixSoftMalletNote(dry, startMs = leadMs, durationMs = 200, freqHz = 523.25, amp = 0.80, decayMs = 85.0)
                mixSoftMalletNote(dry, startMs = leadMs + 125, durationMs = 220, freqHz = 523.25, amp = 0.68, decayMs = 95.0)
            }
        }

        // Short, soft room tail (3 low-passed taps) — adds air without smearing the notes or ringing on.
        val wet = dry.copyOf()
        val taps = arrayOf(
            29 to 0.16,
            47 to 0.10,
            79 to 0.06
        )
        for ((delayMs, gain) in taps) {
            val d = (sampleRate * delayMs) / 1000
            var lp = 0.0
            val lpAlpha = 0.18
            for (i in d until wet.size) {
                lp += lpAlpha * (dry[i - d] - lp)
                wet[i] += lp * gain
            }
        }
        val endFade = maxOf(1, (sampleRate * 30) / 1000)
        for (i in 0 until minOf(endFade, wet.size)) {
            val idx = wet.size - 1 - i
            wet[idx] *= 0.5 - 0.5 * cos(PI * i / endFade)
        }

        // Loudness normalization: measure the active (audible) body, scale it to TARGET_RMS_DB, then apply the
        // PEAK_CEILING_DB limiter so every cue sounds equally gentle and can never clip or spike above speech.
        val activeFrom = (sampleRate * leadMs) / 1000
        var sumSq = 0.0
        var activeCount = 0
        for (i in activeFrom until wet.size) {
            val v = wet[i]
            if (abs(v) > 0.002) {
                sumSq += v * v
                activeCount++
            }
        }
        val activeRms = sqrt(sumSq / maxOf(1, activeCount))
        val targetRms = 10.0.pow(TARGET_RMS_DB / 20.0)
        val peakAmplitude = wet.maxOf { abs(it) }
        val ceiling = 10.0.pow(PEAK_CEILING_DB / 20.0)
        var gain = if (activeRms > 1e-6) targetRms / activeRms else 1.0
        if (peakAmplitude * gain > ceiling) gain = ceiling / maxOf(peakAmplitude, 1e-6)
        val limit = 0.98
        return ShortArray(wet.size) { i ->
            val v = (wet[i] * gain).coerceIn(-limit, limit)
            (v * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /** Renders [cue] as little-endian 16-bit mono signed PCM bytes (e.g. for JVM SourceDataLine). */
    fun synthesizePcm16LeBytes(
        cue: VoiceCue,
        sampleRate: Int = 48_000,
        leadMs: Int = 10
    ): ByteArray {
        val samples = synthesizePcm16(cue, sampleRate, leadMs)
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            bytes[2 * i] = (v and 0xFF).toByte()
            bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
