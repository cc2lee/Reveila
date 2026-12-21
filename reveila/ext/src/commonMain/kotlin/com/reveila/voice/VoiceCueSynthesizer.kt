package com.reveila.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Pure-Kotlin, platform-independent audio earcon synthesizer for [VoiceCue] turn-taking cues.
 *
 * Synthesizes a soft, shimmering "celesta / space bell" triad with gently detuned twin chorus voices
 * and a warm 6-tap low-passed hall reverb tail so every Reveila app (Android, Desktop, iOS, Web)
 * shares identical non-verbal audio feedback.
 */
object VoiceCueSynthesizer {

    /** Renders [cue] as 16-bit mono signed PCM samples at [sampleRate] Hz. */
    fun synthesizePcm16(
        cue: VoiceCue,
        sampleRate: Int = 48_000,
        leadMs: Int = 25
    ): ShortArray {
        fun mixSpaceBellNote(
            buf: DoubleArray,
            startMs: Int,
            durationMs: Int,
            freqHz: Double,
            amp: Double,
            decayMs: Double
        ) {
            val startIdx = (sampleRate * startMs) / 1000
            val count = (sampleRate * durationMs) / 1000
            val attackSamples = maxOf(1, (sampleRate * 5) / 1000)
            val releaseSamples = maxOf(1, (sampleRate * 45) / 1000)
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
                val env1 = exp(-tMs / decayMs)
                val env2 = exp(-tMs / (decayMs * 0.72))
                val env3 = exp(-tMs / (decayMs * 0.52))
                val envSparkle = exp(-tMs / (decayMs * 0.30))
                val w = freqHz * twoPi * tSec
                // Twin gently detuned voices give the warm spreading bell bloom
                val fund = (sin(w * 0.9986) + sin(w * 1.0016)) * 0.5
                val oct = (sin(w * 1.9990) + sin(w * 2.0022)) * 0.5
                val twelfth = sin(w * 3.0012)
                val sparkle = sin(w * 4.0055)
                val sample = (
                    fund * 0.54 * env1 +
                        oct * 0.28 * env2 +
                        twelfth * 0.12 * env3 +
                        sparkle * 0.06 * envSparkle
                    ) * amp * attack * tailFade
                buf[idx] += sample
            }
        }

        val totalMs = when (cue) {
            VoiceCue.READY -> 740
            VoiceCue.CAPTURED -> 520
            VoiceCue.BUSY -> 460
        }
        val dry = DoubleArray((sampleRate * totalMs) / 1000)
        when (cue) {
            VoiceCue.READY -> {
                // Soft shimmering ascending celesta triad bloom: C6 -> E6 -> G6
                mixSpaceBellNote(dry, startMs = leadMs, durationMs = 460, freqHz = 1046.50, amp = 0.22, decayMs = 155.0)
                mixSpaceBellNote(dry, startMs = leadMs + 62, durationMs = 480, freqHz = 1318.51, amp = 0.21, decayMs = 175.0)
                mixSpaceBellNote(dry, startMs = leadMs + 124, durationMs = 540, freqHz = 1567.98, amp = 0.24, decayMs = 220.0)
            }
            VoiceCue.CAPTURED -> {
                // Gentle descending shimmer: G6 -> D6
                mixSpaceBellNote(dry, startMs = leadMs, durationMs = 300, freqHz = 1567.98, amp = 0.19, decayMs = 110.0)
                mixSpaceBellNote(dry, startMs = leadMs + 64, durationMs = 360, freqHz = 1174.66, amp = 0.20, decayMs = 145.0)
            }
            VoiceCue.BUSY -> {
                // Soft airy space double-bell: A5 -> E5
                mixSpaceBellNote(dry, startMs = leadMs, durationMs = 240, freqHz = 880.00, amp = 0.17, decayMs = 95.0)
                mixSpaceBellNote(dry, startMs = leadMs + 80, durationMs = 280, freqHz = 659.25, amp = 0.16, decayMs = 115.0)
            }
        }

        // Lush 6-tap spreading hall reverb tail with gentle warm damping
        val wet = dry.copyOf()
        val taps = arrayOf(
            37 to 0.34,
            67 to 0.28,
            103 to 0.22,
            149 to 0.16,
            203 to 0.11,
            269 to 0.07
        )
        for ((delayMs, gain) in taps) {
            val d = (sampleRate * delayMs) / 1000
            var lp = 0.0
            val lpAlpha = 0.22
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
        return ShortArray(wet.size) { i ->
            val v = wet[i].coerceIn(-0.85, 0.85)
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
