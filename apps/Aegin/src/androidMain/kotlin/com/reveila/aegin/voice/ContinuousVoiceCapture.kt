package com.reveila.aegin.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.reveila.voice.ContinuousListenMode
import com.reveila.voice.ContinuousListeningListener
import com.reveila.voice.UtteranceEndpointer
import com.reveila.voice.stripNonSpeechTranscriptArtifacts
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Session-long hands-free capture engine (Android).
 *
 * One persistent 16 kHz [AudioRecord] stays open for the whole listening phase with a 2.5 s ring buffer
 * (pre-roll), so nothing said right after the wake word or at speech onset is lost. The on-device Sherpa
 * keyword spotter gates [ContinuousListenMode.WAKE_WORD] (side conversations never reach any recognizer),
 * the shared [UtteranceEndpointer] segments utterances with a stream-calibrated noise floor, and each
 * utterance is transcribed either by the OS recognizer fed directly from this stream via
 * [RecognizerIntent.EXTRA_AUDIO_SOURCE] (Android 13+: no mic handoff, no chimes, no AudioFocus churn) or by
 * local whisper.cpp. Callbacks are delivered on the main thread.
 */
internal class ContinuousVoiceCapture(
    private val ctx: Context,
    private val uiHandler: Handler,
    private val handoffProvider: () -> FloatArray?,
    private val neuralVadEnabled: () -> Boolean = { false },
    /** True while the device is in voice-communication (call) mode: only the VOICE_COMMUNICATION source gets audio. */
    private val voiceCommMode: () -> Boolean = { false },
    /** Called (capture thread) when the mic delivers pure digital silence for several seconds. */
    private val onSilentMic: () -> Unit = {}
) {
    private companion object {
        const val TAG = "AeginVoice"
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 640 // 40 ms
        const val RING_SECONDS = 2.5f
        const val OPEN_MIC_PRE_ROLL_MS = 600L
        const val WAKE_PRE_ROLL_MS = 1_200L
        const val FOLLOW_UP_WINDOW_MS = 15_000L
        const val POST_WAKE_PROMPT_MIN_SPEECH_MS = 180L
        const val IDLE_TIMEOUT_MS = 8_000L
        const val INJECT_FILE = "voice_inject.wav"
    }

    private enum class State { STANDBY_WAKE, FOLLOW_UP_WAIT, OPEN_LISTEN, CAPTURING, TRANSCRIBING }

    /** What the persistent stream is used for right now. The microphone stays open across all of them. */
    private enum class Activity { LISTEN, IDLE, BARGE_IN }

    /** Wake-word barge-in while Aegin speaks, detected on this same (already echo-adapted) stream. */
    class BargeInCallbacks(
        val onDetected: (keyword: String) -> Unit,
        val onRmsLevel: (Float) -> Unit,
        val isSelfTrigger: (keyword: String) -> Boolean
    )

    @Volatile private var activity = Activity.LISTEN
    @Volatile private var bargeIn: BargeInCallbacks? = null
    /** Absolute ring index from which the post-barge-in utterance starts (wake word + what followed). */
    @Volatile private var pendingWakeFromSample = -1L

    val isRunning: Boolean get() = running.get() && thread?.isAlive == true

    /** Keeps the microphone open but stops listening (e.g. while Aegin thinks or speaks). */
    fun pauseListening() {
        if (!isRunning) return
        activity = Activity.IDLE
        modeChangeToken++
    }

    /** Starts wake-word barge-in detection on the open stream. Returns false if the stream is not running. */
    fun startBargeIn(callbacks: BargeInCallbacks): Boolean {
        if (!isRunning) return false
        bargeIn = callbacks
        activity = Activity.BARGE_IN
        modeChangeToken++
        return true
    }

    fun stopBargeIn() {
        if (activity == Activity.BARGE_IN) {
            activity = Activity.IDLE
            modeChangeToken++
        }
        bargeIn = null
    }

    private val running = AtomicBoolean(false)
    private val sessionSeq = AtomicLong(0L)
    private val forceFinishRequested = AtomicBoolean(false)
    @Volatile private var thread: Thread? = null
    @Volatile private var activeRecord: AudioRecord? = null
    @Volatile private var listener: ContinuousListeningListener? = null
    @Volatile private var requestedMode: ContinuousListenMode = ContinuousListenMode.OPEN_MIC
    @Volatile private var modeChangeToken = 0L
    @Volatile private var osPipeBroken = false

    /** Immediately ends an active utterance capture (cuts remaining silence wait to 0 ms). */
    fun finishCurrentUtterance() {
        forceFinishRequested.set(true)
    }

    fun isSupported(mode: ContinuousListenMode): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return false
        if (mode != ContinuousListenMode.OPEN_MIC && !SherpaWakeWordSpotter.hasBundledAssets(ctx)) return false
        return canUsePipedOsRecognizer() || isWhisperReady()
    }

    private fun canUsePipedOsRecognizer(): Boolean =
        !osPipeBroken && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)

    private fun isWhisperReady(): Boolean =
        WhisperJniBridge.isNativeAvailable && WhisperJniBridge.isModelDownloaded(ctx)

    fun start(mode: ContinuousListenMode, newListener: ContinuousListeningListener) {
        listener = newListener
        requestedMode = mode
        activity = Activity.LISTEN
        bargeIn = null
        modeChangeToken++
        if (running.get() && thread?.isAlive == true) {
            Log.i(TAG, "Continuous capture switched to mode=$mode")
            return
        }
        running.set(true)
        val session = sessionSeq.incrementAndGet()
        thread = thread(name = "aegin-continuous-capture", isDaemon = true) { runLoop(session) }
    }

    /** Reopens the microphone (e.g. after an audio-mode change) keeping the current mode and listener. */
    fun restartCapture() {
        val l = listener ?: return
        val mode = requestedMode
        stop()
        uiHandler.postDelayed({ if (listener == null) start(mode, l) }, 150L)
    }

    fun stop() {
        activity = Activity.LISTEN
        bargeIn = null
        pendingWakeFromSample = -1L
        running.set(false)
        sessionSeq.incrementAndGet()
        runCatching { activeRecord?.stop() }
        listener = null
    }

    private fun post(session: Long, block: (ContinuousListeningListener) -> Unit) {
        uiHandler.post {
            if (sessionSeq.get() != session || !running.get()) return@post
            listener?.let(block)
        }
    }

    // ---------------------------------------------------------------------------------------- capture loop

    @SuppressLint("MissingPermission")
    private fun runLoop(session: Long) {
        var record: AudioRecord? = null
        var ns: NoiseSuppressor? = null
        var kwsStream: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var injector = DebugWavInjector.takeHandoff() ?: DebugWavInjector.openIfPresent(ctx, INJECT_FILE)
        var injectMix = false
        var bargeKws: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var vad: com.k2fsa.sherpa.onnx.Vad? = null
        var vadFailed = false
        try {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(FRAME_SAMPLES * 4)
            val sources = if (voiceCommMode()) {
                intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION)
            } else {
                intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
            }
            var chosenSource = -1
            for (src in sources) {
                val candidate = AudioRecord(src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    record = candidate
                    chosenSource = src
                    break
                }
                runCatching { candidate.release() }
            }
            val rec = record ?: run {
                post(session) { it.onError("Microphone could not be opened for continuous listening.", recoverable = false) }
                return
            }
            activeRecord = rec
            runCatching {
                if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
            }
            rec.startRecording()
            Log.i(TAG, "Continuous capture started (mode=$requestedMode, source=$chosenSource, osPipe=${canUsePipedOsRecognizer()}, whisper=${isWhisperReady()}, inject=${injector != null})")
            var levelPeak = 0f
            var levelSum = 0.0
            var levelFrames = 0
            var levelWindowStart = SystemClock.elapsedRealtime()
            var silentSinceMs = -1L
            val openedInCommMode = voiceCommMode()

            val ring = PcmRing((SAMPLE_RATE * RING_SECONDS).toInt())
            val endpointer = UtteranceEndpointer()
            val frame = ShortArray(FRAME_SAMPLES)
            val frameMs = FRAME_SAMPLES * 1000L / SAMPLE_RATE
            val vadWindow = FloatArray(SileroVadSupport.WINDOW_SIZE)
            var vadWindowFill = 0
            var speechProb = 0f

            /** Neural speech decision for this frame, or null to use the energy endpointer. */
            fun neuralVoicing(floats: FloatArray): Boolean? {
                if (!neuralVadEnabled() || vadFailed) {
                    if (vad != null) {
                        runCatching { vad?.release() }
                        vad = null
                        Log.i(TAG, "Continuous capture: energy voice detection")
                    }
                    return null
                }
                val v = vad ?: SileroVadSupport.create(ctx)?.also {
                    vad = it
                    Log.i(TAG, "Continuous capture: neural (Silero) voice detection")
                } ?: run {
                    vadFailed = true
                    return null
                }
                for (s in floats) {
                    vadWindow[vadWindowFill++] = s
                    if (vadWindowFill == vadWindow.size) {
                        speechProb = runCatching { v.compute(vadWindow.copyOf()) }.getOrDefault(0f)
                        vadWindowFill = 0
                    }
                }
                return speechProb >= SileroVadSupport.SPEECH_THRESHOLD
            }

            fun feedEndpointer(rms: Float, floats: FloatArray): UtteranceEndpointer.Event {
                val voiced = neuralVoicing(floats)
                return if (voiced == null) endpointer.feed(rms, frameMs) else endpointer.feedVoicing(voiced, rms, frameMs)
            }

            var seenModeToken = -1L
            var listenReset = false
            var state = State.OPEN_LISTEN
            var wakeConfirmed = false
            var wakeAtSample = -1L
            var standbyOnsetSample = -1L
            var followUpDeadline = 0L
            /** True when CAPTURING started right as KWS spotted the wake word; waits for real post-wake speech before switching UI to "Hearing" or transcribing. */
            var awaitingPostWakeSpeech = false
            var postWakeSpeechMs = 0L
            var lastSpeechAtMs = SystemClock.elapsedRealtime()
            var utterance: UtteranceCapture? = null
            /** Onset of speech that began while a previous utterance was being transcribed (else -1). */
            var pendingOnsetSample = -1L
            var transcribingId = -1L
            var warnedBusyForId = -1L
            var lastPostedSilenceProgress = -1f

            fun emitSilenceProgress(progress: Float) {
                val clamped = progress.coerceIn(0f, 1f)
                // Quantize slightly to avoid redundant UI-thread posts when idle at 0f.
                if (clamped == 0f && lastPostedSilenceProgress == 0f) return
                if (kotlin.math.abs(clamped - lastPostedSilenceProgress) < 0.03f && clamped != 0f && clamped != 1f) return
                lastPostedSilenceProgress = clamped
                post(session) { it.onSilenceProgress(clamped) }
            }

            fun ensureKws(): com.k2fsa.sherpa.onnx.OnlineStream? {
                if (kwsStream == null) kwsStream = SherpaWakeWordSpotter.createStream(ctx)
                return kwsStream
            }

            fun resetKws() {
                SherpaWakeWordSpotter.releaseStream(kwsStream)
                kwsStream = null
            }

            fun enterIdleState() {
                endpointer.resetUtterance()
                standbyOnsetSample = -1L
                awaitingPostWakeSpeech = false
                postWakeSpeechMs = 0L
                when (requestedMode) {
                    ContinuousListenMode.WAKE_WORD -> {
                        state = State.STANDBY_WAKE
                        wakeConfirmed = false
                    }
                    ContinuousListenMode.WAKE_CONFIRMED -> {
                        state = State.FOLLOW_UP_WAIT
                        wakeConfirmed = true
                        followUpDeadline = SystemClock.elapsedRealtime() + FOLLOW_UP_WINDOW_MS
                    }
                    ContinuousListenMode.OPEN_MIC -> {
                        state = State.OPEN_LISTEN
                        wakeConfirmed = false
                        lastSpeechAtMs = SystemClock.elapsedRealtime()
                    }
                }
            }

            fun beginUtterance(fromSample: Long, isWakeTail: Boolean = false) {
                forceFinishRequested.set(false)
                val cap = UtteranceCapture(session, wakeConfirmed)
                cap.begin()
                val pre = ring.readFrom(fromSample)
                if (pre.isNotEmpty()) cap.feed(pre)
                utterance = cap
                state = State.CAPTURING
                awaitingPostWakeSpeech = isWakeTail
                postWakeSpeechMs = 0L
                emitSilenceProgress(0f)
                if (!isWakeTail) {
                    post(session) { it.onSpeechStarted() }
                }
            }

            fun finishUtterance(discard: Boolean) {
                forceFinishRequested.set(false)
                emitSilenceProgress(0f)
                val wasWakeOnlyPause = awaitingPostWakeSpeech && postWakeSpeechMs < POST_WAKE_PROMPT_MIN_SPEECH_MS
                awaitingPostWakeSpeech = false
                postWakeSpeechMs = 0L
                val cap = utterance ?: return
                utterance = null
                if (wasWakeOnlyPause) {
                    // User said only the wake word ("Aegin") and paused to see Listening mode: skip transcribing
                    // the lone wake word and wait patiently in FOLLOW_UP_WAIT for the actual prompt.
                    cap.cancel()
                    endpointer.resetUtterance()
                    state = State.FOLLOW_UP_WAIT
                    wakeConfirmed = true
                    followUpDeadline = SystemClock.elapsedRealtime() + FOLLOW_UP_WINDOW_MS
                    return
                }
                if (discard) {
                    cap.cancel()
                    post(session) { it.onUtteranceDiscarded() }
                    enterIdleState()
                    return
                }
                state = State.TRANSCRIBING
                transcribingId = cap.id
                warnedBusyForId = -1L
                post(session) { it.onTranscribing() }
                cap.finish { text ->
                    // Called on main thread.
                    if (sessionSeq.get() != session) return@finish
                    if (text == null) {
                        // Hard transcriber failure without fallback.
                        listener?.onError("Speech transcription is unavailable.", recoverable = false)
                        return@finish
                    }
                    val clean = stripNonSpeechTranscriptArtifacts(text)
                    if (clean.isBlank() && !cap.wakeConfirmed) {
                        listener?.onUtteranceDiscarded()
                    } else {
                        listener?.onUtterance(clean, cap.wakeConfirmed)
                    }
                    transcriptionDoneId.set(cap.id)
                }
            }

            while (running.get() && sessionSeq.get() == session) {
                val read = rec.read(frame, 0, frame.size)
                if (read <= 0) {
                    if (read < 0) break
                    continue
                }
                if (injectMix) injector?.mixInto(frame, read) else injector?.overwrite(frame, read)
                if (voiceCommMode() != openedInCommMode) {
                    // Audio mode changed after the mic opened: reopen it with the right source for the new mode.
                    Log.i(TAG, "Audio mode changed (commMode=${voiceCommMode()}); reopening microphone")
                    uiHandler.post { restartCapture() }
                    break
                }

                if (seenModeToken != modeChangeToken) {
                    seenModeToken = modeChangeToken
                    utterance?.cancel()
                    utterance = null
                    if (activity == Activity.BARGE_IN) {
                        if (bargeKws == null) bargeKws = SherpaWakeWordSpotter.createStream(ctx, sensitive = true)
                        DebugWavInjector.openIfPresent(ctx, "voice_inject_bargein.wav")?.let {
                            injector?.close()
                            injector = it
                            injectMix = true
                        }
                    } else {
                        SherpaWakeWordSpotter.releaseStream(bargeKws)
                        bargeKws = null
                    }
                    listenReset = activity == Activity.LISTEN
                }
                if (activity != Activity.LISTEN) {
                    // Stream stays open (keeping the platform echo processing adapted and the ring filled).
                    val fl = FloatArray(read)
                    var sq = 0.0
                    for (i in 0 until read) {
                        val v = frame[i] / 32768f
                        fl[i] = v
                        sq += (v * v).toDouble()
                    }
                    ring.write(fl)
                    val cb = bargeIn
                    if (activity == Activity.BARGE_IN && cb != null) {
                        val lvl = (sqrt(sq / read).toFloat() * 5f).coerceIn(0f, 1f)
                        uiHandler.post { if (bargeIn === cb) cb.onRmsLevel(lvl) }
                        val spotted = bargeKws?.let { SherpaWakeWordSpotter.feedSamples(it, fl, SAMPLE_RATE) }
                        if (spotted != null) {
                            if (cb.isSelfTrigger(spotted)) {
                                Log.i(TAG, "KWS match '$spotted' suppressed (Aegin's own name being spoken)")
                            } else {
                                Log.i(TAG, "KWS barge-in triggered on persistent stream: keyword=$spotted")
                                pendingWakeFromSample = ring.totalSamples - msToSamples(1_500L)
                                activity = Activity.IDLE
                                bargeIn = null
                                uiHandler.post { cb.onDetected(spotted) }
                            }
                        }
                    }
                    continue
                }
                if (listenReset) {
                    listenReset = false
                    if (requestedMode != ContinuousListenMode.OPEN_MIC) ensureKws() else resetKws()
                    val carriedOnset = if (endpointer.inUtterance) pendingOnsetSample else -1L
                    enterIdleState()
                    if (requestedMode == ContinuousListenMode.WAKE_CONFIRMED && carriedOnset >= 0) {
                        // The request started while the wake-word-only utterance was being transcribed: keep it.
                        endpointer.forceStart()
                        beginUtterance(carriedOnset - msToSamples(OPEN_MIC_PRE_ROLL_MS))
                    }
                    pendingOnsetSample = -1L
                    val wakeFrom = pendingWakeFromSample
                    pendingWakeFromSample = -1L
                    if (requestedMode == ContinuousListenMode.WAKE_CONFIRMED && wakeFrom >= 0) {
                        // Barge-in on this same stream: capture from just before the wake word (already buffered).
                        endpointer.forceStart()
                        beginUtterance(wakeFrom)
                    } else if (requestedMode == ContinuousListenMode.WAKE_CONFIRMED) {
                        // Barge-in hand-off from a separate monitor stream: seed its audio as pre-roll.
                        val handoff = handoffProvider()
                        if (handoff != null && handoff.isNotEmpty()) {
                            val start = ring.totalSamples
                            ring.write(handoff)
                            endpointer.forceStart()
                            beginUtterance(start)
                        }
                    }
                }

                val floats = FloatArray(read)
                var sumSq = 0.0
                for (i in 0 until read) {
                    val v = frame[i] / 32768f
                    floats[i] = v
                    sumSq += (v * v).toDouble()
                }
                val rms = sqrt(sumSq / read).toFloat()
                val nowMs = SystemClock.elapsedRealtime()
                levelPeak = maxOf(levelPeak, rms)
                levelSum += rms
                levelFrames++
                if (nowMs - levelWindowStart >= 3_000L) {
                    Log.d(TAG, "Continuous mic level avg=${"%.4f".format(levelSum / levelFrames)} peak=${"%.4f".format(levelPeak)} state=$state")
                    levelPeak = 0f
                    levelSum = 0.0
                    levelFrames = 0
                    levelWindowStart = nowMs
                }
                // Digital silence (exact zeros) means this capture is being muted by the OS (e.g. call-mode policy).
                if (injector == null && sumSq == 0.0) {
                    if (silentSinceMs < 0) silentSinceMs = nowMs
                    if (nowMs - silentSinceMs >= 4_000L) {
                        Log.w(TAG, "Continuous capture receives digital silence (source=$chosenSource); requesting audio recovery")
                        silentSinceMs = -1L
                        onSilentMic()
                    }
                } else {
                    silentSinceMs = -1L
                }
                val frameStartSample = ring.totalSamples
                ring.write(floats)
                post(session) { it.onRmsLevel((rms * 5f).coerceIn(0f, 1f)) }

                when (state) {
                    State.STANDBY_WAKE -> {
                        val ev = feedEndpointer(rms, floats)
                        if (ev == UtteranceEndpointer.Event.SPEECH_START) {
                            standbyOnsetSample = frameStartSample - (endpointerOnsetSamples())
                        } else if (!endpointer.inUtterance) {
                            standbyOnsetSample = -1L
                        }
                        val stream = ensureKws()
                        val spotted = stream?.let { SherpaWakeWordSpotter.feedSamples(it, floats, SAMPLE_RATE) }
                        if (spotted != null) {
                            wakeConfirmed = true
                            wakeAtSample = ring.totalSamples
                            post(session) { it.onWakeWordDetected(spotted) }
                            if (endpointer.inUtterance) {
                                // Speaking straight through ("Aegin, what's the weather") OR saying only "Aegin"
                                // and pausing: capture in wake-tail mode so if they pause, we stay cleanly in
                                // Listening mode (FOLLOW_UP_WAIT) without flashing Transcribing on the wake word alone.
                                val from = if (standbyOnsetSample >= 0) standbyOnsetSample - SAMPLE_RATE / 5
                                else wakeAtSample - msToSamples(WAKE_PRE_ROLL_MS)
                                beginUtterance(from, isWakeTail = true)
                            } else {
                                state = State.FOLLOW_UP_WAIT
                                followUpDeadline = SystemClock.elapsedRealtime() + FOLLOW_UP_WINDOW_MS
                            }
                        }
                    }
                    State.FOLLOW_UP_WAIT -> {
                        val ev = feedEndpointer(rms, floats)
                        if (ev == UtteranceEndpointer.Event.SPEECH_START) {
                            beginUtterance(frameStartSample - endpointerOnsetSamples() - msToSamples(OPEN_MIC_PRE_ROLL_MS))
                        } else if (SystemClock.elapsedRealtime() > followUpDeadline) {
                            if (requestedMode == ContinuousListenMode.WAKE_CONFIRMED) requestedModeFallbackToWake()
                            state = State.STANDBY_WAKE
                            wakeConfirmed = false
                            resetKws()
                            ensureKws()
                            post(session) { it.onFollowUpWindowExpired() }
                        }
                    }
                    State.OPEN_LISTEN -> {
                        val ev = feedEndpointer(rms, floats)
                        if (ev == UtteranceEndpointer.Event.SPEECH_START) {
                            lastSpeechAtMs = SystemClock.elapsedRealtime()
                            beginUtterance(frameStartSample - endpointerOnsetSamples() - msToSamples(OPEN_MIC_PRE_ROLL_MS))
                        } else if (SystemClock.elapsedRealtime() - lastSpeechAtMs >= IDLE_TIMEOUT_MS) {
                            lastSpeechAtMs = SystemClock.elapsedRealtime()
                            post(session) { it.onIdleTimeout() }
                        }
                    }
                    State.CAPTURING -> {
                        val cap = utterance
                        cap?.feed(floats)
                        if (forceFinishRequested.getAndSet(false)) {
                            awaitingPostWakeSpeech = false
                            endpointer.resetUtterance()
                            finishUtterance(discard = false)
                        } else {
                            val ev = feedEndpointer(rms, floats)
                            if (awaitingPostWakeSpeech && endpointer.inUtterance && endpointer.silenceProgress == 0f) {
                                postWakeSpeechMs += frameMs
                                if (postWakeSpeechMs >= POST_WAKE_PROMPT_MIN_SPEECH_MS) {
                                    awaitingPostWakeSpeech = false
                                    post(session) { it.onSpeechStarted() }
                                }
                            }
                            // If Android's OS recognizer finalized early during a brief mid-sentence pause and
                            // the user resumed speaking, spin up a continuation recognizer so trailing words aren't lost.
                            if (cap != null && cap.segmentEndedEarly && endpointer.inUtterance && endpointer.silenceProgress == 0f) {
                                cap.resumeRecognizerAfterPause(ring.readFrom(frameStartSample - msToSamples(400L)))
                            }
                            when (ev) {
                                UtteranceEndpointer.Event.SPEECH_END, UtteranceEndpointer.Event.MAX_LENGTH -> finishUtterance(discard = false)
                                UtteranceEndpointer.Event.TOO_SHORT -> finishUtterance(discard = !wakeConfirmed)
                                else -> {
                                    if (!awaitingPostWakeSpeech) {
                                        emitSilenceProgress(endpointer.silenceProgress)
                                    }
                                }
                            }
                        }
                    }
                    State.TRANSCRIBING -> {
                        // Keep the noise floor calibrated and remember where new speech started.
                        if (feedEndpointer(rms, floats) == UtteranceEndpointer.Event.SPEECH_START) {
                            pendingOnsetSample = frameStartSample - endpointerOnsetSamples()
                            if (warnedBusyForId != transcribingId) {
                                warnedBusyForId = transcribingId
                                post(session) { it.onSpeechWhileBusy() }
                            }
                        } else if (!endpointer.inUtterance) {
                            pendingOnsetSample = -1L
                        }
                        if (transcriptionDoneId.get() == transcribingId) {
                            lastSpeechAtMs = SystemClock.elapsedRealtime()
                            enterIdleState()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Continuous capture failed", t)
            post(session) { it.onError("Continuous listening stopped: ${t.message}", recoverable = false) }
        } finally {
            if (activeRecord === record) activeRecord = null
            SherpaWakeWordSpotter.releaseStream(kwsStream)
            SherpaWakeWordSpotter.releaseStream(bargeKws)
            runCatching { vad?.release() }
            runCatching { ns?.release() }
            runCatching { record?.stop() }
            runCatching { record?.release() }
            injector?.close()
            Log.i(TAG, "Continuous capture stopped")
        }
    }

    /** Id of the most recent utterance whose transcription callback completed. */
    private val transcriptionDoneId = AtomicLong(-1L)
    private val utteranceSeq = AtomicLong(0L)

    private fun requestedModeFallbackToWake() {
        requestedMode = ContinuousListenMode.WAKE_WORD
    }

    private fun msToSamples(ms: Long): Long = ms * SAMPLE_RATE / 1000L
    private fun endpointerOnsetSamples(): Long = msToSamples(160L)

    // ---------------------------------------------------------------------------------------- utterances

    /** One utterance: always buffers PCM (for whisper fallback) and streams it to the OS recognizer when possible. */
    private inner class UtteranceCapture(private val session: Long, val wakeConfirmed: Boolean) {
        val id: Long = utteranceSeq.incrementAndGet()
        private val chunks = ArrayList<FloatArray>()
        private val finalizedSegments = java.util.Collections.synchronizedList(ArrayList<String>())
        @Volatile private var piped: PipedOsRecognizer? = null
        @Volatile var segmentEndedEarly: Boolean = false
            private set

        private fun startPipedRecognizer(): PipedOsRecognizer? {
            if (!canUsePipedOsRecognizer()) return null
            segmentEndedEarly = false
            lateinit var p: PipedOsRecognizer
            p = PipedOsRecognizer(
                session = session,
                partialPrefix = { synchronized(finalizedSegments) { finalizedSegments.joinToString(" ") } },
                onEarlySegment = { text ->
                    if (text.isNotBlank()) finalizedSegments.add(text)
                    if (piped === p) piped = null
                    segmentEndedEarly = true
                    val combined = synchronized(finalizedSegments) { finalizedSegments.joinToString(" ") }
                    if (combined.isNotEmpty() && sessionSeq.get() == session) {
                        listener?.onPartialTranscript(combined)
                    }
                }
            )
            p.start()
            piped = p
            return p
        }

        fun begin() {
            startPipedRecognizer()
        }

        fun resumeRecognizerAfterPause(preRoll: FloatArray) {
            if (!segmentEndedEarly || piped != null) return
            val p = startPipedRecognizer() ?: return
            if (preRoll.isNotEmpty()) p.write(preRoll)
        }

        fun feed(samples: FloatArray) {
            chunks.add(samples)
            piped?.write(samples)
        }

        fun cancel() {
            segmentEndedEarly = false
            piped?.cancel()
            piped = null
            finalizedSegments.clear()
            chunks.clear()
        }

        /** [onText] runs on the main thread; null means no transcriber could produce a result. */
        fun finish(onText: (String?) -> Unit) {
            segmentEndedEarly = false
            val pcm = flatten()
            val p = piped
            if (p != null) {
                p.finish(
                    onResult = { text ->
                        val parts = synchronized(finalizedSegments) { finalizedSegments.toMutableList() }
                        if (text.isNotBlank()) parts.add(text)
                        onText(parts.joinToString(" ").trim())
                    },
                    onBroken = {
                        val prior = synchronized(finalizedSegments) { finalizedSegments.joinToString(" ").trim() }
                        if (prior.isNotEmpty()) {
                            onText(prior)
                        } else {
                            osPipeBroken = true
                            Log.w(TAG, "Piped OS recognizer unsupported/failed; falling back")
                            transcribeWithWhisper(pcm, onText)
                        }
                    }
                )
            } else {
                val prior = synchronized(finalizedSegments) { finalizedSegments.joinToString(" ").trim() }
                if (prior.isNotEmpty()) {
                    uiHandler.post { onText(prior) }
                } else {
                    transcribeWithWhisper(pcm, onText)
                }
            }
        }

        private fun transcribeWithWhisper(pcm: FloatArray, onText: (String?) -> Unit) {
            if (!isWhisperReady()) {
                uiHandler.post { onText(null) }
                return
            }
            thread(name = "aegin-continuous-whisper", isDaemon = true) {
                val (ok, text) = WhisperJniBridge.transcribePcm(ctx, pcm)
                uiHandler.post { onText(if (ok) text else "") }
            }
        }

        private fun flatten(): FloatArray {
            val out = FloatArray(chunks.sumOf { it.size })
            var o = 0
            for (c in chunks) {
                c.copyInto(out, o)
                o += c.size
            }
            return out
        }

        /** Streams 16-bit PCM into the OS SpeechRecognizer through a pipe (Android 13+ EXTRA_AUDIO_SOURCE). */
        private inner class PipedOsRecognizer(
            private val session: Long,
            private val partialPrefix: () -> String,
            private val onEarlySegment: (String) -> Unit
        ) {
            private val queue = LinkedBlockingQueue<ByteArray>()
            private val eof = ByteArray(0)
            private var recognizer: SpeechRecognizer? = null
            private var readSide: ParcelFileDescriptor? = null
            private var writeSide: ParcelFileDescriptor? = null
            @Volatile private var done = false
            private var resultCb: ((String) -> Unit)? = null
            private var brokenCb: (() -> Unit)? = null
            private var lastPartial = ""
            private var finished = false
            private var pendingOutcome: (() -> Unit)? = null

            fun start() {
                val pipe = ParcelFileDescriptor.createPipe()
                readSide = pipe[0]
                writeSide = pipe[1]
                thread(name = "aegin-stt-pipe-writer", isDaemon = true) {
                    val out = ParcelFileDescriptor.AutoCloseOutputStream(writeSide)
                    try {
                        while (true) {
                            val chunk = queue.take()
                            if (chunk === eof) break
                            out.write(chunk)
                        }
                    } catch (_: Exception) {
                    } finally {
                        runCatching { out.close() }
                    }
                }
                uiHandler.post {
                    if (done) return@post
                    try {
                        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
                        recognizer = sr
                        sr.setRecognitionListener(listenerImpl)
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                            // Our own endpointer decides the end of speech; keep the recognizer from cutting early.
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500L)
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                // Bias the decoder toward the assistant's name so "Aegin" is spelled correctly.
                                putStringArrayListExtra(
                                    RecognizerIntent.EXTRA_BIASING_STRINGS,
                                    ArrayList(com.reveila.voice.VoiceVocabulary.biasingTerms)
                                )
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                            }
                        }
                        sr.startListening(intent)
                    } catch (e: Exception) {
                        Log.w(TAG, "Piped recognizer start failed: ${e.message}")
                        deliverBroken()
                    }
                }
            }

            fun write(samples: FloatArray) {
                if (done) return
                val bytes = ByteArray(samples.size * 2)
                for (i in samples.indices) {
                    val s = (samples[i] * 32767f).toInt().coerceIn(-32768, 32767)
                    bytes[2 * i] = (s and 0xFF).toByte()
                    bytes[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
                }
                queue.offer(bytes)
            }

            fun finish(onResult: (String) -> Unit, onBroken: () -> Unit) {
                uiHandler.post {
                    resultCb = onResult
                    brokenCb = onBroken
                    finished = true
                    queue.offer(eof)
                    pendingOutcome?.let { it(); pendingOutcome = null }
                    // Watchdog: if the recognizer never answers, fall back.
                    uiHandler.postDelayed({
                        if (!done) {
                            Log.w(TAG, "Piped recognizer timed out; falling back")
                            deliverBroken()
                        }
                    }, 6_000L)
                }
            }

            fun cancel() {
                done = true
                queue.offer(eof)
                uiHandler.post { teardown() }
            }

            private fun teardown() {
                runCatching { recognizer?.cancel() }
                runCatching { recognizer?.destroy() }
                recognizer = null
                runCatching { readSide?.close() }
                readSide = null
            }

            private fun deliverResult(text: String) {
                if (done) return
                if (!finished) {
                    // Recognizer ended early during a mid-sentence pause: store this segment and release
                    // this recognizer so UtteranceCapture can open a continuation if the user keeps talking.
                    done = true
                    queue.offer(eof)
                    teardown()
                    onEarlySegment(text)
                    return
                }
                done = true
                teardown()
                resultCb?.invoke(text)
            }

            private fun deliverBroken() {
                if (done) return
                if (!finished) {
                    pendingOutcome = { deliverBroken() }
                    return
                }
                done = true
                teardown()
                brokenCb?.invoke()
            }

            private val listenerImpl = object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        lastPartial = text
                        val prefix = partialPrefix()
                        val display = if (prefix.isEmpty()) text else "$prefix $text"
                        if (sessionSeq.get() == session) listener?.onPartialTranscript(display)
                    }
                }

                override fun onResults(results: Bundle?) {
                    val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull { !it.isNullOrBlank() }?.trim()
                    Log.i(TAG, "Piped OS STT result='${best ?: lastPartial}'")
                    deliverResult(best ?: lastPartial)
                }

                override fun onError(error: Int) {
                    Log.w(TAG, "Piped OS STT onError=$error partial='$lastPartial'")
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> deliverResult(lastPartial)
                        else -> if (lastPartial.count { it.isLetterOrDigit() } >= 2) deliverResult(lastPartial) else deliverBroken()
                    }
                }
            }
        }
    }

    /** Fixed-size float ring buffer addressed by absolute sample index. */
    private class PcmRing(private val capacity: Int) {
        private val buf = FloatArray(capacity)
        var totalSamples = 0L
            private set

        fun write(samples: FloatArray) {
            for (s in samples) {
                buf[(totalSamples % capacity).toInt()] = s
                totalSamples++
            }
        }

        /** Returns samples from absolute index [from] (clamped to what is still buffered) up to now. */
        fun readFrom(from: Long): FloatArray {
            val oldest = (totalSamples - capacity).coerceAtLeast(0L)
            val start = from.coerceIn(oldest, totalSamples)
            val n = (totalSamples - start).toInt()
            val out = FloatArray(n)
            for (i in 0 until n) out[i] = buf[((start + i) % capacity).toInt()]
            return out
        }
    }

}

