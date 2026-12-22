package com.reveila.voice

enum class HandsFreePhase {
    INACTIVE,
    LISTENING,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    PAUSED
}

enum class VadDecision {
    CONTINUE,
    END_OF_SPEECH,
    NO_SPEECH_TIMEOUT
}

/**
 * Adaptive, dual-threshold RMS Voice Activity Detector for hands-free PCM capture.
 * Continuously tracks changing ambient noise floors (e.g., car road/engine noise)
 * with no blind startup window and hysteresis onset/release thresholds so it neither
 * locks open on steady road noise nor misses conversational speech.
 */
class RmsSilenceVad(
    private val minSpeechDurationMs: Long = 200L,
    private val silenceEndDurationMs: Long = 1500L,
    private val noSpeechTimeoutMs: Long = 8000L,
    private val minOnsetThreshold: Float = 0.032f,
    private val onsetMultiplier: Float = 1.9f,
    private val onsetMargin: Float = 0.015f,
    private val releaseMultiplier: Float = 1.45f,
    private val releaseMargin: Float = 0.008f
) {
    private var elapsedMs: Long = 0L
    private var initializedFloor: Boolean = false
    private var noiseFloor: Float = 0.01f

    var speechDetected: Boolean = false
        private set
    private var inActiveSpeech: Boolean = false
    private var speechDurationMs: Long = 0L
    private var trailingSilenceMs: Long = 0L

    fun reset() {
        elapsedMs = 0L
        initializedFloor = false
        noiseFloor = 0.01f
        speechDetected = false
        inActiveSpeech = false
        speechDurationMs = 0L
        trailingSilenceMs = 0L
    }

    fun feed(rms: Float, frameDurationMs: Long): VadDecision {
        if (frameDurationMs <= 0L) return VadDecision.CONTINUE
        val level = rms.coerceIn(0f, 1f)
        elapsedMs += frameDurationMs

        if (!initializedFloor) {
            noiseFloor = level.coerceIn(0.004f, 0.25f)
            initializedFloor = true
            return VadDecision.CONTINUE
        }

        val onsetThreshold = maxOf(minOnsetThreshold, noiseFloor * onsetMultiplier + onsetMargin)
        val releaseThreshold = maxOf(minOnsetThreshold * 0.7f, noiseFloor * releaseMultiplier + releaseMargin)

        val isVoiceFrame = if (inActiveSpeech) {
            level >= releaseThreshold
        } else {
            level >= onsetThreshold
        }

        if (isVoiceFrame) {
            inActiveSpeech = true
            speechDetected = true
            speechDurationMs += frameDurationMs
            trailingSilenceMs = 0L
        } else {
            inActiveSpeech = false
            // Continuously adapt noise floor during non-speech frames so changing road noise stays tracked
            val alpha = if (level < noiseFloor) 0.18f else 0.06f
            noiseFloor = ((1f - alpha) * noiseFloor + alpha * level).coerceIn(0.004f, 0.25f)

            if (speechDetected) {
                trailingSilenceMs += frameDurationMs
                if (speechDurationMs >= minSpeechDurationMs && trailingSilenceMs >= silenceEndDurationMs) {
                    return VadDecision.END_OF_SPEECH
                }
            } else if (elapsedMs >= noSpeechTimeoutMs) {
                return VadDecision.NO_SPEECH_TIMEOUT
            }
        }

        return VadDecision.CONTINUE
    }
}

/**
 * Pure-Kotlin sustained-speech detector for full-duplex voice barge-in during TTS playback.
 *
 * On headsets/earbuds ([isHeadsetMode] = true), there is negligible speaker-to-mic echo, so
 * barge-in arms quickly with a responsive low threshold.
 *
 * On loudspeaker ([isHeadsetMode] = false), TTS playback typically takes 250-550ms to start
 * outputting sound after synthesis is requested, and loudspeaker speech is bursty. To prevent
 * calibrating on pre-TTS silence (which would immediately self-interrupt on Aegin's first words),
 * the detector waits until TTS audio output is actually active ([isTtsOutputActive]), tracks the
 * peak residual echo envelope during calibration, and requires sustained user energy above that
 * peak echo floor.
 */
