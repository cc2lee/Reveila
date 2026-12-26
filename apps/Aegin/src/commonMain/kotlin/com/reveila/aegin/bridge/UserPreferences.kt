package com.reveila.aegin.bridge

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Optional platform-provided hardware IME details surfaced by [PlatformEngineBridge.listInputMethods]
 * so the "choose a keyboard for Voice Input" dialog can present friendly labels and show which
 * languages the keyboard can type in.
 */
data class InputMethodOption(
    val id: String,
    val label: String,
    /** BCP-47 language tags of the keyboard's enabled subtypes (e.g. "en-US", "zh-CN"). */
    val languages: List<String> = emptyList()
)

/**
 * User-scoped preferences persisted in [system.home]/configs/settings/user-preferences.json.
 *
 * - [voiceInputKeyboardId] / [voiceInputKeyboardLabel]: the text keyboard paired with Aegin Voice
 *   Input for **English** typing (the original single-pairing fields, kept for compatibility).
 * - [voiceInputKeyboardIdZh] / [voiceInputKeyboardLabelZh]: the paired text keyboard for **Mandarin**
 *   typing. Aegin keeps one pairing per typing language so editing a transcript offers the keyboard
 *   that can actually type that language.
 * - [voiceInputAutoSend]: mirrors the "Auto Send: On/Off" toggle for the Voice Input IME - when true
 *   the final transcript is inserted into the host field immediately; when false it is staged in the
 *   editable transcript field so the user can review/edit before tapping Insert.
 */
@Serializable
data class AeginUserPreferences(
    val voiceInputKeyboardId: String? = null,
    val voiceInputKeyboardLabel: String? = null,
    val voiceInputKeyboardIdZh: String? = null,
    val voiceInputKeyboardLabelZh: String? = null,
    val voiceInputAutoSend: Boolean = true
)

/** JSON codec for [AeginUserPreferences] backed by kotlinx.serialization. */
object AeginUserPreferencesCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun parse(raw: String?): AeginUserPreferences {
        if (raw.isNullOrBlank()) return AeginUserPreferences()
        return try {
            json.decodeFromString(AeginUserPreferences.serializer(), raw)
        } catch (_: Exception) {
            AeginUserPreferences()
        }
    }

    fun encode(prefs: AeginUserPreferences): String =
        json.encodeToString(AeginUserPreferences.serializer(), prefs)
}
