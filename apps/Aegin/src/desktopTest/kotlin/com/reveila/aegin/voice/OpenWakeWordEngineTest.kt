package com.reveila.aegin.voice

import com.reveila.voice.OpenWakeWordModel
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenWakeWordEngineTest {

    private fun loadModelFromRepo(): OpenWakeWordModel {
        val candidates = listOf(
            File("assets/oww"),
            File("../../assets/oww"),
            File("../assets/oww")
        )
        val dir = candidates.firstOrNull { File(it, "aegin_wakeword.onnx").exists() }
            ?: error("Could not locate assets/oww/aegin_wakeword.onnx from ${File(".").absolutePath}")
        return OpenWakeWordModel.load(
            melModelBytes = File(dir, "melspectrogram.onnx").readBytes(),
            embModelBytes = File(dir, "embedding_model.onnx").readBytes(),
            clfModelBytes = File(dir, "aegin_wakeword.onnx").readBytes()
        )
    }

    @Test
    fun loadsBundledModelsAndStaysSilentOnSilenceAndNoise() {
        val model = loadModelFromRepo()
        model.use { m ->
            val stream = m.createStream(threshold = 0.60f, instantThreshold = 0.85f)
            // 3 seconds of pure silence (40ms frames = 640 samples, matching Android capture)
            val silence = FloatArray(640)
            for (i in 0 until 75) {
                assertNull(stream.acceptSamples(silence), "Unexpected wake hit on silence frame $i (prob=${stream.lastMaxProb})")
            }

            // 3 seconds of random background noise
            val rng = Random(42)
            for (i in 0 until 75) {
                val noise = FloatArray(640) { (rng.nextFloat() * 2f - 1f) * 0.03f }
                assertNull(stream.acceptSamples(noise), "Unexpected wake hit on noise frame $i (label=${stream.lastTopLabel}, prob=${stream.lastMaxProb})")
            }
            assertTrue(stream.lastMaxProb < 0.5f, "Expected low noise probability, got ${stream.lastMaxProb}")
        }
    }

    @Test
    fun desktopLoaderResourcesAvailable() {
        assertTrue(DesktopOpenWakeWord.isAvailable, "DesktopOpenWakeWord should find /oww/*.onnx on classpath")
        val stream = DesktopOpenWakeWord.createStream()
        assertNotNull(stream, "DesktopOpenWakeWord.createStream() should succeed")
        assertNull(stream.acceptSamples(FloatArray(1600)))
        assertEquals(5, DesktopOpenWakeWord.ensureLoaded()?.labels?.size)
    }
}