/**
 * Debug builds only: plays a 16 kHz mono 16-bit WAV from `<external files>/<name>` into a capture stream (in real
 * time), then deletes it. `overwrite` replaces the microphone signal; `mixInto` adds to it (e.g. a voice over the
 * echo-cancelled loudspeaker residue during barge-in). Enables automated on-device end-to-end voice tests.
 */
internal class DebugWavInjector private constructor(private val raf: RandomAccessFile, private val file: File) {
        var exhausted = false
            private set

        fun mixInto(frame: ShortArray, n: Int) {
            if (exhausted) return
            val bytes = ByteArray(n * 2)
            val got = runCatching { raf.read(bytes) }.getOrDefault(-1)
            if (got <= 0) {
                exhausted = true
                close()
                return
            }
            for (i in 0 until minOf(n, got / 2)) {
                val inj = (bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)
                frame[i] = (frame[i] + inj.toShort()).coerceIn(-32768, 32767).toShort()
            }
        }

        fun overwrite(frame: ShortArray, n: Int) {
            if (exhausted) return
            val bytes = ByteArray(n * 2)
            val got = runCatching { raf.read(bytes) }.getOrDefault(-1)
            if (got <= 0) {
                exhausted = true
                close()
                return
            }
            val samples = got / 2
            for (i in 0 until n) {
                frame[i] = if (i < samples) {
                    ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort()
                } else 0
            }
        }

