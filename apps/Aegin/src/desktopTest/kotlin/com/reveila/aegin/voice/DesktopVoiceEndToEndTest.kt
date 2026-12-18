package com.reveila.aegin.voice

import com.reveila.voice.ContinuousListenMode
import com.reveila.voice.ContinuousListeningListener
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import org.junit.Assume.assumeTrue

/**
 * End-to-end test of desktop hands-free capture on Windows: speech synthesized by the OS voice is fed through the real
 * capture engine (WAV in place of a microphone), segmented by the shared endpointer, and transcribed by the real
 * Windows recognizer. Skipped on other platforms.
 */
class DesktopVoiceEndToEndTest {
    private val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun synthWav(name: String, ssmlBody: String): File {
        val out = File.createTempFile("aegin_test_$name", ".wav")
        val script = File.createTempFile("aegin_test_synth", ".ps1")
        script.writeText(
            """
            Add-Type -AssemblyName System.Speech
            ${'$'}s = New-Object System.Speech.Synthesis.SpeechSynthesizer
            ${'$'}f = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000,[System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,[System.Speech.AudioFormat.AudioChannel]::Mono)
            ${'$'}s.SetOutputToWaveFile('${out.absolutePath}', ${'$'}f)
            ${'$'}s.SpeakSsml("<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>$ssmlBody</speak>")
            ${'$'}s.Dispose()
            """.trimIndent()
        )
        val p = ProcessBuilder("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath)
            .redirectErrorStream(true).start()
        p.inputStream.readBytes()
        p.waitFor(60, TimeUnit.SECONDS)
        script.delete()
        return out
    }

    @Test
    fun recognizerTranscribesSynthesizedSpeech() {
        assumeTrue(isWindows)
        val wav = synthWav("france", "<break time='500ms'/>What is the capital of France?<break time='800ms'/>")
        val helper = WindowsSpeechRecognizerHelper()
        try {
            val text = helper.transcribe(wav)
            assertNotNull(text)
            assertTrue(text.lowercase().contains("what is the capital of"), "transcript was '$text'")
        } finally {
            helper.close()
            wav.delete()
        }
    }

    @Test
    fun continuousCaptureSegmentsAndTranscribesUtteranceAfterSideConversation() {
        assumeTrue(isWindows)
        val wav = synthWav(
            "wake",
            "<break time='1500ms'/>Let us grab lunch after the meeting.<break time='2500ms'/>" +
                "Hey Aegin, what is the capital of Japan?<break time='2500ms'/>"
        )
        val helper = WindowsSpeechRecognizerHelper()
        val utterances = CopyOnWriteArrayList<String>()
        val latch = CountDownLatch(2)
        val engine = DesktopContinuousCapture(
            sourceFactory = { WavPcmSource(wav) },
            transcribe = { helper.transcribe(it) },
            dispatch = { it() }
        )
        try {
            engine.start(ContinuousListenMode.WAKE_WORD, object : ContinuousListeningListener {
                override fun onUtterance(transcript: String, wakeWordConfirmed: Boolean) {
                    utterances.add(transcript)
                    latch.countDown()
                }
                override fun onError(message: String, recoverable: Boolean) {
                    utterances.add("ERROR: $message")
                    while (latch.count > 0) latch.countDown()
                }
            })
            assertTrue(latch.await(60, TimeUnit.SECONDS), "expected 2 utterances, got $utterances")
            println("DESKTOP-E2E utterances: $utterances")
            val joined = utterances.joinToString(" | ").lowercase()
            assertTrue(joined.contains("lunch"), "side conversation not segmented: $utterances")
            assertTrue(joined.contains("capital of japan"), "wake utterance not captured: $utterances")
            assertTrue(utterances.size >= 2 && utterances[0].lowercase() != utterances[1].lowercase())
        } finally {
            engine.stop()
            helper.close()
            wav.delete()
        }
    }
    private fun runWakeFlow(neural: Boolean): List<String> {
        val wav = synthWav(
            if (neural) "wake_neural" else "wake_kws",
            "<break time='1500ms'/>Let us grab lunch after the meeting.<break time='2500ms'/>" +
                "Hey Aygin, what is the capital of Japan?<break time='3000ms'/>"
        )
        val helper = WindowsSpeechRecognizerHelper()
        val utterances = CopyOnWriteArrayList<String>()
        val wakeEvents = CopyOnWriteArrayList<String>()
        val latch = CountDownLatch(1)
        val engine = DesktopContinuousCapture(
            sourceFactory = { WavPcmSource(wav) },
            transcribe = { helper.transcribe(it) },
            dispatch = { it() },
            useWakeSpotter = { true },
            neuralVadEnabled = { neural }
        )
        try {
            engine.start(ContinuousListenMode.WAKE_WORD, object : ContinuousListeningListener {
                override fun onWakeWordDetected(keyword: String) { wakeEvents.add(keyword) }
                override fun onUtterance(transcript: String, wakeWordConfirmed: Boolean) {
                    utterances.add("$transcript [confirmed=$wakeWordConfirmed]")
                    latch.countDown()
                }
                override fun onError(message: String, recoverable: Boolean) {
                    utterances.add("ERROR: $message")
                    latch.countDown()
                }
            })
            assertTrue(latch.await(60, TimeUnit.SECONDS), "no utterance; wake=$wakeEvents utterances=$utterances")
            Thread.sleep(3000) // anything else (e.g. the side conversation) would have arrived by now
            println("DESKTOP-E2E neural=$neural wake=$wakeEvents utterances=$utterances")
            assertTrue(wakeEvents.isNotEmpty(), "wake word spotter never fired")
            return utterances.toList()
        } finally {
            engine.stop()
            helper.close()
            wav.delete()
        }
    }

    @Test
    fun wakeWordSpotterGatesTranscriptionSoSideConversationIsNeverTranscribed() {
        assumeTrue(isWindows && DesktopWakeWordSpotter.isAvailable)
        val utterances = runWakeFlow(neural = false)
        assertTrue(utterances.size == 1, "side conversation must not be transcribed: $utterances")
        assertTrue(utterances[0].lowercase().contains("capital of japan") && utterances[0].contains("confirmed=true"), "$utterances")
    }

    @Test
    fun neuralVadAndWakeWordSpotterWorkTogether() {
        assumeTrue(isWindows && DesktopWakeWordSpotter.isAvailable)
        val (ok, err) = DesktopSileroVad.ensureModel { }
        assertTrue(ok, "Silero model unavailable: $err")
        val utterances = runWakeFlow(neural = true)
        assertTrue(utterances.size == 1, "side conversation must not be transcribed: $utterances")
        assertTrue(utterances[0].lowercase().contains("capital of japan"), "$utterances")
    }
}