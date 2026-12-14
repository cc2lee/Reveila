package com.reveila.aegin.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sqrt

actual object PlatformVoiceController {
    actual val isVoiceInputSupported: Boolean = true
    actual val isTtsSupported: Boolean = true
    actual val isWhisperLocalAvailable: Boolean
        get() = WhisperJniBridge.isNativeAvailable

    private val uiHandler = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var requestPermissionFn: (() -> Unit)? = null

    private var recognizer: SpeechRecognizer? = null
    private var recorder: MediaRecorder? = null
    private var activeRecordingPath: String? = null
    private var activeMode: VoiceCaptureMode = VoiceCaptureMode.WHISPER_LOCAL_PCM
    private val pcmRecordingActive = AtomicBoolean(false)
    private val pcmLock = Any()
    private val pcmChunks = mutableListOf<FloatArray>()
    @Volatile
    private var activePcmRecord: AudioRecord? = null
    @Volatile
    private var activePcmThread: Thread? = null
    private var ttsEngine: TextToSpeech? = null
    private var ttsReady: Boolean = false

    private var pendingStart: (() -> Unit)? = null
    private var currentFinalCb: ((String) -> Unit)? = null
    private var currentAudioCb: ((String) -> Unit)? = null
    private var currentErrorCb: ((String) -> Unit)? = null
    private var currentStatusCb: ((String) -> Unit)? = null
    private var currentTtsDoneCb: (() -> Unit)? = null

    fun attachAndroidHost(context: Context, permissionRequester: () -> Unit) {
        appCtx = context.applicationContext
        requestPermissionFn = permissionRequester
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
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onAudioRecorded: (wavFilePath: String) -> Unit,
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
        currentErrorCb = onError
        currentStatusCb = onStatusUpdate
        activeMode = mode

        val launch: () -> Unit = {
            uiHandler.post {
                stopSpeaking()
                when (mode) {
                    VoiceCaptureMode.WHISPER_LOCAL_PCM -> beginPcmRecording(ctx, onRmsLevel, onError, onStatusUpdate)
                    VoiceCaptureMode.AUDIO_RECORD_WAV -> beginMediaRecording(ctx, onError)
                    VoiceCaptureMode.OS_SPEECH_RECOGNIZER -> beginOsRecognition(ctx, onPartial, onFinal, onError, onRmsLevel)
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
        onRmsLevel: (Float) -> Unit,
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
            try {
                // Prefer MIC (more consistent across Android emulators & hardware HALs), fallback to VOICE_RECOGNITION
                val sources = intArrayOf(
                    MediaRecorder.AudioSource.MIC,
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                )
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
                audioRecord.startRecording()
                val shortBuf = ShortArray(minBuf / 2)
                val maxSamples = sampleRate * 60 // cap at 60 seconds
                var totalSamples = 0
                var signaledReady = false
                while (pcmRecordingActive.get() && totalSamples < maxSamples) {
                    val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                    if (read > 0) {
                        if (!signaledReady) {
                            signaledReady = true
                            uiHandler.post {
                                if (pcmRecordingActive.get()) {
                                    onStatusUpdate("Listening • Speak now (tap Send or ■)")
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
                        uiHandler.post { onRmsLevel((rms * 5f).coerceIn(0f, 1f)) }
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                pcmRecordingActive.set(false)
                uiHandler.post { onError("Voice capture error: ${e.message}") }
            } finally {
                if (activePcmRecord === audioRecord) {
                    activePcmRecord = null
                }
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
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
        onRmsLevel: (Float) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            onError("Speech recognition service is not available on this device.")
            return
        }
        try {
            recognizer?.destroy()
            val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    onRmsLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Please try again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied."
                        else -> "Speech recognition error ($error)."
                    }
                    onError(msg)
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) onFinal(formatSpokenSentence(text)) else onError("No speech recognized.")
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) onPartial(text)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                }
            }
            recognizer = sr
            sr.startListening(intent)
        } catch (e: Exception) {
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
                    val captureThread = activePcmThread
                    val ctx = appCtx
                    val finalCb = currentFinalCb
                    val errCb = currentErrorCb
                    val statusCb = currentStatusCb
                    thread(name = "aegin-whisper-infer", isDaemon = true) {
                        try {
                            captureThread?.join(1000)
                        } catch (_: Exception) {
                        }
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
                            uiHandler.post { errCb?.invoke("Recording was too short. Please speak and tap Stop.") }
                            return@thread
                        }
                        val (ok, textOrErr) = WhisperJniBridge.transcribePcm(
                            context = ctx,
                            samples = combined,
                            onStatus = { status -> uiHandler.post { statusCb?.invoke(status) } }
                        )
                        uiHandler.post {
                            if (ok) {
                                finalCb?.invoke(textOrErr)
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
        uiHandler.post {
            pcmRecordingActive.set(false)
            try {
                activePcmRecord?.stop()
            } catch (_: Exception) {
            }
            synchronized(pcmLock) { pcmChunks.clear() }
            releaseRecorder()
            try {
                recognizer?.cancel()
                recognizer?.destroy()
            } catch (_: Exception) {
            }
            recognizer = null
        }
    }

    actual fun speak(text: String, onDone: () -> Unit) {
        val ctx = appCtx ?: run {
            onDone()
            return
        }
        val cleaned = sanitizeForSpeech(text)
        if (cleaned.isBlank()) {
            onDone()
            return
        }
        currentTtsDoneCb = onDone
        uiHandler.post {
            val engine = ttsEngine
            if (engine != null && ttsReady) {
                enqueueSpeech(engine, cleaned)
            } else {
                ttsEngine = TextToSpeech(ctx) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        ttsEngine?.language = Locale.getDefault()
                        ttsEngine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) {
                                uiHandler.post { currentTtsDoneCb?.invoke() }
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                uiHandler.post { currentTtsDoneCb?.invoke() }
                            }
                        })
                        ttsEngine?.let { enqueueSpeech(it, cleaned) }
                    } else {
                        uiHandler.post { onDone() }
                    }
                }
            }
        }
    }

    actual fun stopSpeaking() {
        uiHandler.post {
            try {
                ttsEngine?.stop()
            } catch (_: Exception) {
            }
        }
    }

    private fun enqueueSpeech(engine: TextToSpeech, cleaned: String) {
        engine.speak(cleaned.take(3500), TextToSpeech.QUEUE_FLUSH, null, "aegin-tts-${System.currentTimeMillis()}")
    }

    private fun releaseRecorder() {
        try {
            recorder?.release()
        } catch (_: Exception) {
        }
        recorder = null
    }

    private fun formatSpokenSentence(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val capitalized = trimmed.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
        val lastChar = capitalized.last()
        return if (lastChar == '.' || lastChar == '?' || lastChar == '!') capitalized else "$capitalized."
    }

    private fun sanitizeForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[#*_`|~>]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
