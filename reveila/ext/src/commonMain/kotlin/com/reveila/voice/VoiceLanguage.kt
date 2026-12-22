package com.reveila.voice

/**
 * Language preference for voice chat (STT, TTS, sentence chunking, and spoken prompts).
 */
enum class VoiceLanguage(
    val code: String,
    val bcp47Tag: String,
    val whisperCode: String
) {
    ENGLISH(code = "en", bcp47Tag = "en-US", whisperCode = "en"),
    MANDARIN(code = "zh-CN", bcp47Tag = "zh-CN", whisperCode = "zh"),
    /** Follows system/UI default for STT and auto-switches TTS per sentence between Mandarin and English. */
    AUTO(code = "auto", bcp47Tag = "", whisperCode = "auto");

    companion object {
        fun fromCode(raw: String?): VoiceLanguage = when (raw?.trim()?.lowercase()) {
            "zh", "zh-cn", "zh_cn", "zh-hans", "mandarin", "chinese" -> MANDARIN
            "auto" -> AUTO
            else -> ENGLISH
        }
    }
}

/** Returns true if [text] contains any CJK Unified Ideograph character (Mandarin/Chinese text). */
fun containsCjk(text: String): Boolean {
    for (ch in text) {
        val cp = ch.code
        if (cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0xF900..0xFAFF) {
            return true
        }
    }
    return false
}
