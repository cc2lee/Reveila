package com.reveila.voice

/**
 * How a continuous listening session should treat incoming speech.
 */
enum class ContinuousListenMode {
    /** Idle until the on-device keyword spotter hears the wake word; side conversations never reach STT. */
    WAKE_WORD,

    /**
     * The wake word was just heard (e.g. during barge-in or right before a "Yes?" prompt): capture the next
     * utterance without requiring the wake word again. Falls back to [WAKE_WORD] standby if nobody speaks
     * within the follow-up window.
     */
    WAKE_CONFIRMED,

    /** Every utterance is captured and transcribed (Wake Word mode off). */
    OPEN_MIC
}

/**
 * Callbacks from a platform's continuous listening engine. All callbacks must arrive on the controller's
 * (UI/main) thread.
 */
interface ContinuousListeningListener {
    /** The keyword spotter heard the wake word (e.g. "Aegin", "Hey_Aegin"). */
    fun onWakeWordDetected(keyword: String) {}

    /** Voice activity started an utterance capture (pre-roll included). */
    fun onSpeechStarted() {}

    fun onPartialTranscript(text: String) {}

    /** Speech ended and transcription has started (mic is busy processing this utterance). */
    fun onTranscribing() {}

    /**
     * Trailing-silence progress in 0..1 while actively capturing speech (0 while talking, climbs toward 1
     * during the post-speech pause before the utterance locks in and transcribes).
     */
    fun onSilenceProgress(fraction: Float) {}

    /** User began speaking while the engine is still transcribing the previous utterance. */
    fun onSpeechWhileBusy() {}

    /**
     * A complete utterance was transcribed. [wakeWordConfirmed] is true when the keyword spotter already
     * confirmed the wake word for this utterance, so the transcript need not start with it.
     */
    fun onUtterance(transcript: String, wakeWordConfirmed: Boolean)

    /** Speech was captured but produced no usable transcript (noise, too short, recognizer no-match). */
    fun onUtteranceDiscarded() {}

    /** In [ContinuousListenMode.WAKE_CONFIRMED], nobody spoke within the follow-up window; now in wake standby. */
    fun onFollowUpWindowExpired() {}

    /** In [ContinuousListenMode.OPEN_MIC], no speech for a while (lets the controller apply its silence policy). */
    fun onIdleTimeout() {}

    fun onRmsLevel(level: Float) {}

    /**
     * An error occurred. When [recoverable] is false the engine has stopped and the controller should fall back
     * to classic per-utterance listening for the rest of the session.
     */
    fun onError(message: String, recoverable: Boolean)
}

/**
 * Stream-level energy endpointer for continuous capture: keeps an adaptive noise floor across the whole
 * session (so it is already calibrated when an utterance starts), detects speech onset after a short
 * sustained run of voiced frames, and ends the utterance after conversational trailing silence.
 */
