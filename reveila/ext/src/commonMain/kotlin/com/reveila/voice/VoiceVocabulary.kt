package com.reveila.voice

/**
 * Proper nouns the speech decoders should spell correctly on the first try. Passed to the on-device Whisper
 * decoder as its initial prompt and to the OS recognizer as biasing strings.
 */
object VoiceVocabulary {
    /** Terms in priority order; "Aegis" (AI avatar), "Reveila" (platform), and "Aegin" (app) are wake words. */
    val biasingTerms: List<String> = listOf(
        "Hey Aegis", "Aegis listen", "Aegis stop", "Aegis",
        "Reveila", "Hey Reveila", "Aegin", "Hey Aegin"
    )

    /** Whisper `initial_prompt`: text that reads like a transcript containing the terms (a bare list works poorly). */
    const val WHISPER_INITIAL_PROMPT: String =
        "Hey Aegis, Aegis listen, Aegis stop, hey Reveila, hey Aegin, this is Aegis in Aegin powered by Reveila."
}
