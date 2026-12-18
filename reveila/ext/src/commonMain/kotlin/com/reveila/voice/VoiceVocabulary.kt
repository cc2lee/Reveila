package com.reveila.voice

/**
 * Proper nouns the speech decoders should spell correctly on the first try. Passed to the on-device Whisper
 * decoder as its initial prompt and to the OS recognizer as biasing strings.
 */
object VoiceVocabulary {
    /** Terms in priority order; "Aegin" is the assistant's name and wake word. */
    val biasingTerms: List<String> = listOf("Aegin", "Hey Aegin", "Reveila", "Aegi")

    /** Whisper `initial_prompt`: text that reads like a transcript containing the terms (a bare list works poorly). */
    const val WHISPER_INITIAL_PROMPT: String = "Hey Aegin, this is Reveila. Aegin, Reveila, Aegin."
}
