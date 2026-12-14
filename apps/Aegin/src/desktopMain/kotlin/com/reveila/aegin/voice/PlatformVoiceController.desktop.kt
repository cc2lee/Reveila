package com.reveila.aegin.voice

actual object PlatformVoiceController {
    actual val isVoiceInputSupported: Boolean = false
    actual val isTtsSupported: Boolean = false
    actual val isWhisperLocalAvailable: Boolean = false

    actual fun startListening(
        mode: VoiceCaptureMode,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onAudioRecorded: (wavFilePath: String) -> Unit,
        onError: (String) -> Unit,
        onRmsLevel: (Float) -> Unit,
        onStatusUpdate: (String) -> Unit
    ) {
        onError("Voice input is not yet enabled on Desktop.")
    }

    actual fun stopListening() {}
    actual fun cancelListening() {}
    actual fun speak(text: String, onDone: () -> Unit) { onDone() }
    actual fun stopSpeaking() {}
}
