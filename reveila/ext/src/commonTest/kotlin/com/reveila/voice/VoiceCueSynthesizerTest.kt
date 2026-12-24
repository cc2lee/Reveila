package com.reveila.voice

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VoiceCueSynthesizerTest {

    private val sampleRate = 48_000
    private val leadMs = 25

    private fun activeRms(pcm: ShortArray): Double {
        val from = (sampleRate * leadMs) / 1000
        var sum = 0.0
        var n = 0
        for (i in from until pcm.size) {
            val v = pcm[i] / Short.MAX_VALUE.toDouble()
            if (abs(v) > 0.002) {
                sum += v * v
                n++
            }
        }
        return sqrt(sum / maxOf(1, n))
    }

    @Test
    fun everyCueIsSoftNormalizedAndClickFree() {
        for (cue in VoiceCue.values()) {
            val pcm = VoiceCueSynthesizer.synthesizePcm16(cue, sampleRate = sampleRate, leadMs = leadMs)
            assertTrue(pcm.size >= sampleRate * 380 / 1000, "$cue should last at least 380 ms")
            assertTrue(pcm.size <= sampleRate * 900 / 1000, "$cue should stay a short earcon (<= 900 ms)")
            assertEquals(0, pcm[0].toInt(), "$cue must start at digital silence (no click)")
            assertTrue(abs(pcm.last().toInt()) <= 2, "$cue must end at digital silence (no click)")
            // A short silent lead-in guarantees the cue never collides with the tail of the previous sound.
            val leadSamples = (sampleRate * 20) / 1000
            assertTrue(pcm.take(leadSamples).all { abs(it.toInt()) <= 1 }, "$cue must have a silent lead-in")
            val peak = pcm.maxOf { abs(it.toInt()) } / Short.MAX_VALUE.toDouble()
            assertTrue(peak <= 0.55, "$cue peak $peak must stay well below full scale (no clipping, no spike)")
            val rms = activeRms(pcm)
            assertTrue(
                rms in 0.05..0.11,
                "$cue active RMS $rms should sit at the gentle speech-relative target (${VoiceCueSynthesizer.TARGET_RMS_DB} dBFS)"
            )
        }
    }

    @Test
    fun allCuesShareTheSamePerceivedLoudness() {
        val rates = VoiceCue.values().associateWith { activeRms(VoiceCueSynthesizer.synthesizePcm16(it, sampleRate, leadMs)) }
        val min = rates.values.min()
        val max = rates.values.max()
        assertTrue(max / min <= 1.25, "cues must be loudness-normalized to the same level: $rates")
    }

    @Test
    fun cuePeakNeverExceedsCeilingAtAnySampleRate() {
        val ceiling = Math.pow(10.0, VoiceCueSynthesizer.PEAK_CEILING_DB / 20.0)
        for (sr in intArrayOf(16_000, 44_100, 48_000)) {
            for (cue in VoiceCue.values()) {
                val pcm = VoiceCueSynthesizer.synthesizePcm16(cue, sampleRate = sr, leadMs = 20)
                val peak = pcm.maxOf { abs(it.toInt()) } / Short.MAX_VALUE.toDouble()
                assertTrue(peak <= ceiling + 0.01, "$cue peak $peak at $sr Hz must respect the ${ceiling} ceiling")
            }
        }
    }
}
