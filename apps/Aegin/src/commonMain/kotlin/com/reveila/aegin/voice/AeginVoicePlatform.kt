package com.reveila.aegin.voice

import com.reveila.voice.VoicePlatform

/**
 * Adapts Aegin's per-target [PlatformVoiceController] (expect/actual) to the app-independent
 * [VoicePlatform] interface consumed by the shared hands-free conversation controller in reveila/ext.
 */
object AeginVoicePlatform : VoicePlatform {
    override val isVoiceInputSupported: Boolean get() = PlatformVoiceController.isVoiceInputSupported
    override val isTtsSupported: Boolean get() = PlatformVoiceController.isTtsSupported
    override val isWhisperLocalAvailable: Boolean get() = PlatformVoiceController.isWhisperLocalAvailable
    override val isOsSpeechRecognizerAvailable: Boolean get() = PlatformVoiceController.isOsSpeechRecognizerAvailable
    override val isVoiceBargeInSupported: Boolean get() = PlatformVoiceController.isVoiceBargeInSupported
    override val isWakeWordKwsAvailable: Boolean get() = PlatformVoiceController.isWakeWordKwsAvailable

    override fun startListening(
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
    ) = PlatformVoiceController.startListening(
        mode, autoStopOnSilence, preferWakeWordCandidate, onPartial, onFinal,
        onAudioRecorded, onNoSpeechTimeout, onError, onRmsLevel, onStatusUpdate
    )

    override fun stopListening() = PlatformVoiceController.stopListening()
    override fun cancelListening() = PlatformVoiceController.cancelListening()
    override fun speak(text: String, onDone: () -> Unit) = PlatformVoiceController.speak(text, onDone)
    override fun speakQueued(text: String, onAllDone: () -> Unit) = PlatformVoiceController.speakQueued(text, onAllDone)
    override fun stopSpeaking() = PlatformVoiceController.stopSpeaking()
    override fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit) =
        PlatformVoiceController.setHandsFreeActive(active, onAudioFocusLost)

    override fun setPlaybackAudioFocusActive(active: Boolean, onAudioFocusLost: () -> Unit) =
        PlatformVoiceController.setPlaybackAudioFocusActive(active, onAudioFocusLost)

    override fun startBargeInMonitor(
        requireWakeWord: Boolean,
        onBargeInDetected: () -> Unit,
        onWakeWordDetected: (String) -> Unit,
        onRmsLevel: (Float) -> Unit
    ) = PlatformVoiceController.startBargeInMonitor(requireWakeWord, onBargeInDetected, onWakeWordDetected, onRmsLevel)

    override fun stopBargeInMonitor() = PlatformVoiceController.stopBargeInMonitor()

    override fun isContinuousListeningSupported(mode: com.reveila.voice.ContinuousListenMode): Boolean =
        PlatformVoiceController.isContinuousListeningSupported(mode)

    override fun startContinuousListening(
        mode: com.reveila.voice.ContinuousListenMode,
        listener: com.reveila.voice.ContinuousListeningListener
    ) = PlatformVoiceController.startContinuousListening(mode, listener)

    override fun stopContinuousListening() = PlatformVoiceController.stopContinuousListening()

    override val isWakeWordInterruptSupported: Boolean get() = PlatformVoiceController.isWakeWordInterruptSupported
    override val isNeuralVadSupported: Boolean get() = PlatformVoiceController.isNeuralVadSupported

    override fun prepareNeuralVad(onStatus: (String) -> Unit, onDone: (Boolean, String?) -> Unit) =
        PlatformVoiceController.prepareNeuralVad(onStatus, onDone)

    override fun setNeuralVadEnabled(enabled: Boolean) = PlatformVoiceController.setNeuralVadEnabled(enabled)

    override fun finishCurrentUtterance() = PlatformVoiceController.finishCurrentUtterance()
    override fun cancelCurrentUtterance() = PlatformVoiceController.cancelCurrentUtterance()
    override val isHeadsetConnected: Boolean get() = PlatformVoiceController.isHeadsetConnected
    override fun setHeadsetConnectionListener(listener: ((Boolean) -> Unit)?) =
        PlatformVoiceController.setHeadsetConnectionListener(listener)

    override fun playVoiceCue(cue: com.reveila.voice.VoiceCue) = PlatformVoiceController.playVoiceCue(cue)
    override fun setVoiceLanguage(language: com.reveila.voice.VoiceLanguage) = PlatformVoiceController.setVoiceLanguage(language)
    override fun logVoiceDiag(message: String) = PlatformVoiceController.logVoiceDiag(message)
    override fun recoverListeningAudio() = PlatformVoiceController.recoverListeningAudio()
}