class BargeInDetector(
    private val isHeadsetMode: Boolean = false,
    private val startupGraceMs: Long = if (isHeadsetMode) 200L else 600L,
    private val ttsAudioSettleMs: Long = if (isHeadsetMode) 0L else 160L,
    private val maxPreTtsWaitMs: Long = 1500L,
    private val speechThreshold: Float = if (isHeadsetMode) 0.045f else 0.085f,
    private val echoBaselineMultiplier: Float = if (isHeadsetMode) 1.8f else 1.45f,
    private val echoBaselineMargin: Float = if (isHeadsetMode) 0.018f else 0.025f,
    private val maxAdaptiveThreshold: Float = if (isHeadsetMode) 0.14f else 0.28f,
    private val requiredSustainedSpeechMs: Long = if (isHeadsetMode) 180L else 240L,
    private val allowedBriefDipMs: Long = 140L
) {
    private var totalElapsedMs: Long = 0L
    private var activeTtsElapsedMs: Long = 0L
    private var calibrationElapsedMs: Long = 0L
    private var sawTtsOutput: Boolean = false
    private var echoPeak: Float = 0.01f
    private var sustainedSpeechMs: Long = 0L
    private var briefDipMs: Long = 0L
    var lastEffectiveThreshold: Float = speechThreshold
        private set
    val currentEchoPeak: Float
        get() = echoPeak
    var triggered: Boolean = false
        private set

    fun reset() {
        totalElapsedMs = 0L
        activeTtsElapsedMs = 0L
        calibrationElapsedMs = 0L
        sawTtsOutput = false
        echoPeak = 0.01f
        sustainedSpeechMs = 0L
        briefDipMs = 0L
        lastEffectiveThreshold = speechThreshold
        triggered = false
    }

    /**
     * Feeds a single PCM frame's RMS level and duration.
     * [isTtsOutputActive] indicates whether the TTS engine has started playing audio (`onStart` fired).
     * Returns true once sustained user speech is detected and barge-in should trigger.
     */
    fun feed(rms: Float, frameDurationMs: Long, isTtsOutputActive: Boolean = true): Boolean {
        if (triggered || frameDurationMs <= 0L) return false
        val level = rms.coerceIn(0f, 1f)
        totalElapsedMs += frameDurationMs

        if (isTtsOutputActive) {
            sawTtsOutput = true
            activeTtsElapsedMs += frameDurationMs
        }

        // On loudspeaker, wait for TTS audio to actually begin and settle acoustically before calibrating
        // the echo peak envelope so we never calibrate on pre-TTS silence and self-trigger on word #1.
        if (!isHeadsetMode) {
            if (!sawTtsOutput && totalElapsedMs < maxPreTtsWaitMs) {
                echoPeak = maxOf(echoPeak * 0.95f, level).coerceIn(0.004f, 0.22f)
                return false
            }
            if (sawTtsOutput && activeTtsElapsedMs <= ttsAudioSettleMs) {
                echoPeak = maxOf(echoPeak, level).coerceIn(0.004f, 0.22f)
                return false
            }
        }

        if (calibrationElapsedMs < startupGraceMs) {
            calibrationElapsedMs += frameDurationMs
            // Track peak envelope of residual TTS echo (with gentle decay) rather than raw mean,
            // so inter-word pauses do not under-estimate loudspeaker syllable peaks.
            echoPeak = if (level >= echoPeak) {
                (echoPeak * 0.35f + level * 0.65f).coerceIn(0.004f, 0.22f)
            } else {
                (echoPeak * 0.96f + level * 0.04f).coerceIn(0.004f, 0.22f)
            }
            return false
        }

        val effectiveThreshold = if (!isHeadsetMode && !isTtsOutputActive && sawTtsOutput) {
            // Silent pause between TTS utterances: user can jump in at a responsive threshold
            maxOf(0.06f, (echoPeak * 0.7f + 0.02f)).coerceAtMost(maxAdaptiveThreshold)
        } else {
            maxOf(
                speechThreshold,
                (echoPeak * echoBaselineMultiplier + echoBaselineMargin)
            ).coerceAtMost(maxAdaptiveThreshold)
        }
        lastEffectiveThreshold = effectiveThreshold

        if (level >= effectiveThreshold) {
            sustainedSpeechMs += frameDurationMs
            briefDipMs = 0L
            if (sustainedSpeechMs >= requiredSustainedSpeechMs) {
                triggered = true
                return true
            }
        } else {
            if (sustainedSpeechMs == 0L) {
                // Smoothly track the loudspeaker echo peak when user is not speaking
                val upAlpha = if (isHeadsetMode) 0.08f else 0.18f
                val downAlpha = if (isHeadsetMode) 0.08f else 0.03f
                val alpha = if (level > echoPeak) upAlpha else downAlpha
                echoPeak = ((1f - alpha) * echoPeak + alpha * level).coerceIn(0.004f, 0.22f)
            } else {
                briefDipMs += frameDurationMs
                if (briefDipMs > allowedBriefDipMs) {
                    // Brief spike that did not sustain was likely a loud TTS syllable: nudge echoPeak up slightly
                    if (!isHeadsetMode && isTtsOutputActive) {
                        echoPeak = (echoPeak * 0.85f + effectiveThreshold * 0.15f).coerceIn(0.004f, 0.22f)
                    }
                    sustainedSpeechMs = 0L
                    briefDipMs = 0L
                }
            }
        }
        return false
    }
}

