package com.reveila.voice

import com.reveila.system.concurrency.PlatformLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Result of enrolling or passively observing a speaker's wake-word pronunciation.
 */
data class WakeAdaptationOutcome(
    val accepted: Boolean,
    val newlyAdded: Boolean,
    val heardText: String,
    val bpeSequence: String,
    val message: String,
    val totalLearned: Int
)

/**
 * One user-specific wake-word pronunciation learned on-device from the speaker's actual voice/accent.
 */
data class LearnedWakeVariant(
    val bpeTokens: List<String>,
    val label: String,
    val heardText: String,
    val source: String, // "enrolled" or "adapted"
    val boostScore: Float = 2.2f,
    val threshold: Float = 0.16f,
    val hitCount: Int = 1
) {
    val bpeKey: String get() = bpeTokens.joinToString(" ")

    fun toKwsLine(sensitive: Boolean = false): String {
        val score = if (sensitive) maxOf(boostScore, 2.8f) else boostScore
        val thr = if (sensitive) minOf(threshold, 0.12f) else threshold
        return "$bpeKey :$score #$thr @$label"
    }

    fun serialize(): String {
        val safeHeard = heardText.replace("\t", " ").replace("\n", " ").replace("\r", " ").trim()
        val safeLabel = label.replace(Regex("[^A-Za-z0-9_]"), "_").ifBlank { "Hey_Aegis" }
        return listOf(bpeKey, safeLabel, safeHeard, source, boostScore.toString(), threshold.toString(), hitCount.toString())
            .joinToString("\t")
    }

    companion object {
        fun deserialize(line: String): LearnedWakeVariant? {
            val parts = line.trim().split('\t')
            if (parts.size < 4) return null
            val tokens = parts[0].split(' ').filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return null
            val label = parts[1].trim().ifEmpty { "Hey_Aegis" }
            val heard = parts[2].trim()
            val source = if (parts[3] == "enrolled") "enrolled" else "adapted"
            val score = parts.getOrNull(4)?.toFloatOrNull() ?: if (source == "enrolled") 2.2f else 2.0f
            val thr = parts.getOrNull(5)?.toFloatOrNull() ?: if (source == "enrolled") 0.16f else 0.18f
            val hits = parts.getOrNull(6)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            return LearnedWakeVariant(
                bpeTokens = tokens,
                label = label,
                heardText = heard,
                source = source,
                boostScore = score,
                threshold = thr,
                hitCount = hits
            )
        }
    }
}

/**
 * On-device adaptive wake-word learner that tailors keyword spotting and STT wake stripping to each speaker's
 * accent, tone, and pronunciation (especially helpful for non-native English speakers).
 *
 * Works in two complementary modes:
 * 1. **Explicit enrollment ([enrollFromRecognizerTokens])**: User speaks their wake word naturally during training;
 *    Sherpa's Zipformer decoder extracts the exact BPE token sequence their accent produces and immediately adds it.
 * 2. **Passive adaptation ([observeConfirmedWakeTokens])**: Whenever KWS confirms a wake word in standby, the
 *    trailing audio is decoded in the background; recurring speaker-specific BPE variants not yet in the base list
 *    are safely promoted into the personal profile.
 */
object PersonalWakeWordAdapter {
    const val MAX_VARIANTS = 24

    private val COMMON_STOP_PHRASES = setOf(
        "the", "and", "hello", "hey", "hi", "ok", "okay", "yes", "no", "yeah", "please", "thanks", "thank you",
        "sorry", "excuse me", "good morning", "good afternoon", "good evening", "good night", "how are you",
        "what is", "what are", "i think", "you know", "hey there", "hi there", "hey guys", "hey everyone",
        "okay so", "all right", "alright", "let me", "can you", "could you", "would you", "tell me", "stop",
        "pause", "wait", "never mind", "one moment"
    )

    private val GREETING_PREFIX_WORDS = setOf("hey", "hi", "ok", "okay", "yo", "hello", "listen")

    private val PHONETIC_ANCHOR_REGEX = Regex(
        "(?:aeg|egis|eg|ag|aj|ej|age|ach|eak|aik|rev|rav|rov|ruv|vel|vil|val|rebel|reveal|agent|ages|edges|atheist|egypt)",
        RegexOption.IGNORE_CASE
    )

    private val lock = PlatformLock()
    private val variants = mutableListOf<LearnedWakeVariant>()
    private val passivePendingCounts = mutableMapOf<String, Int>()
    private val learnedSttWords = mutableSetOf<String>()

