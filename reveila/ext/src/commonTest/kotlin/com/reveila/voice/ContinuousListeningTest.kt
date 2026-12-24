package com.reveila.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContinuousListeningTest {

    private fun UtteranceEndpointer.run(level: Float, ms: Long, frameMs: Long = 20L): List<UtteranceEndpointer.Event> {
        val events = mutableListOf<UtteranceEndpointer.Event>()
        var t = 0L
        while (t < ms) {
            val e = feed(level, frameMs)
            if (e != UtteranceEndpointer.Event.NONE) events.add(e)
            t += frameMs
        }
        return events
    }

    @Test
    fun detectsOnsetAndConversationalEnd() {
        val ep = UtteranceEndpointer()
        assertTrue(ep.run(0.01f, 2000).isEmpty(), "steady room noise must not start an utterance")
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_START), ep.run(0.2f, 400))
        // A mid-thought pause shorter than the end-silence window keeps the utterance open.
        assertTrue(ep.run(0.01f, 900).isEmpty())
        assertTrue(ep.run(0.2f, 600).isEmpty())
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_END), ep.run(0.01f, 2000))
    }

    @Test
    fun briefClickIsIgnoredAndShortBlipIsTooShort() {
        val ep = UtteranceEndpointer()
        ep.run(0.01f, 1000)
        assertTrue(ep.run(0.3f, 100).isEmpty(), "100ms click is below the onset window")
        ep.run(0.01f, 500)
        ep.forceStart()
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_END), ep.run(0.01f, 2000), "forceStart counts as speech")
        val ep2 = UtteranceEndpointer(minSpeechMs = 400L)
        ep2.run(0.01f, 1000)
        val ev = ep2.run(0.2f, 200) + ep2.run(0.01f, 2000)
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_START, UtteranceEndpointer.Event.TOO_SHORT), ev)
    }

    @Test
    fun noiseFloorAdaptsToLouderEnvironment() {
        val ep = UtteranceEndpointer()
        ep.run(0.05f, 4000) // road noise
        assertTrue(ep.noiseFloor > 0.04f)
        assertTrue(ep.run(0.07f, 1000).isEmpty(), "slightly louder road noise is not speech")
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_START), ep.run(0.3f, 300))
    }

    @Test
    fun maxLengthEndsRunawayUtterance() {
        val ep = UtteranceEndpointer(maxUtteranceMs = 2000L)
        ep.run(0.01f, 500)
        val ev = ep.run(0.3f, 2100)
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_START, UtteranceEndpointer.Event.MAX_LENGTH), ev)
    }

    @Test
    fun wakeConfirmedPromptStripsKnownAndMisheardWakeWords() {
        assertEquals("What's the weather", resolveWakeConfirmedPrompt("Aegin what's the weather"))
        assertEquals("What's the weather tonight", resolveWakeConfirmedPrompt("bacon what's the weather tonight"))
        assertEquals("How old are you", resolveWakeConfirmedPrompt("Pagan, how old are you"))
        assertEquals("How old are you", resolveWakeConfirmedPrompt("zorgan how old are you"))
        // Pre-roll did not contain the wake word: keep the request intact.
        assertEquals("what's the weather tonight", resolveWakeConfirmedPrompt("what's the weather tonight"))
        assertEquals("Turn on the lights", resolveWakeConfirmedPrompt("Turn on the lights"))
        // Only the wake word.
        assertEquals("", resolveWakeConfirmedPrompt("Aegin"))
        assertEquals("", resolveWakeConfirmedPrompt("Megan"))
        assertEquals("", resolveWakeConfirmedPrompt(""))
        // Greeting + misheard wake word, alone or before a request.
        assertEquals("", resolveWakeConfirmedPrompt("hey 80"))
        // Contextual aliases the recognizer uses for "Aegin".
        assertEquals("Set a timer", resolveWakeConfirmedPrompt("Asian set a timer"))
        assertEquals("Set a timer", resolveWakeConfirmedPrompt("listen agent, set a timer"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("Aegean what time is it"))
        // Alternate pronunciations: AY-jen / AY-gen.
        assertEquals("Set a timer", resolveWakeConfirmedPrompt("Aejen set a timer"))
        assertEquals("Set a timer", resolveWakeConfirmedPrompt("aegen, set a timer"))
        assertEquals("", resolveWakeConfirmedPrompt("Ajen"))
        assertEquals("What's the weather for tonight", resolveWakeConfirmedPrompt("hi Hagen what's the weather for tonight"))
        assertEquals("What's the weather", resolveWakeConfirmedPrompt("hey what's the weather"))
    }

    @Test
    fun wakeConfirmedPromptDropsMisheardListenCommandButKeepsRealRequests() {
        // The wake command itself caught by the piped OS STT ("Reveila Listen" → "ravela Lisa" / "Kayla Lisa")
        // must never be submitted as the user's prompt.
        assertEquals("", resolveWakeConfirmedPrompt("ravela Lisa"))
        assertEquals("", resolveWakeConfirmedPrompt("Kayla Lisa"))
        assertEquals("", resolveWakeConfirmedPrompt("reveila listen"))
        assertEquals("", resolveWakeConfirmedPrompt("Aegin listen"))
        assertEquals("", resolveWakeConfirmedPrompt("agent stop"))
        assertEquals("", resolveWakeConfirmedPrompt("kayla resume"))
        // Stacked remnant + real request: drop the remnant, keep the request.
        assertEquals(
            "What is the tallest mountain on Earth",
            resolveWakeConfirmedPrompt("ravela Lisa what is the tallest mountain on Earth")
        )
        // Genuine two-word requests starting with a common utterance starter are kept.
        assertEquals("Call Lisa", resolveWakeConfirmedPrompt("Call Lisa"))
        assertEquals("Tell Lisa", resolveWakeConfirmedPrompt("Tell Lisa"))
    }
    @Test
    fun neuralVoicingDrivesSegmentationRegardlessOfLoudness() {
        val ep = UtteranceEndpointer()
        fun run(speech: Boolean, rms: Float, ms: Long): List<UtteranceEndpointer.Event> {
            val out = mutableListOf<UtteranceEndpointer.Event>()
            var t = 0L
            while (t < ms) {
                val e = ep.feedVoicing(speech, rms, 20L)
                if (e != UtteranceEndpointer.Event.NONE) out.add(e)
                t += 20L
            }
            return out
        }
        // Loud non-speech (e.g. road noise / music) never starts an utterance when the neural VAD says no speech.
        assertTrue(run(false, 0.4f, 2000).isEmpty())
        // Quiet speech is still detected.
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_START), run(true, 0.02f, 400))
        assertEquals(listOf(UtteranceEndpointer.Event.SPEECH_END), run(false, 0.4f, 1800))
    }
}