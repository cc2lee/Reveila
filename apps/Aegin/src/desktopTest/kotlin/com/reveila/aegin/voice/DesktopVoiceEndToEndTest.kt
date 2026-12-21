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

    @Test
    fun sharedKwsKeywordsFileHasLfEndingsAndValidTokens() {
        val kwsDir = listOf(File("assets/kws"), File("../../assets/kws")).firstOrNull { it.isDirectory }
        assertNotNull(kwsDir, "Could not locate shared assets/kws directory")
        val tokensFile = File(kwsDir, "tokens.txt")
        val keywordsFile = File(kwsDir, "keywords.txt")
        val rawBytes = keywordsFile.readBytes()
        assertTrue(rawBytes.none { it == '\r'.code.toByte() }, "assets/kws/keywords.txt must use LF-only line endings")
        val validTokens = tokensFile.readLines(Charsets.UTF_8)
            .mapNotNull { it.trim().split(' ').firstOrNull()?.takeIf(String::isNotEmpty) }
            .toSet()
        val lines = keywordsFile.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue(lines.isNotEmpty(), "assets/kws/keywords.txt must not be empty")
        for ((idx, line) in lines.withIndex()) {
            for (tok in line.split(' ').filter { it.isNotEmpty() }) {
                if (tok.startsWith(":") || tok.startsWith("#") || tok.startsWith("@")) continue
                assertTrue(tok in validTokens, "Invalid KWS token '$tok' on line ${idx + 1}: $line")
            }
        }
    }

    @Test
    fun wakeWordSpotterDetectsAllThreeWakeWords() {
        assumeTrue(isWindows && DesktopWakeWordSpotter.isAvailable)
        assertTrue(DesktopWakeWordSpotter.ensureLoaded(), "DesktopWakeWordSpotter failed to load")
        val cases = listOf(
            "Hey Aegis" to "<break time='400ms'/>Hey Aegis<break time='800ms'/>",
            "Hey Aegis (EE-jis)" to "<break time='400ms'/>Hey <phoneme alphabet='ipa' ph='&#x02C8;i&#x02D0;d&#x0292;&#x026A;s'>Aegis</phoneme><break time='800ms'/>",
            "Hey Aegis (AY-jis)" to "<break time='400ms'/>Hey <phoneme alphabet='ipa' ph='&#x02C8;e&#x026A;d&#x0292;&#x026A;s'>Aegis</phoneme><break time='800ms'/>",
            "Reveila" to "<break time='400ms'/>Reveila<break time='800ms'/>",
            "Hey Reveila" to "<break time='400ms'/>Hey Reveila<break time='800ms'/>",
            "Hey Aegin" to "<break time='400ms'/>Hey Aegin<break time='800ms'/>",
            "Aegin" to "<break time='400ms'/>Aegin<break time='800ms'/>"
        )
        for ((label, ssml) in cases) {
            val wav = synthWav("kw_${label.replace(Regex("[^a-zA-Z0-9]"), "_")}", ssml)
            try {
                val stream = DesktopWakeWordSpotter.createStream()
                assertNotNull(stream, "KWS stream unavailable")
                var spotted: String? = null
                try {
                    val src = WavPcmSource(wav, realTime = false)
                    try {
                        val buf = ShortArray(640)
                        val maxFrames = ((wav.length() / 2L) / buf.size + 10L).toInt().coerceAtLeast(25)
                        for (frameIdx in 0 until maxFrames) {
                            val n = src.read(buf)
                            if (n <= 0) break
                            val fl = FloatArray(n) { buf[it] / 32768f }
                            val hit = DesktopWakeWordSpotter.feed(stream, fl)
                            if (hit != null) {
                                spotted = hit
                                break
                            }
                        }
                    } finally {
                        src.close()
                    }
                } finally {
                    DesktopWakeWordSpotter.release(stream)
                }
                assertNotNull(spotted, "Wake word spotter did not detect '$label'")
            } finally {
                wav.delete()
            }
        }
    }

    @Test
    fun personalAccentEnrollmentTeachesSpotterToRecognizeNewPronunciation() {
        assumeTrue(isWindows && DesktopWakeWordSpotter.isAvailable)
        assertTrue(DesktopWakeWordSpotter.ensureLoaded(), "DesktopWakeWordSpotter failed to load")
        val saved = com.reveila.voice.PersonalWakeWordAdapter.exportSerialized()
        com.reveila.voice.PersonalWakeWordAdapter.clearAll()
        // Simulate a non-native pronunciation that isn't in built-in keywords.txt (e.g. "Hey Ajis-o" / "Hey Zora")
        val wav = synthWav("enroll_accent", "<break time='400ms'/>Hey Zora<break time='800ms'/>")
        try {
            val pcmList = ArrayList<Float>()
            val src = WavPcmSource(wav, realTime = false)
            try {
                val buf = ShortArray(640)
                val maxFrames = ((wav.length() / 2L) / buf.size + 4L).toInt().coerceAtLeast(20)
                for (i in 0 until maxFrames) {
                    val n = src.read(buf)
                    if (n <= 0) break
                    for (j in 0 until n) pcmList.add(buf[j] / 32768f)
                }
            } finally {
                src.close()
            }
            val pcm = pcmList.toFloatArray()
            val outcome = DesktopWakeWordSpotter.enrollWakeWordAudio(pcm, "Hey_Aegis")
            assertTrue(outcome.accepted, "Expected enrollment to accept clear spoken sample: $outcome")
            // Now a freshly created stream must immediately detect that exact pronunciation as Hey_Aegis!
            val stream = DesktopWakeWordSpotter.createStream()
            assertNotNull(stream)
            var spotted: String? = null
            try {
                var off = 0
                while (off < pcm.size) {
                    val end = minOf(pcm.size, off + 640)
                    val hit = DesktopWakeWordSpotter.feed(stream, pcm.copyOfRange(off, end))
                    if (hit != null) {
                        spotted = hit
                        break
                    }
                    off = end
                }
            } finally {
                DesktopWakeWordSpotter.release(stream)
            }
            assertNotNull(spotted, "Enrolled pronunciation '${outcome.heardText}' [${outcome.bpeSequence}] was not spotted by KWS!")
        } finally {
            if (saved.isBlank()) {
                DesktopWakeWordSpotter.clearPersonalProfile()
            } else {
                com.reveila.voice.PersonalWakeWordAdapter.clearAll()
                DesktopWakeWordSpotter.warmUpPersonalProfile()
            }
            wav.delete()
        }
    }
}