/**
 * Tracks consecutive no-speech timeouts using BOTH elapsed silence duration and count,
 * ignoring rapid spurious OS SpeechRecognizer ERROR_NO_MATCH aborts (< [minValidCycleMs])
 * that commonly happen right after TTS stops or barge-in handoffs.
 */
class HandsFreeSilenceTracker(
    private val openMicMinCycles: Int = 6,
    private val openMicMaxSilenceMs: Long = 45_000L,
    private val wakeWordMinCycles: Int = 30,
    private val wakeWordMaxSilenceMs: Long = 300_000L,
    private val minValidCycleMs: Long = 1_800L
) {
    private var silenceStartedAtMs: Long? = null
    var consecutiveValidTimeouts: Int = 0
        private set

    fun reset() {
        silenceStartedAtMs = null
        consecutiveValidTimeouts = 0
    }

    /**
     * Records a no-speech timeout occurring at [nowMs] for a listening cycle that began at [cycleStartedAtMs].
     * Returns true when hands-free should auto-pause due to genuine sustained silence.
     */
    fun recordTimeout(
        nowMs: Long,
        cycleStartedAtMs: Long,
        isWakeWordIdle: Boolean
    ): Boolean {
        val cycleElapsedMs = (nowMs - cycleStartedAtMs).coerceAtLeast(0L)
        if (silenceStartedAtMs == null) {
            silenceStartedAtMs = cycleStartedAtMs.coerceAtMost(nowMs)
        }
        // Ignore rapid <1.8s spurious ERROR_NO_MATCH bursts right after TTS/barge-in handoffs
        if (cycleElapsedMs >= minValidCycleMs) {
            consecutiveValidTimeouts++
        }
        val totalSilentMs = (nowMs - (silenceStartedAtMs ?: nowMs)).coerceAtLeast(0L)
        val requiredCycles = if (isWakeWordIdle) wakeWordMinCycles else openMicMinCycles
        val requiredSilenceMs = if (isWakeWordIdle) wakeWordMaxSilenceMs else openMicMaxSilenceMs
        return consecutiveValidTimeouts >= requiredCycles && totalSilentMs >= requiredSilenceMs
    }
}

/**
 * Sanitizes markdown / rich assistant text into natural spoken prose for TTS.
 */
