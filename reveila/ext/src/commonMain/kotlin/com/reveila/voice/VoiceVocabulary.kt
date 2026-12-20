package com.reveila.voice

/**
 * Proper nouns the speech decoders should spell correctly on the first try. Passed to the on-device Whisper
 * decoder as its initial prompt and to the OS recognizer as biasing strings.
 */
object VoiceVocabulary {
    /** Terms in priority order; "Reveila", "Aegin", and "Aegi" are the assistant's names and wake words. */
    val biasingTerms: List<String> = listOf("Reveila", "Hey Reveila", "Aegin", "Hey Aegin", "Aegi")

    /** Whisper `initial_prompt`: text that reads like a transcript containing the terms (a bare list works poorly). */
    const val WHISPER_INITIAL_PROMPT: String = "Hey Reveila, hey Aegin, this is Reveila. Reveila, Aegin, Aegi."
}
