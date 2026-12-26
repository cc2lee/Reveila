package com.reveila.aegin.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reveila.aegin.bridge.AeginUserPreferences
import com.reveila.aegin.bridge.AeginUserPreferencesCodec
import com.reveila.aegin.bridge.InputMethodOption
import com.reveila.aegin.bridge.PlatformEngineBridge
import com.reveila.aegin.ui.i18n.AeginStrings
import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.theme.LocalAeginColors
import com.reveila.voice.VoiceLanguage

/** Language a paired text keyboard is expected to type in. */
internal enum class TypingKeyboardLanguage(val langPrefix: String) {
    ENGLISH("en"),
    MANDARIN("zh")
}

/** Maps Aegin's voice/app language onto the text-keyboard typing language (AUTO follows the UI). */
internal fun resolveTypingKeyboardLanguage(
    voiceLanguage: VoiceLanguage,
    appLanguage: AppLanguage
): TypingKeyboardLanguage = when (voiceLanguage) {
    VoiceLanguage.MANDARIN -> TypingKeyboardLanguage.MANDARIN
    VoiceLanguage.ENGLISH -> TypingKeyboardLanguage.ENGLISH
    VoiceLanguage.AUTO -> if (appLanguage == AppLanguage.CHINESE_SIMPLIFIED) {
        TypingKeyboardLanguage.MANDARIN
    } else {
        TypingKeyboardLanguage.ENGLISH
    }
}

private fun loadKeyboardPrefs(): AeginUserPreferences =
    AeginUserPreferencesCodec.parse(runCatching { PlatformEngineBridge.loadUserPreferences() }.getOrNull())

/** Text keyboard paired for [language] (Aegin stores one pairing per typing language). */
internal fun AeginUserPreferences.pairedKeyboardId(language: TypingKeyboardLanguage): String? = when (language) {
    TypingKeyboardLanguage.ENGLISH -> voiceInputKeyboardId
    TypingKeyboardLanguage.MANDARIN -> voiceInputKeyboardIdZh
}

internal fun AeginUserPreferences.pairedKeyboardLabel(language: TypingKeyboardLanguage): String? = when (language) {
    TypingKeyboardLanguage.ENGLISH -> voiceInputKeyboardLabel
    TypingKeyboardLanguage.MANDARIN -> voiceInputKeyboardLabelZh
}

internal fun currentPairedKeyboardId(language: TypingKeyboardLanguage): String? =
    loadKeyboardPrefs().pairedKeyboardId(language)

internal fun currentPairedKeyboardLabel(language: TypingKeyboardLanguage): String? =
    loadKeyboardPrefs().pairedKeyboardLabel(language)

/**
 * True when the keyboard advertises subtype languages that include [language]. Keyboards that
 * report no language tags at all are treated as compatible because we cannot know better.
 */
internal fun InputMethodOption.supportsTypingLanguage(language: TypingKeyboardLanguage): Boolean {
    if (languages.isEmpty()) return true
    return languages.any { tag -> tag.trim().lowercase().startsWith(language.langPrefix) }
}

/**
 * False when a keyboard IS paired for [language] but it is no longer installed/enabled or cannot
 * type that language. An unpaired language counts as "no mismatch" (the pairing prompt covers it).
 */
internal fun pairedKeyboardMatchesLanguage(language: TypingKeyboardLanguage): Boolean {
    val pairedId = loadKeyboardPrefs().pairedKeyboardId(language) ?: return true
    val options = runCatching { PlatformEngineBridge.listInputMethods() }.getOrNull() ?: return true
    val option = options.firstOrNull { it.id == pairedId } ?: return false
    return option.supportsTypingLanguage(language)
}

/**
 * Returns true on Android only while **Aegin Voice Input is the OS default keyboard** and the text
 * keyboard paired for [language] is missing, was uninstalled/disabled, or cannot type that language.
 *
 * Aegin Voice Input is dictation for *other* apps: inside Aegin it yields (`AeginVoiceInputService`)
 * so the in-app composer never shows a second voice pane. That means typing an edit inside Aegin
 * needs a different keyboard, which the user picks here. When any other keyboard is the system
 * default, tapping a text field simply opens that keyboard, so no prompt is needed.
 */
