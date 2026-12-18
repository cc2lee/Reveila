package com.reveila.aegin.bridge

/**
 * The model appends a self-assessed "Confidence: 0.98." line to its answers. The governance process needs it in the
 * raw AI response (to judge reliability / hallucination risk), but end users should not see it. This is applied only
 * at display time (chat bubbles, copy, read-aloud); stored and governed text keeps the raw line.
 */
private const val NUM = "\\d+(?:\\.\\d+)?\\s*%?"
private val CONFIDENCE_LINE_REGEX = Regex(
    "(?im)^[ \\t>*_-]*\\**\\s*confidence(?:[- ]score)?\\s*\\**\\s*[:=]\\s*\\**\\s*$NUM\\s*\\**\\.?[ \\t]*(?:\\r?\\n|$)"
)
private val CONFIDENCE_TRAILING_REGEX = Regex(
    "(?i)[ \\t]*\\(?\\**\\s*confidence(?:[- ]score)?\\s*\\**\\s*[:=]\\s*\\**\\s*$NUM\\s*\\**\\)?\\.?\\s*$"
)

fun stripModelConfidenceForDisplay(text: String): String {
    if (!text.contains("onfidence", ignoreCase = true)) return text
    var out = text.replace(CONFIDENCE_LINE_REGEX, "")
    out = out.replace(CONFIDENCE_TRAILING_REGEX, "")
    return out.trimEnd()
}
