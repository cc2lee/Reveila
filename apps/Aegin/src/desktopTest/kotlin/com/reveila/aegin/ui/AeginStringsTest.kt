package com.reveila.aegin.ui

import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.EnglishStrings
import com.reveila.aegin.ui.i18n.SimplifiedChineseStrings
import com.reveila.aegin.ui.i18n.VoiceLanguagePreference
import com.reveila.aegin.ui.i18n.mascotStatusTextFor
import com.reveila.aegin.ui.i18n.stringsFor
import com.reveila.aegin.ui.i18n.uiChineseTranslations
import com.reveila.aegin.ui.i18n.uiTextFor
import com.reveila.aegin.ui.i18n.uiTextFormatFor
import com.reveila.voice.VoiceLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AeginStringsTest {

    @Test
    fun appLanguageAndVoiceLanguagePreferenceResolveAndParseCorrectly() {
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode("en"))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguage.fromCode("zh-CN"))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguage.fromCode("zh"))

        assertEquals(VoiceLanguagePreference.MATCH_APP, VoiceLanguagePreference.fromCode(null))
        assertEquals(VoiceLanguagePreference.ENGLISH, VoiceLanguagePreference.fromCode("en"))
        assertEquals(VoiceLanguagePreference.MANDARIN, VoiceLanguagePreference.fromCode("zh-CN"))
        assertEquals(VoiceLanguagePreference.AUTO, VoiceLanguagePreference.fromCode("auto"))

        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguagePreference.MATCH_APP.resolve(AppLanguage.ENGLISH))
        assertEquals(VoiceLanguage.MANDARIN, VoiceLanguagePreference.MATCH_APP.resolve(AppLanguage.CHINESE_SIMPLIFIED))
        assertEquals(VoiceLanguage.MANDARIN, VoiceLanguagePreference.MANDARIN.resolve(AppLanguage.ENGLISH))
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguagePreference.ENGLISH.resolve(AppLanguage.CHINESE_SIMPLIFIED))
        assertEquals(VoiceLanguage.AUTO, VoiceLanguagePreference.AUTO.resolve(AppLanguage.ENGLISH))
    }

    @Test
    fun englishAndSimplifiedChineseStringPacksArePopulatedAndDistinct() {
        val en = stringsFor(AppLanguage.ENGLISH)
        val zh = stringsFor(AppLanguage.CHINESE_SIMPLIFIED)
        assertEquals(EnglishStrings, en)
        assertEquals(SimplifiedChineseStrings, zh)

        assertTrue(en.navAssistant.isNotBlank())
        assertTrue(zh.navAssistant.isNotBlank())
        assertNotEquals(en.navAssistant, zh.navAssistant)
        assertNotEquals(en.pause, zh.pause)
        assertNotEquals(en.resume, zh.resume)
        assertNotEquals(en.settingsHeaderTitle, zh.settingsHeaderTitle)
        assertNotEquals(
            en.emptyVaultReplyFormat("/vault", "Summarize"),
            zh.emptyVaultReplyFormat("/vault", "总结")
        )
        assertTrue(zh.helpVoiceIntro.contains("普通话") || zh.helpVoiceControls.contains("普通话") || zh.voiceLanguageHint.contains("普通话"))
    }

    @Test
    fun uiTextCatalogLocalizesBacklogLiteralsAndFallsBackToEnglish() {
        val sample = "Reset Context"
        assertEquals(sample, uiTextFor(AppLanguage.ENGLISH, sample))
        assertEquals("重置上下文", uiTextFor(AppLanguage.CHINESE_SIMPLIFIED, sample))

        // Unknown literals should fall through to the English source text instead of rendering blank.
        assertEquals("Some future label", uiTextFor(AppLanguage.ENGLISH, "Some future label"))
        assertEquals("Some future label", uiTextFor(AppLanguage.CHINESE_SIMPLIFIED, "Some future label"))

        // Catalog hygiene: every key and translation must be non-blank.
        val blankKeys = uiChineseTranslations.filterKeys { it.isBlank() }
        val blankValues = uiChineseTranslations.filterValues { it.isBlank() }
        assertTrue(blankKeys.isEmpty(), "Blank keys in UiText catalog: $blankKeys")
        assertTrue(blankValues.isEmpty(), "Blank translations in UiText catalog: $blankValues")
    }

    @Test
    fun uiTextFormatLocalizesTemplatesAndRendersPositionalArguments() {
        // English is the identity and still binds its placeholders.
        assertEquals("3 files", uiTextFormatFor(AppLanguage.ENGLISH, "{0} files", 3))
        // Simplified Chinese uses the catalog entry and keeps the argument positions.
        assertEquals("3 个文件", uiTextFormatFor(AppLanguage.CHINESE_SIMPLIFIED, "{0} files", 3))
        // Word order is free to change: both arguments follow the localized template.
        assertEquals(
            "知识库扫描完成（3 个文件，5 个分段）。",
            uiTextFormatFor(
                AppLanguage.CHINESE_SIMPLIFIED,
                "Knowledge Vault scan completed ({0} files, {1} sections).",
                3,
                5
            )
        )
        // Unknown templates fall back to the English template with the same bindings.
        assertEquals(
            "Unknown X label",
            uiTextFormatFor(AppLanguage.CHINESE_SIMPLIFIED, "Unknown {0} label", "X")
        )
        // Unbound placeholders stay intact instead of rendering blank.
        assertEquals("a of {1}", uiTextFormatFor(AppLanguage.ENGLISH, "{0} of {1}", "a"))
    }

    @Test
    fun mascotStatusLabelsLocalizeStaticAndDynamicValues() {
        assertEquals("Ready", mascotStatusTextFor(AppLanguage.ENGLISH, "Ready"))
        assertEquals("就绪", mascotStatusTextFor(AppLanguage.CHINESE_SIMPLIFIED, "Ready"))
        assertEquals(
            "Coordinating with DeepSeek...",
            mascotStatusTextFor(AppLanguage.ENGLISH, "Coordinating with DeepSeek...")
        )
        assertEquals(
            "正在与 DeepSeek 协同…",
            mascotStatusTextFor(AppLanguage.CHINESE_SIMPLIFIED, "Coordinating with DeepSeek...")
        )
        // Unknown labels fall through unchanged.
        assertEquals("Custom label", mascotStatusTextFor(AppLanguage.CHINESE_SIMPLIFIED, "Custom label"))
    }
}
