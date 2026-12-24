package com.reveila.voice

/**
 * Voice-chat control commands recognised from keyword-spotter labels (e.g. `Aegis_Listen`,
 * `Aegin_Stop`, `Reveila_Resume`) or from a pure STT transcript (e.g. "Reveila resume").
 *
 * These three commands are the ONLY wake words for hands-free voice chat:
 *  - [LISTEN]  stops Aegis reading aloud (if it is reading) and activates listening; it is also the
 *              activation command when the assistant is idle.
 *  - [STOP]    pauses the voice chat (NOT ending the session) so it can be resumed later.
 *  - [RESUME]  resumes a previously paused voice chat; does nothing when nothing is paused.
 *
 * Each command may be prefixed by any brand name: "Reveila", "Aegin", or "Aegis".
 */
enum class VoiceCommand {
    LISTEN,
    STOP,
    RESUME
}

private val VOICE_COMMAND_BRANDS = setOf("aegis", "aegin", "reveila")
private val VOICE_COMMAND_GREETINGS = setOf("hey", "hi", "ok", "okay", "yo", "hello")
private val VOICE_COMMAND_WORDS = mapOf(
    "listen" to VoiceCommand.LISTEN,
    "stop" to VoiceCommand.STOP,
    "resume" to VoiceCommand.RESUME
)

/**
 * Maps a keyword-spotter label (`Aegis_Listen`, `Aegin_Stop`, `Reveila_Resume`, …) to its [VoiceCommand].
 * Returns null for bare/legacy labels such as `Aegis`, `Hey_Aegis` or `Reveila`, which are no longer wake words.
 */
fun voiceCommandFromKeyword(keyword: String): VoiceCommand? {
    val norm = keyword.trim().lowercase().replace('-', '_')
    if (norm.isEmpty()) return null
    val parts = norm.split('_').filter { it.isNotEmpty() }
    if (parts.size < 2) return null
    if (parts.first() !in VOICE_COMMAND_BRANDS) return null
    return VOICE_COMMAND_WORDS[parts.last()]
}

/**
 * Maps a *pure* spoken command transcript ("Aegis stop", "hey Reveila listen", "Aegin resume") to its
 * [VoiceCommand]. Returns null when the utterance contains anything else (e.g. "Aegin listen, what's the
 * weather" keeps its request and is handled as a prompt) or has no recognised brand prefix.
 */
fun voiceCommandFromTranscript(transcript: String): VoiceCommand? {
    val words = transcript.trim().lowercase()
        .replace(Regex("[^a-z0-9\\u4e00-\\u9fff\\s]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .split(' ')
        .filter { it.isNotEmpty() }
    if (words.size < 2) return null
    var idx = 0
    while (idx < words.size && words[idx] in VOICE_COMMAND_GREETINGS) idx++
    if (idx >= words.size) return null
    if (words[idx] !in VOICE_COMMAND_BRANDS) return null
    idx++
    if (idx != words.size - 1) return null
    return VOICE_COMMAND_WORDS[words[idx]]
}
