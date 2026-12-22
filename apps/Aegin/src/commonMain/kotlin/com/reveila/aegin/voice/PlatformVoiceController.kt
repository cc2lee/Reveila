package com.reveila.aegin.voice

typealias VoiceCaptureMode = com.reveila.voice.VoiceCaptureMode

/**
 * Multiplatform voice input (whisper.cpp / STT / audio recording) and voice output (TTS) controller for Aegin chat.
 */
expect object PlatformVoiceController {
    val isVoiceInputSupported: Boolean
    val isTtsSupported: Boolean
    val isWhisperLocalAvailable: Boolean
    val isOsSpeechRecognizerAvailable: Boolean
    val isVoiceBargeInSupported: Boolean
    val isWakeWordKwsAvailable: Boolean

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

    /**
     * Enables/disables platform hands-free lifecycle hooks (Android AudioFocus + keep-screen-on).
     */
    fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit = {})

    /**
     * Enables/disables lightweight playback-only audio focus for per-message read-aloud.
     */
    fun setPlaybackAudioFocusActive(active: Boolean, onAudioFocusLost: () -> Unit = {})

    /**
     * Starts a low-overhead full-duplex barge-in monitor backed by hardware Acoustic Echo Cancellation
     * while TTS is speaking. Invokes [onBargeInDetected] once sustained user speech is detected
     * (after cleanly releasing the monitor's audio capture handle).
     */
    fun startBargeInMonitor(
        requireWakeWord: Boolean = false,
        onBargeInDetected: () -> Unit,
        onWakeWordDetected: (String) -> Unit = {},
        onRmsLevel: (Float) -> Unit = {}
    )

    fun stopBargeInMonitor()

    /** See [com.reveila.voice.VoicePlatform.isContinuousListeningSupported]. */
    fun isContinuousListeningSupported(mode: com.reveila.voice.ContinuousListenMode): Boolean
    fun startContinuousListening(mode: com.reveila.voice.ContinuousListenMode, listener: com.reveila.voice.ContinuousListeningListener)
    fun stopContinuousListening()

    /** Wake word can interrupt speech (keyword spotter + echo handling). Android yes; desktop not yet. */
    val isWakeWordInterruptSupported: Boolean
    val isNeuralVadSupported: Boolean
    fun prepareNeuralVad(onStatus: (String) -> Unit, onDone: (Boolean, String?) -> Unit)
    fun setNeuralVadEnabled(enabled: Boolean)
    fun finishCurrentUtterance()
    fun cancelCurrentUtterance()
    val isHeadsetConnected: Boolean
    fun setHeadsetConnectionListener(listener: ((Boolean) -> Unit)?)
    fun playVoiceCue(cue: com.reveila.voice.VoiceCue)
    fun setVoiceLanguage(language: com.reveila.voice.VoiceLanguage)

    /** Records a short spoken sample and adapts KWS + STT to the user's own accent/pronunciation on-device. */
    fun trainWakeWordPronunciation(
        targetLabel: String,
        onProgress: (String) -> Unit,
        onDone: (com.reveila.voice.WakeAdaptationOutcome) -> Unit
    )
    /** Clears all learned personal wake-word pronunciations and reverts to built-in defaults. */
    fun resetPersonalWakeWords()
    /** Loads any persisted personal wake-word pronunciations into [com.reveila.voice.PersonalWakeWordAdapter]. */
    fun warmUpPersonalWakeWords()
}