object SpeechTextSanitizer {
    private val fencedCodeRegex = Regex("```[\\s\\S]*?```")
    private val markdownLinkRegex = Regex("\\[([^\\]]+)]\\(https?://[^)]+\\)")
    private val urlRegex = Regex("https?://\\S+")
    private val markdownSymbolsRegex = Regex("[*_`#>~]+")
    private val bulletPrefixRegex = Regex("(?m)^\\s*[-•+]\\s+")
    private val multiSpaceRegex = Regex("\\s+")
    /** Model self-assessment such as "Confidence: 0.98." or "**Confidence score:** 95%" is for the UI, not speech. */
    private val confidenceRegex =
        Regex("(?i)\\**\\s*confidence(?:[- ]score)?\\s*\\**\\s*[:=]\\s*\\**\\s*\\d+(?:\\.\\d+)?\\s*%?\\s*\\**\\.?")
    /** TTS-only phonetic spellings so OS synthesizers pronounce brand names accurately (never shown in UI). */
    private val ttsAegisRegex = Regex("\\bAegis\\b", RegexOption.IGNORE_CASE)
    private val ttsReveilaRegex = Regex("\\bReveila\\b", RegexOption.IGNORE_CASE)
    private val ttsAeginRegex = Regex("\\bAegin\\b", RegexOption.IGNORE_CASE)
    private val ttsReveilaLuhRegex = Regex("\\b(?:reh|ruh)[- ]?vay[- ]?luh\\b", RegexOption.IGNORE_CASE)

    fun sanitize(raw: String, language: VoiceLanguage = VoiceLanguage.ENGLISH): String {
        if (raw.isBlank()) return ""
        var text = raw.replace("\r\n", "\n")
        val useMandarin = language == VoiceLanguage.MANDARIN || containsCjk(text)

        // Never read the model's internal confidence score aloud
        text = text.replace(confidenceRegex, " ")

        // Summarize fenced code blocks instead of reading raw syntax
        val codeSummary = if (useMandarin) " 屏幕上已附上代码块。 " else " I've included a code block on screen. "
        text = text.replace(fencedCodeRegex, codeSummary)

        // Summarize markdown tables instead of reading pipe characters
        text = replaceMarkdownTables(text, useMandarin)

        // Convert [label](url) to label, then drop bare URLs
        text = text.replace(markdownLinkRegex, "$1")
        text = text.replace(urlRegex, "")

        // Remove list bullets and markdown formatting symbols
        text = text.replace(bulletPrefixRegex, "")
        text = text.replace(markdownSymbolsRegex, " ")
        text = text.replace("|", " ")

        // Normalize brand-name pronunciation for English TTS engines (skip phonetic mangling inside Mandarin prose)
        if (!useMandarin) {
            text = text.replace(ttsReveilaLuhRegex, "reh-vay-la")
            text = text.replace(ttsReveilaRegex, "Revayla")
            text = text.replace(ttsAegisRegex, "Ayjis")
            text = text.replace(ttsAeginRegex, "Ayjin")
        }

        return text.replace(multiSpaceRegex, " ").trim()
    }

    private fun replaceMarkdownTables(input: String, useMandarin: Boolean = false): String {
        val lines = input.lines()
        val out = StringBuilder()
        var i = 0
        val tableSummary = if (useMandarin) " 屏幕上已附上表格详情。 \n" else " I've included a table with the details on screen. \n"
        while (i < lines.size) {
            val line = lines[i].trim()
            val next = lines.getOrNull(i + 1)?.trim().orEmpty()
            val isTableStart = line.contains('|') &&
                next.contains('|') &&
                next.replace("|", "").replace("-", "").replace(":", "").replace(" ", "").isEmpty() &&
                next.contains("---")
            if (isTableStart) {
                out.append(tableSummary)
                i += 2
                while (i < lines.size && lines[i].trim().contains('|')) {
                    i++
                }
            } else {
                out.append(lines[i]).append('\n')
                i++
            }
        }
        return out.toString()
    }
}

/**
 * Incrementally extracts complete, speakable sentences from streaming assistant text
 * so TTS can start speaking sentence-by-sentence while the LLM is still generating.
 */