internal fun shouldPromptVoiceInputKeyboard(language: TypingKeyboardLanguage): Boolean {
    if (!PlatformEngineBridge.isVoiceInputImeSupported()) return false
    if (!PlatformEngineBridge.isVoiceInputImeDefault()) return false
    val pairedId = loadKeyboardPrefs().pairedKeyboardId(language)
    if (pairedId.isNullOrBlank()) return true
    val options = runCatching { PlatformEngineBridge.listInputMethods() }.getOrNull() ?: return false
    val option = options.firstOrNull { it.id == pairedId } ?: return true
    return !option.supportsTypingLanguage(language)
}

/** Persists the keyboard choice for [language] into user-preferences.json (preserving other prefs). */
internal fun saveVoiceInputKeyboardChoice(
    option: InputMethodOption,
    language: TypingKeyboardLanguage = TypingKeyboardLanguage.ENGLISH
) {
    val prefs = loadKeyboardPrefs()
    val updated = when (language) {
        TypingKeyboardLanguage.ENGLISH -> prefs.copy(
            voiceInputKeyboardId = option.id,
            voiceInputKeyboardLabel = option.label
        )
        TypingKeyboardLanguage.MANDARIN -> prefs.copy(
            voiceInputKeyboardIdZh = option.id,
            voiceInputKeyboardLabelZh = option.label
        )
    }
    runCatching { PlatformEngineBridge.saveUserPreferences(AeginUserPreferencesCodec.encode(updated)) }
}

/**
 * "Choose which installed keyboard to use with Voice Input" dialog. Presented when the user first
 * focuses the Aegin Voice Input transcription field, again whenever the pairing becomes invalid, and
 * on demand from Settings → Language → Typing keyboard (to change the picked keyboard).
 * [pairedKeyboardId] is the keyboard currently paired for the relevant typing language, if any.
 */
@Composable
internal fun VoiceInputKeyboardChooserDialog(
    strings: AeginStrings,
    onDismiss: () -> Unit,
    onSelected: (InputMethodOption) -> Unit,
    onOpenSettings: () -> Unit,
    pairedKeyboardId: String? = null
) {
    val theme = LocalAeginColors.current
    val keyboards = remember { PlatformEngineBridge.listInputMethods() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.voiceInputKeyboardTitle, color = theme.text) },
        text = {
            Column {
                Text(
                    text = strings.voiceInputKeyboardSubtitle,
                    color = theme.subText,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                if (keyboards.isEmpty()) {
                    Text(
                        text = strings.voiceInputKeyboardEnableHint,
                        color = theme.subText,
                        fontSize = 13.sp
                    )
                } else {
                    keyboards.forEach { option ->
                        val languageSummary = option.languages
                            .map { tag -> keyboardLanguageLabel(tag, strings) }
                            .filter { it.isNotBlank() }
                            .distinct()
                            .joinToString(" · ")
                        val isCurrent = !pairedKeyboardId.isNullOrBlank() && option.id == pairedKeyboardId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelected(option) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    color = theme.text,
                                    fontSize = 14.sp
                                )
                                if (languageSummary.isNotBlank()) {
                                    Text(
                                        text = languageSummary,
                                        color = theme.subText,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            if (isCurrent) {
                                Text(
                                    text = strings.settingsTypingKeyboardCurrent,
                                    color = theme.cyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Text(
                        text = strings.voiceInputKeyboardOnDemandHint,
                        color = theme.subText,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) {
                Text(strings.voiceInputKeyboardOpenSettings, color = theme.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancel, color = theme.subText)
            }
        }
    )
}

/**
 * Localized short label for a keyboard subtype language tag (e.g. "zh-CN" -> 中文, "en-US" -> English);
 * other languages fall back to their uppercased primary subtag.
 */
private fun keyboardLanguageLabel(tag: String, strings: AeginStrings): String {
    val normalized = tag.trim().lowercase()
    return when {
        normalized.isEmpty() -> ""
        normalized.startsWith("zh") -> strings.keyboardLanguageChinese
        normalized.startsWith("en") -> strings.keyboardLanguageEnglish
        else -> normalized.substringBefore('-').uppercase()
    }
}