        fun close() {
            runCatching { raf.close() }
            runCatching { file.delete() }
        }

        companion object {
            private const val TAG = "AeginVoice"
            @Volatile private var handoff: DebugWavInjector? = null

            /** Barge-in → listening: the rest of an injected utterance continues in the next capture stream. */
            fun handOff(injector: DebugWavInjector) {
                if (!injector.exhausted) handoff = injector else injector.close()
            }

            fun takeHandoff(): DebugWavInjector? = handoff.also { handoff = null }

            fun openIfPresent(ctx: Context, name: String): DebugWavInjector? {
                if (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
                val f = File(ctx.getExternalFilesDir(null) ?: return null, name)
                if (!f.exists() || f.length() <= 44) return null
                return runCatching {
                    val raf = RandomAccessFile(f, "r")
                    // Locate the "data" chunk (headers vary: 44 bytes canonical, 46+ with WAVEFORMATEX/LIST chunks).
                    val head = ByteArray(minOf(512L, f.length()).toInt())
                    raf.readFully(head)
                    var dataStart = 44
                    for (i in 12 until head.size - 8) {
                        if (head[i] == 'd'.code.toByte() && head[i + 1] == 'a'.code.toByte() &&
                            head[i + 2] == 't'.code.toByte() && head[i + 3] == 'a'.code.toByte()
                        ) {
                            dataStart = i + 8
                            break
                        }
                    }
                    raf.seek(dataStart.toLong())
                    f.delete() // consumed once: the open handle keeps reading, the file never replays
                    Log.i(TAG, "Debug WAV injection active: ${f.length()} bytes (data@$dataStart)")
                    DebugWavInjector(raf, f)
                }.getOrNull()
            }
        }
    }