class StreamingSentenceChunker(
    private val minChunkChars: Int = 18,
    private val maxClauseChars: Int = 260,
    private val firstClauseMinChars: Int = 38
) {
    private var consumedLength: Int = 0
    private var consumedText: String = ""

    fun reset() {
        consumedLength = 0
        consumedText = ""
    }

    /**
     * The authoritative final reply can differ slightly from the live-streamed text (e.g. formatting or
     * governance redaction). If the new text no longer starts with what was already spoken, continue right
     * after the last spoken passage instead of repeating or slicing mid-word; if it cannot be located,
     * treat the reply as fully spoken (it is still shown on screen).
     */
    private fun realignTo(text: String) {
        if (consumedLength == 0 || text.startsWith(consumedText)) return
        // Anchor on the longest run (8 down to 2 words) of the last spoken words that still appears verbatim.
        val spokenWords = consumedText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        var resumeAt = -1
        for (k in minOf(8, spokenWords.size) downTo 2) {
            val phrase = spokenWords.takeLast(k).joinToString(" ")
            val idx = text.lastIndexOf(phrase)
            if (idx >= 0) {
                resumeAt = idx + phrase.length
                break
            }
        }
        if (resumeAt < 0 && containsCjk(consumedText)) {
            val trimmedConsumed = consumedText.trim()
            for (len in minOf(12, trimmedConsumed.length) downTo 4) {
                val suffix = trimmedConsumed.takeLast(len)
                val idx = text.lastIndexOf(suffix)
                if (idx >= 0) {
                    resumeAt = idx + suffix.length
                    break
                }
            }
        }
        consumedLength = if (resumeAt >= 0) resumeAt else text.length
        consumedText = text.substring(0, consumedLength)
    }

    /**
     * Given the latest full `streamedText`, returns any newly completed sentences ready to queue for TTS.
     * Holds back incomplete code fences or markdown tables until they close.
     */
    fun pollCompletedSentences(streamedText: String): List<String> {
        realignTo(streamedText)
        if (streamedText.length <= consumedLength) return emptyList()

        // If an unclosed fenced code block exists in the unconsumed suffix, wait for it to close.
        val unconsumed = streamedText.substring(consumedLength)
        val fenceCount = Regex("```").findAll(streamedText).count()
        if (fenceCount % 2 == 1) {
            return emptyList()
        }

        // If the unconsumed tail ends inside a markdown table row, wait until a non-table line arrives.
        val lastLine = unconsumed.substringAfterLast('\n').trim()
        if (lastLine.startsWith("|") || lastLine.count { it == '|' } >= 2) {
            return emptyList()
        }

        val ready = mutableListOf<String>()
        var searchStart = consumedLength

        while (searchStart < streamedText.length) {
            val allowClauseSplit = searchStart == 0 && consumedLength == 0 && ready.isEmpty()
            val boundary = findNextBoundary(streamedText, searchStart, allowClauseSplit = allowClauseSplit)
            if (boundary < 0) break

            val rawSlice = streamedText.substring(searchStart, boundary)
            val cleaned = SpeechTextSanitizer.sanitize(rawSlice)
            val meetsMinChunk = cleaned.length >= minChunkChars ||
                (containsCjk(cleaned) && cleaned.length >= 6) ||
                rawSlice.contains("\n\n")
            if (meetsMinChunk) {
                ready.addAll(splitIfTooLong(cleaned))
                searchStart = boundary
            } else {
                // Keep accumulating a tiny fragment (e.g. "1." or "Yes.") with the next sentence
                // unless there is another boundary right after it.
                val nextBoundary = findNextBoundary(streamedText, boundary, allowClauseSplit = false)
                if (nextBoundary < 0) break
                val mergedSlice = streamedText.substring(searchStart, nextBoundary)
                val mergedClean = SpeechTextSanitizer.sanitize(mergedSlice)
                if (mergedClean.isNotBlank()) {
                    ready.addAll(splitIfTooLong(mergedClean))
                }
                searchStart = nextBoundary
            }
        }

        consumedLength = searchStart
        consumedText = streamedText.substring(0, consumedLength)
        return ready.filter { it.isNotBlank() }
    }

    /**
     * Flushes any remaining unspoken text once the assistant turn has finished generating.
     */
    fun flushRemaining(finalText: String): List<String> {
        realignTo(finalText)
        if (finalText.length <= consumedLength) return emptyList()
        val tail = finalText.substring(consumedLength)
        consumedLength = finalText.length
        consumedText = finalText
        val cleaned = SpeechTextSanitizer.sanitize(tail)
        if (cleaned.isBlank()) return emptyList()
        return splitIfTooLong(cleaned)
    }

    private fun findNextBoundary(text: String, start: Int, allowClauseSplit: Boolean = false): Int {
        var i = start
        while (i < text.length) {
            val ch = text[i]
            if (ch == '。' || ch == '！' || ch == '？') {
                // CJK full-width sentence terminators do not require a trailing space
                var end = i + 1
                while (end < text.length && (text[end] == ' ' || text[end] == '\t' || text[end] == '”' || text[end] == '」')) {
                    end++
                }
                return end
            } else if (allowClauseSplit && (ch == '，' || ch == '；' || ch == '：')) {
                if ((i - start) >= 14) {
                    return i + 1
                }
            } else if (ch == '.' || ch == '?' || ch == '!') {
                val next = text.getOrNull(i + 1)
                if (next == ' ' || next == '\n' || next == '\r' || next == '\t') {
                    // Avoid splitting decimal numbers like "3.5"
                    val prev = if (i > start) text[i - 1] else ' '
                    if (ch == '.' && prev.isDigit() && text.getOrNull(i + 1)?.isDigit() == true) {
                        i++
                        continue
                    }
                    return i + 2
                }
            } else if (allowClauseSplit && (ch == ',' || ch == ';' || ch == ':' || ch == '—')) {
                val next = text.getOrNull(i + 1)
                if ((next == ' ' || next == '\n') && (i - start) >= firstClauseMinChars) {
                    return i + 2
                }
            } else if (ch == '\n' && text.getOrNull(i + 1) == '\n') {
                return i + 2
            }
            i++
        }
        return -1
    }

    private fun splitIfTooLong(sentence: String): List<String> {
        val effectiveLimit = if (containsCjk(sentence)) minOf(maxClauseChars, 110) else maxClauseChars
        if (sentence.length <= effectiveLimit) return listOf(sentence)
        val parts = mutableListOf<String>()
        var remaining = sentence
        while (remaining.length > effectiveLimit) {
            val window = remaining.take(effectiveLimit)
            val cut = listOf(
                window.lastIndexOf('。'),
                window.lastIndexOf('！'),
                window.lastIndexOf('？'),
                window.lastIndexOf('，'),
                window.lastIndexOf('；'),
                window.lastIndexOf('：'),
                window.lastIndexOf('、'),
                window.lastIndexOf(", "),
                window.lastIndexOf("; "),
                window.lastIndexOf(": "),
                window.lastIndexOf(' ')
            ).max().let { if (it >= effectiveLimit / 2) it + 1 else effectiveLimit }
            parts.add(remaining.substring(0, cut).trim())
            remaining = remaining.substring(cut).trim()
        }
        if (remaining.isNotBlank()) parts.add(remaining)
        return parts
    }
}

