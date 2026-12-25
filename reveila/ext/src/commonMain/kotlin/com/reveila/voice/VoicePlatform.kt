package com.reveila.voice

/** Short non-verbal audio cues that signal hands-free turn transitions without interrupting conversation. */
enum class VoiceCue {
    /** Mic is open / wake word confirmed — user's turn to speak. */
    READY,
    /** Utterance ended and transcription/processing began — user should pause a moment. */
    CAPTURED,
    /** User spoke while Aegin is still transcribing/thinking — gentle hold-on cue. */
    BUSY
}

enum class VoiceCaptureMode {
    /** Native on-device whisper.cpp 16kHz PCM capture & local punctuated transcription (default sovereign engine). */
    WHISPER_LOCAL_PCM,
    /** Native OS SpeechRecognizer with auto-punctuation & live partial streaming. */
    OS_SPEECH_RECOGNIZER,
    /** Records 16kHz audio for transcription via a multimodal orchestrator (Cloud Whisper/Gemini). */
    AUDIO_RECORD_WAV
}

/**
 * Platform abstraction for voice input (STT / whisper / wake-word / barge-in) and voice output (TTS).
 *
 * Each app/target (Android, Windows, macOS, Linux, iOS, ...) provides an implementation; all
 * hands-free conversation logic lives in [HandsFreeConversationController] and only talks to this interface.
 * All callbacks MUST be delivered on the same thread/dispatcher the controller's scope runs on (UI/main).
 */
interface VoicePlatform {
    val isVoiceInputSupported: Boolean
    val isTtsSupported: Boolean
    val isWhisperLocalAvailable: Boolean
    val isOsSpeechRecognizerAvailable: Boolean
    val isVoiceBargeInSupported: Boolean
    val isWakeWordKwsAvailable: Boolean

    /** The wake word can interrupt the assistant while it is speaking (needs a keyword spotter AND echo handling). */
    val isWakeWordInterruptSupported: Boolean get() = isWakeWordKwsAvailable

    fun startListening(
        mode: VoiceCaptureMode = VoiceCaptureMode.WHISPER_LOCAL_PCM,
        autoStopOnSilence: Boolean = false,
        preferWakeWordCandidate: Boolean = false,
        onPartial: (String) -> Unit = {},
        onFinal: (String) -> Unit = {},
        onAudioRecorded: (wavFilePath: String) -> Unit = {},
        onNoSpeechTimeout: () -> Unit = {},
        onError: (String) -> Unit = {},
        onRmsLevel: (Float) -> Unit = {},
        onStatusUpdate: (String) -> Unit = {}
    )

    fun stopListening()
    fun cancelListening()

    fun speak(text: String, onDone: () -> Unit = {})
    fun speakQueued(text: String, onAllDone: () -> Unit = {})
    fun stopSpeaking()

