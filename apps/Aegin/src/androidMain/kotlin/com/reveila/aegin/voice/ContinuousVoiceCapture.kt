package com.reveila.aegin.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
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
import com.reveila.voice.BargeInDetector
import com.reveila.voice.ContinuousListenMode
import com.reveila.voice.ContinuousListeningListener
import com.reveila.voice.OpenWakeWordStream
import com.reveila.voice.UtteranceEndpointer
import com.reveila.voice.VoiceLanguage
import com.reveila.voice.WakeWordMatch
import com.reveila.voice.matchHandsFreeWakeWord
import com.reveila.voice.resolveWakeConfirmedPrompt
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
    /** True during loudspeaker/Bluetooth hands-free when full-duplex software AEC3 + AudioSource.UNPROCESSED should run inline. */
    private val softwareAecEnabled: () -> Boolean = { false },
    /** True when audio routes over Bluetooth (car stereo / BT speaker / earbuds) where render latency is ~150-380 ms. */
    private val bluetoothAudio: () -> Boolean = { false },
    /** Active STT/TTS language preference (English, Mandarin, or Auto). */
    private val voiceLanguageProvider: () -> VoiceLanguage = { VoiceLanguage.ENGLISH },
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
        /** Soft-knee post-AEC gain when capturing from AudioSource.UNPROCESSED (raw ADC is ~7-10x quieter than VOICE_RECOGNITION). */
        const val UNPROCESSED_POST_AEC_GAIN = 7.5f
        /** Dual-stream KWS sliding reset window during long TTS replies so the beam never drifts or cuts mid-word. */
        const val BARGE_KWS_RESET_INTERVAL_MS = 4_000L
        const val BARGE_KWS_STAGGER_MS = 2_000L
        /** Dual-stream sliding reset window during standby wake listening so RNN-T beam never drifts over idle time. */
        const val STANDBY_KWS_RESET_INTERVAL_MS = 6_000L
        const val STANDBY_KWS_STAGGER_MS = 3_000L
    }

    private enum class State { STANDBY_WAKE, FOLLOW_UP_WAIT, OPEN_LISTEN, CAPTURING, TRANSCRIBING }

    /** What the persistent stream is used for right now. The microphone stays open across all of them. */
    private enum class Activity { LISTEN, IDLE, BARGE_IN }

    /** Full-duplex barge-in (wake-word KWS or open-mic adaptive RMS) while Aegis speaks, on this same echo-adapted stream. */
    class BargeInCallbacks(
        val requireWakeWord: Boolean = true,
        val isHeadset: Boolean = false,
        val isTtsOutputActive: () -> Boolean = { true },
        val onDetected: (keyword: String) -> Unit,
        val onRmsLevel: (Float) -> Unit,
        val isSelfTrigger: (keyword: String) -> Boolean = { false }
    )

    @Volatile private var activity = Activity.LISTEN
    @Volatile private var bargeIn: BargeInCallbacks? = null
    @Volatile private var activeBargeStt: BargeInPipedStt? = null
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
        val stt = activeBargeStt
        activeBargeStt = null
        if (stt != null) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                stt.cancelSyncOnMain()
            } else {
                stt.cancel()
            }
        }
        if (activity == Activity.BARGE_IN) {
            activity = Activity.IDLE
            modeChangeToken++
        }
        bargeIn = null
    }

    private val running = AtomicBoolean(false)
    private val sessionSeq = AtomicLong(0L)
    private val forceFinishRequested = AtomicBoolean(false)
    private val forceCancelRequested = AtomicBoolean(false)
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

    /** Discards any in-progress utterance without transcribing/submitting and returns cleanly to listening. */
    fun cancelCurrentUtterance() {
        forceCancelRequested.set(true)
    }

    fun isSupported(mode: ContinuousListenMode): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return false
        if (mode != ContinuousListenMode.OPEN_MIC &&
            !SherpaWakeWordSpotter.hasBundledAssets(ctx) &&
            !AndroidOpenWakeWord.hasBundledAssets(ctx)
        ) return false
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
        var kwsStreamB: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var standbyOww: OpenWakeWordStream? = null
        var kwsStreamAAgeMs = 0L
        var kwsStreamBAgeMs = -STANDBY_KWS_STAGGER_MS
        var injector = DebugWavInjector.takeHandoff() ?: DebugWavInjector.openIfPresent(ctx, INJECT_FILE)
        var injectMix = false
        var bargeKwsA: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var bargeKwsB: com.k2fsa.sherpa.onnx.OnlineStream? = null
        var bargeOww: OpenWakeWordStream? = null
        var bargeOwwPeak = 0f
        var bargeOwwPeakLabel = ""
        var bargeKwsAAgeMs = 0L
        var bargeKwsBAgeMs = 0L
        var bargeStt: BargeInPipedStt? = null
        var bargeTriggered = AtomicBoolean(false)
        var aecCanceller: FullDuplexEchoCanceller? = null
        var openMicBargeDetector: BargeInDetector? = null
        var bargeLevelPeak = 0f
        var bargeLevelSum = 0.0
        var bargeRawSum = 0.0
        var bargeLevelFrames = 0
        var bargeLevelWindowStart = 0L
        var bargeDuckLoggedUntilMs = 0L
        var bargeRecentSpeechPeak = 0f
        var bargeLastVoicePeakMs = 0L
        var vad: com.k2fsa.sherpa.onnx.Vad? = null
        var vadFailed = false
        try {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(FRAME_SAMPLES * 4)
            val openedInCommMode = voiceCommMode()
            val openedWithSoftAec = softwareAecEnabled()
            val supportsUnprocessed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && runCatching {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
                    .equals("true", ignoreCase = true)
            }.getOrDefault(false)

            val sources = when {
                openedInCommMode -> intArrayOf(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                )
                // Always try UNPROCESSED first for software AEC3 on API 24+: even when CDD's strict
                // PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED flag is false (e.g. Samsung S23 Ultra),
                // UNPROCESSED still opens and bypasses the HAL's non-linear AGC/compressor so AEC3 ERLE jumps dramatically.
                openedWithSoftAec && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N -> intArrayOf(
                    MediaRecorder.AudioSource.UNPROCESSED,
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC
                )
                else -> intArrayOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC
                )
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
            if (openedWithSoftAec) {
                // Full-duplex software AEC3 needs linear audio: skip platform NoiseSuppressor (non-linear DSP fights AEC3
                // and crushes double-talk wake words under speaker playback).
                aecCanceller = FullDuplexEchoCanceller().takeIf { it.isValid }
            } else {
                runCatching {
                    if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                }
            }
            rec.startRecording()
            Log.i(
                TAG,
                "Continuous capture started (mode=$requestedMode, source=$chosenSource, unprocessedSupported=$supportsUnprocessed, softAec=${aecCanceller?.backendName ?: "off"}, osPipe=${canUsePipedOsRecognizer()}, whisper=${isWhisperReady()}, inject=${injector != null})"
            )
            var levelPeak = 0f
            var levelSum = 0.0
            var levelFrames = 0
            var levelWindowStart = SystemClock.elapsedRealtime()
            var silentSinceMs = -1L

            val ring = PcmRing((SAMPLE_RATE * RING_SECONDS).toInt())
            val endpointer = UtteranceEndpointer()
            val frame = ShortArray(FRAME_SAMPLES)
            val aecRefFrame = ShortArray(FRAME_SAMPLES)
            val aecOutFrame = ShortArray(FRAME_SAMPLES)
            val captureTs = AudioTimestamp()
            var smoothedCaptureLatencyMs = 20
            var totalCapturedFrames = 0L
            // Pre-KWS 1-pole 120 Hz HPF state (strips phone-body speaker bass resonance during barge-in).
            var hpfPrevIn = 0f
            var hpfPrevOut = 0f
            val hpfAlpha = 0.954f // fc ~= 120 Hz @ 16 kHz
            // Smooth syllable-preserving AGC gain states (avoid 25 Hz per-frame gain pumping inside Zipformer mel features).
            var bargeAgcGain = 1.0f
            var standbyAgcGain = 1.0f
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
            var standbySawSpeech = false
            var standbyQuietMs = 0L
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
            val keepFollowUpOnDone = AtomicBoolean(false)

            fun emitSilenceProgress(progress: Float) {
                val clamped = progress.coerceIn(0f, 1f)
                // Quantize slightly to avoid redundant UI-thread posts when idle at 0f.
                if (clamped == 0f && lastPostedSilenceProgress == 0f) return
                if (kotlin.math.abs(clamped - lastPostedSilenceProgress) < 0.03f && clamped != 0f && clamped != 1f) return
                lastPostedSilenceProgress = clamped
                post(session) { it.onSilenceProgress(clamped) }
            }

            var kwsAppliedVersion = -1L

            fun ensureKws(): com.k2fsa.sherpa.onnx.OnlineStream? {
                val curVer = com.reveila.voice.PersonalWakeWordAdapter.version
                if ((kwsStream != null || kwsStreamB != null) && kwsAppliedVersion != curVer) {
                    SherpaWakeWordSpotter.releaseStream(kwsStream)
                    SherpaWakeWordSpotter.releaseStream(kwsStreamB)
                    kwsStream = null
                    kwsStreamB = null
                }
                if (kwsStream == null) {
                    kwsStream = SherpaWakeWordSpotter.createStream(ctx)
                    kwsStreamAAgeMs = 0L
                    kwsAppliedVersion = curVer
                }
                if (kwsStreamB == null) {
                    kwsStreamB = SherpaWakeWordSpotter.createStream(ctx)
                    kwsStreamBAgeMs = -STANDBY_KWS_STAGGER_MS
                }
                return kwsStream
            }

            fun resetKws() {
                SherpaWakeWordSpotter.releaseStream(kwsStream)
                SherpaWakeWordSpotter.releaseStream(kwsStreamB)
                kwsStream = null
                kwsStreamB = null
                kwsStreamAAgeMs = 0L
                kwsStreamBAgeMs = -STANDBY_KWS_STAGGER_MS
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
                        standbySawSpeech = false
                        standbyQuietMs = 0L
                        SherpaWakeWordSpotter.resetStream(kwsStream)
                        SherpaWakeWordSpotter.resetStream(kwsStreamB)
                        standbyOww?.reset()
                        kwsStreamAAgeMs = 0L
                        kwsStreamBAgeMs = -STANDBY_KWS_STAGGER_MS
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
                val cap = UtteranceCapture(session, wakeConfirmed, suppressPartials = isWakeTail)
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
                keepFollowUpOnDone.set(false)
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
                        if (cap.wakeConfirmed && (clean.isBlank() || resolveWakeConfirmedPrompt(clean).isBlank())) {
                            // Lone wake word or empty OS-STT no-match after confirmed wake: keep capture in FOLLOW_UP_WAIT
                            // (Listening mode) instead of dropping back to STANDBY_WAKE.
                            keepFollowUpOnDone.set(true)
                        }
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
                totalCapturedFrames += read
                if (injectMix) injector?.mixInto(frame, read) else injector?.overwrite(frame, read)
                if (voiceCommMode() != openedInCommMode || softwareAecEnabled() != openedWithSoftAec) {
                    // Audio route/mode changed after mic opened (e.g. headset plugged/unplugged): reopen with ideal source.
                    Log.i(TAG, "Audio mode changed (commMode=${voiceCommMode()}, softAec=${softwareAecEnabled()}); reopening microphone")
                    uiHandler.post { restartCapture() }
                    break
                }

                // Inline full-duplex WebRTC AEC3 with continuous 10 ms clock cadence & AudioTimestamp delay alignment.
                // Run on EVERY frame (padding zero reference when speaker is silent) so AEC3's internal delay
                // estimator & adaptive filter stay smoothly locked across utterances without timing slips.
                var rawFrameRms = 0f
                val activeCanceller = aecCanceller
                if (activeCanceller != null) {
                    var rawSq = 0.0
                    for (i in 0 until read) {
                        val v = frame[i] / 32768.0
                        rawSq += v * v
                    }
                    rawFrameRms = sqrt(rawSq / read).toFloat()

                    // Measure live capture pipeline delay via AudioRecord.getTimestamp (API 24+)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        rec.getTimestamp(captureTs, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                    ) {
                        val nowNs = System.nanoTime()
                        val ageMs = ((nowNs - captureTs.nanoTime) / 1_000_000.0)
                        val expectedPos = captureTs.framePosition + (ageMs * SAMPLE_RATE / 1000.0)
                        val capLagMs = ((expectedPos - totalCapturedFrames) * 1000.0 / SAMPLE_RATE).toInt()
                        if (capLagMs in 5..120) {
                            smoothedCaptureLatencyMs = (smoothedCaptureLatencyMs * 3 + capLagMs) / 4
                        }
                    }

                    // Keep EchoReference tightly aligned (~20 ms max) with our continuous 10 ms render clock
                    // so crystal drift never introduces a >100 ms delay jump into WebRTC AEC3.
                    if (EchoReference.bufferedSamples() > 1_600) {
                        EchoReference.trimTo(320)
                    }
                    val refQueuedMs = (EchoReference.bufferedSamples() * 1000) / SAMPLE_RATE
                    EchoReference.pop(aecRefFrame, read)
                    // True remaining acoustic+HAL delay after subtracting what was already queued in EchoReference.
                    // Built-in speaker: ~64-72 ms (clamped 50..85 ms). Bluetooth/car stereo: ~150-380 ms (clamped 40..420 ms).
                    val minHint = if (bluetoothAudio()) 40 else 50
                    val maxHint = if (bluetoothAudio()) 420 else 85
                    val totalDelayMs = (EchoReference.estimatedRenderLatencyMs - refQueuedMs + smoothedCaptureLatencyMs)
                        .coerceIn(minHint, maxHint)
                    activeCanceller.processBlock(frame, aecRefFrame, aecOutFrame, read, totalDelayMs)
                    if (EchoReference.isActive || activity == Activity.BARGE_IN) {
                        aecOutFrame.copyInto(frame, 0, 0, read)
                    }
                }

                // UNPROCESSED raw ADC is ~6-7x quieter than VOICE_RECOGNITION; apply soft-knee gain *after* AEC3
                // so AEC3 gets pure linear audio (20 dB ERLE!) while KWS, open-mic barge-in, and STT get full-level speech
                // without hard-clipping close-up loud speech.
                val postAecScale = if (chosenSource == MediaRecorder.AudioSource.UNPROCESSED) UNPROCESSED_POST_AEC_GAIN else 1.0f
                if (postAecScale > 1.01f) {
                    for (i in 0 until read) {
                        val x = (frame[i] / 32768f) * postAecScale
                        val shaped = (x / (1f + 0.45f * kotlin.math.abs(x))).coerceIn(-0.95f, 0.95f)
                        frame[i] = (shaped * 32767f).toInt().toShort()
                    }
                }
                val scaledRawRms = rawFrameRms * postAecScale

                if (seenModeToken != modeChangeToken) {
                    seenModeToken = modeChangeToken
                    utterance?.cancel()
                    utterance = null
                    // Never run OS NoiseSuppressor during KWS barge-in (squashes double-talk wake words).
                    val suppressNsForBarge = activity == Activity.BARGE_IN && bargeIn?.requireWakeWord == true
                    runCatching { ns?.enabled = !suppressNsForBarge }
                    if (activity == Activity.BARGE_IN) {
                        val cb = bargeIn
                        bargeLevelPeak = 0f
                        bargeLevelSum = 0.0
                        bargeRawSum = 0.0
                        bargeLevelFrames = 0
                        bargeLevelWindowStart = SystemClock.elapsedRealtime()
                        bargeDuckLoggedUntilMs = 0L
                        bargeRecentSpeechPeak = 0f
                        bargeLastVoicePeakMs = 0L
                        EchoReference.clearDuck()
                        hpfPrevIn = 0f
                        hpfPrevOut = 0f
                        bargeAgcGain = 1.0f
                        if (cb?.requireWakeWord == true) {
                            openMicBargeDetector = null
                            bargeStt?.cancel()
                            bargeStt = null
                            bargeTriggered = AtomicBoolean(false)
                            bargeKwsAAgeMs = 0L
                            bargeKwsBAgeMs = -BARGE_KWS_STAGGER_MS
                            bargeOwwPeak = 0f
                            bargeOwwPeakLabel = ""
                            if (bargeOww == null) bargeOww = AndroidOpenWakeWord.createBargeInStream(ctx)
                            else bargeOww?.reset()
                            // OWW-only barge-in: disable Sherpa KWS and piped OS-STT whenever custom openWakeWord
                            // is available (eliminates 100% of Sherpa single-word "Aegis" self-interrupts and OS-STT
                            // Binder churn while Aegis is speaking). Keep Sherpa strictly as fallback if OWW failed.
                            if (bargeOww != null) {
                                SherpaWakeWordSpotter.releaseStream(bargeKwsA)
                                SherpaWakeWordSpotter.releaseStream(bargeKwsB)
                                bargeKwsA = null
                                bargeKwsB = null
                                activeBargeStt = null
                            } else {
                                if (bargeKwsA == null) bargeKwsA = SherpaWakeWordSpotter.createStream(ctx, sensitive = false)
                                else SherpaWakeWordSpotter.resetStream(bargeKwsA)
                                if (bargeKwsB == null) bargeKwsB = SherpaWakeWordSpotter.createStream(ctx, sensitive = false)
                                else SherpaWakeWordSpotter.resetStream(bargeKwsB)
                            }
                            DebugWavInjector.openIfPresent(ctx, "voice_inject_bargein.wav")?.let {
                                injector?.close()
                                injector = it
                                injectMix = true
                            }
                        } else {
                            bargeStt?.cancel()
                            bargeStt = null
                            SherpaWakeWordSpotter.releaseStream(bargeKwsA)
                            SherpaWakeWordSpotter.releaseStream(bargeKwsB)
                            bargeKwsA = null
                            bargeKwsB = null
                            val hs = cb?.isHeadset == true
                            openMicBargeDetector = BargeInDetector(
                                isHeadsetMode = hs,
                                startupGraceMs = if (hs) 180L else 400L,
                                speechThreshold = if (hs) 0.032f else 0.038f,
                                echoBaselineMultiplier = if (hs) 1.6f else 1.8f,
                                echoBaselineMargin = if (hs) 0.015f else 0.020f,
                                maxAdaptiveThreshold = if (hs) 0.14f else 0.14f,
                                requiredSustainedSpeechMs = if (hs) 120L else 120L,
                                allowedBriefDipMs = 160L
                            )
                        }
                    } else {
                        bargeStt?.cancel()
                        bargeStt = null
                        SherpaWakeWordSpotter.releaseStream(bargeKwsA)
                        SherpaWakeWordSpotter.releaseStream(bargeKwsB)
                        bargeKwsA = null
                        bargeKwsB = null
                        openMicBargeDetector = null
                    }
                    listenReset = activity == Activity.LISTEN
                }
                if (activity != Activity.LISTEN) {
                    // Stream stays open (keeping WebRTC AEC3 converged and the ring filled).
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
                        val rmsBarge = sqrt(sq / read).toFloat().coerceIn(0f, 1f)
                        val lvl = (rmsBarge * 5f).coerceIn(0f, 1f)
                        uiHandler.post { if (bargeIn === cb) cb.onRmsLevel(lvl) }
                        val nowMs = SystemClock.elapsedRealtime()
                        bargeLevelPeak = maxOf(bargeLevelPeak, rmsBarge)
                        bargeLevelSum += rmsBarge
                        bargeRawSum += rawFrameRms
                        bargeLevelFrames++
                        if (cb.requireWakeWord) {
                            if (nowMs - bargeLevelWindowStart >= 3_000L && bargeLevelFrames > 0) {
                                val refQueuedMs = (EchoReference.bufferedSamples() * 1000) / SAMPLE_RATE
                                val minHint = if (bluetoothAudio()) 40 else 50
                                val maxHint = if (bluetoothAudio()) 420 else 85
                                val effHint = (EchoReference.estimatedRenderLatencyMs - refQueuedMs + smoothedCaptureLatencyMs).coerceIn(minHint, maxHint)
                                val aecInfo = aecCanceller?.let {
                                    " raw=${"%.4f".format(bargeRawSum / bargeLevelFrames)} ${it.metricsSummary()} hintDelay=${effHint}ms refBuf=${refQueuedMs}ms"
                                } ?: ""
                                val owwInfo = if (bargeOww != null) {
                                    " owwMax=${"%.2f".format(bargeOwwPeak)}(${bargeOwwPeakLabel.ifEmpty { "-" }})"
                                } else ""
                                Log.d(
                                    TAG,
                                    "KWS barge-in mic level avg=${"%.4f".format(bargeLevelSum / bargeLevelFrames)} peak=${"%.4f".format(bargeLevelPeak)}$aecInfo$owwInfo tts=${cb.isTtsOutputActive()}"
                                )
                                bargeLevelPeak = 0f
                                bargeLevelSum = 0.0
                                bargeRawSum = 0.0
                                bargeLevelFrames = 0
                                bargeOwwPeak = 0f
                                bargeOwwPeakLabel = ""
                                bargeLevelWindowStart = nowMs
                            }

                            // Pre-KWS conditioning: 120 Hz HPF removes phone-body speaker bass resonance.
                            // Boost post-AEC audio ONLY when AEC3 is actively cancelling echo (raw > 1.8x clean)
                            // or speaker is quiet, so we lift quiet double-talk speech without amplifying raw echo.
                            val kwsFloats = FloatArray(read)
                            var hpfSq = 0.0
                            for (i in 0 until read) {
                                val x = fl[i]
                                val y = hpfAlpha * (hpfPrevOut + x - hpfPrevIn)
                                hpfPrevIn = x
                                hpfPrevOut = y
                                kwsFloats[i] = y
                                hpfSq += (y * y).toDouble()
                            }
                            val hpfRms = sqrt(hpfSq / read).toFloat()
                            val isDuckedNow = EchoReference.isDucked
                            val echoLockedNow = aecCanceller == null || aecCanceller.isEchoLocked()
                            // Track recent voice-level peak (decays after 1.6 s) to distinguish real human speech
                            // (>= 0.022 RMS) from whisper-quiet low-volume TTS leakage (< 0.020 RMS).
                            if (rmsBarge >= 0.022f) {
                                bargeRecentSpeechPeak = maxOf(bargeRecentSpeechPeak, rmsBarge)
                                bargeLastVoicePeakMs = nowMs
                            } else if (nowMs - bargeLastVoicePeakMs > 1_600L) {
                                bargeRecentSpeechPeak = 0f
                            }
                            // Only boost real speech (>= 0.009 RMS) when AEC3 is locked or TTS is ducked —
                            // never amplify quiet low-volume residual speaker echo (0.002-0.008 RMS) into KWS/STT!
                            val maxAgcBoost = when {
                                isDuckedNow -> 5.0f
                                echoLockedNow -> 3.0f
                                else -> 1.0f
                            }
                            val targetGain = if (maxAgcBoost > 1.0f && hpfRms in 0.009f..0.110f) {
                                (0.12f / hpfRms).coerceIn(1.0f, maxAgcBoost)
                            } else 1.0f
                            // Smooth attack/slow release keeps gain steady across syllables so phonemes aren't chopped.
                            val agcAlpha = if (targetGain < bargeAgcGain) 0.30f else 0.16f
                            bargeAgcGain = bargeAgcGain * (1f - agcAlpha) + targetGain * agcAlpha
                            if (bargeAgcGain > 1.03f) {
                                for (i in 0 until read) {
                                    val g = kwsFloats[i] * bargeAgcGain
                                    kwsFloats[i] = (g / (1f + 0.28f * kotlin.math.abs(g))).coerceIn(-0.95f, 0.95f)
                                }
                            }

                            val ttsPlayingNow = cb.isTtsOutputActive()

                            // Feed parallel piped OS STT with the exact same AEC3-cleaned audio (Android 13+):
                            // Google's large Conformer catches wake words reliably even on quiet double-talk,
                            // running alongside openWakeWord and Sherpa KWS so whichever spots first interrupts.
                            bargeStt?.write(kwsFloats)

                            // Custom-trained offline openWakeWord ONNX detector (trained on Aegin phrases + double-talk).
                            // Also drives neural-only Duck-to-Listen: TTS volume stays 100% rock-steady during normal
                            // speech (owwMax=0.00) and only dips -16 dB when a real wake-word onset crosses 0.28!
                            val owwSpotted = bargeOww?.let { oww ->
                                val hit = oww.acceptSamples(kwsFloats, read)
                                if (oww.lastMaxProb > bargeOwwPeak) {
                                    bargeOwwPeak = oww.lastMaxProb
                                    bargeOwwPeakLabel = oww.lastTopLabel
                                }
                                if (hit == null && ttsPlayingNow && oww.lastMaxProb >= 0.24f && !cb.isSelfTrigger(oww.lastTopLabel)) {
                                    EchoReference.requestDuck(1_200L)
                                    if (nowMs >= bargeDuckLoggedUntilMs) {
                                        bargeDuckLoggedUntilMs = nowMs + 1_500L
                                        Log.i(
                                            TAG,
                                            "Neural Duck-to-Listen active (oww=${"%.2f".format(oww.lastMaxProb)} label=${oww.lastTopLabel})"
                                        )
                                    }
                                }
                                hit
                            }

                            // Dual staggered overlapping KWS streams eliminate long-TTS beam drift without boundary drops.
                            bargeKwsAAgeMs += frameMs
                            if (bargeKwsAAgeMs >= BARGE_KWS_RESET_INTERVAL_MS) {
                                SherpaWakeWordSpotter.resetStream(bargeKwsA)
                                bargeKwsAAgeMs = 0L
                            }
                            val spottedA = bargeKwsA?.let { SherpaWakeWordSpotter.feedSamples(it, kwsFloats, SAMPLE_RATE) }

                            bargeKwsBAgeMs += frameMs
                            val spottedB = if (bargeKwsBAgeMs >= 0L) {
                                if (bargeKwsBAgeMs >= BARGE_KWS_RESET_INTERVAL_MS) {
                                    SherpaWakeWordSpotter.resetStream(bargeKwsB)
                                    bargeKwsBAgeMs = 0L
                                }
                                bargeKwsB?.let { SherpaWakeWordSpotter.feedSamples(it, kwsFloats, SAMPLE_RATE) }
                            } else null

                            val spotted = owwSpotted ?: spottedA ?: spottedB
                            val spotSource = when {
                                owwSpotted != null -> "OWW(${"%.2f".format(bargeOww?.lastMaxProb ?: 0f)})"
                                else -> "KWS"
                            }
                            if (spotted != null) {
                                val lowVolumeEchoOnly = owwSpotted == null && ttsPlayingNow &&
                                    !isDuckedNow && bargeRecentSpeechPeak < 0.022f
                                if (cb.isSelfTrigger(spotted)) {
                                    Log.i(TAG, "$spotSource match '$spotted' suppressed (Aegis's own name being spoken)")
                                } else if (lowVolumeEchoOnly) {
                                    Log.i(TAG, "$spotSource match '$spotted' suppressed (low-volume TTS echo peak=${"%.3f".format(bargeRecentSpeechPeak)})")
                                    SherpaWakeWordSpotter.resetStream(bargeKwsA)
                                    SherpaWakeWordSpotter.resetStream(bargeKwsB)
                                } else if (bargeTriggered.compareAndSet(false, true)) {
                                    Log.i(TAG, "$spotSource barge-in triggered on persistent stream: keyword=$spotted (${aecCanceller?.metricsSummary() ?: "hw-dsp"})")
                                    bargeOww?.reset()
                                    SherpaWakeWordSpotter.resetStream(bargeKwsA)
                                    SherpaWakeWordSpotter.resetStream(bargeKwsB)
                                    val sttToClose = bargeStt ?: activeBargeStt
                                    bargeStt = null
                                    activeBargeStt = null
                                    // Rewind only 250ms (the wake word just finished); avoids dragging pre-wake TTS audio into STT.
                                    pendingWakeFromSample = ring.totalSamples - msToSamples(250L)
                                    activity = Activity.IDLE
                                    bargeIn = null
                                    uiHandler.post {
                                        // Tear down barge-in SpeechRecognizer synchronously BEFORE UtteranceCapture starts one.
                                        sttToClose?.cancelSyncOnMain()
                                        cb.onDetected(spotted)
                                    }
                                }
                            }
                        } else {
                            val detector = openMicBargeDetector
                            if (detector != null) {
                                val ttsPlaying = cb.isTtsOutputActive()
                                val aecLocked = cb.isHeadset || aecCanceller == null || aecCanceller.isEchoLocked()
                                if (nowMs - bargeLevelWindowStart >= 3_000L && bargeLevelFrames > 0) {
                                    val aecStr = aecCanceller?.let { " raw=${"%.4f".format(bargeRawSum / bargeLevelFrames)} ${it.metricsSummary()} locked=$aecLocked" } ?: ""
                                    Log.d(
                                        TAG,
                                        "Open-mic barge-in mic level avg=${"%.4f".format(bargeLevelSum / bargeLevelFrames)} peak=${"%.4f".format(bargeLevelPeak)} echoPeak=${"%.4f".format(detector.currentEchoPeak)} thr=${"%.4f".format(detector.lastEffectiveThreshold)} tts=$ttsPlaying$aecStr"
                                    )
                                    bargeLevelPeak = 0f
                                    bargeLevelSum = 0.0
                                    bargeRawSum = 0.0
                                    bargeLevelFrames = 0
                                    bargeLevelWindowStart = nowMs
                                }
                                // On loudspeaker while AEC3 is still locking delay (erle < 3 dB), skip feeding the
                                // detector so un-cancelled echo neither false-triggers nor poisons echoPeak; allow
                                // close-up loud speech to still break through immediately.
                                val shoutOverride = !aecLocked && ttsPlaying &&
                                    rmsBarge >= 0.35f && rmsBarge > scaledRawRms * 1.15f
                                val fired = when {
                                    shoutOverride -> true
                                    aecLocked || !ttsPlaying -> detector.feed(rmsBarge, frameMs, isTtsOutputActive = ttsPlaying)
                                    else -> false
                                }
                                if (fired) {
                                    Log.i(
                                        TAG,
                                        "Open-mic barge-in triggered on persistent stream: rms=${"%.3f".format(rmsBarge)} raw=${"%.3f".format(rawFrameRms)} threshold=${"%.3f".format(detector.lastEffectiveThreshold)} echoPeak=${"%.3f".format(detector.currentEchoPeak)} headset=${cb.isHeadset} ttsPlaying=$ttsPlaying aecLocked=$aecLocked"
                                    )
                                    pendingWakeFromSample = ring.totalSamples - msToSamples(1_000L)
                                    activity = Activity.IDLE
                                    bargeIn = null
                                    openMicBargeDetector = null
                                    uiHandler.post { cb.onDetected("") }
                                }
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
                    if (wakeFrom >= 0 && (requestedMode == ContinuousListenMode.WAKE_CONFIRMED || requestedMode == ContinuousListenMode.OPEN_MIC)) {
                        // Barge-in on this same stream: capture from just before the interrupting speech (already buffered).
                        // In WAKE_CONFIRMED mode use wake-tail so a lone "Hey Aegis" barge-in transitions cleanly into
                        // green FOLLOW_UP_WAIT instead of transcribing/sending residual wake-word or TTS tail audio.
                        endpointer.forceStart()
                        beginUtterance(wakeFrom, isWakeTail = requestedMode == ContinuousListenMode.WAKE_CONFIRMED)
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
                            standbySawSpeech = true
                            standbyQuietMs = 0L
                        } else if (endpointer.inUtterance || rms >= 0.015f) {
                            standbySawSpeech = true
                            standbyQuietMs = 0L
                        } else {
                            standbyOnsetSample = -1L
                            if (standbySawSpeech) {
                                standbyQuietMs += frameMs
                                if (standbyQuietMs >= 600L) {
                                    // Clear stale RNN-T beam state after non-matching speech so every wake attempt starts fresh.
                                    SherpaWakeWordSpotter.resetStream(kwsStream)
                                    SherpaWakeWordSpotter.resetStream(kwsStreamB)
                                    kwsStreamAAgeMs = 0L
                                    kwsStreamBAgeMs = -STANDBY_KWS_STAGGER_MS
                                    standbySawSpeech = false
                                    standbyQuietMs = 0L
                                }
                            }
                        }
                        // Smooth noise-gated pre-KWS speech AGC lifts quiet arm's-length speech (~0.004-0.07 RMS)
                        // toward Zipformer's sweet spot (~0.10 RMS) without 25 Hz per-frame envelope pumping.
                        val targetStandbyGain = if (rms in 0.0035f..0.075f) {
                            (0.10f / rms).coerceIn(1.0f, 3.0f)
                        } else 1.0f
                        val standbyAlpha = if (targetStandbyGain < standbyAgcGain) 0.30f else 0.12f
                        standbyAgcGain = standbyAgcGain * (1f - standbyAlpha) + targetStandbyGain * standbyAlpha
                        val standbyKwsFloats = if (standbyAgcGain > 1.03f) {
                            FloatArray(read) { idx ->
                                val g = floats[idx] * standbyAgcGain
                                (g / (1f + 0.30f * kotlin.math.abs(g))).coerceIn(-0.95f, 0.95f)
                            }
                        } else floats

                        // Custom-trained offline openWakeWord ONNX detector (standby wake listening).
                        if (standbyOww == null) standbyOww = AndroidOpenWakeWord.createStandbyStream(ctx)
                        val owwStandbySpotted = standbyOww?.acceptSamples(standbyKwsFloats, read)

                        // Dual staggered KWS streams guarantee standby RNN-T beam state never drifts across long idle periods.
                        val streamA = ensureKws()
                        kwsStreamAAgeMs += frameMs
                        if (kwsStreamAAgeMs >= STANDBY_KWS_RESET_INTERVAL_MS) {
                            SherpaWakeWordSpotter.resetStream(streamA)
                            kwsStreamAAgeMs = 0L
                        }
                        val spottedA = streamA?.let { SherpaWakeWordSpotter.feedSamples(it, standbyKwsFloats, SAMPLE_RATE) }

                        kwsStreamBAgeMs += frameMs
                        val spottedB = if (kwsStreamBAgeMs >= 0L) {
                            if (kwsStreamBAgeMs >= STANDBY_KWS_RESET_INTERVAL_MS) {
                                SherpaWakeWordSpotter.resetStream(kwsStreamB)
                                kwsStreamBAgeMs = 0L
                            }
                            kwsStreamB?.let { SherpaWakeWordSpotter.feedSamples(it, standbyKwsFloats, SAMPLE_RATE) }
                        } else null

                        val spotted = owwStandbySpotted ?: spottedA ?: spottedB
                        if (spotted != null) {
                            if (owwStandbySpotted != null) {
                                Log.i(TAG, "OWW standby wake detected: keyword=$spotted prob=${"%.2f".format(standbyOww?.lastMaxProb ?: 0f)}")
                            }
                            standbyOww?.reset()
                            SherpaWakeWordSpotter.resetStream(kwsStream)
                            SherpaWakeWordSpotter.resetStream(kwsStreamB)
                            kwsStreamAAgeMs = 0L
                            kwsStreamBAgeMs = -STANDBY_KWS_STAGGER_MS
                            standbySawSpeech = false
                            standbyQuietMs = 0L
                            wakeConfirmed = true
                            wakeAtSample = ring.totalSamples
                            // Passive accent adaptation: decode the confirmed wake-word window on a background thread
                            // to learn speaker-specific BPE variants automatically.
                            val wakeClip = ring.readFrom(wakeAtSample - msToSamples(1_400L))
                            SherpaWakeWordSpotter.observeConfirmedWakeAudio(ctx, wakeClip, spotted)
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
                        // Stay continuously in active listening until the user speaks or ends voice chat (no auto-timeout).
                        val ev = feedEndpointer(rms, floats)
                        if (ev == UtteranceEndpointer.Event.SPEECH_START) {
                            beginUtterance(frameStartSample - endpointerOnsetSamples() - msToSamples(OPEN_MIC_PRE_ROLL_MS))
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
                        if (forceCancelRequested.getAndSet(false)) {
                            awaitingPostWakeSpeech = false
                            endpointer.resetUtterance()
                            finishUtterance(discard = true)
                        } else if (forceFinishRequested.getAndSet(false)) {
                            awaitingPostWakeSpeech = false
                            endpointer.resetUtterance()
                            finishUtterance(discard = false)
                        } else {
                            val ev = feedEndpointer(rms, floats)
                            if (awaitingPostWakeSpeech && endpointer.inUtterance && endpointer.silenceProgress == 0f) {
                                postWakeSpeechMs += frameMs
                                if (postWakeSpeechMs >= POST_WAKE_PROMPT_MIN_SPEECH_MS) {
                                    awaitingPostWakeSpeech = false
                                    cap?.suppressPartials = false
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
                            if (keepFollowUpOnDone.getAndSet(false)) {
                                endpointer.resetUtterance()
                                awaitingPostWakeSpeech = false
                                postWakeSpeechMs = 0L
                                state = State.FOLLOW_UP_WAIT
                                wakeConfirmed = true
                                followUpDeadline = SystemClock.elapsedRealtime() + FOLLOW_UP_WINDOW_MS
                            } else {
                                enterIdleState()
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Continuous capture failed", t)
            post(session) { it.onError("Continuous listening stopped: ${t.message}", recoverable = false) }
        } finally {
            if (activeRecord === record) activeRecord = null
            bargeStt?.cancel()
            bargeStt = null
            activeBargeStt?.cancel()
            activeBargeStt = null
            SherpaWakeWordSpotter.releaseStream(kwsStream)
            SherpaWakeWordSpotter.releaseStream(kwsStreamB)
            SherpaWakeWordSpotter.releaseStream(bargeKwsA)
            SherpaWakeWordSpotter.releaseStream(bargeKwsB)
            runCatching { aecCanceller?.release() }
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
    private inner class UtteranceCapture(
        private val session: Long,
        val wakeConfirmed: Boolean,
        @Volatile var suppressPartials: Boolean = false
    ) {
        val id: Long = utteranceSeq.incrementAndGet()
        private val chunks = ArrayList<FloatArray>()
        private val finalizedSegments = java.util.Collections.synchronizedList(ArrayList<String>())
        @Volatile private var piped: PipedOsRecognizer? = null
        @Volatile var segmentEndedEarly: Boolean = false
            private set

        private fun formatPartialForDisplay(raw: String): String {
            val cleaned = stripNonSpeechTranscriptArtifacts(raw)
            return if (wakeConfirmed) resolveWakeConfirmedPrompt(cleaned) else cleaned
        }

        private fun startPipedRecognizer(): PipedOsRecognizer? {
            if (!canUsePipedOsRecognizer()) return null
            segmentEndedEarly = false
            lateinit var p: PipedOsRecognizer
            p = PipedOsRecognizer(
                session = session,
                partialPrefix = { synchronized(finalizedSegments) { finalizedSegments.joinToString(" ") } },
                shouldEmitPartial = { !suppressPartials },
                formatPartial = { raw -> formatPartialForDisplay(raw) },
                onEarlySegment = { text ->
                    if (text.isNotBlank()) finalizedSegments.add(text)
                    if (piped === p) piped = null
                    segmentEndedEarly = true
                    if (!suppressPartials && sessionSeq.get() == session) {
                        val combined = formatPartialForDisplay(synchronized(finalizedSegments) { finalizedSegments.joinToString(" ") })
                        if (combined.isNotEmpty()) listener?.onPartialTranscript(combined)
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
            val lang = voiceLanguageProvider()
            thread(name = "aegin-continuous-whisper", isDaemon = true) {
                val (ok, text) = WhisperJniBridge.transcribePcm(ctx, pcm, language = lang)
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
            private val shouldEmitPartial: () -> Boolean,
            private val formatPartial: (String) -> String,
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
                        val sttLangTag = voiceLanguageProvider().bcp47Tag.ifBlank { Locale.getDefault().toLanguageTag() }
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, sttLangTag)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, sttLangTag)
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
                        if (shouldEmitPartial() && sessionSeq.get() == session) {
                            val prefix = partialPrefix()
                            val combined = if (prefix.isEmpty()) text else "$prefix $text"
                            val display = formatPartial(combined)
                            if (display.isNotEmpty()) listener?.onPartialTranscript(display)
                        }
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

    /**
     * Parallel Android 13+ piped OS SpeechRecognizer for wake-word barge-in while Aegis is speaking.
     * Feeds the exact same AEC3-cleaned PCM stream via EXTRA_AUDIO_SOURCE (zero mic handoff, zero chimes)
     * and fires immediately on partial transcripts matching a wake word ("Hey Aegis", "Aegis stop",
     * "Aegis listen", "Reveila", "Aegin", plus fuzzy STT aliases) while remaining immune to TTS self-triggers.
     */
    private inner class BargeInPipedStt(
        private val session: Long,
        private val isSelfTrigger: (String) -> Boolean,
        private val onWakeDetected: (label: String, heardText: String) -> Unit
    ) {
        private val queue = LinkedBlockingQueue<ByteArray>(256)
        private val eof = ByteArray(0)
        @Volatile private var cancelled = false
        private var recognizer: SpeechRecognizer? = null
        private var readSide: ParcelFileDescriptor? = null
        private var writeSide: ParcelFileDescriptor? = null
        private var writerThread: Thread? = null
        private var restarts = 0
        private var networkErrors = 0
        private var sawNonEmptyPartial = false
        private var pendingRestart: Runnable? = null
        private var cycleWatchdog: Runnable? = null
        private var emptyStallWatchdog: Runnable? = null

        fun start() {
            if (cancelled) return
            uiHandler.post { startCycleOnMain() }
        }

        fun write(samples: FloatArray) {
            if (cancelled) return
            val bytes = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val s = (samples[i] * 32767f).toInt().coerceIn(-32768, 32767)
                bytes[2 * i] = (s and 0xFF).toByte()
                bytes[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
            }
            // Drop oldest frame if recognizer briefly lags during restart so audio stays real-time.
            if (!queue.offer(bytes)) {
                queue.poll()
                queue.offer(bytes)
            }
        }

        fun cancel() {
            cancelled = true
            queue.clear()
            queue.offer(eof)
            uiHandler.post { teardownCycleOnMain() }
        }

        /** Must be called on the main thread when KWS wins the race so SpeechRecognizer is freed immediately. */
        fun cancelSyncOnMain() {
            cancelled = true
            queue.clear()
            queue.offer(eof)
            teardownCycleOnMain()
        }

        private fun startCycleOnMain() {
            if (cancelled || sessionSeq.get() != session || !running.get()) return
            teardownCycleOnMain()
            try {
                val pipe = ParcelFileDescriptor.createPipe()
                readSide = pipe[0]
                writeSide = pipe[1]
                queue.clear()
                val outFd = writeSide!!
                writerThread = thread(name = "aegin-barge-stt-writer", isDaemon = true) {
                    val out = ParcelFileDescriptor.AutoCloseOutputStream(outFd)
                    try {
                        while (!cancelled) {
                            val chunk = queue.take()
                            if (chunk === eof) break
                            out.write(chunk)
                        }
                    } catch (_: Exception) {
                    } finally {
                        runCatching { out.close() }
                    }
                }
                val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
                recognizer = sr
                sr.setRecognitionListener(recListener)
                val sttLangTag = voiceLanguageProvider().bcp47Tag.ifBlank { Locale.getDefault().toLanguageTag() }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, sttLangTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, sttLangTag)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 15_000L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 12_000L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        putStringArrayListExtra(
                            RecognizerIntent.EXTRA_BIASING_STRINGS,
                            ArrayList(com.reveila.voice.VoiceVocabulary.biasingTerms)
                        )
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                    }
                }
                sr.startListening(intent)
                sawNonEmptyPartial = false
                // In continuous car/cabin noise Google SpeechRecognizer can stop emitting partials without firing
                // onResults/onError; proactively recycle every 8.5 s so barge-in stays responsive across long replies.
                val wd = Runnable {
                    cycleWatchdog = null
                    if (!cancelled) {
                        Log.d(TAG, "OS-STT barge-in periodic recycle (cycle=$restarts)")
                        scheduleRestartOnMain(120L)
                    }
                }
                cycleWatchdog = wd
                uiHandler.postDelayed(wd, 8_500L)
                Log.d(TAG, "OS-STT barge-in pipe started (cycle=$restarts)")
            } catch (e: Exception) {
                Log.w(TAG, "OS-STT barge-in start failed (KWS remains active): ${e.message}")
                teardownCycleOnMain()
            }
        }

        private fun teardownCycleOnMain() {
            pendingRestart?.let { uiHandler.removeCallbacks(it) }
            pendingRestart = null
            cycleWatchdog?.let { uiHandler.removeCallbacks(it) }
            cycleWatchdog = null
            emptyStallWatchdog?.let { uiHandler.removeCallbacks(it) }
            emptyStallWatchdog = null
            queue.offer(eof)
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
            runCatching { readSide?.close() }
            readSide = null
            writeSide = null
        }

        private fun scheduleRestartOnMain(delayMs: Long = 220L) {
            if (cancelled || sessionSeq.get() != session || !running.get() || restarts >= 16) return
            restarts++
            teardownCycleOnMain()
            val task = Runnable {
                pendingRestart = null
                startCycleOnMain()
            }
            pendingRestart = task
            uiHandler.postDelayed(task, delayMs)
        }

        private fun inspectCandidates(candidates: List<String>?): Boolean {
            if (cancelled || candidates.isNullOrEmpty()) return false
            for (raw in candidates) {
                val cleaned = stripNonSpeechTranscriptArtifacts(raw).trim()
                if (cleaned.isEmpty()) continue
                val label = matchBargeInSttWakeWord(cleaned) ?: continue
                if (isSelfTrigger(label)) {
                    Log.i(TAG, "OS-STT barge-in '$label' suppressed (Aegis's own name being spoken, text='$cleaned')")
                    continue
                }
                cancelled = true
                // Tear down SpeechRecognizer synchronously BEFORE triggering UtteranceCapture's recognizer.
                teardownCycleOnMain()
                onWakeDetected(label, cleaned)
                return true
            }
            return false
        }

        private val recListener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val first = list?.firstOrNull()?.trim().orEmpty()
                if (first.isNotEmpty()) {
                    sawNonEmptyPartial = true
                    networkErrors = 0
                    emptyStallWatchdog?.let { uiHandler.removeCallbacks(it) }
                    emptyStallWatchdog = null
                    Log.d(TAG, "OS-STT barge-in partial='$first'")
                } else if (sawNonEmptyPartial && emptyStallWatchdog == null) {
                    // Recognizer finished an internal phrase and dropped to empty partials under continuous road noise:
                    // recycle after 2.5 s so it stays fresh for the user's next wake-word attempt.
                    val stallTask = Runnable {
                        emptyStallWatchdog = null
                        if (!cancelled) {
                            Log.d(TAG, "OS-STT barge-in recycling after empty-partial stall")
                            scheduleRestartOnMain(120L)
                        }
                    }
                    emptyStallWatchdog = stallTask
                    uiHandler.postDelayed(stallTask, 2_500L)
                }
                inspectCandidates(list)
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!inspectCandidates(list) && !cancelled) {
                    scheduleRestartOnMain(180L)
                }
            }

            override fun onError(error: Int) {
                if (cancelled) return
                Log.d(TAG, "OS-STT barge-in onError=$error")
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> scheduleRestartOnMain(220L)
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                        // Transient cellular hiccup while driving: retry a few times instead of going silent.
                        if (networkErrors++ < 4) scheduleRestartOnMain(450L) else teardownCycleOnMain()
                    }
                    else -> teardownCycleOnMain() // Fatal/busy error: let Sherpa KWS continue solo.
                }
            }
        }
    }

    /**
     * Echo-safe wake-word matcher for streaming OS-STT barge-in partials.
     * Matches unambiguous single names ("aegis", "aegin", "reveila", "ravila", ...) anywhere in the
     * recent tail, OR 2-word wake/command phrases ("hey ages", "aegis stop", "agent listen", ...),
     * while rejecting bare common English homophones ("again", "agent", "ages", "edges") alone.
     */
    private fun matchBargeInSttWakeWord(transcript: String): String? {
        val rawWords = transcript.lowercase()
            .replace(Regex("[^a-z0-9'\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (rawWords.isEmpty()) return null
        val tail = rawWords.takeLast(5)

        val greetings = setOf("hey", "hi", "ok", "okay")
        val stopCommands = setOf("stop", "quiet", "silence", "halt")
        val listenCommands = setOf("listen", "lisa", "listening")
        val unambiguousAegis = setOf("aegis", "egis", "eagis", "ajis", "ejis", "hiatus", "agents")
        val unambiguousAegin = setOf("aegin", "aegean", "aegen", "agin", "agen", "eagin", "aiden", "aidan", "ayden", "aydan", "aden")
        val unambiguousReveila = setOf("reveila", "ravila", "revela", "ravela", "revila", "ravella", "revella", "reveala", "revealers", "revealer")
        val fuzzyAegisNames = unambiguousAegis + setOf("ages", "age", "edges", "agent", "agents", "egypt", "each", "eaches", "eat", "eats", "haties", "atheist", "aegis's", "youtube")
        val fuzzyAeginNames = unambiguousAegin + setOf("aiden", "aiken", "hagen", "asian", "again", "agent", "agents", "bacon", "vegan", "eage")
        val fuzzyReveilaNames = unambiguousReveila + setOf("reveal", "rebel", "revel", "ravel", "ravilla", "villa")

        // 1. Check 2-word command phrases first ("Aegis stop", "Aegis listen", "Hagen Lisa", "Agent stop", ...).
        for (i in 0 until tail.size - 1) {
            val w1 = tail[i]
            val w2 = tail[i + 1]
            if (w2 in stopCommands) {
                if (w1 in fuzzyAegisNames) return "Aegis_Stop"
                if (w1 in fuzzyAeginNames) return "Aegin_Stop"
                if (w1 in fuzzyReveilaNames) return "Reveila_Stop"
            }
            if (w2 in listenCommands) {
                if (w1 in fuzzyAegisNames) return "Aegis_Listen"
                if (w1 in fuzzyAeginNames) return "Aegin_Listen"
                if (w1 in fuzzyReveilaNames) return "Reveila_Listen"
            }
            if (w1 in greetings) {
                if (w2 in fuzzyAegisNames) return "Hey_Aegis"
                if (w2 in fuzzyAeginNames) return "Hey_Aegin"
                if (w2 in fuzzyReveilaNames) return "Hey_Reveila"
                // Also consult shared wake-word matcher for multi-word greeting aliases ("hey a g", "ok atheist").
                val pair = tail.subList(i, minOf(tail.size, i + 3)).joinToString(" ")
                if (matchHandsFreeWakeWord(pair) !is WakeWordMatch.NoMatch) {
                    return "Hey_Aegis"
                }
            }
        }

        // 2. Check unambiguous single wake-word names (never bare "again"/"agent"/"ages"/"reveal").
        for (w in tail.takeLast(3)) {
            if (w in unambiguousReveila) return "Reveila"
            if (w in unambiguousAegis) return "Aegis"
            if (w in unambiguousAegin) return "Aegin"
        }
        return null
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