/**
 * Result of checking a spoken transcript for an activation keyword ("Aegis", "Reveila", or "Aegin").
 */
sealed class WakeWordMatch {
    data object NoMatch : WakeWordMatch()
    /** User spoke only the activation keyword (e.g. "Hey Aegis") with no follow-up request yet. */
    data object WakeWordOnly : WakeWordMatch()
    /** User spoke the activation keyword followed immediately by a prompt. */
    data class MatchedWithPrompt(val strippedPrompt: String) : WakeWordMatch()
}

private val wakeWordLeadingRegex = Regex(
    pattern = "^\\s*(?:(?:hey|hi|ok|okay|yo|hello|listen|你好|您好|嗨|嘿|喂)[,，\\s]*)?(?:" +
        // Mandarin phonetic aliases for Aegis / Reveila / Aegin (no ASCII \b needed; may be followed directly by CJK text or punctuation)
        "(?:艾吉斯|小盾|瑞维拉|艾金)(?:[\\s,，.。:：;；!！?？-]|(?=[\\u4E00-\\u9FFF])|$)|" +
        // English & STT phonetic variants
        "(?:" +
        // "Aegis" real-English AI avatar wake word (EE-jis / AY-jis / AY-jees) & STT variants
        "aegis|a\\s+aegis|egis|eejis|ejis|ayjis|ajis|ayjees|egys|eaches|eachus|aeg\\s+is|ag's|agents|" +
        // "Reveila" platform wake word phonetic renderings (reh-VAY-luh, ruh-VAY-luh, ruh-VEE-luh)
        "reveila|revayla|reveela|revela|revila|ravila|rovila|ruvila|ravela|raveela|revella|revilla|revelia|reveala|revealer|revel\\s+a|" +
        "rebel\\s+at|prevail\\s+at|bridle\\s+at|" +
        // "Aegin" app wake word phonetic renderings (AY-jin, AY-gin, EE-jin, EH-jin, AH-gin, AY-ken)
        // Includes empirically observed Android SODA ("vegan", "bacon", "Aiken") and Windows System.Speech
        // ("AEG and", "Agee and", "Age and", "Page in", "Page and", "The gent", "Pagenet", "A E.G.") spellings.
        "aegin|agen|agin|aigen|aegyn|egin|egan|eagan|eagen|again|aiden|aidan|ayden|aydan|aden|eden|eugene|agon|igan|heygan|" +
        "bacon|vegan|began|megan|meagan|keegan|teagan|taken|pagan|pagenet|reagan|hagen|hagan|sagan|fagin|cajun|" +
        "aiken|akin|aken|aikin|ayken|eiken|eyken|haken|aching|" +
        "aygin|ayjen|aejen|aegen|aejin|ajen|aijen|aygen|ajin|ajan|igen|edging|" +
        "aeg\\s+and|agee\\s+and|age\\s+and|egy\\s+and|page\\s+in|page\\s+and|the\\s+gent|" +
        "age\\s+in|a\\s+gin|a\\s+gen|a\\s+jin|a\\s+jen|e\\s+gin|e\\s+gen|edge\\s+in|egg\\s+in|" +
        "hey\\s+gen|hey\\s+jen|hey\\s+gin|" +
        "aeg|a\\.e\\.g\\.?|a\\s+e\\.?\\s*g\\.?|ag|a\\.g\\.|a\\s+g|e\\.g\\." +
        ")(?:\\b|[\\s,，.。:：;；!！?？-]|$)" +
        ")(.*)$",
    option = RegexOption.IGNORE_CASE
)