    private val _variantsFlow = MutableStateFlow<List<LearnedWakeVariant>>(emptyList())
    /** Reactive stream of learned personal wake-word pronunciations for UI observation. */
    val variantsFlow: StateFlow<List<LearnedWakeVariant>> = _variantsFlow.asStateFlow()

    @kotlin.concurrent.Volatile
    var version: Long = 0L
        private set

    /** Snapshot of currently active personal wake-word variants. */
    fun snapshot(): List<LearnedWakeVariant> = lock.withLock { variants.toList() }

    /** Count of learned personal variants. */
    fun learnedCount(): Int = lock.withLock { variants.size }

    /** Learned single/two-word STT aliases (lowercase) derived from enrolled/adapted wake pronunciations. */
    fun learnedSttAliases(): Set<String> = lock.withLock { learnedSttWords.toSet() }

    /**
     * Converts raw Sherpa `OnlineRecognizerResult.tokens` (which use ASCII space `' '` for SentencePiece word
     * boundaries) back to `tokens.txt` format (`'▁'`, U+2581), dropping special/punctuation tokens and validating
     * every token against [validTokens].
     */
    fun normalizeRecognizerTokens(
        rawTokens: List<String>,
        validTokens: Set<String>
    ): List<String> {
        if (rawTokens.isEmpty() || validTokens.isEmpty()) return emptyList()
        val out = ArrayList<String>(rawTokens.size)
        for (raw in rawTokens) {
            if (raw.isEmpty()) continue
            val normalized = raw.replace(' ', '\u2581')
            if (normalized == "<blk>" || normalized == "<sos/eos>" || normalized == "<unk>") continue
            if (normalized == "'" || normalized == "-" || normalized == "\u2581") {
                if (normalized == "\u2581" && normalized in validTokens) out.add(normalized)
                continue
            }
            if (normalized !in validTokens) {
                return emptyList()
            }
            out.add(normalized)
        }
        while (out.isNotEmpty() && out.last() == "\u2581") out.removeAt(out.lastIndex)
        return out
    }

    /** Reconstructs readable uppercase text from SentencePiece BPE tokens (e.g. `["▁HE","Y","▁E","G","Y"]` -> `"HEY EGY"`). */
    fun tokensToText(bpeTokens: List<String>): String =
        bpeTokens.joinToString("").replace('\u2581', ' ').replace(Regex("\\s+"), " ").trim()

    /**
     * Extracts the trailing wake-word tokens (last 1–2 spoken words, capped at [maxTokens]) from a longer window
     * so background chatter spoken before the wake word is never included in passive adaptation.
     */
    fun extractTrailingWakeTokens(bpeTokens: List<String>, maxWords: Int = 2, maxTokens: Int = 8): List<String> {
        if (bpeTokens.isEmpty()) return emptyList()
        val wordStarts = ArrayList<Int>()
        for (i in bpeTokens.indices) {
            if (i == 0 || bpeTokens[i].startsWith('\u2581')) wordStarts.add(i)
        }
        val sliceStart = if (wordStarts.size > maxWords) wordStarts[wordStarts.size - maxWords] else 0
        val tail = bpeTokens.subList(sliceStart, bpeTokens.size)
        return if (tail.size <= maxTokens) tail.toList() else tail.takeLast(maxTokens)
    }

