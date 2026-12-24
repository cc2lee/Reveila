package com.reveila.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VoiceCommandTest {

    @Test
    fun keywordLabelsMapToThreeCommandsAcrossAllBrands() {
        val expected = mapOf(
            "Aegis_Listen" to VoiceCommand.LISTEN,
            "Aegin_Listen" to VoiceCommand.LISTEN,
            "Reveila_Listen" to VoiceCommand.LISTEN,
            "Aegis_Stop" to VoiceCommand.STOP,
            "Aegin_Stop" to VoiceCommand.STOP,
            "Reveila_Stop" to VoiceCommand.STOP,
            "Aegis_Resume" to VoiceCommand.RESUME,
            "Aegin_Resume" to VoiceCommand.RESUME,
            "Reveila_Resume" to VoiceCommand.RESUME
        )
        for ((label, command) in expected) {
            assertEquals(command, voiceCommandFromKeyword(label), label)
            assertEquals(command, voiceCommandFromKeyword(label.uppercase()), label)
        }
    }

    @Test
    fun bareAndLegacyWakeLabelsAreNoLongerCommands() {
        for (label in listOf(
            "Aegis", "Aegin", "Reveila",
            "Hey_Aegis", "Hey_Aegin", "Hey_Reveila",
            "OK_Aegis", "Aegis_Pause", "hello", ""
        )) {
            assertNull(voiceCommandFromKeyword(label), label)
        }
    }

    @Test
    fun pureCommandTranscriptsMatchButRequestsWithContentDoNot() {
        assertEquals(VoiceCommand.LISTEN, voiceCommandFromTranscript("Aegis listen"))
        assertEquals(VoiceCommand.STOP, voiceCommandFromTranscript("Reveila, stop!"))
        assertEquals(VoiceCommand.RESUME, voiceCommandFromTranscript("hey Aegin resume"))
        assertEquals(VoiceCommand.STOP, voiceCommandFromTranscript("Okay Aegis stop."))

        // Utterances carrying a request keep their prompt instead of being treated as a command.
        assertNull(voiceCommandFromTranscript("Aegin listen, where is Tokyo"))
        assertNull(voiceCommandFromTranscript("Resume the download"))
        assertNull(voiceCommandFromTranscript("what's the weather today"))
        assertNull(voiceCommandFromTranscript("stop"))
    }

    @Test
    fun wakeConfirmedPromptStripsResumeCommandLikeListenAndStop() {
        assertEquals("", resolveWakeConfirmedPrompt("Aegis resume"))
        assertEquals("", resolveWakeConfirmedPrompt("Reveila resume"))
        assertEquals("Where is Tokyo", resolveWakeConfirmedPrompt("Aegis resume, where is Tokyo"))
    }
}
