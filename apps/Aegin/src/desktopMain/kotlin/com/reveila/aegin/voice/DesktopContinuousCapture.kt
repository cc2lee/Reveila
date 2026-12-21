package com.reveila.aegin.voice

import com.reveila.voice.ContinuousListenMode
import com.reveila.voice.ContinuousListeningListener
import com.reveila.voice.OpenWakeWordStream
import com.reveila.voice.UtteranceEndpointer
import com.reveila.voice.stripNonSpeechTranscriptArtifacts
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.sqrt

/** 16 kHz mono 16-bit PCM frame source: the microphone in the app, a WAV file in tests / debug injection. */
internal interface PcmSource {
    /** Blocks until [frame] is filled; returns the number of samples read or -1 at end/failure. */
    fun read(frame: ShortArray): Int
    fun close()
}

internal class MicrophonePcmSource : PcmSource {
    private val line: TargetDataLine
    private val bytes = ByteArray(0)

    init {
        val format = AudioFormat(16_000f, 16, 1, true, false)
        line = AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
        line.open(format, 16_000 * 2) // ~1 s buffer
        line.start()
    }

    override fun read(frame: ShortArray): Int {
        val buf = ByteArray(frame.size * 2)
        var got = 0
        while (got < buf.size) {
            val n = line.read(buf, got, buf.size - got)
            if (n <= 0) return -1
            got += n
        }
        for (i in frame.indices) {
            frame[i] = ((buf[2 * i + 1].toInt() shl 8) or (buf[2 * i].toInt() and 0xFF)).toShort()
        }
        return frame.size
    }

    override fun close() {
        runCatching { line.stop() }
        runCatching { line.close() }
    }

    companion object {
        fun isAvailable(): Boolean = runCatching {
            AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, AudioFormat(16_000f, 16, 1, true, false)))
        }.getOrDefault(false)
    }
}

/** Plays a PCM16 mono 16 kHz WAV in real time, then silence (like an idle microphone). */
internal class WavPcmSource(file: File, private val realTime: Boolean = true) : PcmSource {
    private val raf = RandomAccessFile(file, "r")
    private var nextAtNs = System.nanoTime()

    init {
        val head = ByteArray(minOf(512L, raf.length()).toInt())
        raf.readFully(head)
        var start = 44
        for (i in 12 until head.size - 8) {
            if (head[i] == 'd'.code.toByte() && head[i + 1] == 'a'.code.toByte() &&
                head[i + 2] == 't'.code.toByte() && head[i + 3] == 'a'.code.toByte()
            ) {
                start = i + 8
                break
            }
        }
        raf.seek(start.toLong())
    }

    override fun read(frame: ShortArray): Int {
        if (realTime) {
            val frameNs = frame.size * 1_000_000_000L / 16_000L
            nextAtNs += frameNs
            val sleepMs = (nextAtNs - System.nanoTime()) / 1_000_000L
            if (sleepMs > 0) Thread.sleep(sleepMs)
        }
        val buf = ByteArray(frame.size * 2)
        val n = raf.read(buf)
        for (i in frame.indices) {
            frame[i] = if (n > 0 && 2 * i + 1 < n) {
                ((buf[2 * i + 1].toInt() shl 8) or (buf[2 * i].toInt() and 0xFF)).toShort()
            } else 0
        }
        return frame.size
    }

    override fun close() {
        runCatching { raf.close() }
    }
}