    /**
     * Explicitly enrolls a user's spoken pronunciation during guided "Train My Voice" setup.
     * Accepts any accent/phoneme pattern as long as it has valid tokens, enough acoustic substance (>= 4 letters,
     * >= 2 tokens), and isn't a common everyday English stop phrase.
     */
    fun enrollFromRecognizerTokens(
        rawTokens: List<String>,
        validTokens: Set<String>,
        targetLabel: String,
        builtInBpeKeys: Set<String> = emptySet()
    ): WakeAdaptationOutcome {
        val norm = normalizeRecognizerTokens(rawTokens, validTokens)
        if (norm.isEmpty()) {
            return WakeAdaptationOutcome(
                accepted = false,
                newlyAdded = false,
                heardText = "",
                bpeSequence = "",
                message = "Didn't catch clear speech — try speaking a bit closer and clearer.",
                totalLearned = learnedCount()
            )
        }
        val candidate = extractTrailingWakeTokens(norm, maxWords = 3, maxTokens = 9)
        val heard = tokensToText(candidate)
        val cleanLower = heard.lowercase().replace(Regex("[^a-z\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val letterCount = cleanLower.count { it.isLetter() }
        if (candidate.size < 2 || letterCount < 4) {
            return WakeAdaptationOutcome(
                accepted = false,
                newlyAdded = false,
                heardText = heard,
                bpeSequence = candidate.joinToString(" "),
                message = "Too short ('$heard') to distinguish reliably — try saying \"Hey Aegis\" or \"Reveila\".",
                totalLearned = learnedCount()
            )
        }
        if (cleanLower in COMMON_STOP_PHRASES) {
            return WakeAdaptationOutcome(
                accepted = false,
                newlyAdded = false,
                heardText = heard,
                bpeSequence = candidate.joinToString(" "),
                message = "Heard common phrase '$heard' — try emphasizing the wake word clearly.",
                totalLearned = learnedCount()
            )
        }
        val safeLabel = sanitizeLabel(targetLabel)
        val bpeKey = candidate.joinToString(" ")
        val alreadyBuiltIn = bpeKey in builtInBpeKeys
        var added = false
        val total = lock.withLock {
            val existingIdx = variants.indexOfFirst { it.bpeKey == bpeKey }
            if (existingIdx >= 0) {
                val cur = variants[existingIdx]
                variants[existingIdx] = cur.copy(
                    label = safeLabel,
                    source = "enrolled",
                    boostScore = 2.2f,
                    threshold = 0.16f,
                    hitCount = cur.hitCount + 1
                )
            } else {
                variants.add(
                    LearnedWakeVariant(
                        bpeTokens = candidate,
                        label = safeLabel,
                        heardText = heard,
                        source = "enrolled",
                        boostScore = 2.2f,
                        threshold = 0.16f,
                        hitCount = 1
                    )
                )
                added = true
                trimToCapLocked()
            }
            rebuildSttAliasesLocked()
            version++
            _variantsFlow.value = variants.toList()
            variants.size
        }
        val msg = when {
            alreadyBuiltIn && !added -> "Recognized '$heard' (already tuned for ${safeLabel.replace('_', ' ')})."
            added -> "Learned your pronunciation ('$heard') for ${safeLabel.replace('_', ' ')}."
            else -> "Reinforced your pronunciation ('$heard') for ${safeLabel.replace('_', ' ')}."
        }
        return WakeAdaptationOutcome(
            accepted = true,
            newlyAdded = added,
            heardText = heard,
            bpeSequence = bpeKey,
            message = msg,
            totalLearned = total
        )
    }

    /**
     * Passively observes the Zipformer BPE decoding of a KWS-confirmed wake-word clip.
     * Promotes speaker-specific phonetic renderings not yet in [builtInBpeKeys] once safety gates pass
     * (prevents noise or unrelated words from ever entering the keyword graph).
     */
    fun observeConfirmedWakeTokens(
        rawTokens: List<String>,
        validTokens: Set<String>,
        spottedLabel: String,
        builtInBpeKeys: Set<String>
    ): WakeAdaptationOutcome {
        val norm = normalizeRecognizerTokens(rawTokens, validTokens)
        if (norm.isEmpty()) {
            return WakeAdaptationOutcome(false, false, "", "", "No tokens", learnedCount())
        }
        val candidate = extractTrailingWakeTokens(norm, maxWords = 2, maxTokens = 7)
        val heard = tokensToText(candidate)
        val cleanLower = heard.lowercase().replace(Regex("[^a-z\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val letterCount = cleanLower.count { it.isLetter() }
        if (candidate.size < 2 || letterCount < 4 || letterCount > 18 || cleanLower in COMMON_STOP_PHRASES) {
            return WakeAdaptationOutcome(false, false, heard, candidate.joinToString(" "), "Filtered", learnedCount())
        }
        val bpeKey = candidate.joinToString(" ")
        if (bpeKey in builtInBpeKeys) {
            return WakeAdaptationOutcome(false, false, heard, bpeKey, "Already built-in", learnedCount())
        }
        val words = cleanLower.split(' ').filter { it.isNotEmpty() }
        val hasGreetingAndTarget = words.size == 2 && words[0] in GREETING_PREFIX_WORDS && words[1].length >= 3
        val hasPhoneticAnchor = PHONETIC_ANCHOR_REGEX.containsMatchIn(cleanLower)
        if (!hasGreetingAndTarget && !hasPhoneticAnchor) {
            val seen = lock.withLock {
                val next = (passivePendingCounts[bpeKey] ?: 0) + 1
                passivePendingCounts[bpeKey] = next
                next
            }
            if (seen < 2) {
                return WakeAdaptationOutcome(false, false, heard, bpeKey, "Observed ($seen/2)", learnedCount())
            }
        }
        val safeLabel = sanitizeLabel(spottedLabel)
        var added = false
        val total = lock.withLock {
            val existingIdx = variants.indexOfFirst { it.bpeKey == bpeKey }
            if (existingIdx >= 0) {
                val cur = variants[existingIdx]
                variants[existingIdx] = cur.copy(hitCount = cur.hitCount + 1)
            } else {
                variants.add(
                    LearnedWakeVariant(
                        bpeTokens = candidate,
                        label = safeLabel,
                        heardText = heard,
                        source = "adapted",
                        boostScore = 2.0f,
                        threshold = 0.18f,
                        hitCount = 1
                    )
                )
                passivePendingCounts.remove(bpeKey)
                added = true
                trimToCapLocked()
                rebuildSttAliasesLocked()
                version++
                _variantsFlow.value = variants.toList()
            }
            variants.size
        }
        return WakeAdaptationOutcome(
            accepted = true,
            newlyAdded = added,
            heardText = heard,
            bpeSequence = bpeKey,
            message = if (added) "Auto-adapted wake variant '$heard' for $safeLabel" else "Reinforced '$heard'",
            totalLearned = total
        )
    }

    /** Builds the `/`-delimited extra keywords string for Sherpa `KeywordSpotter.createStream(...)`. */
    fun buildExtraKwsString(validTokens: Set<String>, sensitive: Boolean = false): String =
        lock.withLock {
            variants
                .filter { v -> v.bpeTokens.all { it in validTokens } }
                .joinToString("/") { it.toKwsLine(sensitive = sensitive) }
        }

    /** Serializes all personal variants to a UTF-8 LF text blob for local persistence. */
    fun exportSerialized(): String = lock.withLock {
        variants.joinToString("\n") { it.serialize() }
    }

    /** Loads persisted personal variants, filtering out any entries with tokens missing from [validTokens]. */
    fun loadSerialized(rawText: String, validTokens: Set<String>) {
        val loaded = rawText.lineSequence()
            .mapNotNull { LearnedWakeVariant.deserialize(it) }
            .filter { v -> v.bpeTokens.size >= 2 && v.bpeTokens.all { it in validTokens } }
            .take(MAX_VARIANTS)
        lock.withLock {
            variants.clear()
            variants.addAll(loaded)
            passivePendingCounts.clear()
            rebuildSttAliasesLocked()
            version++
            _variantsFlow.value = variants.toList()
        }
    }

    /** Clears all learned personal wake-word variants (returns to default built-in list). */
    fun clearAll() {
        lock.withLock {
            variants.clear()
            passivePendingCounts.clear()
            learnedSttWords.clear()
            version++
            _variantsFlow.value = emptyList()
        }
    }

    private fun sanitizeLabel(raw: String): String {
        val norm = raw.trim().replace(' ', '_')
        return when {
            norm.contains("aegis", ignoreCase = true) -> if (norm.startsWith("Hey", ignoreCase = true)) "Hey_Aegis" else "Aegis"
            norm.contains("reveila", ignoreCase = true) -> if (norm.startsWith("Hey", ignoreCase = true)) "Hey_Reveila" else "Reveila"
            norm.contains("aegin", ignoreCase = true) -> if (norm.startsWith("Hey", ignoreCase = true)) "Hey_Aegin" else "Aegin"
            else -> norm.replace(Regex("[^A-Za-z0-9_]"), "_").ifBlank { "Hey_Aegis" }
        }
    }

    private fun trimToCapLocked() {
        if (variants.size <= MAX_VARIANTS) return
        variants.sortWith(
            compareByDescending<LearnedWakeVariant> { it.source == "enrolled" }
                .thenByDescending { it.hitCount }
        )
        while (variants.size > MAX_VARIANTS) {
            variants.removeAt(variants.lastIndex)
        }
    }

    private fun rebuildSttAliasesLocked() {
        learnedSttWords.clear()
        for (v in variants) {
            val clean = v.heardText.lowercase().replace(Regex("[^a-z\\s]"), " ").replace(Regex("\\s+"), " ").trim()
            if (clean.isEmpty() || clean in COMMON_STOP_PHRASES) continue
            val words = clean.split(' ').filter { it.isNotEmpty() }
            if (words.size == 1 && words[0].length >= 4) {
                learnedSttWords.add(words[0])
            } else if (words.size == 2) {
                learnedSttWords.add(clean)
                if (words[0] in GREETING_PREFIX_WORDS && words[1].length >= 4 && words[1] !in COMMON_STOP_PHRASES) {
                    learnedSttWords.add(words[1])
                }
            }
        }
    }
}