class UtteranceEndpointer(
    private val onsetMs: Long = 160L,
    private val endSilenceMs: Long = 1800L,
    private val neuralEndSilenceMs: Long = 1600L,
    private val maxUtteranceMs: Long = 30_000L,
    private val minSpeechMs: Long = 250L,
    private val minOnsetThreshold: Float = 0.03f,
    private val onsetMultiplier: Float = 2.2f,
    private val onsetMargin: Float = 0.012f,
    private val releaseMultiplier: Float = 1.5f,
    private val releaseMargin: Float = 0.006f,
    /**
     * Optional noise gate for neural onsets (0 = off, the pure neural decision). When enabled, a Silero "speech"
     * frame may only *start* an utterance while its RMS is at least
     * `max(neuralOnsetMinRms, [noiseFloor] * neuralOnsetNoiseMultiplier)`. Suppresses non-stationary noise bursts
     * (wind/vent gusts, road thumps) that a neural VAD occasionally scores as speech; mid-utterance frames are
     * never gated, so quiet syllables still extend a running utterance.
     */
    private val neuralOnsetNoiseMultiplier: Float = 0f,
    private val neuralOnsetMinRms: Float = 0f,
    /**
     * How fast the tracked floor may *rise* while the neural gate is active. Deliberately slow (min-statistics
     * style leak) so a temporary gust cannot inflate the floor and then block the user's speech — an
     * under-estimated floor only risks a recoverable false onset, an over-estimated one sticks on "Listening…".
     */
    private val neuralFloorRiseAlpha: Float = 0.01f
) {
    enum class Event { NONE, SPEECH_START, SPEECH_END, TOO_SHORT, MAX_LENGTH }

    var noiseFloor: Float = 0.01f
        private set
    private var floorInitialized = false
    var inUtterance: Boolean = false
        private set
    private var candidateMs = 0L
    private var speechMs = 0L
    private var silenceMs = 0L
    private var utteranceMs = 0L
    private var activeEndSilenceMs: Long = endSilenceMs

    /** Fraction (0..1) of trailing silence accumulated toward end-of-utterance while [inUtterance] is true. */
    val silenceProgress: Float
        get() = if (!inUtterance || silenceMs <= 0L || activeEndSilenceMs <= 0L) 0f
        else (silenceMs.toFloat() / activeEndSilenceMs.toFloat()).coerceIn(0f, 1f)

    /**
     * Effective RMS a neural onset frame must clear right now, or 0 when the neural noise gate is disabled.
     * Exposed so a platform engine can log/diagnose exactly why an onset was accepted or refused.
     */
    val neuralOnsetGateRms: Float
        get() = if (neuralOnsetNoiseMultiplier <= 0f) 0f
        else maxOf(neuralOnsetMinRms, noiseFloor * neuralOnsetNoiseMultiplier)

    /** Ends any utterance in progress but keeps the calibrated noise floor. */
    fun resetUtterance() {
        inUtterance = false
        candidateMs = 0L
        speechMs = 0L
        silenceMs = 0L
        utteranceMs = 0L
    }

    /** Starts an utterance immediately (e.g. the wake word was just spoken and speech may be ongoing). */
    fun forceStart() {
        inUtterance = true
        candidateMs = 0L
        speechMs = minSpeechMs
        silenceMs = 0L
        utteranceMs = 0L
    }

    fun feed(rms: Float, frameMs: Long): Event {
        if (frameMs <= 0L) return Event.NONE
        activeEndSilenceMs = endSilenceMs
        val level = rms.coerceIn(0f, 1f)
        if (!floorInitialized) {
            noiseFloor = level.coerceIn(0.004f, 0.2f)
            floorInitialized = true
            return Event.NONE
        }
        val onsetThreshold = maxOf(minOnsetThreshold, noiseFloor * onsetMultiplier + onsetMargin)
        val releaseThreshold = maxOf(minOnsetThreshold * 0.7f, noiseFloor * releaseMultiplier + releaseMargin)
        val voiced = if (inUtterance) level >= releaseThreshold else level >= onsetThreshold
        return step(voiced, level, frameMs)
    }

    /**
     * Same segmentation driven by a neural voice-activity decision (e.g. Silero VAD) instead of energy.
     * [rms] is still used to keep the energy noise floor calibrated for seamless fallback.
     *
     * When [neuralOnsetNoiseMultiplier] is enabled the frame must additionally clear
     * `max(neuralOnsetMinRms, [noiseFloor] * neuralOnsetNoiseMultiplier)` to *start* an utterance, so
     * non-stationary cabin noise (vent/road gusts) cannot false-start one. Once [inUtterance] the raw neural
     * decision drives the endpointer, so quiet syllables still extend the utterance.
     */
    fun feedVoicing(isSpeech: Boolean, rms: Float, frameMs: Long): Event {
        if (frameMs <= 0L) return Event.NONE
        activeEndSilenceMs = neuralEndSilenceMs
        val level = rms.coerceIn(0f, 1f)
        if (!floorInitialized) {
            noiseFloor = level.coerceIn(0.004f, 0.2f)
            floorInitialized = true
        }
        val voiced = if (inUtterance) isSpeech
        else isSpeech && neuralOnsetGateRms.let { gate -> gate <= 0f || level >= gate }
        val riseAlpha = if (neuralOnsetNoiseMultiplier > 0f) neuralFloorRiseAlpha else 0.04f
        return step(voiced, level, frameMs, riseAlpha)
    }

    private fun step(voiced: Boolean, level: Float, frameMs: Long, floorRiseAlpha: Float = 0.04f): Event {
        if (!inUtterance) {
            if (voiced) {
                candidateMs += frameMs
                if (candidateMs >= onsetMs) {
                    inUtterance = true
                    speechMs = candidateMs
                    silenceMs = 0L
                    utteranceMs = candidateMs
                    candidateMs = 0L
                    return Event.SPEECH_START
                }
            } else {
                candidateMs = 0L
                adaptFloor(level, floorRiseAlpha)
            }
            return Event.NONE
        }

        utteranceMs += frameMs
        if (voiced) {
            speechMs += frameMs
            silenceMs = 0L
        } else {
            silenceMs += frameMs
        }
        if (utteranceMs >= maxUtteranceMs) {
            resetUtterance()
            return Event.MAX_LENGTH
        }
        if (silenceMs >= activeEndSilenceMs) {
            val enough = speechMs >= minSpeechMs
            resetUtterance()
            return if (enough) Event.SPEECH_END else Event.TOO_SHORT
        }
        return Event.NONE
    }

    private fun adaptFloor(level: Float, riseAlpha: Float = 0.04f) {
        val alpha = if (level < noiseFloor) 0.2f else riseAlpha
        noiseFloor = ((1f - alpha) * noiseFloor + alpha * level).coerceIn(0.004f, 0.2f)
    }
}

