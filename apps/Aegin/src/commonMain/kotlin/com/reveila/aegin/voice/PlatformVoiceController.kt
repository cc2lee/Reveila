package com.reveila.aegin.voice

enum class VoiceCaptureMode {
    /** Native on-device whisper.cpp 16kHz PCM capture & local punctuated transcription (default sovereign engine). */
    WHISPER_LOCAL_PCM,
    /** Native OS SpeechRecognizer with API 33+ auto-punctuation & live partial streaming. */
    OS_SPEECH_RECOGNIZER,
    /** Records 16kHz M4A audio for transcription via MultimodalOrchestrator (Cloud Whisper/Gemini). */
    AUDIO_RECORD_WAV
}

/**
 * Multiplatform voice input (whisper.cpp / STT / audio recording) and voice output (TTS) controller for Aegin chat.
 */
expect object PlatformVoiceController {
    val isVoiceInputSupported: Boolean
    val isTtsSupported: Boolean
    val isWhisperLocalAvailable: Boolean

    fun startListening(
        mode: VoiceCaptureMode = VoiceCaptureMode.WHISPER_LOCAL_PCM,
        onPartial: (String) -> Unit = {},
        onFinal: (String) -> Unit = {},
        onAudioRecorded: (wavFilePath: String) -> Unit = {},
        onError: (String) -> Unit = {},
        onRmsLevel: (Float) -> Unit = {},
        onStatusUpdate: (String) -> Unit = {}
    )

    fun stopListening()
    fun cancelListening()

    fun speak(text: String, onDone: () -> Unit = {})
    fun stopSpeaking()
}
