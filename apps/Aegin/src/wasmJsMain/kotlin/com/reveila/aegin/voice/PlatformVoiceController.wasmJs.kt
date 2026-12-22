package com.reveila.aegin.voice

actual object PlatformVoiceController {
    actual val isVoiceInputSupported: Boolean = false
    actual val isTtsSupported: Boolean = false
    actual val isWhisperLocalAvailable: Boolean = false
    actual val isOsSpeechRecognizerAvailable: Boolean = false
    actual val isVoiceBargeInSupported: Boolean = false
    actual val isWakeWordKwsAvailable: Boolean = false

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
        onError("Voice input is not yet enabled on Web.")
    }

    actual fun stopListening() {}
    actual fun cancelListening() {}
    actual fun speak(text: String, onDone: () -> Unit) { onDone() }
    actual fun speakQueued(text: String, onAllDone: () -> Unit) { onAllDone() }
    actual fun stopSpeaking() {}
    actual fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit) {}
    actual fun setPlaybackAudioFocusActive(active: Boolean, onAudioFocusLost: () -> Unit) {}
    actual fun startBargeInMonitor(
        requireWakeWord: Boolean,
        onBargeInDetected: () -> Unit,
        onWakeWordDetected: (String) -> Unit,
        onRmsLevel: (Float) -> Unit
    ) {}
    actual fun stopBargeInMonitor() {}

    actual fun isContinuousListeningSupported(mode: com.reveila.voice.ContinuousListenMode): Boolean = false
    actual fun startContinuousListening(mode: com.reveila.voice.ContinuousListenMode, listener: com.reveila.voice.ContinuousListeningListener) {}
    actual fun stopContinuousListening() {}
    actual val isWakeWordInterruptSupported: Boolean = false
    actual val isNeuralVadSupported: Boolean = false
    actual fun prepareNeuralVad(onStatus: (String) -> Unit, onDone: (Boolean, String?) -> Unit) {
        onDone(false, "Neural voice detection is not available on this platform yet.")
    }
    actual fun setNeuralVadEnabled(enabled: Boolean) {}
    actual fun finishCurrentUtterance() {}
    actual fun cancelCurrentUtterance() {}
    actual val isHeadsetConnected: Boolean = false
    actual fun setHeadsetConnectionListener(listener: ((Boolean) -> Unit)?) {}
    actual fun playVoiceCue(cue: com.reveila.voice.VoiceCue) {}
    actual fun setVoiceLanguage(language: com.reveila.voice.VoiceLanguage) {}
    actual fun trainWakeWordPronunciation(
        targetLabel: String,
        onProgress: (String) -> Unit,
        onDone: (com.reveila.voice.WakeAdaptationOutcome) -> Unit
    ) {
        onDone(com.reveila.voice.WakeAdaptationOutcome(false, false, "", "", "Voice training is not available on Web yet.", 0))
    }
    actual fun resetPersonalWakeWords() { com.reveila.voice.PersonalWakeWordAdapter.clearAll() }
    actual fun warmUpPersonalWakeWords() {}
}