    /** Enables/disables platform hands-free lifecycle hooks (e.g. Android AudioFocus + keep-screen-on). */
    fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit = {})

    /**
     * Enables/disables lightweight playback-only audio focus (for per-message read-aloud outside hands-free,
     * without mic/wake-word or keep-screen-on). Invokes [onAudioFocusLost] on the UI thread when an incoming
     * phone call or external media app takes audio focus.
     */
    fun setPlaybackAudioFocusActive(active: Boolean, onAudioFocusLost: () -> Unit = {}) {}

    /**
     * Starts a low-overhead full-duplex barge-in monitor while TTS is speaking. Invokes [onBargeInDetected]
     * once sustained user speech (or the wake word when [requireWakeWord]) is detected, after cleanly
     * releasing the monitor's audio capture handle.
     */
    fun startBargeInMonitor(
        requireWakeWord: Boolean = false,
        onBargeInDetected: () -> Unit,
        onWakeWordDetected: (String) -> Unit = {},
        onRmsLevel: (Float) -> Unit = {}
    )

    fun stopBargeInMonitor()

    /**
     * Whether this platform can run a session-long continuous listening engine for [mode]: one persistent
     * microphone stream with a pre-roll buffer, on-device voice-activity / wake-word gating, and transcription
     * without restarting a recognizer per utterance (no start/stop chimes, no deaf gaps, no lost syllables).
     * Platforms that return false use the classic [startListening] cycle.
     */
    fun isContinuousListeningSupported(mode: ContinuousListenMode): Boolean = false

    /** Starts (or switches) continuous listening. Runs until [stopContinuousListening]. */
    fun startContinuousListening(mode: ContinuousListenMode, listener: ContinuousListeningListener) {}

    fun stopContinuousListening() {}

    /** Whether a neural voice-activity detector (e.g. Silero VAD) can be used by continuous listening. */
    val isNeuralVadSupported: Boolean get() = false

    /**
     * Makes the neural VAD ready (downloading its model on first use). [onStatus] reports progress; [onDone]
     * receives (success, errorMessage). Both are invoked on the controller's (UI/main) thread.
     */
    fun prepareNeuralVad(onStatus: (String) -> Unit, onDone: (Boolean, String?) -> Unit) {
        onDone(false, "Neural voice detection is not available on this device.")
    }

    /** Switches continuous listening between neural and energy-based voice detection (takes effect live). */
    fun setNeuralVadEnabled(enabled: Boolean) {}

    /** Immediately finalizes an in-progress utterance (cuts trailing silence wait to 0 ms). */
    fun finishCurrentUtterance() {}

    /** Discards any in-progress captured utterance without transcribing/submitting and keeps listening fresh. */
    fun cancelCurrentUtterance() {}

    /** True when a wired, USB, or Bluetooth headset/headphones output device is currently connected. */
    val isHeadsetConnected: Boolean get() = false

    /** Registers (or clears when null) a live callback notified on the UI thread when headset connection changes. */
    fun setHeadsetConnectionListener(listener: ((Boolean) -> Unit)?) {}

    /** Plays a subtle, short non-verbal audio cue (earcon) for hands-free pacing. */
    fun playVoiceCue(cue: VoiceCue) {}

    /** Configures the active STT/TTS voice language (e.g. English, Mandarin, or Auto bilingual). */
    fun setVoiceLanguage(language: VoiceLanguage) {}

    /**
     * Writes a line to the platform's voice diagnostics log. Android persists a rolling session log on
     * disk (pullable with adb) so a stuck-listening incident can be analysed after logcat has rotated away.
     */
    fun logVoiceDiag(message: String) {}

    /**
     * Platform-side recovery for a stuck listening state (no speech onset / no capture for a long time):
     * e.g. reopen the microphone with a fallback audio source and restart the recognizer.
     */
    fun recoverListeningAudio() {}
}

enum class HandsFreeTurnStatus {
    /** Queued / thinking / any non-streaming, non-terminal state. */
    IN_PROGRESS,
    STREAMING,
    COMPLETED,
    PROMOTED_TO_TASK,
    FAILED_RETRYABLE,
    CANCELLED,
    /** Any other terminal state (e.g. failed non-retryable). */
    OTHER_TERMINAL;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == PROMOTED_TO_TASK || this == FAILED_RETRYABLE ||
            this == CANCELLED || this == OTHER_TERMINAL
}

/** App-agnostic snapshot of a chat turn, mapped by the host app from its own turn model. */
data class HandsFreeTurnSnapshot(
    val turnId: String,
    val status: HandsFreeTurnStatus,
    val rawPrompt: String,
    val streamedText: String,
    val hasGovernancePrompt: Boolean = false,
    val stageHint: String = ""
)

/** App-side integration points required by [HandsFreeConversationController]. */
interface HandsFreeHost {
    /**
     * Submits a recognized user prompt to the chat engine. Must invoke [onTurnEnqueued] with the new turn id
     * once the turn has been enqueued (may be never, e.g. if the app needs on-screen confirmation first).
     */
    fun submitPrompt(prompt: String, onTurnEnqueued: (turnId: String) -> Unit)

    /** Cancels the given turn, or the currently active turn if [turnId] is null. */
    fun cancelTurn(turnId: String?)
}