private val WAKE_GREETINGS = setOf("hey", "hi", "ok", "okay", "hello", "yo", "listen")
private val POST_WAKE_COMMAND_WORDS = setOf("listen", "stop", "resume")

/** How the OS recognizer tends to render the command word when it hears the wake command itself. */
private val WAKE_COMMAND_WORD_VARIANTS = setOf(
    "listen", "listening", "listens", "listener", "listened", "lisa", "lisen", "lisin", "listenin",
    "stop", "stops", "stopped",
    "resume", "resumes", "resumed", "resuming"
)

private fun stripLeadingWakeCommand(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    val parts = trimmed.split(Regex("\\s+"))
    val first = parts.first().lowercase().trim(',', '.', '!', '?', ':', ';', '-')
    if (first !in POST_WAKE_COMMAND_WORDS) return trimmed
    if (parts.size == 1) return ""
    return parts.drop(1).joinToString(" ").trimStart(',', '.', '!', '?', ':', ';', '-', ' ')
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

private val COMMON_UTTERANCE_STARTERS = setOf(
    "what", "whats", "what's", "how", "who", "whos", "when", "where", "why", "which", "can", "could", "would",
    "will", "should", "tell", "please", "is", "are", "was", "were", "do", "does", "did", "set", "play", "turn",
    "call", "text", "send", "open", "show", "find", "give", "make", "remind", "i", "im", "i'm", "my", "the", "a",
    "an", "and", "so", "ok", "okay", "yes", "no", "stop", "start", "read", "search", "navigate", "take", "add",
    "let", "lets", "let's", "hey", "hi", "hello", "thanks", "thank", "explain", "write", "translate", "check"
)

private val WAKE_CONFIRMED_TWO_WORD_PREFIXES = setOf(
    "e.g. and", "each and", "egy and", "h and", "the aegean", "the gent", "the june", "the two",
    "haji and", "bj and", "dj and", "teenage and",
    "rebel at", "prevail at", "bridle at", "they revel", "a rebel",
    "aeg is", "each s", "the gist", "t g's", "ge just",
    "the ages", "the agent", "the agents", "the edges", "a atheist", "an atheist"
)

/**
 * Resolves the user's request from a transcript whose wake word was already confirmed by the keyword spotter
 * (the pre-roll audio usually contains the wake word, which STT may render as "bacon", "vegan", "AEG and", ...).
 * Returns "" when the utterance was only the wake word.
 */
fun resolveWakeConfirmedPrompt(transcript: String): String {
    val cleaned = transcript.trim()
    if (cleaned.isEmpty()) return ""
    val words = cleaned.split(Regex("\\s+"))
    if (words.size >= 2) {
        val firstTwo = "${words[0].lowercase().trim(',', '!', '?', ':', ';', '-')} ${words[1].lowercase().trim(',', '.', '!', '?', ':', ';', '-')}"
        if (firstTwo in WAKE_CONFIRMED_TWO_WORD_PREFIXES) {
            if (words.size == 2) return ""
            return words.drop(2).joinToString(" ").trimStart(',', '.', ':', ';', '-', ' ')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }
    when (val m = matchHandsFreeWakeWord(cleaned)) {
        is WakeWordMatch.MatchedWithPrompt -> {
            val prompt = stripLeadingWakeCommand(m.strippedPrompt).trim()
            val parts = prompt.split(Regex("\\s+"))
            val head = parts.first().lowercase().trim(',', '.', '!', '?', ':', ';', '-')
            if (head in WAKE_COMMAND_WORD_VARIANTS) {
                // "<Brand> Listen" heard as "<brand> Lisa" / "<brand> listen": the wake command itself, not a
                // request. Drop it (and keep anything genuinely said after it).
                val rest = parts.drop(1).joinToString(" ").trimStart(',', '.', '!', '?', ':', ';', '-', ' ')
                return if (rest.isBlank()) "" else rest.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            return prompt
        }
        WakeWordMatch.WakeWordOnly -> return ""
        WakeWordMatch.NoMatch -> {}
    }
    // CJK scripts (e.g. Mandarin Chinese) do not separate words with spaces, so never apply
    // English single-word or Latin-prefix misheard-wake-word heuristics that would discard valid
    // Chinese sentences (e.g. "你听得懂中文吗" has words.size == 1 when split on whitespace).
    if (containsCjk(cleaned)) {
        return cleaned
    }
    val firstWord = words.first().lowercase().trim(',', '.', '!', '?', ':', ';', '-')
    if (firstWord in POST_WAKE_COMMAND_WORDS) {
        // Post-barge-in audio began right after "Aegis" and captured only "listen ..." or "stop ...".
        return stripLeadingWakeCommand(cleaned)
    }
    if (firstWord in WAKE_GREETINGS && words.size >= 2) {
        // "Hey <misheard wake word> ..." (e.g. "hey 80", "hi Hagen what's the weather"): drop the greeting and
        // resolve the rest the same way, so the misheard wake word is never sent as the request.
        return resolveWakeConfirmedPrompt(words.drop(1).joinToString(" ").trimStart(',', '.', ' '))
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
    if (firstWord in AEGIN_CONTEXTUAL_ALIASES && words.size >= 2) {
        // The keyword spotter already confirmed the wake word, so a leading "agent"/"asian"/... is just how the
        // recognizer spelled "Aegin" (the greeting before it was dropped above or fell outside the audio).
        return stripLeadingWakeCommand(words.drop(1).joinToString(" ").trimStart(',', '.', ':', ';', '-', ' '))
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
    if (words.size == 1) {
        // A lone unknown word right after the wake word is almost always the mis-transcribed wake word itself.
        return ""
    }
    val first = words.first().lowercase().trim(',', '.', '!', '?', ':', ';', '-')
    if (words.size == 2 && first !in COMMON_UTTERANCE_STARTERS &&
        words[1].lowercase().trim(',', '.', '!', '?', ':', ';', '-') in WAKE_COMMAND_WORD_VARIANTS
    ) {
        // "ravela Lisa", "Kayla Lisa", "agent stop": the wake command itself (mangled brand + Listen/Stop/Resume)
        // picked up by the recognizer — not a request, so never submit it as the prompt.
        return ""
    }
    val looksLikeMisheardWakeWord = words.size >= 3 &&
        first.length in 3..8 &&
        first.all { it.isLetter() } &&
        first !in COMMON_UTTERANCE_STARTERS
    if (!looksLikeMisheardWakeWord) return cleaned
    val rest = words.drop(1).joinToString(" ").trimStart(',', '.', ':', ';', '-', ' ')
    // Recurse so stacked mishearings ("ravela Lisa what's the weather") lose every leading remnant.
    return resolveWakeConfirmedPrompt(rest).replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}
