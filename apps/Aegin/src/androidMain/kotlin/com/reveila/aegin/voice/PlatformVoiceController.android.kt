package com.reveila.aegin.voice

import com.reveila.voice.*

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.sqrt

actual object PlatformVoiceController {
    actual val isVoiceInputSupported: Boolean = true
    actual val isTtsSupported: Boolean = true
    actual val isWhisperLocalAvailable: Boolean
        get() = WhisperJniBridge.isNativeAvailable
    actual val isOsSpeechRecognizerAvailable: Boolean
        get() = appCtx?.let { runCatching { SpeechRecognizer.isRecognitionAvailable(it) }.getOrDefault(false) } ?: false
    actual val isVoiceBargeInSupported: Boolean
        get() = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
    actual val isWakeWordKwsAvailable: Boolean
        get() = appCtx?.let { SherpaWakeWordSpotter.hasBundledAssets(it) } ?: false

    private val uiHandler = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var requestPermissionFn: (() -> Unit)? = null
    private var keepScreenOnFn: ((Boolean) -> Unit)? = null

    private var audioFocusRequestObj: AudioFocusRequest? = null
    private var audioFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var onAudioFocusLostCb: (() -> Unit)? = null
    private var pendingTransientFocusLossRunnable: Runnable? = null

    private var recognizer: SpeechRecognizer? = null
    private val osRecognizerActive = AtomicBoolean(false)
    private val listeningSessionSeq = AtomicLong(0L)
    private var recorder: MediaRecorder? = null
    private var activeRecordingPath: String? = null
    private var activeMode: VoiceCaptureMode = VoiceCaptureMode.WHISPER_LOCAL_PCM
    private var activeAutoStopOnSilence: Boolean = false
    private val pcmRecordingActive = AtomicBoolean(false)
    private val pcmLock = Any()
    private val pcmChunks = mutableListOf<FloatArray>()
    @Volatile
    private var activePcmRecord: AudioRecord? = null
    @Volatile
    private var activePcmThread: Thread? = null
    private val bargeInActive = AtomicBoolean(false)
    @Volatile
    private var activeBargeInRecord: AudioRecord? = null
    @Volatile
    private var activeBargeInThread: Thread? = null
    private var ttsEngine: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private var ttsInitializing: Boolean = false
    private val utteranceSeq = AtomicLong(0L)
    private val ttsSessionSeq = AtomicLong(0L)
    private val ttsAudioOutputActive = AtomicBoolean(false)
    /** Text of the TTS utterance playing now and the one just before it (KWS fires ~0.5 s after the audio). */
    @Volatile private var currentlySpokenText: String = ""
    @Volatile private var previousSpokenText: String = ""
    private val utteranceTextById = HashMap<String, String>()
    private val ttsLock = Any()
    private val activeUtteranceIds = LinkedHashSet<String>()
    private val pendingInitChunks = mutableListOf<Pair<String, Boolean>>() // (cleanedText, flush)
    private var pendingDispatchCount = 0

    private var pendingStart: (() -> Unit)? = null
    private var currentFinalCb: ((String) -> Unit)? = null
    private var currentAudioCb: ((String) -> Unit)? = null
    private var currentNoSpeechCb: (() -> Unit)? = null
    private var currentErrorCb: ((String) -> Unit)? = null
    private var currentStatusCb: ((String) -> Unit)? = null
    private var currentTtsDoneCb: (() -> Unit)? = null

    /** Session-long continuous capture engine (lazily created). */
    private var continuousCapture: ContinuousVoiceCapture? = null
    /** Audio captured by the wake-word barge-in monitor just before it fired: (samples, elapsedRealtime). */
    @Volatile private var bargeInHandoff: Pair<FloatArray, Long>? = null

    @Volatile private var neuralVadOn = false

    private fun continuousEngine(ctx: Context): ContinuousVoiceCapture =
        continuousCapture ?: ContinuousVoiceCapture(
            ctx = ctx,
            uiHandler = uiHandler,
            handoffProvider = {
                val h = bargeInHandoff
                bargeInHandoff = null
                if (h != null && android.os.SystemClock.elapsedRealtime() - h.second <= 1_500L) h.first else null
            },
            neuralVadEnabled = { neuralVadOn },
            voiceCommMode = { voiceCommModeActive },
            onSilentMic = {
                // Safety net: never stay deaf. Leave call mode and reopen the mic with the normal source.
                uiHandler.post {
                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@post
                    voiceCommModeDisabledForSession = true
                    exitVoiceCommMode(am)
                    continuousCapture?.restartCapture()
                }
            }
        ).also { continuousCapture = it }

    actual val isWakeWordInterruptSupported: Boolean get() = isWakeWordKwsAvailable
    actual val isNeuralVadSupported: Boolean = true

    actual fun prepareNeuralVad(onStatus: (String) -> Unit, onDone: (Boolean, String?) -> Unit) {
        val ctx = appCtx ?: run {
            onDone(false, "Android host context is unavailable.")
            return
        }
        thread(name = "aegin-vad-prepare", isDaemon = true) {
            val (ok, err) = SileroVadSupport.ensureModel(ctx) { status -> uiHandler.post { onStatus(status) } }
            uiHandler.post { onDone(ok, err) }
        }
    }

    actual fun setNeuralVadEnabled(enabled: Boolean) {
        neuralVadOn = enabled
    }

    actual fun finishCurrentUtterance() {
        continuousCapture?.finishCurrentUtterance()
    }

    actual fun playVoiceCue(cue: VoiceCue) {
        thread(name = "aegin-voice-cue", isDaemon = true) {
            runCatching {
                val sampleRate = 16_000
                val pcm = synthesizeVoiceCuePcm16(cue, sampleRate)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val byteCount = (pcm.size * 2).coerceAtLeast(
                    android.media.AudioTrack.getMinBufferSize(
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                )
                val track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(byteCount)
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .build()
                try {
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    Thread.sleep((pcm.size * 1000L / sampleRate) + 35L)
                } finally {
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
            }
        }
    }

    private fun synthesizeVoiceCuePcm16(cue: VoiceCue, sampleRate: Int): ShortArray {
        fun toneSegment(ms: Int, startHz: Double, endHz: Double, amp: Double): ShortArray {
            val count = (sampleRate * ms) / 1000
            val fade = (sampleRate * 10) / 1000
            val out = ShortArray(count)
            var phase = 0.0
            for (i in 0 until count) {
                val t = if (count > 1) i.toDouble() / (count - 1) else 0.0
                val freq = startHz + (endHz - startHz) * t
                phase += 2.0 * kotlin.math.PI * freq / sampleRate
                val env = when {
                    i < fade -> 0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * i / fade)
                    i >= count - fade -> 0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * (count - 1 - i) / fade)
                    else -> 1.0
                }
                out[i] = (kotlin.math.sin(phase) * amp * env * Short.MAX_VALUE).toInt().toShort()
            }
            return out
        }
        return when (cue) {
            VoiceCue.READY -> {
                val a = toneSegment(42, 523.25, 523.25, 0.14)
                val b = toneSegment(55, 659.25, 659.25, 0.14)
                ShortArray(a.size + b.size).also {
                    a.copyInto(it, 0)
                    b.copyInto(it, a.size)
                }
            }
            VoiceCue.CAPTURED -> toneSegment(72, 440.0, 349.23, 0.12)
            VoiceCue.BUSY -> toneSegment(65, 310.0, 290.0, 0.10)
        }
    }

    actual fun isContinuousListeningSupported(mode: ContinuousListenMode): Boolean {
        val ctx = appCtx ?: return false
        return runCatching { continuousEngine(ctx).isSupported(mode) }.getOrDefault(false)
    }

    actual fun startContinuousListening(mode: ContinuousListenMode, listener: ContinuousListeningListener) {
        val ctx = appCtx ?: run {
            listener.onError("Android host context is unavailable.", recoverable = false)
            return
        }
        // Release the barge-in monitor's mic (keeping its hand-off audio) and any classic recognizer first.
        stopBargeInMonitor(waitForRelease = true)
        listeningSessionSeq.incrementAndGet()
        osRecognizerActive.set(false)
        runCatching { recognizer?.cancel() }
        pcmRecordingActive.set(false)
        continuousEngine(ctx).start(mode, listener)
    }

    actual fun stopContinuousListening() {
        // During a hands-free session keep the microphone stream open (idle) so wake-word barge-in reuses the same,
        // already echo-adapted stream while Aegin speaks; it is fully closed when the session ends.
        if (handsFreeSessionActive) continuousCapture?.pauseListening() else continuousCapture?.stop()
    }

    fun attachAndroidHost(
        context: Context,
        permissionRequester: () -> Unit,
        keepScreenOnSetter: (Boolean) -> Unit = {}
    ) {
        appCtx = context.applicationContext
        requestPermissionFn = permissionRequester
        keepScreenOnFn = keepScreenOnSetter
    }

    fun onMicPermissionResult(granted: Boolean) {
        val startAction = pendingStart
        pendingStart = null
        if (granted) {
            startAction?.invoke()
        } else {
            currentErrorCb?.invoke("Microphone permission is required for voice chat.")
        }
    }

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
        val ctx = appCtx ?: run {
            onError("Android host context is unavailable.")
            return
        }
        currentFinalCb = onFinal
        currentAudioCb = onAudioRecorded
        currentNoSpeechCb = onNoSpeechTimeout
        currentErrorCb = onError
        currentStatusCb = onStatusUpdate
        activeMode = mode
        activeAutoStopOnSilence = autoStopOnSilence
        val sessionId = listeningSessionSeq.incrementAndGet()

        val launch: () -> Unit = {
            uiHandler.post {
                if (listeningSessionSeq.get() != sessionId) return@post
                stopBargeInMonitor(waitForRelease = true)
                stopSpeaking()
                when (mode) {
                    VoiceCaptureMode.WHISPER_LOCAL_PCM -> beginPcmRecording(
                        ctx = ctx,
                        sessionId = sessionId,
                        autoStopOnSilence = autoStopOnSilence,
                        onRmsLevel = onRmsLevel,
                        onNoSpeechTimeout = onNoSpeechTimeout,
                        onError = onError,
                        onStatusUpdate = onStatusUpdate
                    )
                    VoiceCaptureMode.AUDIO_RECORD_WAV -> beginMediaRecording(ctx, onError)
                    VoiceCaptureMode.OS_SPEECH_RECOGNIZER -> beginOsRecognition(
                        ctx = ctx,
                        sessionId = sessionId,
                        autoStopOnSilence = autoStopOnSilence,
                        preferWakeWordCandidate = preferWakeWordCandidate,
                        onPartial = onPartial,
                        onFinal = onFinal,
                        onNoSpeechTimeout = onNoSpeechTimeout,
                        onError = onError,
                        onRmsLevel = onRmsLevel
                    )
                }
            }
        }

        val hasPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            launch()
        } else {
            pendingStart = launch
            requestPermissionFn?.invoke() ?: onError("Unable to request microphone permission.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun beginPcmRecording(
        ctx: Context,
        sessionId: Long,
        autoStopOnSilence: Boolean,
        onRmsLevel: (Float) -> Unit,
        onNoSpeechTimeout: () -> Unit,
        onError: (String) -> Unit,
        onStatusUpdate: (String) -> Unit
    ) {
        onStatusUpdate("Starting microphone...")
        // Ensure any prior AudioRecord session is fully stopped and released before acquiring the mic
        pcmRecordingActive.set(false)
        try {
            activePcmRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            activePcmThread?.join(1000)
        } catch (_: Exception) {
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        synchronized(pcmLock) { pcmChunks.clear() }
        pcmRecordingActive.set(true)

        activePcmThread = thread(name = "aegin-whisper-pcm", isDaemon = true) {
            var audioRecord: AudioRecord? = null
            var ns: NoiseSuppressor? = null
            var agc: AutomaticGainControl? = null
            try {
                // Prefer VOICE_RECOGNITION in hands-free mode so Android applies DSP noise suppression
                // for noisy environments (e.g. driving), falling back to MIC.
                val sources = if (autoStopOnSilence) {
                    intArrayOf(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        MediaRecorder.AudioSource.MIC
                    )
                } else {
                    intArrayOf(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        MediaRecorder.AudioSource.MIC
                    )
                }
                for (src in sources) {
                    val candidate = AudioRecord(
                        src,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                    if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                        audioRecord = candidate
                        break
                    } else {
                        try {
                            candidate.release()
                        } catch (_: Exception) {
                        }
                    }
                }
                if (audioRecord == null) {
                    pcmRecordingActive.set(false)
                    uiHandler.post { onError("Microphone AudioRecord failed to initialize.") }
                    return@thread
                }
                activePcmRecord = audioRecord
                runCatching {
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(audioRecord.audioSessionId)?.apply { enabled = true }
                    }
                }
                runCatching {
                    if (AutomaticGainControl.isAvailable()) {
                        agc = AutomaticGainControl.create(audioRecord.audioSessionId)?.apply { enabled = true }
                    }
                }
                audioRecord.startRecording()
                val shortBuf = ShortArray(minBuf / 2)
                val maxSamples = sampleRate * 60 // cap at 60 seconds
                var totalSamples = 0
                var signaledReady = false
                val vad = if (autoStopOnSilence) RmsSilenceVad() else null
                var vadAutoStopped = false
                var vadTimedOut = false
                while (pcmRecordingActive.get() && totalSamples < maxSamples) {
                    val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                    if (read > 0) {
                        if (!signaledReady) {
                            signaledReady = true
                            uiHandler.post {
                                if (listeningSessionSeq.get() == sessionId && pcmRecordingActive.get()) {
                                    onStatusUpdate(
                                        if (autoStopOnSilence) {
                                            "Hands-free listening • Speak naturally..."
                                        } else {
                                            "Listening • Speak now (tap Send or ■)"
                                        }
                                    )
                                }
                            }
                        }
                        val floats = FloatArray(read)
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val v = shortBuf[i] / 32768.0f
                            floats[i] = v
                            sumSq += (v * v).toDouble()
                        }
                        synchronized(pcmLock) { pcmChunks.add(floats) }
                        totalSamples += read
                        val rms = sqrt(sumSq / read).toFloat().coerceIn(0f, 1f)
                        uiHandler.post {
                            if (listeningSessionSeq.get() == sessionId) {
                                onRmsLevel((rms * 5f).coerceIn(0f, 1f))
                            }
                        }

                        if (vad != null) {
                            val frameDurationMs = (read * 1000L) / sampleRate
                            when (vad.feed(rms, frameDurationMs)) {
                                VadDecision.END_OF_SPEECH -> {
                                    vadAutoStopped = true
                                    pcmRecordingActive.set(false)
                                    break
                                }
                                VadDecision.NO_SPEECH_TIMEOUT -> {
                                    vadTimedOut = true
                                    pcmRecordingActive.set(false)
                                    break
                                }
                                VadDecision.CONTINUE -> {}
                            }
                        }
                    } else if (read < 0) {
                        break
                    }
                }
                if (vadTimedOut) {
                    synchronized(pcmLock) { pcmChunks.clear() }
                    uiHandler.post {
                        if (listeningSessionSeq.get() != sessionId) return@post
                        onRmsLevel(0f)
                        onNoSpeechTimeout()
                    }
                } else if (vadAutoStopped) {
                    uiHandler.post {
                        if (listeningSessionSeq.get() != sessionId) return@post
                        onRmsLevel(0f)
                        onStatusUpdate("Transcribing locally...")
                        stopListening()
                    }
                }
            } catch (e: Exception) {
                pcmRecordingActive.set(false)
                uiHandler.post {
                    if (listeningSessionSeq.get() != sessionId) return@post
                    onError("Voice capture error: ${e.message}")
                }
            } finally {
                if (activePcmRecord === audioRecord) {
                    activePcmRecord = null
                }
                runCatching { ns?.release() }
                runCatching { agc?.release() }
                try {
                    audioRecord?.stop()
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun beginMediaRecording(ctx: Context, onError: (String) -> Unit) {
        try {
            releaseRecorder()
            val outFile = File(ctx.cacheDir, "aegin_voice_${System.currentTimeMillis()}.m4a")
            activeRecordingPath = outFile.absolutePath
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(ctx)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16000)
            mr.setAudioEncodingBitRate(64000)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
        } catch (e: Exception) {
            releaseRecorder()
            onError("Failed to start voice recording: ${e.message}")
        }
    }

    private fun beginOsRecognition(
        ctx: Context,
        sessionId: Long,
        autoStopOnSilence: Boolean,
        preferWakeWordCandidate: Boolean,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onNoSpeechTimeout: () -> Unit,
        onError: (String) -> Unit,
        onRmsLevel: (Float) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onError("Speech recognition service is not available on this device.")
            return
        }
        try {
            // Cancel any in-flight OS recognition cleanly before starting a fresh cycle so we never hit ERROR_RECOGNIZER_BUSY
            recognizer?.let { existing ->
                runCatching { existing.cancel() }
            }
            val sr = recognizer ?: SpeechRecognizer.createSpeechRecognizer(ctx).also { recognizer = it }
            var lastPartialTranscript = ""
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    if (listeningSessionSeq.get() != sessionId) return
                    onRmsLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    if (listeningSessionSeq.get() != sessionId) return
                    osRecognizerActive.set(false)
                    val rescuedPartial = stripNonSpeechTranscriptArtifacts(lastPartialTranscript)
                    lastPartialTranscript = ""
                    Log.w("AeginVoice", "OS STT onError code=$error autoStop=$autoStopOnSilence rescuedPartial='$rescuedPartial'")
                    // Reset recognizer instance on binder/audio/busy errors so the next cycle starts clean
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_AUDIO
                    ) {
                        runCatching { recognizer?.destroy() }
                        recognizer = null
                    }
                    // Google's SODA recognizer frequently emits valid onPartialResults and then ends with
                    // ERROR_NO_MATCH (7) or ERROR_SPEECH_TIMEOUT (6) instead of onResults. Promote a
                    // meaningful partial transcript so spoken prompts visible in the card are sent to AI
                    // instead of being silently dropped.
                    if (autoStopOnSilence &&
                        (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) &&
                        rescuedPartial.count { it.isLetterOrDigit() } >= 2
                    ) {
                        Log.i("AeginVoice", "Promoting rescued OS STT partial transcript to final: '$rescuedPartial'")
                        onFinal(formatSpokenSentence(rescuedPartial))
                        return
                    }
                    if (autoStopOnSilence && (
                            error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                                error == SpeechRecognizer.ERROR_CLIENT ||
                                error == SpeechRecognizer.ERROR_AUDIO
                            )
                    ) {
                        onNoSpeechTimeout()
                        return
                    }
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Please try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied."
                        else -> "Speech recognition error ($error)."
                    }
                    onError(msg)
                }
                override fun onResults(results: Bundle?) {
                    if (listeningSessionSeq.get() != sessionId) return
                    osRecognizerActive.set(false)
                    val fallbackPartial = stripNonSpeechTranscriptArtifacts(lastPartialTranscript)
                    lastPartialTranscript = ""
                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        .orEmpty()
                    if (candidates.isNotEmpty()) {
                        val chosen = if (preferWakeWordCandidate) {
                            selectBestWakeWordCandidate(candidates)
                        } else {
                            candidates.first()
                        }
                        Log.i("AeginVoice", "OS STT candidates=$candidates -> chosen='$chosen' (preferWake=$preferWakeWordCandidate)")
                        onFinal(formatSpokenSentence(chosen))
                    } else if (autoStopOnSilence && fallbackPartial.count { it.isLetterOrDigit() } >= 2) {
                        Log.i("AeginVoice", "Empty OS STT onResults — promoting partial: '$fallbackPartial'")
                        onFinal(formatSpokenSentence(fallbackPartial))
                    } else if (autoStopOnSilence) {
                        onNoSpeechTimeout()
                    } else {
                        onError("No speech recognized.")
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (listeningSessionSeq.get() != sessionId) return
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        lastPartialTranscript = text
                        onPartial(text)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(com.reveila.voice.VoiceVocabulary.biasingTerms))
                }
                if (autoStopOnSilence) {
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                }
            }
            recognizer = sr
            osRecognizerActive.set(true)
            sr.startListening(intent)
        } catch (e: Exception) {
            osRecognizerActive.set(false)
            onError("Could not start speech recognizer: ${e.message}")
        }
    }

    actual fun stopListening() {
        uiHandler.post {
            when (activeMode) {
                VoiceCaptureMode.WHISPER_LOCAL_PCM -> {
                    pcmRecordingActive.set(false)
                    // Unblock any pending AudioRecord.read() immediately so release() always completes
                    try {
                        activePcmRecord?.stop()
                    } catch (_: Exception) {
                    }
                    val sessionId = listeningSessionSeq.get()
                    val captureThread = activePcmThread
                    val ctx = appCtx
                    val isAutoStop = activeAutoStopOnSilence
                    val finalCb = currentFinalCb
                    val noSpeechCb = currentNoSpeechCb
                    val errCb = currentErrorCb
                    val statusCb = currentStatusCb
                    thread(name = "aegin-whisper-infer", isDaemon = true) {
                        try {
                            captureThread?.join(1000)
                        } catch (_: Exception) {
                        }
                        if (listeningSessionSeq.get() != sessionId) return@thread
                        val combined = synchronized(pcmLock) {
                            val total = pcmChunks.sumOf { it.size }
                            val out = FloatArray(total)
                            var offset = 0
                            for (chunk in pcmChunks) {
                                chunk.copyInto(out, offset)
                                offset += chunk.size
                            }
                            pcmChunks.clear()
                            out
                        }
                        if (ctx == null || combined.size < 3200) {
                            uiHandler.post {
                                if (listeningSessionSeq.get() != sessionId) return@post
                                if (isAutoStop) {
                                    noSpeechCb?.invoke()
                                } else {
                                    errCb?.invoke("Recording was too short. Please speak and tap Stop.")
                                }
                            }
                            return@thread
                        }
                        if (isAutoStop) {
                            var peak = 0f
                            for (s in combined) {
                                val a = if (s < 0f) -s else s
                                if (a > peak) peak = a
                            }
                            // Pure HVAC/vent/fan noise stays below ~0.11 peak; skip Whisper CPU work & hallucinations
                            if (peak < 0.11f) {
                                Log.i("AeginVoice", "Skipping Whisper on low-peak ambient noise (peak=$peak)")
                                uiHandler.post {
                                    if (listeningSessionSeq.get() != sessionId) return@post
                                    noSpeechCb?.invoke()
                                }
                                return@thread
                            }
                        }
                        val (ok, textOrErr) = WhisperJniBridge.transcribePcm(
                            context = ctx,
                            samples = combined,
                            onStatus = { status ->
                                uiHandler.post {
                                    if (listeningSessionSeq.get() == sessionId) statusCb?.invoke(status)
                                }
                            }
                        )
                        uiHandler.post {
                            if (listeningSessionSeq.get() != sessionId) return@post
                            if (ok) {
                                val sanitized = stripNonSpeechTranscriptArtifacts(textOrErr)
                                if (sanitized.isEmpty() && isAutoStop) {
                                    Log.i("AeginVoice", "Filtered Whisper non-speech artifact: '$textOrErr'")
                                    noSpeechCb?.invoke()
                                } else {
                                    finalCb?.invoke(sanitized.ifEmpty { textOrErr })
                                }
                            } else {
                                errCb?.invoke(textOrErr)
                            }
                        }
                    }
                }
                VoiceCaptureMode.AUDIO_RECORD_WAV -> {
                    val path = activeRecordingPath
                    val cb = currentAudioCb
                    try {
                        recorder?.stop()
                    } catch (_: Exception) {
                    } finally {
                        releaseRecorder()
                    }
                    if (!path.isNullOrBlank() && File(path).exists() && File(path).length() > 128) {
                        cb?.invoke(path)
                    } else {
                        currentErrorCb?.invoke("Recording was too short. Please speak and tap Stop.")
                    }
                }
                VoiceCaptureMode.OS_SPEECH_RECOGNIZER -> {
                    try {
                        recognizer?.stopListening()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    actual fun cancelListening() {
        listeningSessionSeq.incrementAndGet()
        stopBargeInMonitor()
        uiHandler.post {
            pcmRecordingActive.set(false)
            try {
                activePcmRecord?.stop()
            } catch (_: Exception) {
            }
            synchronized(pcmLock) { pcmChunks.clear() }
            releaseRecorder()
            osRecognizerActive.set(false)
            try {
                recognizer?.cancel()
                recognizer?.destroy()
            } catch (_: Exception) {
            }
            recognizer = null
        }
    }

    actual fun speak(text: String, onDone: () -> Unit) {
        dispatchTts(text = text, flush = true, onAllDone = onDone)
    }

    actual fun speakQueued(text: String, onAllDone: () -> Unit) {
        dispatchTts(text = text, flush = false, onAllDone = onAllDone)
    }

    private fun dispatchTts(text: String, flush: Boolean, onAllDone: () -> Unit) {
        val ctx = appCtx ?: run {
            onAllDone()
            return
        }
        val sessionGen = if (flush) ttsSessionSeq.incrementAndGet() else ttsSessionSeq.get()
        val cleaned = sanitizeForSpeech(text)

        if (cleaned.isBlank()) {
            val isQueueEmpty = synchronized(ttsLock) {
                activeUtteranceIds.isEmpty() && pendingInitChunks.isEmpty() && pendingDispatchCount == 0
            }
            if (isQueueEmpty) {
                onAllDone()
            } else {
                currentTtsDoneCb = onAllDone
            }
            return
        }
        synchronized(ttsLock) {
            pendingDispatchCount++
        }
        uiHandler.post {
            try {
                // Abort if stopSpeaking() or a newer flush-speak invalidated this queued dispatch
                if (ttsSessionSeq.get() != sessionGen) return@post
                if (flush) {
                    synchronized(ttsLock) {
                        activeUtteranceIds.clear()
                        pendingInitChunks.clear()
                    }
                    ttsAudioOutputActive.set(false)
                }
                currentTtsDoneCb = onAllDone
                val engine = ttsEngine
                if (engine != null && ttsReady) {
                    enqueueSpeech(engine, cleaned, flush, sessionGen)
                } else {
                    synchronized(ttsLock) {
                        pendingInitChunks.add(cleaned to flush)
                    }
                    if (ttsInitializing) return@post
                    ttsInitializing = true
                    try {
                        ttsEngine?.shutdown()
                    } catch (_: Exception) {
                    }
                    ttsEngine = null
                    ttsReady = false
                    ttsAudioOutputActive.set(false)
                    ttsEngine = TextToSpeech(ctx) { status ->
                        uiHandler.post {
                            ttsInitializing = false
                            if (status == TextToSpeech.SUCCESS) {
                                val initializedEngine = ttsEngine
                                if (initializedEngine == null) {
                                    flushInitQueueOnFailure()
                                    return@post
                                }
                                ttsReady = true
                                applyTtsAudioAttributes(initializedEngine)
                                val langStatus = initializedEngine.setLanguage(Locale.getDefault())
                                if (langStatus == TextToSpeech.LANG_MISSING_DATA || langStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
                                    initializedEngine.setLanguage(Locale.US)
                                }
                                initializedEngine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                    override fun onStart(utteranceId: String?) {
                                        if (pcmPlayer?.isSynthesisId(utteranceId) == true) return
                                        handleUtteranceStarted(utteranceId)
                                    }
                                    override fun onDone(utteranceId: String?) {
                                        val p = pcmPlayer
                                        if (p != null && p.isSynthesisId(utteranceId)) {
                                            p.onSynthesisDone(utteranceId!!, success = true)
                                            return
                                        }
                                        onUtteranceCompleted(utteranceId)
                                    }
                                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                                        val p = pcmPlayer
                                        if (p != null && p.isSynthesisId(utteranceId)) {
                                            p.onSynthesisDone(utteranceId!!, success = false)
                                            return
                                        }
                                        onUtteranceCompleted(utteranceId)
                                    }
                                    @Deprecated("Deprecated in Java")
                                    override fun onError(utteranceId: String?) {
                                        val p = pcmPlayer
                                        if (p != null && p.isSynthesisId(utteranceId)) {
                                            p.onSynthesisDone(utteranceId!!, success = false)
                                            return
                                        }
                                        onUtteranceCompleted(utteranceId)
                                    }
                                    override fun onError(utteranceId: String?, errorCode: Int) {
                                        val p = pcmPlayer
                                        if (p != null && p.isSynthesisId(utteranceId)) {
                                            p.onSynthesisDone(utteranceId!!, success = false)
                                            return
                                        }
                                        onUtteranceCompleted(utteranceId)
                                    }
                                })
                                val currentGen = ttsSessionSeq.get()
                                val queued = synchronized(ttsLock) {
                                    val copy = pendingInitChunks.toList()
                                    pendingInitChunks.clear()
                                    copy
                                }
                                for ((chunkText, shouldFlush) in queued) {
                                    enqueueSpeech(initializedEngine, chunkText, shouldFlush, currentGen)
                                }
                            } else {
                                try {
                                    ttsEngine?.shutdown()
                                } catch (_: Exception) {
                                }
                                ttsEngine = null
                                ttsReady = false
                                ttsAudioOutputActive.set(false)
                                flushInitQueueOnFailure()
                            }
                        }
                    }
                }
            } finally {
                synchronized(ttsLock) {
                    if (pendingDispatchCount > 0) pendingDispatchCount--
                }
            }
        }
    }

    private fun handleUtteranceStarted(utteranceId: String?) {
        val isCurrent = synchronized(ttsLock) {
            utteranceId != null && utteranceId in activeUtteranceIds
        }
        if (isCurrent) {
            ttsAudioOutputActive.set(true)
            previousSpokenText = currentlySpokenText
            currentlySpokenText = synchronized(ttsLock) { utteranceTextById.remove(utteranceId) }.orEmpty()
        }
    }

    // ---------------------------------------------------------------- software echo cancellation (hands-free)

    /** True between setHandsFreeActive(true) and (false). */
    @Volatile private var handsFreeSessionActive = false
    /** Plays hands-free TTS through our own AudioTrack so the echo canceller has the exact far-end signal. */
    @Volatile private var pcmPlayer: TtsPcmPlayer? = null
    /** Session-long echo canceller (keeps its converged echo-path model across turns). */
    @Volatile private var echoCanceller: SpeexEchoCanceller? = null

    /** Software AEC is used for hands-free on the loudspeaker (headsets have no acoustic echo). */
    private fun useSoftwareAec(ctx: Context): Boolean =
        USE_SOFTWARE_AEC && handsFreeSessionActive && SpeexDsp.isAvailable && !isHeadsetAudioOutput(ctx)

    /**
     * Speex software AEC with our own TTS playback. Off by default: on the S23 Ultra the VOICE_RECOGNITION mic
     * path already removes loudspeaker echo (~-40 dB once adapted) and the Speex stage measured no additional
     * reduction on top of it, while own-playback adds ~0.6 s before speech starts. Kept for devices/tuning.
     */
    private val USE_SOFTWARE_AEC = false

    private fun pcmPlayerFor(ctx: Context): TtsPcmPlayer =
        pcmPlayer ?: TtsPcmPlayer(
            ctx = ctx,
            uiHandler = uiHandler,
            onPlaybackStart = { uid -> handleUtteranceStarted(uid) },
            onPlaybackDone = { uid -> onUtteranceCompleted(uid) }
        ).also { pcmPlayer = it }

    private fun releaseSoftwareAec() {
        pcmPlayer?.release()
        pcmPlayer = null
        echoCanceller?.release()
        echoCanceller = null
        EchoReference.clear()
    }

    private fun onUtteranceCompleted(utteranceId: String?) {
        val sessionGen = ttsSessionSeq.get()
        val (wasTracked, allFinished) = synchronized(ttsLock) {
            val removed = if (utteranceId != null) {
                activeUtteranceIds.remove(utteranceId)
            } else {
                val hadAny = activeUtteranceIds.isNotEmpty()
                activeUtteranceIds.clear()
                hadAny
            }
            val emptyNow = activeUtteranceIds.isEmpty() && pendingInitChunks.isEmpty() && pendingDispatchCount == 0
            if (activeUtteranceIds.isEmpty()) {
                ttsAudioOutputActive.set(false)
            }
            removed to emptyNow
        }
        if (wasTracked && allFinished) {
            uiHandler.post {
                if (ttsSessionSeq.get() != sessionGen) return@post
                val stillEmpty = synchronized(ttsLock) {
                    activeUtteranceIds.isEmpty() && pendingInitChunks.isEmpty() && pendingDispatchCount == 0
                }
                if (stillEmpty) {
                    val cb = currentTtsDoneCb
                    currentTtsDoneCb = null
                    cb?.invoke()
                }
            }
        }
    }

    private fun flushInitQueueOnFailure() {
        synchronized(ttsLock) {
            activeUtteranceIds.clear()
            pendingInitChunks.clear()
            pendingDispatchCount = 0
        }
        ttsAudioOutputActive.set(false)
        val cb = currentTtsDoneCb
        currentTtsDoneCb = null
        cb?.invoke()
    }

    actual fun stopSpeaking() {
        ttsSessionSeq.incrementAndGet()
        ttsAudioOutputActive.set(false)
        pcmPlayer?.stopAll()
        synchronized(ttsLock) {
            activeUtteranceIds.clear()
            pendingInitChunks.clear()
            pendingDispatchCount = 0
        }
        currentTtsDoneCb = null
        // TextToSpeech.stop() is thread-safe Binder IPC; invoke immediately so audio stops
        // synchronously before OS SpeechRecognizer opens the mic (and also post as safety net).
        val engine = ttsEngine
        if (engine != null) {
            try {
                engine.stop()
            } catch (_: Exception) {
            }
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            uiHandler.post {
                try {
                    ttsEngine?.stop()
                } catch (_: Exception) {
                }
            }
        }
    }

    /** Experimental VoIP-style audio mode for hardware AEC during hands-free; off (see [enterVoiceCommMode]). */
    private const val USE_VOICE_COMM_MODE = false

    /** True while hands-free runs in full-duplex voice-communication audio mode (loudspeaker, no headset). */
    @Volatile private var voiceCommModeActive = false
    /** Set if call mode silenced our capture; disables it until the next hands-free session. */
    @Volatile private var voiceCommModeDisabledForSession = false

    private fun applyTtsAudioAttributes(engine: TextToSpeech) {
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (voiceCommModeActive) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        }
    }

    /**
     * Android's hardware echo canceller only receives Aegin's TTS as its echo reference when playback runs in
     * voice-communication mode (as in VoIP calls). On the loudspeaker this removes Aegin's own voice from the
     * microphone, so "Aegin" barge-in works while it is talking. Headsets don't need it (no acoustic echo).
     */
    private fun enterVoiceCommMode(ctx: Context, am: AudioManager) {
        // Disabled: on tested Samsung devices (S23 Ultra) call mode mutes app microphone capture outside a real
        // call (digital silence while idle, heavy attenuation while speaking), which made Aegin deaf.
        if (!USE_VOICE_COMM_MODE) return
        if (voiceCommModeActive || voiceCommModeDisabledForSession || isHeadsetAudioOutput(ctx)) return
        runCatching {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.let { am.setCommunicationDevice(it) }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }
            voiceCommModeActive = true
            ttsEngine?.let { applyTtsAudioAttributes(it) }
            Log.i("AeginVoice", "Hands-free audio: voice-communication mode (speaker + hardware AEC)")
        }.onFailure { Log.w("AeginVoice", "Could not enter voice-communication mode: ${it.message}") }
    }

    private fun exitVoiceCommMode(am: AudioManager) {
        if (!voiceCommModeActive) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            am.mode = AudioManager.MODE_NORMAL
        }
        voiceCommModeActive = false
        ttsEngine?.let { applyTtsAudioAttributes(it) }
        Log.i("AeginVoice", "Hands-free audio: normal mode")
    }

    actual fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit) {
        handsFreeSessionActive = active
        if (!active) {
            releaseSoftwareAec()
            continuousCapture?.stop()
        }
        if (active) {
            // Warm up the keyword spotter (~1 s model load) off the capture thread so no early speech is missed.
            appCtx?.let { ctx ->
                thread(name = "aegin-kws-warmup", isDaemon = true) { SherpaWakeWordSpotter.ensureInitialized(ctx) }
                // Enter call mode synchronously, before the first listening cycle opens the microphone.
                (ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.let { enterVoiceCommMode(ctx, it) }
            }
        }
        uiHandler.post {
            keepScreenOnFn?.invoke(active)
            val ctx = appCtx ?: return@post
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@post
            if (active) {
                // Cleanly abandon any prior focus request before registering a fresh listener
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioFocusRequestObj?.let { runCatching { am.abandonAudioFocusRequest(it) } }
                    audioFocusRequestObj = null
                } else {
                    @Suppress("DEPRECATION")
                    audioFocusListener?.let { runCatching { am.abandonAudioFocus(it) } }
                }
                audioFocusListener = null

                onAudioFocusLostCb = onAudioFocusLost
                pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingTransientFocusLossRunnable = null
                lateinit var listener: AudioManager.OnAudioFocusChangeListener
                listener = AudioManager.OnAudioFocusChangeListener { change ->
                    if (audioFocusListener !== listener) return@OnAudioFocusChangeListener
                    when (change) {
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientFocusLossRunnable = null
                        }
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientFocusLossRunnable = null
                            Log.i("AeginVoice", "Permanent AUDIOFOCUS_LOSS — pausing hands-free")
                            uiHandler.post { onAudioFocusLostCb?.invoke() }
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            // Android's com.google.android.tts (which backs both SpeechRecognizer and TTS)
                            // briefly grabs transient focus for ~10-150ms when starting/stopping speech.
                            // Debounce by 1500ms and cancel if focus returns (AUDIOFOCUS_GAIN) or our own
                            // recognizer/TTS is actively running, so real phone calls pause Hands-Free
                            // while internal TTS/STT handoffs never falsely pause it.
                            pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            val pauseTask = Runnable {
                                pendingTransientFocusLossRunnable = null
                                val ttsBusy = synchronized(ttsLock) {
                                    activeUtteranceIds.isNotEmpty() || pendingInitChunks.isNotEmpty() || pendingDispatchCount > 0
                                }
                                if (!osRecognizerActive.get() && !pcmRecordingActive.get() && !bargeInActive.get() && !ttsBusy) {
                                    Log.i("AeginVoice", "Sustained AUDIOFOCUS_LOSS_TRANSIENT — pausing hands-free")
                                    onAudioFocusLostCb?.invoke()
                                } else {
                                    Log.i("AeginVoice", "Ignoring AUDIOFOCUS_LOSS_TRANSIENT while own STT/PCM/KWS/TTS active")
                                }
                            }
                            pendingTransientFocusLossRunnable = pauseTask
                            // Debounce by 3500ms so brief notification chimes (~2-3s) and internal
                            // Google TTS/STT focus handoffs never falsely pause Hands-Free.
                            uiHandler.postDelayed(pauseTask, 3500L)
                        }
                    }
                }
                audioFocusListener = listener
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setOnAudioFocusChangeListener(listener)
                        .build()
                    audioFocusRequestObj = req
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(
                        listener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    )
                }
                enterVoiceCommMode(ctx, am)
            } else {
                stopBargeInMonitor()
                exitVoiceCommMode(am)
                voiceCommModeDisabledForSession = false
                pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingTransientFocusLossRunnable = null
                onAudioFocusLostCb = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioFocusRequestObj?.let { am.abandonAudioFocusRequest(it) }
                    audioFocusRequestObj = null
                } else {
                    @Suppress("DEPRECATION")
                    audioFocusListener?.let { am.abandonAudioFocus(it) }
                }
                audioFocusListener = null
            }
        }
    }

    @SuppressLint("MissingPermission")
    actual fun startBargeInMonitor(
        requireWakeWord: Boolean,
        onBargeInDetected: () -> Unit,
        onWakeWordDetected: (String) -> Unit,
        onRmsLevel: (Float) -> Unit
    ) {
        val ctx = appCtx ?: return
        if (!requireWakeWord && !isVoiceBargeInSupported) return
        if (requireWakeWord && !isWakeWordKwsAvailable) return
        if (requireWakeWord && !useSoftwareAec(ctx)) {
            val engine = continuousCapture
            val started = engine?.startBargeIn(
                ContinuousVoiceCapture.BargeInCallbacks(
                    onDetected = { keyword ->
                        stopSpeaking()
                        onWakeWordDetected(keyword)
                        onBargeInDetected()
                    },
                    onRmsLevel = onRmsLevel,
                    isSelfTrigger = { _ ->
                        ttsAudioOutputActive.get() && "$previousSpokenText $currentlySpokenText".lowercase().let {
                            it.contains("aegin") || it.contains("aegi") || it.contains("reveila") || it.contains("aegis")
                        }
                    }
                )
            ) == true
            if (started) {
                Log.i("AeginVoice", "Barge-in monitor active on persistent stream (wake word)")
                return
            }
        }
        val hasPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return

        // Stop any prior monitor before starting a new one
        bargeInActive.set(false)
        try {
            activeBargeInRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            activeBargeInThread?.join(500)
        } catch (_: Exception) {
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        bargeInActive.set(true)
        activeBargeInThread = thread(name = if (requireWakeWord) "aegin-kws-barge-in" else "aegin-barge-in-aec", isDaemon = true) {
            var audioRecord: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var kwsStream: com.k2fsa.sherpa.onnx.OnlineStream? = null
            var injector: DebugWavInjector? = null
            var triggered = false
            var matchedKeyword = ""
            try {
                if (requireWakeWord) {
                    kwsStream = SherpaWakeWordSpotter.createStream(ctx, sensitive = true)
                    if (kwsStream == null) {
                        Log.w("AeginVoice", "KWS barge-in aborted: SherpaWakeWordSpotter stream unavailable")
                        bargeInActive.set(false)
                        return@thread
                    }
                }
                // Software AEC needs a linear (unprocessed) microphone signal; platform voice processing would fight it.
                val softAec = requireWakeWord && useSoftwareAec(ctx)
                // Wake-word barge-in listens on VOICE_RECOGNITION: on tested devices its built-in processing removes
                // Aegin's loudspeaker echo far better than VOICE_COMMUNICATION outside a real call (~0.002 vs ~0.2).
                val sources = if (softAec || requireWakeWord) {
                    intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
                } else {
                    intArrayOf(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        MediaRecorder.AudioSource.MIC
                    )
                }
                var chosenSource = -1
                for (src in sources) {
                    val candidate = AudioRecord(
                        src,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                    if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                        audioRecord = candidate
                        chosenSource = src
                        break
                    } else {
                        runCatching { candidate.release() }
                    }
                }
                val initializedRecord = audioRecord
                if (initializedRecord == null) {
                    Log.w("AeginVoice", "Barge-in AudioRecord failed to initialize on all audio sources")
                    bargeInActive.set(false)
                    return@thread
                }
                activeBargeInRecord = initializedRecord
                val isHeadset = isHeadsetAudioOutput(ctx)
                if (!requireWakeWord && !isHeadset) {
                    // Loudspeaker echo of Aegin's own TTS exceeds any safe RMS threshold (observed echo ~0.28-0.30),
                    // so open-mic RMS barge-in self-triggers every turn. Only allow it on headsets.
                    Log.i("AeginVoice", "Open-mic barge-in disabled on loudspeaker (self-echo); use wake word or Interrupt button")
                    bargeInActive.set(false)
                    return@thread
                }
                Log.i("AeginVoice", "Barge-in monitor active: requireWakeWord=$requireWakeWord audioSource=$chosenSource headset=$isHeadset softwareAec=$softAec")

                if (!softAec && !requireWakeWord) runCatching {
                    if (AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(initializedRecord.audioSessionId)?.apply {
                            enabled = true
                        }
                    }
                }
                // Extra noise suppression on top of AEC squashes the user's voice under loudspeaker echo, which hides
                // the wake word from the keyword spotter; only use it for the energy-based (open-mic) detector.
                if (!requireWakeWord) runCatching {
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(initializedRecord.audioSessionId)?.apply {
                            enabled = true
                        }
                    }
                }

                initializedRecord.startRecording()
                val canceller: SpeexEchoCanceller? = if (softAec) {
                    (echoCanceller ?: SpeexEchoCanceller().also { echoCanceller = it }).takeIf { it.isValid }
                } else null
                // Bound the reference lead to the expected playback latency so it stays aligned with the mic.
                if (canceller != null) EchoReference.trimTo(sampleRate / 25)
                val shortBuf = ShortArray(if (canceller != null) SpeexEchoCanceller.FRAME else minBuf / 2)
                val rawFrame = ShortArray(shortBuf.size)
                val refFrame = ShortArray(shortBuf.size)
                var rawLevelSum = 0.0
                val detector = if (!requireWakeWord) BargeInDetector(isHeadsetMode = isHeadset) else null
                // Last ~1.5 s of audio, handed to the continuous listener as pre-roll when the wake word fires,
                // so "Aegin, what's ..." spoken over TTS keeps every syllable after the wake word.
                val handoffFrames = ArrayDeque<FloatArray>()
                var handoffSamples = 0
                bargeInHandoff = null
                injector = if (requireWakeWord) DebugWavInjector.openIfPresent(ctx, "voice_inject_bargein.wav") else null
                var levelPeak = 0f
                var levelSum = 0.0
                var levelFrames = 0
                var levelWindowStart = android.os.SystemClock.elapsedRealtime()
                while (bargeInActive.get()) {
                    val read = if (canceller != null) {
                        // Full 20 ms frames, echo-cancelled against what our own player sent to the loudspeaker.
                        var got = 0
                        while (got < rawFrame.size && bargeInActive.get()) {
                            val r = initializedRecord.read(rawFrame, got, rawFrame.size - got)
                            if (r <= 0) break
                            got += r
                        }
                        if (got == rawFrame.size) {
                            injector?.mixInto(rawFrame, got)
                            var rawSq = 0.0
                            for (s in rawFrame) rawSq += (s / 32768.0) * (s / 32768.0)
                            rawLevelSum += kotlin.math.sqrt(rawSq / got)
                            EchoReference.pop(refFrame)
                            // Linear echo cancellation only: residual-echo suppression also attenuates the user's voice during double
                            // talk (hiding the wake word); the platform mic processing already removes most residual echo.
                            canceller.process(rawFrame, refFrame, shortBuf, residualSuppression = false)
                            got
                        } else -1
                    } else {
                        initializedRecord.read(shortBuf, 0, shortBuf.size).also { r -> if (r > 0) injector?.mixInto(shortBuf, r) }
                    }
                    if (read > 0) {
                        var sumSq = 0.0
                        val floats = if (requireWakeWord) FloatArray(read) else null
                        for (i in 0 until read) {
                            val v = shortBuf[i] / 32768.0f
                            if (floats != null) floats[i] = v
                            sumSq += (v * v).toDouble()
                        }
                        val rms = sqrt(sumSq / read).toFloat().coerceIn(0f, 1f)
                        uiHandler.post {
                            if (bargeInActive.get()) {
                                onRmsLevel((rms * 5f).coerceIn(0f, 1f))
                            }
                        }
                        if (requireWakeWord) {
                            levelPeak = maxOf(levelPeak, rms)
                            levelSum += rms
                            levelFrames++
                            val nowMs = android.os.SystemClock.elapsedRealtime()
                            if (nowMs - levelWindowStart >= 3_000L) {
                                val rawPart = if (canceller != null) " raw=${"%.3f".format(rawLevelSum / levelFrames)}" else ""
                                Log.d("AeginVoice", "KWS barge-in mic level avg=${"%.3f".format(levelSum / levelFrames)} peak=${"%.3f".format(levelPeak)}$rawPart tts=${ttsAudioOutputActive.get()}")
                                levelPeak = 0f
                                levelSum = 0.0
                                rawLevelSum = 0.0
                                levelFrames = 0
                                levelWindowStart = nowMs
                            }
                        }
                        if (requireWakeWord && kwsStream != null && floats != null) {
                            handoffFrames.addLast(floats)
                            handoffSamples += floats.size
                            while (handoffSamples - (handoffFrames.firstOrNull()?.size ?: 0) >= sampleRate * 3 / 2) {
                                handoffSamples -= handoffFrames.removeFirst().size
                            }
                            val spotted = SherpaWakeWordSpotter.feedSamples(kwsStream, floats, sampleRate)
                            val selfTrigger = spotted != null && !isHeadset && ttsAudioOutputActive.get() && run {
                                // Loudspeaker hardening: ignore matches while the sentence being spoken now (or the one
                                // just before it) contains Aegin's own name. (Look-alike English words such as "agent"
                                // and "again" were removed from the keyword list, so a bare "Aegin" is accepted.)
                                val spokenLower = "$previousSpokenText $currentlySpokenText".lowercase()
                                spokenLower.contains("aegin") || spokenLower.contains("aegi") || spokenLower.contains("reveila") || spokenLower.contains("aegis")
                            }
                            if (selfTrigger) {
                                Log.i("AeginVoice", "KWS match '$spotted' suppressed (loudspeaker self-trigger guard)")
                            } else if (spotted != null) {
                                matchedKeyword = spotted
                                triggered = true
                                bargeInActive.set(false)
                                val handoff = FloatArray(handoffSamples)
                                var off = 0
                                for (chunk in handoffFrames) {
                                    chunk.copyInto(handoff, off)
                                    off += chunk.size
                                }
                                bargeInHandoff = handoff to android.os.SystemClock.elapsedRealtime()
                                Log.i("AeginVoice", "KWS barge-in triggered: keyword=$spotted")
                                stopSpeaking()
                                break
                            }
                        } else if (detector != null) {
                            val frameDurationMs = (read * 1000L) / sampleRate
                            val ttsPlaying = ttsAudioOutputActive.get()
                            if (detector.feed(rms, frameDurationMs, isTtsOutputActive = ttsPlaying)) {
                                triggered = true
                                bargeInActive.set(false)
                                Log.i(
                                    "AeginVoice",
                                    "Voice barge-in triggered: rms=${"%.3f".format(rms)} threshold=${"%.3f".format(detector.lastEffectiveThreshold)} echoPeak=${"%.3f".format(detector.currentEchoPeak)} headset=$isHeadset ttsPlaying=$ttsPlaying"
                                )
                                // Immediately mute TTS before releasing AudioRecord to cut latency
                                stopSpeaking()
                                break
                            }
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (_: Exception) {
                bargeInActive.set(false)
            } finally {
                if (activeBargeInRecord === audioRecord) {
                    activeBargeInRecord = null
                }
                SherpaWakeWordSpotter.releaseStream(kwsStream)
                injector?.let { if (triggered) DebugWavInjector.handOff(it) else it.close() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { audioRecord?.stop() }
                runCatching { audioRecord?.release() }
                if (triggered) {
                    // Notify UI ONLY after AudioRecord is fully released so immediate startListening() succeeds cleanly
                    uiHandler.post {
                        onRmsLevel(0f)
                        if (matchedKeyword.isNotEmpty()) {
                            onWakeWordDetected(matchedKeyword)
                        }
                        onBargeInDetected()
                    }
                }
            }
        }
    }

    actual fun stopBargeInMonitor() {
        stopBargeInMonitor(waitForRelease = false)
    }

    private fun stopBargeInMonitor(waitForRelease: Boolean) {
        continuousCapture?.stopBargeIn()
        bargeInActive.set(false)
        try {
            activeBargeInRecord?.stop()
        } catch (_: Exception) {
        }
        if (waitForRelease) {
            val t = activeBargeInThread
            if (t != null && t !== Thread.currentThread() && t.isAlive) {
                try {
                    t.join(350)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun isHeadsetAudioOutput(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        }.getOrDefault(false)
    }

    private fun enqueueSpeech(engine: TextToSpeech, cleaned: String, flush: Boolean, sessionGen: Long) {
        if (ttsSessionSeq.get() != sessionGen) return
        val uid = "aegin-tts-$sessionGen-${utteranceSeq.incrementAndGet()}"
        synchronized(ttsLock) {
            if (ttsSessionSeq.get() != sessionGen) return
            if (flush) {
                activeUtteranceIds.clear()
                utteranceTextById.clear()
            }
            activeUtteranceIds.add(uid)
            utteranceTextById[uid] = cleaned
        }
        val ctx = appCtx
        if (ctx != null && useSoftwareAec(ctx)) {
            if (flush) pcmPlayerFor(ctx).stopAll()
            if (!pcmPlayerFor(ctx).enqueue(engine, uid, cleaned.take(3500))) onUtteranceCompleted(uid)
            return
        }
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val result = engine.speak(cleaned.take(3500), queueMode, null, uid)
        if (result == TextToSpeech.ERROR) {
            onUtteranceCompleted(uid)
        }
    }

    private fun releaseRecorder() {
        try {
            recorder?.release()
        } catch (_: Exception) {
        }
        recorder = null
    }

    internal fun formatSpokenSentence(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val capitalized = trimmed.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        val lastChar = capitalized.last()
        return if (lastChar == '.' || lastChar == '?' || lastChar == '!') capitalized else "$capitalized."
    }

    private fun sanitizeForSpeech(raw: String): String {
        return SpeechTextSanitizer.sanitize(raw)
    }
}
