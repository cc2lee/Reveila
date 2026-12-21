package com.reveila.aegin.voice

import com.reveila.voice.*

import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/**
 * Desktop voice. Windows has the full hands-free feature set through the built-in System.Speech engines (offline,
 * no downloads): persistent TTS with a sentence queue, session-long microphone capture with pre-roll, the shared
 * utterance endpointer and wake-word/alias logic from reveila/ext, and local dictation transcription. macOS and
 * Linux currently provide text-to-speech only.
 *
 * Not available on desktop yet: on-device keyword spotter, neural VAD, and voice barge-in (no echo cancellation —
 * use the Interrupt & Speak button).
 */
actual object PlatformVoiceController {
    private val osNameLower: String = System.getProperty("os.name").orEmpty().lowercase()
    private val isWindows: Boolean = osNameLower.contains("win")
    private val isMac: Boolean = osNameLower.contains("mac")

    private val micAvailable: Boolean by lazy { isWindows && MicrophonePcmSource.isAvailable() }

    actual val isVoiceInputSupported: Boolean get() = micAvailable
    actual val isTtsSupported: Boolean = isWindows || isMac || osNameLower.contains("nux")
    actual val isWhisperLocalAvailable: Boolean = false
    actual val isOsSpeechRecognizerAvailable: Boolean get() = micAvailable
    actual val isVoiceBargeInSupported: Boolean = false
    /** On-device keyword spotter (custom openWakeWord ONNX + Sherpa KWS): wake word gates listening without transcribing side conversations. */
    actual val isWakeWordKwsAvailable: Boolean get() = isWindows && (DesktopOpenWakeWord.isAvailable || DesktopWakeWordSpotter.isAvailable)
    /** No echo cancellation on desktop yet, so the wake word cannot interrupt speech (use Interrupt & Speak). */
    actual val isWakeWordInterruptSupported: Boolean = false

    private val recognizer = WindowsSpeechRecognizerHelper()
    private val synth = WindowsSpeechSynthHelper()
    private val ui: (() -> Unit) -> Unit = { SwingUtilities.invokeLater(it) }

    // ------------------------------------------------------------------ text-to-speech (sentence queue)

    private class TtsItem(val gen: Long, val text: String)

    private val ttsGen = AtomicLong(0L)
    private val ttsQueue = LinkedBlockingQueue<TtsItem>()
    private val ttsPending = AtomicInteger(0)
    @Volatile private var ttsDoneCb: (() -> Unit)? = null
    @Volatile private var activeTtsProcess: Process? = null
    private val ttsWorkerStarted = AtomicBoolean(false)
    private val ttsIds = AtomicLong(0L)

    private fun ensureTtsWorker() {
        if (!ttsWorkerStarted.compareAndSet(false, true)) return
        thread(isDaemon = true, name = "aegin-desktop-tts") {
            while (true) {
                val item = ttsQueue.take()
                if (item.gen == ttsGen.get()) speakBlocking(item)
                val left = ttsPending.decrementAndGet()
                if (left <= 0 && item.gen == ttsGen.get()) {
                    val cb = ttsDoneCb
                    ttsDoneCb = null
                    if (cb != null) ui { cb() }
                }
            }
        }
    }

    private fun speakBlocking(item: TtsItem) {
        runCatching {
            if (isWindows) {
                synth.speak(ttsIds.incrementAndGet(), item.text)
            } else {
                val cmd = if (isMac) listOf("say") else listOf("spd-say", "-w")
                val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
                activeTtsProcess = p
                if (item.gen != ttsGen.get()) {
                    p.destroyForcibly()
                    return
                }
                p.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(item.text) }
                p.waitFor()
                activeTtsProcess = null
            }
        }
    }

    private fun enqueueSpeech(text: String, flush: Boolean, onAllDone: () -> Unit) {
        if (flush) stopSpeaking()
        val spoken = SpeechTextSanitizer.sanitize(text).take(4000)
        if (spoken.isBlank()) {
            if (ttsPending.get() <= 0) onAllDone() else ttsDoneCb = onAllDone
            return
        }
        ensureTtsWorker()
        ttsDoneCb = onAllDone
        ttsPending.incrementAndGet()
        ttsQueue.put(TtsItem(ttsGen.get(), spoken))
    }

    actual fun speak(text: String, onDone: () -> Unit) = enqueueSpeech(text, flush = true, onAllDone = onDone)

    actual fun speakQueued(text: String, onAllDone: () -> Unit) = enqueueSpeech(text, flush = false, onAllDone = onAllDone)

    actual fun stopSpeaking() {
        ttsGen.incrementAndGet()
        ttsDoneCb = null
        val dropped = ArrayList<TtsItem>()
        ttsQueue.drainTo(dropped)
        repeat(dropped.size) { ttsPending.decrementAndGet() }
        activeTtsProcess?.let { runCatching { it.destroyForcibly() } }
        activeTtsProcess = null
        if (isWindows) synth.stop()
    }

    // ------------------------------------------------------------------ push-to-talk / classic listening

    @Volatile private var oneShotStop = false
    private val oneShotSession = AtomicLong(0L)

    actual fun startListening(
        mode: VoiceCaptureMode,
        autoStopOnSilence: Boolean,
        preferWakeWordCandidate: Boolean,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onAudioRecorded: (wavFilePath: String) -> Unit,
        onNoSpeechTimeout: () -> Unit,
        onError: (String) -> Unit,
        onRmsLevel: (Float) -> Unit,
        onStatusUpdate: (String) -> Unit
    ) {
        if (!micAvailable) {
            onError("No microphone or speech recognizer is available on this computer.")
            return
        }
        val s = oneShotSession.incrementAndGet()
        oneShotStop = false
        recognizer.warmUp()
        thread(isDaemon = true, name = "aegin-desktop-ptt") {
            var source: PcmSource? = null
            try {
                source = MicrophonePcmSource()
                ui { if (oneShotSession.get() == s) onStatusUpdate(if (autoStopOnSilence) "Listening…" else "Listening • speak now (tap ■ to send)") }
                val vad = if (autoStopOnSilence) RmsSilenceVad() else null
                val frame = ShortArray(320)
                val chunks = ArrayList<FloatArray>()
                var timedOut = false
                val limit = 16_000L * 60
                var count = 0L
                while (oneShotSession.get() == s && !oneShotStop && count < limit) {
                    val n = source.read(frame)
                    if (n <= 0) break
                    val f = FloatArray(n) { frame[it] / 32768f }
                    chunks.add(f)
                    count += n
                    var sq = 0.0
                    for (v in f) sq += (v * v).toDouble()
                    val rms = kotlin.math.sqrt(sq / n).toFloat()
                    ui { if (oneShotSession.get() == s) onRmsLevel((rms * 5f).coerceIn(0f, 1f)) }
                    if (vad != null) {
                        when (vad.feed(rms, n * 1000L / 16_000L)) {
                            VadDecision.END_OF_SPEECH -> break
                            VadDecision.NO_SPEECH_TIMEOUT -> { timedOut = true; break }
                            VadDecision.CONTINUE -> {}
                        }
                    }
                }
                source.close()
                source = null
                if (oneShotSession.get() != s) return@thread
                if (timedOut || count < 3_200) {
                    ui {
                        if (oneShotSession.get() == s) {
                            onRmsLevel(0f)
                            if (autoStopOnSilence) onNoSpeechTimeout() else onError("Recording was too short. Please speak and tap Stop.")
                        }
                    }
                    return@thread
                }
                ui { if (oneShotSession.get() == s) { onRmsLevel(0f); onStatusUpdate("Transcribing…") } }
                val pcm = FloatArray(chunks.sumOf { it.size }).also { out ->
                    var o = 0
                    for (c in chunks) { c.copyInto(out, o); o += c.size }
                }
                val wav = File.createTempFile("aegin_ptt_", ".wav")
                val text = try {
                    writePcm16Wav(wav, pcm)
                    recognizer.transcribe(wav)
                } finally {
                    wav.delete()
                }
                ui {
                    if (oneShotSession.get() != s) return@ui
                    when {
                        text == null -> onError("Speech recognition is unavailable on this computer.")
                        text.isBlank() && autoStopOnSilence -> onNoSpeechTimeout()
                        text.isBlank() -> onError("No speech recognized.")
                        else -> onFinal(formatSpoken(text))
                    }
                }
            } catch (t: Throwable) {
                ui { if (oneShotSession.get() == s) onError("Microphone error: ${t.message}") }
            } finally {
                runCatching { source?.close() }
            }
        }
    }

    private fun formatSpoken(raw: String): String {
        val t = stripNonSpeechTranscriptArtifacts(raw).trim()
        if (t.isEmpty()) return t
        val cap = t.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        return if (cap.last() in ".?!") cap else "$cap."
    }

    actual fun stopListening() {
        oneShotStop = true
    }

    actual fun cancelListening() {
        oneShotSession.incrementAndGet()
        oneShotStop = true
    }

    // ------------------------------------------------------------------ hands-free session

    actual fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit) {
        if (active && isWindows) {
            recognizer.warmUp()
            synth.warmUp()
            if (DesktopOpenWakeWord.isAvailable || DesktopWakeWordSpotter.isAvailable) {
                thread(isDaemon = true, name = "aegin-kws-warmup") {
                    DesktopOpenWakeWord.ensureLoaded()
                    if (DesktopWakeWordSpotter.isAvailable) DesktopWakeWordSpotter.ensureLoaded()
                }
            }
        }
        if (!active) continuous?.stop()
    }

    actual fun startBargeInMonitor(
        requireWakeWord: Boolean,
        onBargeInDetected: () -> Unit,
        onWakeWordDetected: (String) -> Unit,
        onRmsLevel: (Float) -> Unit
    ) {}

    actual fun stopBargeInMonitor() {}

    @Volatile private var continuous: DesktopContinuousCapture? = null

    actual fun isContinuousListeningSupported(mode: ContinuousListenMode): Boolean = micAvailable

    actual fun startContinuousListening(mode: ContinuousListenMode, listener: ContinuousListeningListener) {
        // The mic is shared with push-to-talk; stop any one-shot recording first.
        oneShotSession.incrementAndGet()
        oneShotStop = true
        val engine = continuous ?: DesktopContinuousCapture(
            sourceFactory = { MicrophonePcmSource() },
            transcribe = { wav -> recognizer.transcribe(wav) },
            dispatch = ui,
            useWakeSpotter = { true },
            neuralVadEnabled = { neuralVadOn }
        ).also { continuous = it }
        engine.start(mode, listener)
    }

    actual fun stopContinuousListening() {
        // No echo cancellation on desktop: the microphone is closed while Aegin speaks or thinks.
        continuous?.stop()
    }

    @Volatile private var neuralVadOn = false

    actual val isNeuralVadSupported: Boolean get() = isWindows && DesktopWakeWordSpotter.isAvailable

    actual fun prepareNeuralVad(onStatus: (String) -> Unit, onDone: (Boolean, String?) -> Unit) {
        thread(isDaemon = true, name = "aegin-vad-prepare") {
            val (ok, err) = DesktopSileroVad.ensureModel { s -> ui { onStatus(s) } }
            ui { onDone(ok, err) }
        }
    }

    actual fun setNeuralVadEnabled(enabled: Boolean) {
        neuralVadOn = enabled
    }

    actual fun finishCurrentUtterance() {
        continuous?.finishCurrentUtterance()
    }

    actual fun playVoiceCue(cue: VoiceCue) {
        thread(isDaemon = true, name = "aegin-desktop-cue") {
            runCatching {
                val sampleRate = 48_000
                val pcm = synthesizeCueBytes(cue, sampleRate)
                val fmt = javax.sound.sampled.AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
                val info = javax.sound.sampled.DataLine.Info(javax.sound.sampled.SourceDataLine::class.java, fmt)
                if (!javax.sound.sampled.AudioSystem.isLineSupported(info)) return@runCatching
                val line = javax.sound.sampled.AudioSystem.getLine(info) as javax.sound.sampled.SourceDataLine
                try {
                    line.open(fmt, pcm.size.coerceAtLeast(4096))
                    line.start()
                    line.write(pcm, 0, pcm.size)
                    line.drain()
                } finally {
                    runCatching { line.stop() }
                    runCatching { line.close() }
                }
            }
        }
    }

    private fun synthesizeCueBytes(cue: VoiceCue, sampleRate: Int): ByteArray {
        fun mixSpaceBellNote(buf: DoubleArray, startMs: Int, durationMs: Int, freqHz: Double, amp: Double, decayMs: Double) {
            val startIdx = (sampleRate * startMs) / 1000
            val count = (sampleRate * durationMs) / 1000
            val attackSamples = maxOf(1, (sampleRate * 5) / 1000)
            val releaseSamples = maxOf(1, (sampleRate * 45) / 1000)
            val twoPi = 2.0 * kotlin.math.PI
            for (i in 0 until count) {
                val idx = startIdx + i
                if (idx >= buf.size) break
                val tSec = i.toDouble() / sampleRate
                val tMs = tSec * 1000.0
                val attack = if (i < attackSamples) 0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * i / attackSamples) else 1.0
                val tailFade = if (i >= count - releaseSamples) {
                    0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * (count - 1 - i) / releaseSamples)
                } else 1.0
                val w = freqHz * twoPi * tSec
                val fund = (kotlin.math.sin(w * 0.9986) + kotlin.math.sin(w * 1.0016)) * 0.5
                val oct = (kotlin.math.sin(w * 1.9990) + kotlin.math.sin(w * 2.0022)) * 0.5
                val sample = (
                    fund * 0.54 * kotlin.math.exp(-tMs / decayMs) +
                        oct * 0.28 * kotlin.math.exp(-tMs / (decayMs * 0.72)) +
                        kotlin.math.sin(w * 3.0012) * 0.12 * kotlin.math.exp(-tMs / (decayMs * 0.52)) +
                        kotlin.math.sin(w * 4.0055) * 0.06 * kotlin.math.exp(-tMs / (decayMs * 0.30))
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
                mixSpaceBellNote(dry, 10, 460, 1046.50, 0.22, 155.0)
                mixSpaceBellNote(dry, 72, 480, 1318.51, 0.21, 175.0)
                mixSpaceBellNote(dry, 134, 540, 1567.98, 0.24, 220.0)
            }
            VoiceCue.CAPTURED -> {
                mixSpaceBellNote(dry, 10, 300, 1567.98, 0.19, 110.0)
                mixSpaceBellNote(dry, 74, 360, 1174.66, 0.20, 145.0)
            }
            VoiceCue.BUSY -> {
                mixSpaceBellNote(dry, 10, 240, 880.00, 0.17, 95.0)
                mixSpaceBellNote(dry, 90, 280, 659.25, 0.16, 115.0)
            }
        }
        val wet = dry.copyOf()
        val taps = arrayOf(37 to 0.34, 67 to 0.28, 103 to 0.22, 149 to 0.16, 203 to 0.11, 269 to 0.07)
        for ((delayMs, gain) in taps) {
            val d = (sampleRate * delayMs) / 1000
            var lp = 0.0
            for (i in d until wet.size) {
                lp += 0.22 * (dry[i - d] - lp)
                wet[i] += lp * gain
            }
        }
        val endFade = maxOf(1, (sampleRate * 30) / 1000)
        for (i in 0 until minOf(endFade, wet.size)) {
            val idx = wet.size - 1 - i
            wet[idx] *= 0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * i / endFade)
        }
        val bytes = ByteArray(wet.size * 2)
        for (i in wet.indices) {
            val v = (wet[i].coerceIn(-0.85, 0.85) * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767)
            bytes[2 * i] = (v and 0xFF).toByte()
            bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    actual fun warmUpPersonalWakeWords() {
        if (DesktopWakeWordSpotter.isAvailable) {
            thread(isDaemon = true, name = "aegin-desktop-kws-personal") { DesktopWakeWordSpotter.warmUpPersonalProfile() }
        }
    }

    actual fun resetPersonalWakeWords() {
        DesktopWakeWordSpotter.clearPersonalProfile()
    }

    actual fun trainWakeWordPronunciation(
        targetLabel: String,
        onProgress: (String) -> Unit,
        onDone: (com.reveila.voice.WakeAdaptationOutcome) -> Unit
    ) {
        if (!DesktopWakeWordSpotter.isAvailable || !micAvailable) {
            ui {
                onDone(
                    com.reveila.voice.WakeAdaptationOutcome(
                        accepted = false,
                        newlyAdded = false,
                        heardText = "",
                        bpeSequence = "",
                        message = "Microphone or wake-word model is unavailable on this computer.",
                        totalLearned = com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                    )
                )
            }
            return
        }
        continuous?.stop()
        thread(isDaemon = true, name = "aegin-desktop-kws-enroll") {
            try {
                val sampleRate = 16_000
                val totalSamples = (sampleRate * 2.4f).toInt()
                val pcm = FloatArray(totalSamples)
                var written = 0
                var peak = 0f
                val src = MicrophonePcmSource()
                try {
                    ui { onProgress("Listening… say \"${targetLabel.replace('_', ' ')}\" naturally") }
                    val buf = ShortArray(320)
                    while (written < totalSamples) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        val take = minOf(n, totalSamples - written)
                        for (i in 0 until take) {
                            val v = buf[i] / 32768f
                            pcm[written + i] = v
                            val a = kotlin.math.abs(v)
                            if (a > peak) peak = a
                        }
                        written += take
                    }
                } finally {
                    src.close()
                }
                if (peak < 0.008f || written < sampleRate / 2) {
                    ui {
                        onDone(
                            com.reveila.voice.WakeAdaptationOutcome(
                                false, false, "", "",
                                "No speech detected — speak closer to your mic and try again.",
                                com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                            )
                        )
                    }
                    return@thread
                }
                ui { onProgress("Learning your pronunciation on-device…") }
                val outcome = DesktopWakeWordSpotter.enrollWakeWordAudio(pcm.copyOf(written), targetLabel)
                ui { onDone(outcome) }
            } catch (t: Throwable) {
                ui {
                    onDone(
                        com.reveila.voice.WakeAdaptationOutcome(
                            false, false, "", "",
                            "Voice training failed: ${t.message}",
                            com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                        )
                    )
                }
            }
        }
    }
}
