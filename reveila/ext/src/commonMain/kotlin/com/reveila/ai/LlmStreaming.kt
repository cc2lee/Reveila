package com.reveila.ai

import com.reveila.system.concurrency.PlatformLock

/**
 * Receives raw incremental text deltas from a streaming LLM provider invocation.
 * Passed to providers via [LlmRequest.metadata] under [LlmStreaming.TEXT_DELTA_LISTENER_KEY].
 * Providers that cannot stream simply ignore it (the full response is still returned from invoke()).
 */
fun interface LlmTextDeltaListener {
    fun onTextDelta(delta: String)
}

object LlmStreaming {
    /** [LlmRequest.metadata] key holding an [LlmTextDeltaListener]. */
    const val TEXT_DELTA_LISTENER_KEY: String = "reveila.stream.textDeltaListener"

    fun listenerOf(request: LlmRequest): LlmTextDeltaListener? =
        request.metadata[TEXT_DELTA_LISTENER_KEY] as? LlmTextDeltaListener
}

/**
 * Process-wide registry through which a host UI (e.g. Aegin's chat / hands-free voice) subscribes to the
 * *governance-checked* answer text of the agent turn currently running in a Space.
 *
 * Listeners receive the full safe answer prefix so far (not deltas). Only final-answer text is delivered:
 * tool calls, reasoning and JSON envelopes are never forwarded (see [StreamingAnswerGate]).
 */
object LiveAnswerStreamHub {
    fun interface Listener {
        fun onSafeAnswerText(fullText: String)
    }

    private val lock = PlatformLock()
    private val listeners = mutableMapOf<String, Listener>()

    fun register(spaceId: String, listener: Listener) {
        val key = AgentSession.normalizeSpaceId(spaceId)
        lock.withLock { listeners[key] = listener }
    }

    fun unregister(spaceId: String, listener: Listener) {
        val key = AgentSession.normalizeSpaceId(spaceId)
        lock.withLock { if (listeners[key] === listener) listeners.remove(key) }
    }

    fun listenerFor(spaceId: String): Listener? {
        val key = AgentSession.normalizeSpaceId(spaceId)
        return lock.withLock { listeners[key] }
    }
}

/**
 * Turns raw streamed model output into speakable, governance-checked answer text.
 *
 * - Plain-text replies are forwarded as they grow.
 * - Agentic JSON envelopes (`{"status": ..., "reasoning": ..., "result": ...}`) are forwarded only when the
 *   `status` is seen first and is COMPLETED; only the decoded `result` string is forwarded. Anything that
 *   looks like a tool call (status TOOL_CALL or a `tool-call` key) suppresses the stream for this turn.
 * - Text is released only at sentence boundaries, and every released prefix first passes
 *   [AiResponseValidator.validateStreamingPrefix] (same DLP + standing safety rules as the final reply),
 *   so nothing is shown or spoken that the final output guardrail would block. Redactions are applied.
 *   Once a prefix is blocked, the gate stops forwarding for the rest of the turn.
 */
