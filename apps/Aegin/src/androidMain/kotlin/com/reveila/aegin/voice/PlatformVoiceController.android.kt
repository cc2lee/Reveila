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
        get() = appCtx?.let { AndroidOpenWakeWord.hasBundledAssets(it) || SherpaWakeWordSpotter.hasBundledAssets(it) } ?: false

    private val uiHandler = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var requestPermissionFn: (() -> Unit)? = null
    private var keepScreenOnFn: ((Boolean) -> Unit)? = null

    private var audioFocusRequestObj: AudioFocusRequest? = null
    private var audioFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var onAudioFocusLostCb: (() -> Unit)? = null
    private var pendingTransientFocusLossRunnable: Runnable? = null
    private var pendingTransientCallCheckRunnable: Runnable? = null

    private var playbackFocusRequestObj: AudioFocusRequest? = null
    private var playbackFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var onPlaybackFocusLostCb: (() -> Unit)? = null
    private var pendingPlaybackTransientLossRunnable: Runnable? = null
    private var pendingPlaybackCallCheckRunnable: Runnable? = null

    private var modeChangedListenerObj: Any? = null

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
    /** Text of the TTS utterance playing now and the one just before it (KWS/STT can fire ~0.5-1.5 s after audio). */
    @Volatile private var currentlySpokenText: String = ""
    @Volatile private var previousSpokenText: String = ""
    @Volatile private var previousSpokenUpdatedMs: Long = 0L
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
    @Volatile private var activeVoiceLanguage: VoiceLanguage = VoiceLanguage.ENGLISH
    @Volatile private var lastAppliedTtsLocale: Locale? = null

    actual fun setVoiceLanguage(language: VoiceLanguage) {
        activeVoiceLanguage = language
    }

    private fun resolveSttLanguageTag(): String =
        activeVoiceLanguage.bcp47Tag.ifBlank { Locale.getDefault().toLanguageTag() }

    private fun applyTtsLanguageForText(engine: TextToSpeech, text: String) {
        val targetLocale = when {
            containsCjk(text) -> Locale.SIMPLIFIED_CHINESE
            activeVoiceLanguage == VoiceLanguage.MANDARIN -> Locale.SIMPLIFIED_CHINESE
            activeVoiceLanguage == VoiceLanguage.ENGLISH -> Locale.US
            else -> Locale.getDefault()
        }
        if (lastAppliedTtsLocale == targetLocale) return
        val status = runCatching { engine.setLanguage(targetLocale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (status != TextToSpeech.LANG_MISSING_DATA && status != TextToSpeech.LANG_NOT_SUPPORTED) {
            lastAppliedTtsLocale = targetLocale
        } else if (targetLocale != Locale.US) {
            runCatching { engine.setLanguage(Locale.US) }
            lastAppliedTtsLocale = Locale.US
        }
    }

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
            softwareAecEnabled = { useSoftwareAec(ctx) },
            bluetoothAudio = { isBluetoothAudioOutput(ctx) },
            voiceLanguageProvider = { activeVoiceLanguage },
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

    actual fun cancelCurrentUtterance() {
        continuousCapture?.cancelCurrentUtterance()
    }

    actual val isHeadsetConnected: Boolean
        get() = appCtx?.let { isHeadsetAudioOutput(it) } ?: false

    @Volatile private var headsetListener: ((Boolean) -> Unit)? = null
    @Volatile private var audioDeviceCallbackObj: Any? = null

    actual fun setHeadsetConnectionListener(listener: ((Boolean) -> Unit)?) {
        headsetListener = listener
        val ctx = appCtx ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        uiHandler.post {
            (audioDeviceCallbackObj as? android.media.AudioDeviceCallback)?.let {
                runCatching { am.unregisterAudioDeviceCallback(it) }
                audioDeviceCallbackObj = null
            }
            if (listener != null) {
                var lastConnected = isHeadsetAudioOutput(ctx)
                val cb = object : android.media.AudioDeviceCallback() {
                    private fun notifyIfChanged() {
                        val nowConnected = isHeadsetAudioOutput(ctx)
                        if (nowConnected != lastConnected) {
                            lastConnected = nowConnected
                            Log.i("AeginVoice", "Audio route changed: headsetConnected=$nowConnected")
                            headsetListener?.invoke(nowConnected)
                        }
                    }
                    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = notifyIfChanged()
                    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = notifyIfChanged()
                }
                audioDeviceCallbackObj = cb
                runCatching { am.registerAudioDeviceCallback(cb, uiHandler) }
            }
        }
    }

    actual fun playVoiceCue(cue: VoiceCue) {
        thread(name = "aegin-voice-cue", isDaemon = true) {
            runCatching {
                // Use 48 kHz (Android native mixer rate) + MODE_STREAM + USAGE_MEDIA so the chime
                // follows Media volume like TTS and never gets cut off by MODE_STATIC buffer padding.
                val sampleRate = 48_000
                val pcm = VoiceCueSynthesizer.synthesizePcm16(cue, sampleRate = sampleRate, leadMs = 25)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val minBuf = android.media.AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)
                val track = android.media.AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(minBuf, sampleRate / 10 * 2))
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .build()
                try {
                    track.play()
                    var off = 0
                    while (off < pcm.size) {
                        val w = track.write(pcm, off, pcm.size - off)
                        if (w <= 0) break
                        off += w
                    }
                    // Wait until the hardware DAC finishes playing all frames (including shimmering reverb tail).
                    val deadline = android.os.SystemClock.elapsedRealtime() + 1_250L
                    while (android.os.SystemClock.elapsedRealtime() < deadline) {
                        val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                        if (head >= pcm.size) break
                        Thread.sleep(15L)
                    }
                    Thread.sleep(40L)
                } finally {
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
            }.onFailure { Log.w("AeginVoice", "playVoiceCue failed: ${it.message}") }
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
                val sttLangTag = resolveSttLanguageTag()
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, sttLangTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, sttLangTag)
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
                            language = activeVoiceLanguage,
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
            previousSpokenUpdatedMs = android.os.SystemClock.elapsedRealtime()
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

    /**
     * Full-duplex software AEC3 is only needed on Bluetooth/car audio (when headset wake-word barge-in is active
     * and Bluetooth speaker/car audio may echo). Wired headsets have zero echo, and built-in loudspeaker uses the
     * explicit "Speak" button to interrupt so Android's native TextToSpeech plays at full clarity with zero overhead.
     */
    private fun useSoftwareAec(ctx: Context): Boolean =
        USE_SOFTWARE_AEC && handsFreeSessionActive && isBluetoothAudioOutput(ctx)

    /**
     * Enables full-duplex WebRTC AEC3 (with SpeexDSP MDF fallback) inline on the persistent
     * [ContinuousVoiceCapture] stream paired with [TtsPcmPlayer] (78% linear speaker headroom +
     * AudioTimestamp hardware delay alignment) and AudioSource.UNPROCESSED.
     */
    private val USE_SOFTWARE_AEC = true

    private fun pcmPlayerFor(ctx: Context): TtsPcmPlayer =
        pcmPlayer ?: TtsPcmPlayer(
            ctx = ctx,
            uiHandler = uiHandler,
            onPlaybackStart = { uid -> handleUtteranceStarted(uid) },
            onPlaybackDone = { uid -> onUtteranceCompleted(uid) }
        ).also { pcmPlayer = it }

    private fun releaseSoftwareAec() {
        // The legacy wake-word barge-in thread may still be inside the shared Speex canceller: wait for it
        // to exit before destroying the native handle (nativeEchoDestroy on an in-flight handle = SIGSEGV).
        stopBargeInMonitor(waitForRelease = true)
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

    private fun isExternalCallAudioActive(am: AudioManager): Boolean {
        val mode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            (!voiceCommModeActive && mode == AudioManager.MODE_IN_COMMUNICATION) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING)
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val hasCallPlayback = runCatching {
                am.activePlaybackConfigurations.any { cfg ->
                    val u = cfg.audioAttributes.usage
                    u == AudioAttributes.USAGE_NOTIFICATION_RINGTONE ||
                        u == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                        u == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
                }
            }.getOrDefault(false)
            if (hasCallPlayback) return true
        }
        return false
    }

    private fun syncCallModeListener(am: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val needed = onAudioFocusLostCb != null || onPlaybackFocusLostCb != null
        val existing = modeChangedListenerObj as? AudioManager.OnModeChangedListener
        if (needed && existing == null) {
            val listener = AudioManager.OnModeChangedListener { mode ->
                val isCallMode = mode == AudioManager.MODE_RINGTONE ||
                    mode == AudioManager.MODE_IN_CALL ||
                    mode == AudioManager.MODE_CALL_SCREENING ||
                    (!voiceCommModeActive && mode == AudioManager.MODE_IN_COMMUNICATION)
                if (isCallMode) {
                    Log.i("AeginVoice", "Audio mode changed to call/ringtone (mode=$mode) — pausing active voice playback")
                    uiHandler.post {
                        onAudioFocusLostCb?.invoke()
                        onPlaybackFocusLostCb?.invoke()
                    }
                }
            }
            modeChangedListenerObj = listener
            runCatching { am.addOnModeChangedListener({ r -> uiHandler.post(r) }, listener) }
        } else if (!needed && existing != null) {
            runCatching { am.removeOnModeChangedListener(existing) }
            modeChangedListenerObj = null
        }
    }

    actual fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit) {
        handsFreeSessionActive = active
        if (!active) {
            releaseSoftwareAec()
            continuousCapture?.stop()
        }
        if (active) {
            // Warm up primary + barge-in keyword spotters (Sherpa KWS + custom openWakeWord ONNX) off the capture thread.
            appCtx?.let { ctx ->
                thread(name = "aegin-kws-warmup", isDaemon = true) {
                    AndroidOpenWakeWord.ensureLoaded(ctx)
                    SherpaWakeWordSpotter.warmUpBargeIn(ctx)
                }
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
                pendingTransientCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingTransientCallCheckRunnable = null
                lateinit var listener: AudioManager.OnAudioFocusChangeListener
                listener = AudioManager.OnAudioFocusChangeListener { change ->
                    if (audioFocusListener !== listener) return@OnAudioFocusChangeListener
                    when (change) {
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientFocusLossRunnable = null
                            pendingTransientCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientCallCheckRunnable = null
                        }
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientFocusLossRunnable = null
                            pendingTransientCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientCallCheckRunnable = null
                            Log.i("AeginVoice", "Permanent AUDIOFOCUS_LOSS — pausing hands-free")
                            uiHandler.post { onAudioFocusLostCb?.invoke() }
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            // Incoming cellular / VoIP calls set ringtone/call audio mode or playback usage:
                            // pause immediately (even while Aegis is mid-sentence reading aloud) so we never talk over a call.
                            pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingTransientCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                            if (isExternalCallAudioActive(am)) {
                                Log.i("AeginVoice", "Incoming call/ringtone AUDIOFOCUS_LOSS_TRANSIENT — pausing hands-free immediately")
                                uiHandler.post { onAudioFocusLostCb?.invoke() }
                                return@OnAudioFocusChangeListener
                            }
                            // Re-check shortly in case the dialer updates AudioManager.mode right after taking focus.
                            val callCheckTask = Runnable {
                                pendingTransientCallCheckRunnable = null
                                if (audioFocusListener === listener && isExternalCallAudioActive(am)) {
                                    pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                                    pendingTransientFocusLossRunnable = null
                                    Log.i("AeginVoice", "Detected call/ringtone after AUDIOFOCUS_LOSS_TRANSIENT — pausing hands-free")
                                    onAudioFocusLostCb?.invoke()
                                }
                            }
                            pendingTransientCallCheckRunnable = callCheckTask
                            uiHandler.postDelayed(callCheckTask, 300L)

                            // Android's com.google.android.tts (which backs both SpeechRecognizer and TTS)
                            // briefly grabs transient focus when starting/stopping speech. Debounce non-call
                            // transient losses by 3500ms so brief chimes & internal TTS/STT handoffs never falsely pause.
                            val pauseTask = Runnable {
                                pendingTransientFocusLossRunnable = null
                                val ttsBusy = synchronized(ttsLock) {
                                    activeUtteranceIds.isNotEmpty() || pendingInitChunks.isNotEmpty() || pendingDispatchCount > 0
                                }
                                if (isExternalCallAudioActive(am) ||
                                    (!osRecognizerActive.get() && !pcmRecordingActive.get() && !bargeInActive.get() && !ttsBusy)
                                ) {
                                    Log.i("AeginVoice", "Sustained AUDIOFOCUS_LOSS_TRANSIENT — pausing hands-free")
                                    onAudioFocusLostCb?.invoke()
                                } else {
                                    Log.i("AeginVoice", "Ignoring non-call AUDIOFOCUS_LOSS_TRANSIENT while own STT/PCM/KWS/TTS active")
                                }
                            }
                            pendingTransientFocusLossRunnable = pauseTask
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
                syncCallModeListener(am)
            } else {
                stopBargeInMonitor()
                exitVoiceCommMode(am)
                voiceCommModeDisabledForSession = false
                pendingTransientFocusLossRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingTransientFocusLossRunnable = null
                pendingTransientCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingTransientCallCheckRunnable = null
                onAudioFocusLostCb = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioFocusRequestObj?.let { am.abandonAudioFocusRequest(it) }
                    audioFocusRequestObj = null
                } else {
                    @Suppress("DEPRECATION")
                    audioFocusListener?.let { am.abandonAudioFocus(it) }
                }
                audioFocusListener = null
                syncCallModeListener(am)
            }
        }
    }

    actual fun setPlaybackAudioFocusActive(active: Boolean, onAudioFocusLost: () -> Unit) {
        uiHandler.post {
            val ctx = appCtx ?: return@post
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@post
            if (active) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    playbackFocusRequestObj?.let { runCatching { am.abandonAudioFocusRequest(it) } }
                    playbackFocusRequestObj = null
                } else {
                    @Suppress("DEPRECATION")
                    playbackFocusListener?.let { runCatching { am.abandonAudioFocus(it) } }
                }
                playbackFocusListener = null
                pendingPlaybackTransientLossRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingPlaybackTransientLossRunnable = null
                pendingPlaybackCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingPlaybackCallCheckRunnable = null

                onPlaybackFocusLostCb = onAudioFocusLost
                lateinit var listener: AudioManager.OnAudioFocusChangeListener
                listener = AudioManager.OnAudioFocusChangeListener { change ->
                    if (playbackFocusListener !== listener) return@OnAudioFocusChangeListener
                    when (change) {
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            pendingPlaybackTransientLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingPlaybackTransientLossRunnable = null
                            pendingPlaybackCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingPlaybackCallCheckRunnable = null
                        }
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            pendingPlaybackTransientLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingPlaybackTransientLossRunnable = null
                            pendingPlaybackCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingPlaybackCallCheckRunnable = null
                            Log.i("AeginVoice", "Permanent AUDIOFOCUS_LOSS — pausing message read-aloud")
                            uiHandler.post { onPlaybackFocusLostCb?.invoke() }
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            pendingPlaybackTransientLossRunnable?.let { uiHandler.removeCallbacks(it) }
                            pendingPlaybackCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                            if (isExternalCallAudioActive(am)) {
                                Log.i("AeginVoice", "Incoming call/ringtone AUDIOFOCUS_LOSS_TRANSIENT — pausing message read-aloud")
                                uiHandler.post { onPlaybackFocusLostCb?.invoke() }
                                return@OnAudioFocusChangeListener
                            }
                            val callCheckTask = Runnable {
                                pendingPlaybackCallCheckRunnable = null
                                if (playbackFocusListener === listener && isExternalCallAudioActive(am)) {
                                    pendingPlaybackTransientLossRunnable?.let { uiHandler.removeCallbacks(it) }
                                    pendingPlaybackTransientLossRunnable = null
                                    Log.i("AeginVoice", "Detected call/ringtone after AUDIOFOCUS_LOSS_TRANSIENT — pausing message read-aloud")
                                    onPlaybackFocusLostCb?.invoke()
                                }
                            }
                            pendingPlaybackCallCheckRunnable = callCheckTask
                            uiHandler.postDelayed(callCheckTask, 300L)

                            val pauseTask = Runnable {
                                pendingPlaybackTransientLossRunnable = null
                                val ttsBusy = synchronized(ttsLock) {
                                    activeUtteranceIds.isNotEmpty() || pendingInitChunks.isNotEmpty() || pendingDispatchCount > 0
                                }
                                if (isExternalCallAudioActive(am) || !ttsBusy) {
                                    Log.i("AeginVoice", "Sustained AUDIOFOCUS_LOSS_TRANSIENT — pausing message read-aloud")
                                    onPlaybackFocusLostCb?.invoke()
                                } else {
                                    Log.i("AeginVoice", "Ignoring non-call AUDIOFOCUS_LOSS_TRANSIENT while own TTS active")
                                }
                            }
                            pendingPlaybackTransientLossRunnable = pauseTask
                            uiHandler.postDelayed(pauseTask, 3500L)
                        }
                    }
                }
                playbackFocusListener = listener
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
                    playbackFocusRequestObj = req
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(
                        listener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    )
                }
                syncCallModeListener(am)
            } else {
                pendingPlaybackTransientLossRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingPlaybackTransientLossRunnable = null
                pendingPlaybackCallCheckRunnable?.let { uiHandler.removeCallbacks(it) }
                pendingPlaybackCallCheckRunnable = null
                onPlaybackFocusLostCb = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    playbackFocusRequestObj?.let { runCatching { am.abandonAudioFocusRequest(it) } }
                    playbackFocusRequestObj = null
                } else {
                    @Suppress("DEPRECATION")
                    playbackFocusListener?.let { runCatching { am.abandonAudioFocus(it) } }
                }
                playbackFocusListener = null
                syncCallModeListener(am)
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
        if (requireWakeWord) {
            val engine = continuousCapture
            val started = engine?.startBargeIn(
                ContinuousVoiceCapture.BargeInCallbacks(
                    requireWakeWord = true,
                    isHeadset = isHeadsetAudioOutput(ctx),
                    isTtsOutputActive = { ttsAudioOutputActive.get() },
                    onDetected = { keyword ->
                        stopSpeaking()
                        onWakeWordDetected(keyword)
                        onBargeInDetected()
                    },
                    onRmsLevel = onRmsLevel,
                    isSelfTrigger = { keyword ->
                        // Narrow self-trigger guard: suppress if the specific spotted wake-word family is in
                        // the currently playing sentence OR the immediately preceding sentence within 2.5 s
                        // (Sherpa KWS / OS-STT can emit 0.5-1.5 s after a sentence boundary).
                        if (!ttsAudioOutputActive.get() || isWiredHeadsetOutput(ctx)) {
                            false
                        } else {
                            val includePrev = android.os.SystemClock.elapsedRealtime() - previousSpokenUpdatedMs <= 2_500L
                            val spokenWindow = (if (includePrev) "$previousSpokenText $currentlySpokenText" else currentlySpokenText).lowercase()
                            val kw = keyword.lowercase()
                            when {
                                // Explicit barge-in command phrases ("Aegis listen", "Aegis stop") are never self-triggers
                                // unless Aegis literally spoke the exact command phrase itself.
                                kw.endsWith("_stop") || kw.endsWith("_listen") -> {
                                    val phrase = kw.replace('_', ' ')
                                    spokenWindow.contains(phrase) ||
                                        spokenWindow.contains(phrase.replace("aegis", "ayjis"))
                                }
                                kw.contains("aegis") ->
                                    spokenWindow.contains("aegis") || spokenWindow.contains("ayjis") ||
                                        spokenWindow.contains("ee-jis") || spokenWindow.contains("ay-jis") ||
                                        spokenWindow.contains("agents")
                                kw.contains("aegin") ->
                                    spokenWindow.contains("aegin") || spokenWindow.contains("ayjin") ||
                                        spokenWindow.contains("ay-jin") || spokenWindow.contains("aiden") ||
                                        spokenWindow.contains("aidan") || spokenWindow.contains("ayden") ||
                                        spokenWindow.contains("aydan") || spokenWindow.contains("aden")
                                kw.contains("reveila") ->
                                    spokenWindow.contains("reveila") || spokenWindow.contains("revayla") ||
                                        spokenWindow.contains("reh-vay") || spokenWindow.contains("revela") ||
                                        spokenWindow.contains("ravela")
                                else -> false
                            }
                        }
                    }
                )
            ) == true
            if (started) {
                Log.i("AeginVoice", "Barge-in monitor active on persistent stream (wake word, softAec=${useSoftwareAec(ctx)})")
                return
            }
        } else if (!requireWakeWord) {
            val engine = continuousCapture
            val isHeadset = isHeadsetAudioOutput(ctx)
            val started = engine?.startBargeIn(
                ContinuousVoiceCapture.BargeInCallbacks(
                    requireWakeWord = false,
                    isHeadset = isHeadset,
                    isTtsOutputActive = { ttsAudioOutputActive.get() },
                    onDetected = { _ ->
                        stopSpeaking()
                        onBargeInDetected()
                    },
                    onRmsLevel = onRmsLevel
                )
            ) == true
            if (started) {
                Log.i("AeginVoice", "Barge-in monitor active on persistent stream (open-mic, headset=$isHeadset)")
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
                // VOICE_RECOGNITION removes loudspeaker TTS echo far better than VOICE_COMMUNICATION outside a real
                // phone call (~0.002 vs ~0.28), so prefer it for both wake-word and loudspeaker open-mic barge-in.
                val isHeadset = isHeadsetAudioOutput(ctx)
                val sources = if (softAec || requireWakeWord || !isHeadset) {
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
                val detector = if (!requireWakeWord) {
                    BargeInDetector(
                        isHeadsetMode = isHeadset,
                        startupGraceMs = if (isHeadset) 180L else 400L,
                        speechThreshold = if (isHeadset) 0.032f else 0.035f,
                        echoBaselineMultiplier = 1.6f,
                        echoBaselineMargin = if (isHeadset) 0.015f else 0.018f,
                        requiredSustainedSpeechMs = if (isHeadset) 140L else 160L
                    )
                } else null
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
                                spokenLower.contains("aegin") || spokenLower.contains("reveila") || spokenLower.contains("aegis")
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

    private fun isWiredHeadsetOutput(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        }.getOrDefault(false)
    }

    private fun isBluetoothAudioOutput(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        }.getOrDefault(false)
    }

    private fun isHeadsetAudioOutput(ctx: Context): Boolean =
        isWiredHeadsetOutput(ctx) || isBluetoothAudioOutput(ctx)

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
        applyTtsLanguageForText(engine, cleaned)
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
        if (containsCjk(trimmed)) {
            return trimmed
        }
        val capitalized = trimmed.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        val lastChar = capitalized.last()
        return if (lastChar == '.' || lastChar == '?' || lastChar == '!' || lastChar == '。' || lastChar == '？' || lastChar == '！') {
            capitalized
        } else {
            "$capitalized."
        }
    }

    private fun sanitizeForSpeech(raw: String): String {
        return SpeechTextSanitizer.sanitize(raw, activeVoiceLanguage)
    }

    actual fun warmUpPersonalWakeWords() {
        val ctx = appCtx ?: return
        thread(name = "aegin-kws-personal-load", isDaemon = true) {
            SherpaWakeWordSpotter.warmUpPersonalProfile(ctx)
        }
    }

    actual fun resetPersonalWakeWords() {
        val ctx = appCtx
        if (ctx != null) SherpaWakeWordSpotter.clearPersonalProfile(ctx)
        else com.reveila.voice.PersonalWakeWordAdapter.clearAll()
    }

    @SuppressLint("MissingPermission")
    actual fun trainWakeWordPronunciation(
        targetLabel: String,
        onProgress: (String) -> Unit,
        onDone: (com.reveila.voice.WakeAdaptationOutcome) -> Unit
    ) {
        val ctx = appCtx ?: run {
            onDone(com.reveila.voice.WakeAdaptationOutcome(false, false, "", "", "Android audio context unavailable.", 0))
            return
        }
        val hasPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            requestPermissionFn?.invoke()
            onDone(
                com.reveila.voice.WakeAdaptationOutcome(
                    false, false, "", "",
                    "Microphone permission is required — grant permission and tap Train again.",
                    com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                )
            )
            return
        }
        val wasRunning = continuousCapture?.isRunning == true
        if (wasRunning) continuousCapture?.pauseListening()
        stopBargeInMonitor(waitForRelease = true)
        stopSpeaking()
        thread(name = "aegin-kws-enroll", isDaemon = true) {
            val sampleRate = 16_000
            val totalSamples = (sampleRate * 2.4f).toInt()
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(4096)
            var rec: AudioRecord? = null
            try {
                for (src in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
                    val c = AudioRecord(src, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
                    if (c.state == AudioRecord.STATE_INITIALIZED) {
                        rec = c
                        break
                    }
                    runCatching { c.release() }
                }
                val activeRec = rec ?: run {
                    uiHandler.post {
                        onDone(
                            com.reveila.voice.WakeAdaptationOutcome(
                                false, false, "", "",
                                "Could not open microphone for voice training.",
                                com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                            )
                        )
                    }
                    return@thread
                }
                uiHandler.post { onProgress("Listening… say \"${targetLabel.replace('_', ' ')}\" naturally") }
                activeRec.startRecording()
                val shortBuf = ShortArray(640)
                val floats = FloatArray(totalSamples)
                var written = 0
                var peak = 0f
                while (written < totalSamples) {
                    val toRead = minOf(shortBuf.size, totalSamples - written)
                    val n = activeRec.read(shortBuf, 0, toRead)
                    if (n <= 0) break
                    for (i in 0 until n) {
                        val v = shortBuf[i] / 32768f
                        floats[written + i] = v
                        val a = kotlin.math.abs(v)
                        if (a > peak) peak = a
                    }
                    written += n
                }
                runCatching { activeRec.stop() }
                runCatching { activeRec.release() }
                rec = null
                if (peak < 0.008f || written < sampleRate / 2) {
                    uiHandler.post {
                        onDone(
                            com.reveila.voice.WakeAdaptationOutcome(
                                false, false, "", "",
                                "No speech detected — speak closer to the mic and try again.",
                                com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                            )
                        )
                    }
                    return@thread
                }
                uiHandler.post { onProgress("Learning your pronunciation on-device…") }
                val outcome = SherpaWakeWordSpotter.enrollWakeWordAudio(ctx, floats.copyOf(written), targetLabel)
                uiHandler.post { onDone(outcome) }
            } catch (t: Throwable) {
                Log.w("AeginVoice", "Wake-word training failed", t)
                uiHandler.post {
                    onDone(
                        com.reveila.voice.WakeAdaptationOutcome(
                            false, false, "", "",
                            "Voice training failed: ${t.message}",
                            com.reveila.voice.PersonalWakeWordAdapter.learnedCount()
                        )
                    )
                }
            } finally {
                runCatching { rec?.stop() }
                runCatching { rec?.release() }
            }
        }
    }
}