internal fun writePcm16Wav(file: File, pcm: FloatArray) {
    val bytes = ByteArray(pcm.size * 2)
    for (i in pcm.indices) {
        val s = (pcm[i] * 32767f).toInt().coerceIn(-32768, 32767)
        bytes[2 * i] = (s and 0xFF).toByte()
        bytes[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
    }
    val format = AudioFormat(16_000f, 16, 1, true, false)
    AudioInputStream(ByteArrayInputStream(bytes), format, pcm.size.toLong()).use {
        AudioSystem.write(it, AudioFileFormat.Type.WAVE, file)
    }
}

/**
 * Desktop session-long hands-free capture: one open microphone stream with a pre-roll buffer, the shared
 * [UtteranceEndpointer] to segment speech, and a local transcriber per utterance. There is no on-device keyword
 * spotter on desktop, so wake-word gating happens on the transcript (the shared controller ignores utterances that
 * do not start with the wake word); audio never leaves the machine.
 *
 * [dispatch] delivers listener callbacks on the UI thread. Capture stops while Aegin speaks (no echo cancellation).
 */
internal class DesktopContinuousCapture(
    private val sourceFactory: () -> PcmSource,
    private val transcribe: (File) -> String?,
    private val dispatch: (() -> Unit) -> Unit,
    /** When true (and the spotter is available) WAKE_WORD mode only transcribes after the keyword spotter fires. */
    private val useWakeSpotter: () -> Boolean = { false },
    /** When true (and the model is ready) Silero decides speech/non-speech instead of loudness. */
    private val neuralVadEnabled: () -> Boolean = { false }
) {
    private companion object {
        const val FRAME = 320 // 20 ms
        const val SAMPLE_RATE = 16_000
        const val FOLLOW_UP_WINDOW_MS = 15_000L
        const val POST_WAKE_PROMPT_MIN_SPEECH_MS = 180L
        const val IDLE_TIMEOUT_MS = 8_000L
        const val PRE_ROLL_MS = 700L
    }

    private val running = AtomicBoolean(false)
    private val session = AtomicLong(0)
    private val forceFinishRequested = AtomicBoolean(false)
    private val forceCancelRequested = AtomicBoolean(false)
    @Volatile private var listener: ContinuousListeningListener? = null
    @Volatile private var mode = ContinuousListenMode.OPEN_MIC
    @Volatile private var modeToken = 0L
    @Volatile private var thread: Thread? = null
    private val transcriber = Executors.newSingleThreadExecutor { r -> Thread(r, "aegin-desktop-stt").apply { isDaemon = true } }

    /** Immediately finalizes an active utterance capture (skips remaining trailing silence wait). */
    fun finishCurrentUtterance() {
        forceFinishRequested.set(true)
    }

    /** Discards any in-progress utterance capture without transcribing/submitting. */
    fun cancelCurrentUtterance() {
        forceCancelRequested.set(true)
    }

    fun start(newMode: ContinuousListenMode, newListener: ContinuousListeningListener) {
        listener = newListener
        mode = newMode
        modeToken++
        if (running.get() && thread?.isAlive == true) return
        running.set(true)
        val s = session.incrementAndGet()
        thread = Thread({ loop(s) }, "aegin-desktop-capture").apply { isDaemon = true; start() }
    }

    fun stop() {
        running.set(false)
        session.incrementAndGet()
        listener = null
    }

    private fun post(s: Long, block: (ContinuousListeningListener) -> Unit) = dispatch {
        if (session.get() == s && running.get()) listener?.let(block)
    }

    private fun loop(s: Long) {
        var source: PcmSource? = null
        var kwsStreamRef: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var vadRef: com.k2fsa.sherpa.onnx.Vad? = null
        try {
            source = sourceFactory()
            val ringCap = (SAMPLE_RATE * 2.5f).toInt()
            val ring = FloatArray(ringCap)
            var total = 0L
            fun readFrom(from: Long): FloatArray {
                val oldest = (total - ringCap).coerceAtLeast(0L)
                val start = from.coerceIn(oldest, total)
                return FloatArray((total - start).toInt()) { i -> ring[((start + i) % ringCap).toInt()] }
            }

            val endpointer = UtteranceEndpointer()
            val frame = ShortArray(FRAME)
            val frameMs = FRAME * 1000L / SAMPLE_RATE
            var seenToken = -1L
            var waitingSince = System.currentTimeMillis()
            var followUpDeadline = 0L
            var wakeConfirmed = false
            var capturing: MutableList<FloatArray>? = null
            var transcribing = false
            var pendingOnset = -1L
            var warnedBusy = false
            var lastPostedSilence = -1f
            val doneFlag = AtomicBoolean(false)

            fun emitSilenceProgress(progress: Float) {
                val clamped = progress.coerceIn(0f, 1f)
                if (clamped == 0f && lastPostedSilence == 0f) return
                if (kotlin.math.abs(clamped - lastPostedSilence) < 0.03f && clamped != 0f && clamped != 1f) return
                lastPostedSilence = clamped
                post(s) { it.onSilenceProgress(clamped) }
            }
            var kwsStream: com.k2fsa.sherpa.onnx.OnlineStream? = null
            var owwStream: OpenWakeWordStream? = null
            var kwsAppliedVersion = -1L
            var kwsActive = false
            var afterWake = false
            var awaitingPostWakeSpeech = false
            var postWakeSpeechMs = 0L
            var standbyOnset = -1L
            var standbySawSpeech = false
            var standbyQuietMs = 0L
            var vad: com.k2fsa.sherpa.onnx.Vad? = null
            var vadFailed = false
            val vadWindow = FloatArray(DesktopSileroVad.WINDOW)
            var vadFill = 0
            var speechProb = 0f

            fun neuralVoicing(fl: FloatArray): Boolean? {
                if (!neuralVadEnabled() || vadFailed) {
                    if (vad != null) { runCatching { vad?.release() }; vad = null; vadRef = null }
                    return null
                }
                val v = vad ?: DesktopSileroVad.create()?.also { vad = it; vadRef = it } ?: run { vadFailed = true; return null }
                for (x in fl) {
                    vadWindow[vadFill++] = x
                    if (vadFill == vadWindow.size) {
                        speechProb = runCatching { v.compute(vadWindow.copyOf()) }.getOrDefault(0f)
                        vadFill = 0
                    }
                }
                return speechProb >= DesktopSileroVad.THRESHOLD
            }

            fun feedEp(rms: Float, fl: FloatArray): UtteranceEndpointer.Event {
                val voiced = neuralVoicing(fl)
                return if (voiced == null) endpointer.feed(rms, frameMs) else endpointer.feedVoicing(voiced, rms, frameMs)
            }

            fun enterIdle() {
                endpointer.resetUtterance()
                capturing = null
                afterWake = false
                awaitingPostWakeSpeech = false
                postWakeSpeechMs = 0L
                standbyOnset = -1L
                waitingSince = System.currentTimeMillis()
                wakeConfirmed = mode == ContinuousListenMode.WAKE_CONFIRMED
                followUpDeadline = if (wakeConfirmed) System.currentTimeMillis() + FOLLOW_UP_WINDOW_MS else 0L
            }

            fun beginCapture(fromSample: Long, isWakeTail: Boolean = false) {
                forceFinishRequested.set(false)
                capturing = mutableListOf(readFrom(fromSample))
                awaitingPostWakeSpeech = isWakeTail
                postWakeSpeechMs = 0L
                emitSilenceProgress(0f)
                if (!isWakeTail) {
                    post(s) { it.onSpeechStarted() }
                }
            }

            fun finishCapture(tooShort: Boolean) {
                forceFinishRequested.set(false)
                emitSilenceProgress(0f)
                val wasWakeOnlyPause = awaitingPostWakeSpeech && postWakeSpeechMs < POST_WAKE_PROMPT_MIN_SPEECH_MS
                awaitingPostWakeSpeech = false
                postWakeSpeechMs = 0L
                val chunks = capturing ?: return
                capturing = null
                if (wasWakeOnlyPause) {
                    endpointer.resetUtterance()
                    afterWake = true
                    wakeConfirmed = true
                    followUpDeadline = System.currentTimeMillis() + FOLLOW_UP_WINDOW_MS
                    return
                }
                if (tooShort && !wakeConfirmed) {
                    post(s) { it.onUtteranceDiscarded() }
                    enterIdle()
                    return
                }
                val pcm = FloatArray(chunks.sumOf { it.size }).also { out ->
                    var o = 0
                    for (c in chunks) { c.copyInto(out, o); o += c.size }
                }
                val confirmed = wakeConfirmed
                transcribing = true
                warnedBusy = false
                doneFlag.set(false)
                post(s) { it.onTranscribing() }
                transcriber.execute {
                    val wav = File.createTempFile("aegin_utt_", ".wav")
                    val text = try {
                        writePcm16Wav(wav, pcm)
                        transcribe(wav)
                    } finally {
                        wav.delete()
                    }
                    dispatch {
                        if (session.get() == s && running.get()) {
                            val l = listener
                            if (text == null) {
                                l?.onError("Speech recognition is unavailable on this computer.", recoverable = false)
                            } else {
                                val clean = stripNonSpeechTranscriptArtifacts(text)
                                if (clean.isBlank() && !confirmed) l?.onUtteranceDiscarded() else l?.onUtterance(clean, confirmed)
                            }
                        }
                        doneFlag.set(true)
                    }
                }
            }

            while (running.get() && session.get() == s) {
                val n = source.read(frame)
                if (n <= 0) break

                if (seenToken != modeToken) {
                    seenToken = modeToken
                    if (capturing != null) {
                        capturing = null
                    }
                    if (!transcribing) enterIdle() else wakeConfirmed = mode == ContinuousListenMode.WAKE_CONFIRMED
                    kwsActive = mode == ContinuousListenMode.WAKE_WORD && useWakeSpotter() &&
                        (DesktopOpenWakeWord.isAvailable || DesktopWakeWordSpotter.isAvailable)
                    if (kwsActive) {
                        if (owwStream == null) owwStream = DesktopOpenWakeWord.createStream()
                        else owwStream?.reset()
                        if (DesktopWakeWordSpotter.isAvailable) {
                            val curVer = com.reveila.voice.PersonalWakeWordAdapter.version
                            if (kwsStream == null || kwsAppliedVersion != curVer) {
                                DesktopWakeWordSpotter.release(kwsStream)
                                kwsStream = DesktopWakeWordSpotter.createStream().also { kwsStreamRef = it }
                                kwsAppliedVersion = curVer
                            }
                        }
                        if (owwStream == null && kwsStream == null) kwsActive = false
                    } else {
                        owwStream?.reset()
                        DesktopWakeWordSpotter.release(kwsStream)
                        kwsStream = null
                        kwsStreamRef = null
                    }
                }

                var sq = 0.0
                val fl = FloatArray(n)
                for (i in 0 until n) {
                    val v = frame[i] / 32768f
                    fl[i] = v
                    ring[((total + i) % ringCap).toInt()] = v
                    sq += (v * v).toDouble()
                }
                val frameStart = total
                total += n
                val rms = sqrt(sq / n).toFloat()
                post(s) { it.onRmsLevel((rms * 5f).coerceIn(0f, 1f)) }
                val onsetSamples = SAMPLE_RATE * 160L / 1000L

                if (transcribing) {
                    if (feedEp(rms, fl) == UtteranceEndpointer.Event.SPEECH_START) {
                        pendingOnset = frameStart - onsetSamples
                        if (!warnedBusy) {
                            warnedBusy = true
                            post(s) { it.onSpeechWhileBusy() }
                        }
                    } else if (!endpointer.inUtterance) pendingOnset = -1L
                    if (doneFlag.get()) {
                        transcribing = false
                        val carried = if (endpointer.inUtterance) pendingOnset else -1L
                        enterIdle()
                        if (carried >= 0) {
                            endpointer.forceStart()
                            beginCapture(carried - SAMPLE_RATE * PRE_ROLL_MS / 1000L)
                        }
                        pendingOnset = -1L
                    }
                    continue
                }

                val cap = capturing
                if (cap != null) {
                    cap.add(FloatArray(n) { ring[((frameStart + it) % ringCap).toInt()] })
                    if (forceCancelRequested.getAndSet(false)) {
                        awaitingPostWakeSpeech = false
                        endpointer.resetUtterance()
                        capturing = null
                        emitSilenceProgress(0f)
                        post(s) { it.onUtteranceDiscarded() }
                        enterIdle()
                    } else if (forceFinishRequested.getAndSet(false)) {
                        awaitingPostWakeSpeech = false
                        endpointer.resetUtterance()
                        finishCapture(tooShort = false)
                    } else {
                        val ev = feedEp(rms, fl)
                        if (awaitingPostWakeSpeech && endpointer.inUtterance && endpointer.silenceProgress == 0f) {
                            postWakeSpeechMs += frameMs
                            if (postWakeSpeechMs >= POST_WAKE_PROMPT_MIN_SPEECH_MS) {
                                awaitingPostWakeSpeech = false
                                post(s) { it.onSpeechStarted() }
                            }
                        }
                        when (ev) {
                            UtteranceEndpointer.Event.SPEECH_END, UtteranceEndpointer.Event.MAX_LENGTH -> finishCapture(tooShort = false)
                            UtteranceEndpointer.Event.TOO_SHORT -> finishCapture(tooShort = true)
                            else -> if (!awaitingPostWakeSpeech) emitSilenceProgress(endpointer.silenceProgress)
                        }
                    }
                    continue
                }

                if (kwsActive && (owwStream != null || kwsStream != null)) {
                    // Wake-word standby: nothing is transcribed until the on-device spotter hears the keyword.
                    val ev = feedEp(rms, fl)
                    if (ev == UtteranceEndpointer.Event.SPEECH_START) standbyOnset = frameStart - onsetSamples
                    else if (!endpointer.inUtterance) standbyOnset = -1L
                    if (afterWake) {
                        if (ev == UtteranceEndpointer.Event.SPEECH_START) {
                            afterWake = false
                            beginCapture(frameStart - onsetSamples - SAMPLE_RATE * PRE_ROLL_MS / 1000L)
                        }
                    } else {
                        if (DesktopWakeWordSpotter.isAvailable) {
                            val curVer = com.reveila.voice.PersonalWakeWordAdapter.version
                            if (kwsAppliedVersion != curVer) {
                                DesktopWakeWordSpotter.release(kwsStream)
                                kwsStream = DesktopWakeWordSpotter.createStream().also { kwsStreamRef = it }
                                kwsAppliedVersion = curVer
                            }
                        }
                        if (endpointer.inUtterance || rms >= 0.015f) {
                            standbySawSpeech = true
                            standbyQuietMs = 0L
                        } else if (standbySawSpeech) {
                            standbyQuietMs += frameMs
                            if (standbyQuietMs >= 600L) {
                                DesktopWakeWordSpotter.reset(kwsStream)
                                standbySawSpeech = false
                                standbyQuietMs = 0L
                            }
                        }
                        val owwSpotted = owwStream?.acceptSamples(fl, n)
                        val kwsSpotted = kwsStream?.let { DesktopWakeWordSpotter.feed(it, fl) }
                        val spotted = owwSpotted ?: kwsSpotted
                        if (spotted != null) {
                            owwStream?.reset()
                            DesktopWakeWordSpotter.reset(kwsStream)
                            standbySawSpeech = false
                            standbyQuietMs = 0L
                            wakeConfirmed = true
                            val wakeClip = readFrom(total - SAMPLE_RATE * 1400L / 1000L)
                            DesktopWakeWordSpotter.observeConfirmedWakeAudio(wakeClip, spotted)
                            post(s) { it.onWakeWordDetected(spotted) }
                            if (endpointer.inUtterance && standbyOnset >= 0) {
                                beginCapture(standbyOnset - SAMPLE_RATE / 5L, isWakeTail = true)
                            } else {
                                afterWake = true
                                followUpDeadline = System.currentTimeMillis() + FOLLOW_UP_WINDOW_MS
                            }
                        }
                    }
                    continue
                }

                if (feedEp(rms, fl) == UtteranceEndpointer.Event.SPEECH_START) {
                    beginCapture(frameStart - onsetSamples - SAMPLE_RATE * PRE_ROLL_MS / 1000L)
                } else {
                    val now = System.currentTimeMillis()
                    if (mode == ContinuousListenMode.OPEN_MIC && now - waitingSince >= IDLE_TIMEOUT_MS) {
                        waitingSince = now
                        post(s) { it.onIdleTimeout() }
                    }
                }
            }
        } catch (t: Throwable) {
            post(session.get()) { it.onError("Microphone unavailable: ${t.message}", recoverable = false) }
        } finally {
            source?.close()
            DesktopWakeWordSpotter.release(kwsStreamRef)
            runCatching { vadRef?.release() }
            running.set(false)
        }
    }
}