class StreamingAnswerGate(
    private val validator: AiResponseValidator,
    private val onSafeText: (String) -> Unit
) : LlmTextDeltaListener {

    private enum class Mode { UNDECIDED, PLAIN, ENVELOPE, SUPPRESSED }

    private val raw = StringBuilder()
    private var mode = Mode.UNDECIDED
    private var checkedAnswerLength = 0

    var isBlocked: Boolean = false
        private set
    var hasEmitted: Boolean = false
        private set

    override fun onTextDelta(delta: String) {
        if (delta.isEmpty() || isBlocked || mode == Mode.SUPPRESSED) return
        raw.append(delta)
        val answer = extractAnswer() ?: return
        val boundary = lastSentenceBoundary(answer)
        if (boundary <= checkedAnswerLength) return
        val candidate = answer.substring(0, boundary).trim()
        if (candidate.isEmpty()) return
        val result = try {
            validator.validateStreamingPrefix(candidate)
        } catch (_: Exception) {
            // Fail closed: if the guardrail cannot evaluate, stop streaming and let the final path decide.
            isBlocked = true
            return
        }
        if (result.isBlocked) {
            isBlocked = true
            return
        }
        checkedAnswerLength = boundary
        hasEmitted = true
        onSafeText(result.sanitizedContent)
    }

    private fun extractAnswer(): String? {
        val text = raw.toString()
        if (mode == Mode.UNDECIDED) {
            val first = text.firstOrNull { !it.isWhitespace() } ?: return null
            mode = if (first == '{' || first == '`') Mode.ENVELOPE else Mode.PLAIN
        }
        return when (mode) {
            Mode.PLAIN -> {
                // A model that starts in prose but then switches into an agent envelope: stop.
                if (ENVELOPE_STATUS_REGEX.containsMatchIn(text) || TOOL_CALL_KEY_REGEX.containsMatchIn(text)) {
                    mode = Mode.SUPPRESSED
                    null
                } else {
                    // Hold back anything from a possible JSON object / code fence onward until it is decided.
                    val cut = listOf(text.indexOf('{'), text.indexOf("```")).filter { it >= 0 }.minOrNull() ?: text.length
                    text.substring(0, cut).trimStart()
                }
            }
            Mode.ENVELOPE -> extractEnvelopeResult(text)
            else -> null
        }
    }

    private fun extractEnvelopeResult(text: String): String? {
        if (TOOL_CALL_KEY_REGEX.containsMatchIn(text)) {
            mode = Mode.SUPPRESSED
            return null
        }
        val statusMatch = ENVELOPE_STATUS_REGEX.find(text)
        val resultKey = RESULT_KEY_REGEX.find(text)
        if (statusMatch == null) {
            // Result arriving before status cannot be verified as a final answer.
            if (resultKey != null) mode = Mode.SUPPRESSED
            return null
        }
        if (resultKey != null && resultKey.range.first < statusMatch.range.first) {
            mode = Mode.SUPPRESSED
            return null
        }
        val status = statusMatch.groupValues[1].trim().uppercase().replace(Regex("\\s+"), "_")
        if (status != "COMPLETED") {
            mode = Mode.SUPPRESSED
            return null
        }
        if (resultKey == null) return null
        return decodeJsonStringPrefix(text, resultKey.range.last + 1)
    }

    companion object {
        private val ENVELOPE_STATUS_REGEX = Regex("\"status\"\\s*:\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        private val RESULT_KEY_REGEX = Regex("\"result\"\\s*:\\s*\"", RegexOption.IGNORE_CASE)
        private val TOOL_CALL_KEY_REGEX = Regex("\"tool[-_]?call\"\\s*:", RegexOption.IGNORE_CASE)

        /** Decodes a JSON string body starting at [start] until the closing quote or the end of available input. */
        internal fun decodeJsonStringPrefix(text: String, start: Int): String {
            val out = StringBuilder()
            var i = start
            while (i < text.length) {
                val c = text[i]
                if (c == '"') break
                if (c == '\\') {
                    if (i + 1 >= text.length) break // incomplete escape; wait for more input
                    when (val e = text[i + 1]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'b', 'f' -> {}
                        'u' -> {
                            if (i + 6 > text.length) break
                            val hex = text.substring(i + 2, i + 6)
                            val code = hex.toIntOrNull(16) ?: break
                            out.append(code.toChar())
                            i += 6
                            continue
                        }
                        else -> out.append(e)
                    }
                    i += 2
                    continue
                }
                out.append(c)
                i++
            }
            return out.toString()
        }

        /** Index just after the last complete sentence (terminal punctuation + whitespace, or a newline). */
        internal fun lastSentenceBoundary(text: String): Int {
            var best = 0
            for (i in text.indices) {
                val c = text[i]
                if (c == '\n') {
                    best = i + 1
                } else if ((c == '.' || c == '!' || c == '?' || c == ':' || c == ';') &&
                    i + 1 < text.length && text[i + 1].isWhitespace()
                ) {
                    best = i + 1
                }
            }
            return best
        }
    }
}