/**
 * Everyday English words that speech recognizers commonly produce for "Aegin". They are accepted ONLY as a
 * contextual replacement right after a leading call word ("hey", "ok", "okay", "listen"), never on their own,
 * so ordinary sentences that merely start with "agent …" or "Asian …" never activate Aegin.
 */
val AEGIN_CONTEXTUAL_ALIASES: Set<String> = setOf("aging", "agent", "aegean", "asian", "ages", "edges", "atheist", "easiest", "egypt")

private val wakeWordContextualRegex = Regex(
    pattern = "^\\s*(?:hey|hi|ok|okay|listen)[,，\\s]+(?:aging|agent|aegean|asian|ages|edges|atheist|easiest|egypt)(?:\\b|[\\s,，.。:：;；!！?？-]|$)(.*)$",
    option = RegexOption.IGNORE_CASE
)

/**
 * Checks whether [transcript] begins with an Aegin activation keyword ("Aegin", "Aegi",
 * optional greeting like "Hey Aegin", plus close STT phonetic variants across natural
 * English pronunciations). Strips the keyword and leading punctuation when matched.
 */
fun matchHandsFreeWakeWord(transcript: String): WakeWordMatch {
    val trimmed = transcript.trim().trimStart('"', '\'', '(', '[')
    if (trimmed.isEmpty()) return WakeWordMatch.NoMatch
    val match = wakeWordLeadingRegex.find(trimmed) ?: wakeWordContextualRegex.find(trimmed)
    if (match != null) {
        val remainder = match.groupValues.getOrElse(1) { "" }
            .trimStart(' ', '\t', ',', '，', '.', '。', ':', '：', ';', '；', '!', '！', '?', '？', '-', '—')
            .trim()
        if (remainder.isEmpty()) return WakeWordMatch.WakeWordOnly
        val polished = remainder.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        return WakeWordMatch.MatchedWithPrompt(polished)
    }
    // Check user-learned personal wake-word aliases (from on-device accent training / passive adaptation)
    val learned = PersonalWakeWordAdapter.learnedSttAliases()
    if (learned.isNotEmpty()) {
        val words = trimmed.split(Regex("\\s+"))
        val w0 = words.first().lowercase().trim(',', '.', '!', '?', ':', ';', '-')
        if (words.size >= 2) {
            val w1 = words[1].lowercase().trim(',', '.', '!', '?', ':', ';', '-')
            val firstTwo = "$w0 $w1"
            if (firstTwo in learned || (w0 in setOf("hey", "hi", "ok", "okay", "yo", "hello", "listen") && w1 in learned)) {
                val rest = words.drop(2).joinToString(" ").trimStart(' ', '\t', ',', '.', ':', ';', '!', '?', '-', '—').trim()
                return if (rest.isEmpty()) WakeWordMatch.WakeWordOnly
                else WakeWordMatch.MatchedWithPrompt(rest.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() })
            }
        }
        if (w0 in learned) {
            val rest = words.drop(1).joinToString(" ").trimStart(' ', '\t', ',', '.', ':', ';', '!', '?', '-', '—').trim()
            return if (rest.isEmpty()) WakeWordMatch.WakeWordOnly
            else WakeWordMatch.MatchedWithPrompt(rest.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() })
        }
    }
    return WakeWordMatch.NoMatch
}

