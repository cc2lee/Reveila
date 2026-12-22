package com.reveila.aegin.ui

import com.reveila.aegin.ui.i18n.AppLanguage
import com.reveila.aegin.ui.i18n.EnglishStrings
import com.reveila.aegin.ui.i18n.SimplifiedChineseStrings
import com.reveila.aegin.ui.i18n.VoiceLanguagePreference
import com.reveila.aegin.ui.i18n.stringsFor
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
}