/**
 * Selects the best transcript from an OS SpeechRecognizer N-best list when Wake Word mode is active.
 * Prefers the first hypothesis matching [WakeWordMatch.MatchedWithPrompt], then [WakeWordMatch.WakeWordOnly],
 * and falls back to the top-1 hypothesis if none match.
 */
fun selectBestWakeWordCandidate(candidates: List<String>): String {
    val cleaned = candidates.mapNotNull { it.trim().takeIf { s -> s.isNotEmpty() } }
    if (cleaned.isEmpty()) return ""
    var wakeOnlyCandidate: String? = null
    for (candidate in cleaned) {
        when (matchHandsFreeWakeWord(candidate)) {
            is WakeWordMatch.MatchedWithPrompt -> return candidate
            WakeWordMatch.WakeWordOnly -> if (wakeOnlyCandidate == null) wakeOnlyCandidate = candidate
            WakeWordMatch.NoMatch -> {}
        }
    }
    return wakeOnlyCandidate ?: cleaned.first()
}

/**
 * Strips non-speech Whisper/STT sound-effect hallucinations such as `[Music]`, `[SOUND]`,
 * `[BLANK_AUDIO]`, `(wind blowing)`, and musical-note markers `♪ ... ♪` that frequently
 * occur on steady HVAC / fan / road background noise.
 */
fun stripNonSpeechTranscriptArtifacts(raw: String): String {
    var text = raw
        .replace(Regex("\\[[^\\]]*]"), " ")
        .replace(Regex("\\([^)]*\\)"), " ")
        .replace(Regex("♪[^♪]*♪"), " ")
        .replace("♪", " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    // If only stray punctuation remains after stripping sound tags, treat as empty
    if (text.none { it.isLetterOrDigit() }) {
        text = ""
    }
    return text
}

/**
 * Returns true if the spoken transcript is an explicit command to exit hands-free voice mode.
 */
fun isHandsFreeExitCommand(transcript: String): Boolean {
    val norm = transcript.trim().lowercase()
        .replace(Regex("[^a-z0-9\\u4e00-\\u9fff\\s'-]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (norm.isEmpty()) return false
    val compactZh = norm.replace(" ", "")
    val zhMatches = setOf(
        "停止语音",
        "退出语音",
        "关闭语音",
        "结束语音",
        "停止语音模式",
        "退出语音模式",
        "关闭语音模式",
        "结束语音模式",
        "停止语音聊天",
        "退出语音聊天",
        "结束语音聊天",
        "停止监听",
        "今天就到这里",
        "先这样吧",
        "再见",
        "拜拜",
        "再见艾吉斯",
        "再见aegis"
    )
    if (compactZh in zhMatches) return true
    val exactMatches = setOf(
        "stop hands free",
        "stop hands-free",
        "exit hands free",
        "exit hands-free",
        "end hands free",
        "end hands-free",
        "turn off hands free",
        "turn off hands-free",
        "stop listening",
        "end voice mode",
        "exit voice mode",
        "stop voice mode",
        "that's all for now",
        "thats all for now",
        "goodbye aegin",
        "bye aegin",
        "goodbye reveila",
        "bye reveila",
        "goodbye aegis",
        "bye aegis"
    )
    return norm in exactMatches
}
