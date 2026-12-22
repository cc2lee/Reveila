package com.reveila.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HandsFreeVoiceEngineTest {

    @Test
    fun vadCalibratesNoiseFloorDetectsSpeechAndAutoStopsAfterSilence() {
        val vad = RmsSilenceVad(
            minSpeechDurationMs = 200L,
            silenceEndDurationMs = 800L,
            noSpeechTimeoutMs = 5000L
        )
        // Ambient quiet room frames
        repeat(3) {
            assertEquals(VadDecision.CONTINUE, vad.feed(0.008f, 100L))
        }
        assertFalse(vad.speechDetected)

        // 500ms of speech
        repeat(5) {
            assertEquals(VadDecision.CONTINUE, vad.feed(0.12f, 100L))
        }
        assertTrue(vad.speechDetected)

        // 700ms of silence -> not yet ended
        repeat(7) {
            assertEquals(VadDecision.CONTINUE, vad.feed(0.007f, 100L))
        }
        // Reaching 800ms of trailing silence -> END_OF_SPEECH
        assertEquals(VadDecision.END_OF_SPEECH, vad.feed(0.007f, 100L))
    }

    @Test
    fun vadAdaptsToNoisyCarCabinAndStillEndsCleanlyAfterSpeech() {
        val vad = RmsSilenceVad(
            minSpeechDurationMs = 200L,
            silenceEndDurationMs = 800L,
            noSpeechTimeoutMs = 5000L
        )
        // Steady road/engine noise around 0.09 RMS
        repeat(5) {
            assertEquals(VadDecision.CONTINUE, vad.feed(0.09f, 100L))
        }
        assertFalse(vad.speechDetected)

        // Driver speaks above road noise (~0.24 RMS) for 500ms
        repeat(5) {
            assertEquals(VadDecision.CONTINUE, vad.feed(0.24f, 100L))
        }
        assertTrue(vad.speechDetected)

        // Returns to road noise (0.09 RMS) -> should detect end of speech after 800ms
        var decision = VadDecision.CONTINUE
        repeat(8) {
            decision = vad.feed(0.09f, 100L)
        }
        assertEquals(VadDecision.END_OF_SPEECH, decision)
    }

    @Test
    fun vadTriggersNoSpeechTimeoutWhenUserStaysSilent() {
        val vad = RmsSilenceVad(
            noSpeechTimeoutMs = 2000L
        )
        var decision = VadDecision.CONTINUE
        repeat(25) {
            decision = vad.feed(0.005f, 100L)
            if (decision != VadDecision.CONTINUE) return@repeat
        }
        assertEquals(VadDecision.NO_SPEECH_TIMEOUT, decision)
        assertFalse(vad.speechDetected)
    }

    @Test
    fun speechSanitizerSummarizesTablesAndCodeBlocksAndStripsUrls() {
        val markdown = """
            Here is your summary:
            | Task | Status |
            | --- | --- |
            | Briefing | Paused |
            | Who are you | Completed |
            Check [docs](https://example.com/docs) or https://example.com/raw
            ```kotlin
            val x = 42
            ```
            **Bottom line:** Everything looks good.
        """.trimIndent()

        val spoken = SpeechTextSanitizer.sanitize(markdown)
        assertTrue(spoken.contains("table with the details on screen"))
        assertTrue(spoken.contains("code block on screen"))
        assertTrue(spoken.contains("docs"))
        assertFalse(spoken.contains("https://"))
        assertFalse(spoken.contains("|"))
        assertFalse(spoken.contains("```"))
        assertTrue(spoken.contains("Bottom line: Everything looks good."))
    }

    @Test
    fun streamingSentenceChunkerEmitsSentencesIncrementallyAndFlushesTail() {
        val chunker = StreamingSentenceChunker()

        // Partial first sentence — nothing emitted yet
        assertTrue(chunker.pollCompletedSentences("Good morning, here is").isEmpty())

        // First sentence finishes, second still streaming
        val batch1 = chunker.pollCompletedSentences("Good morning, here is today's weather. It will be sunny and")
        assertEquals(listOf("Good morning, here is today's weather."), batch1)

        // Second sentence finishes with trailing newline
        val batch2 = chunker.pollCompletedSentences(
            "Good morning, here is today's weather. It will be sunny and warm all afternoon.\nBring sunglasses"
        )
        assertEquals(listOf("It will be sunny and warm all afternoon."), batch2)

        // Flush tail on completion
        val tail = chunker.flushRemaining(
            "Good morning, here is today's weather. It will be sunny and warm all afternoon.\nBring sunglasses"
        )
        assertEquals(listOf("Bring sunglasses"), tail)
    }

    @Test
    fun streamingSentenceChunkerHoldsBackUnclosedCodeBlock() {
        val chunker = StreamingSentenceChunker()
        val partialCode = "Here is a snippet.\n```kotlin\nprintln(\"hi\")"
        assertTrue(chunker.pollCompletedSentences(partialCode).isEmpty())

        val closed = "$partialCode\n```\nDone!"
        val chunks = chunker.pollCompletedSentences(closed) + chunker.flushRemaining(closed)
        val joined = chunks.joinToString(" ")
        assertTrue(joined.contains("Here is a snippet."))
        assertTrue(joined.contains("code block on screen"))
        assertTrue(joined.contains("Done!"))
    }

    @Test
    fun exitCommandRecognizerMatchesNaturalPhrasesOnly() {
        assertTrue(isHandsFreeExitCommand("Stop hands-free."))
        assertTrue(isHandsFreeExitCommand("exit hands free"))
        assertTrue(isHandsFreeExitCommand("Stop listening!"))
        assertTrue(isHandsFreeExitCommand("That's all for now."))
        assertFalse(isHandsFreeExitCommand("Can you tell me how to stop a background task?"))
        assertFalse(isHandsFreeExitCommand("What's in the news?"))
    }

    @Test
    fun bargeInDetectorCalibratesTtsEchoFloorAndTriggersOnNormalUserSpeech() {
        val detector = BargeInDetector(
            isHeadsetMode = false,
            startupGraceMs = 300L,
            ttsAudioSettleMs = 100L,
            speechThreshold = 0.085f,
            requiredSustainedSpeechMs = 220L,
            allowedBriefDipMs = 120L
        )
        // 500ms of pre-TTS synthesis silence before TTS AudioTrack actually starts playing
        repeat(5) {
            assertFalse(detector.feed(0.004f, 100L, isTtsOutputActive = false))
        }
        // TTS starts playing: 100ms settle + 300ms echo-peak calibration measuring residual TTS echo (~0.06 RMS)
        repeat(4) {
            assertFalse(detector.feed(0.06f, 100L, isTtsOutputActive = true))
        }
        // Continued bursty TTS echo (alternating pauses 0.015 and syllables 0.075) -> must NOT self-trigger!
        repeat(6) { idx ->
            val echo = if (idx % 2 == 0) 0.075f else 0.015f
            assertFalse(detector.feed(echo, 100L, isTtsOutputActive = true))
        }
        assertFalse(detector.triggered)

        // Brief click (100ms) followed by echo -> resets and does not trigger
        assertFalse(detector.feed(0.24f, 100L, isTtsOutputActive = true))
        assertFalse(detector.feed(0.03f, 100L, isTtsOutputActive = true))
        assertFalse(detector.feed(0.03f, 100L, isTtsOutputActive = true))
        assertFalse(detector.triggered)

        // Normal user voice (~0.18 RMS) over TTS for ~250ms with a brief 50ms syllable dip -> triggers barge-in!
        assertFalse(detector.feed(0.18f, 100L, isTtsOutputActive = true))
        assertFalse(detector.feed(0.04f, 50L, isTtsOutputActive = true))
        assertFalse(detector.feed(0.18f, 100L, isTtsOutputActive = true))
        assertTrue(detector.feed(0.19f, 100L, isTtsOutputActive = true))
        assertTrue(detector.triggered)
    }

    @Test
    fun bargeInDetectorHeadsetModeTriggersQuicklyAtConversationalVolume() {
        val detector = BargeInDetector(isHeadsetMode = true)
        // 200ms startup grace in quiet headset mic
        repeat(2) {
            assertFalse(detector.feed(0.006f, 100L, isTtsOutputActive = true))
        }
        // Conversational voice (~0.07 RMS) sustained 200ms -> triggers immediately
        assertFalse(detector.feed(0.07f, 100L, isTtsOutputActive = true))
        assertTrue(detector.feed(0.07f, 100L, isTtsOutputActive = true))
        assertTrue(detector.triggered)
    }

    @Test
    fun silenceTrackerIgnoresRapidSpuriousNoMatchAndWaitsForSustainedSilence() {
        val tracker = HandsFreeSilenceTracker(
            openMicMinCycles = 6,
            openMicMaxSilenceMs = 45_000L,
            wakeWordMinCycles = 30,
            wakeWordMaxSilenceMs = 300_000L,
            minValidCycleMs = 1_800L
        )
        var now = 10_000L

        // Two rapid spurious ERROR_NO_MATCH aborts (< 1.8s) right after barge-in -> must NOT count or pause
        assertFalse(tracker.recordTimeout(nowMs = now + 1_200L, cycleStartedAtMs = now, isWakeWordIdle = false))
        assertEquals(0, tracker.consecutiveValidTimeouts)
        now += 1_700L
        assertFalse(tracker.recordTimeout(nowMs = now + 1_500L, cycleStartedAtMs = now, isWakeWordIdle = false))
        assertEquals(0, tracker.consecutiveValidTimeouts)

        // Two normal 5s silence timeouts (~10s total) -> previously paused here; must keep listening!
        now += 2_000L
        repeat(2) {
            assertFalse(tracker.recordTimeout(nowMs = now + 5_000L, cycleStartedAtMs = now, isWakeWordIdle = false))
            now += 5_500L
        }
        assertEquals(2, tracker.consecutiveValidTimeouts)

        // Continue silent cycles until both >= 6 valid cycles AND >= 45s elapsed -> pauses cleanly
        var paused = false
        repeat(10) {
            if (!paused) {
                paused = tracker.recordTimeout(nowMs = now + 5_000L, cycleStartedAtMs = now, isWakeWordIdle = false)
                now += 5_500L
            }
        }
        assertTrue(paused)

        // Reset clears state
        tracker.reset()
        assertEquals(0, tracker.consecutiveValidTimeouts)
    }

    @Test
    fun wakeWordMatcherRecognizesAegisReveilaAeginAndIgnoresSideChatter() {
        // Direct address with prompt
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's in the news?"),
            matchHandsFreeWakeWord("Aegin, what's in the news?")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my reminders"),
            matchHandsFreeWakeWord("Hey Aegis check my reminders")
        )
        // Common Android STT phonetic renderings across natural pronunciations of Aegin
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Summarize my latest statement"),
            matchHandsFreeWakeWord("Hey Agent, summarize my latest statement")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's the weather today?"),
            matchHandsFreeWakeWord("Again, what's the weather today?")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my schedule"),
            matchHandsFreeWakeWord("Aiden check my schedule")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's the stock price right now?"),
            matchHandsFreeWakeWord("Aiken what's the stock price right now?")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Who are you?"),
            matchHandsFreeWakeWord("A.G., who are you?")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Stop hands-free"),
            matchHandsFreeWakeWord("Aegis stop hands-free")
        )
        // Wake word only (including dotted abbreviations)
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Hey Aegin!"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Aegis."))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("A.G."))
        // Dropped "Aegi" / "Edgy" short aliases should not false-trigger ordinary speech
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Edgy design for the website"))

        // Side conversation with passenger & partial-prefix false positives -> ignored!
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Can you hand me the water bottle?"))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Take the next exit on the right."))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Can you say that again?"))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("A great movie tonight"))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Hey guys, what's up?"))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Agenda for tomorrow morning"))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Agile planning meeting"))
    }

    @Test
    fun selectBestWakeWordCandidatePicksMatchingNBestHypothesis() {
        val candidates = listOf(
            "Eigen what's in the news",
            "Aegin what's in the news",
            "Agin what's in the news"
        )
        assertEquals("Aegin what's in the news", selectBestWakeWordCandidate(candidates))

        val sideChatter = listOf("Let's grab coffee", "Let's get coffee")
        assertEquals("Let's grab coffee", selectBestWakeWordCandidate(sideChatter))
    }

    @Test
    fun stripNonSpeechTranscriptArtifactsFiltersWhisperNoiseHallucinations() {
        assertEquals("", stripNonSpeechTranscriptArtifacts("[Music]"))
        assertEquals("", stripNonSpeechTranscriptArtifacts("[SOUND]"))
        assertEquals("", stripNonSpeechTranscriptArtifacts("  [BLANK_AUDIO] (wind blowing) ♪  "))
        assertEquals(
            "Hey Aegin, what's the weather?",
            stripNonSpeechTranscriptArtifacts("[Music] Hey Aegin, what's the weather?")
        )
    }
    @Test
    fun chunkerContinuesAfterSpokenTextWhenFinalReplyDiffersFromStream() {
        val chunker = StreamingSentenceChunker()
        val spoken = chunker.pollCompletedSentences("Your card ending 4242 is active. It renews in May. ")
        assertTrue(spoken.isNotEmpty())
        // Final authoritative reply has a redaction earlier in the text plus a new last sentence.
        val rest = chunker.flushRemaining("Your card ending [REDACTED] is active. It renews in May. Anything else?")
        // The last streamed sentence was still held back (end of stream), so it is spoken now with the new one.
        assertEquals(listOf("It renews in May. Anything else?"), rest)
    }

    @Test
    fun chunkerDoesNotRepeatWhenFinalReplyIsUnrelated() {
        val chunker = StreamingSentenceChunker()
        chunker.pollCompletedSentences("The weather is sunny and warm today. ")
        assertTrue(chunker.flushRemaining("Completely different final wording here.").isEmpty())
    }
    @Test
    fun sanitizerDropsConfidenceScores() {
        assertEquals("Anything else?", SpeechTextSanitizer.sanitize("Confidence: 0.99. Anything else?"))
        assertEquals("Tokyo is the capital.", SpeechTextSanitizer.sanitize("Tokyo is the capital.\n**Confidence score:** 95%"))
        assertEquals("I am confident about this.", SpeechTextSanitizer.sanitize("I am confident about this."))
    }
    @Test
    fun contextualAliasesWorkOnlyAfterCallWord() {
        for (alias in listOf("aging", "agent", "Aegean", "Asian")) {
            for (call in listOf("hey", "ok", "okay", "listen")) {
                assertEquals(
                    WakeWordMatch.MatchedWithPrompt("Set a timer"),
                    matchHandsFreeWakeWord("$call $alias, set a timer"),
                    "$call $alias"
                )
            }
            assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Hey $alias"))
            // Never on their own: ordinary sentences must not activate Aegin.
            assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("$alias food is great"))
            assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Tell $alias friends hello"))
        }
        assertEquals(WakeWordMatch.MatchedWithPrompt("What's the weather"), matchHandsFreeWakeWord("Listen Aegin what's the weather"))
    }
    @Test
    fun matchesWindowsDictationSpellingOfAegin() {
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("And what is the capital of Japan"),
            matchHandsFreeWakeWord("a e.g. and what is the capital of Japan")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("A E.G."))
    }

    @Test
    fun utteranceEndpointerTracksSilenceProgressAndUsesFasterNeuralWindow() {
        val ep = UtteranceEndpointer(onsetMs = 120L, endSilenceMs = 1000L, neuralEndSilenceMs = 600L, minSpeechMs = 200L)
        // Calibrate quiet floor
        assertEquals(UtteranceEndpointer.Event.NONE, ep.feedVoicing(false, 0.005f, 40L))
        assertEquals(0f, ep.silenceProgress)

        // Start speech (120ms onset + 120ms more speech = 240ms >= 200ms)
        var started = false
        repeat(6) {
            if (ep.feedVoicing(true, 0.12f, 40L) == UtteranceEndpointer.Event.SPEECH_START) started = true
        }
        assertTrue(started)
        assertEquals(0f, ep.silenceProgress)

        // 300ms of silence -> ~0.5 progress against 600ms neural window
        repeat(7) {
            assertEquals(UtteranceEndpointer.Event.NONE, ep.feedVoicing(false, 0.005f, 40L))
        }
        assertTrue(ep.silenceProgress in 0.4f..0.55f, "expected ~0.47 progress, got ${ep.silenceProgress}")

        // Finish remaining 320ms -> SPEECH_END before the 1000ms energy window
        var ended = false
        repeat(9) {
            if (ep.feedVoicing(false, 0.005f, 40L) == UtteranceEndpointer.Event.SPEECH_END) {
                ended = true
                return@repeat
            }
        }
        assertTrue(ended, "expected neural window to end speech at 600ms")
        assertEquals(0f, ep.silenceProgress)
    }

    @Test
    fun streamingSentenceChunkerEmitsLongOpeningClauseEarly() {
        val chunker = StreamingSentenceChunker()
        // Short comma fragment (< 38 chars) still held so TTS stays natural
        assertTrue(chunker.pollCompletedSentences("Sure, let me check").isEmpty())
        // Longer natural opening clause (>= 38 chars before comma) emits early for lower TTFS
        val first = chunker.pollCompletedSentences(
            "Sure thing, let me check the full schedule for your afternoon, and then I will"
        )
        assertEquals(listOf("Sure thing, let me check the full schedule for your afternoon,"), first)
        // Subsequent clauses still wait for sentence boundaries so normal pacing is preserved
        assertTrue(
            chunker.pollCompletedSentences(
                "Sure thing, let me check the full schedule for your afternoon, and then I will summarize the top items, including"
            ).isEmpty()
        )
    }

    @Test
    fun matchesEmpiricallyObservedAndroidAndWindowsSttSpellingsOfAegin() {
        // Real S23 Ultra Android SODA logs
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's the weather of today"),
            matchHandsFreeWakeWord("vegan what's the weather of today")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's the capital of China"),
            matchHandsFreeWakeWord("bacon what's the capital of China")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's the distance between the Earth and the Moon"),
            matchHandsFreeWakeWord("Aiken what's the distance between the Earth and the Moon")
        )
        // Real Windows System.Speech probe outputs
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What is the weather today"),
            matchHandsFreeWakeWord("AEG and what is the weather today")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("Agee and what time is it")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my calendar"),
            matchHandsFreeWakeWord("page in check my calendar")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my calendar"),
            matchHandsFreeWakeWord("page and check my calendar")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("AEG what time is it")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Checked my calendar"),
            matchHandsFreeWakeWord("AG checked my calendar")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("The gent"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Pagenet"))

        // KWS-confirmed 2-word Windows prefixes strip cleanly
        assertEquals("What is the weather today", resolveWakeConfirmedPrompt("E.g. and what is the weather today"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("Each and what time is it"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("The Aegean what time is it"))
        assertEquals("What's the weather", resolveWakeConfirmedPrompt("Asian what's the weather"))
        assertEquals("", resolveWakeConfirmedPrompt("Each and"))

        // "Reveila" wake word & phonetic variants
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it?"),
            matchHandsFreeWakeWord("Reveila, what time is it?")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my schedule"),
            matchHandsFreeWakeWord("Hey Reveila check my schedule")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Reveila"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Hey Reveila!"))
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("Rebel at what time is it")
        )
        assertTrue(isHandsFreeExitCommand("Goodbye Reveila"))

        // "Hey Aegis" / "Aegis" (both EE-jis and AY-jis pronunciations + Windows STT variants)
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it?"),
            matchHandsFreeWakeWord("Hey Aegis, what time is it?")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my reminders"),
            matchHandsFreeWakeWord("Aegis check my reminders")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Hey Aegis!"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("A aegis"))
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("AEG is what time is it")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("AG's what time is it")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Set a timer"),
            matchHandsFreeWakeWord("Hey ages, set a timer")
        )
        // "Ages" alone must NOT trigger ordinary sentences
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Ages ago we visited Rome"))
        assertTrue(isHandsFreeExitCommand("Goodbye Aegis"))
        // Newly observed Zipformer/STT spellings (including S23 Ultra Android SODA logs)
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("Hey egys what time is it")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check the weather"),
            matchHandsFreeWakeWord("Ravela check the weather")
        )
        assertEquals("What time is it", resolveWakeConfirmedPrompt("Egy and what time is it"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("okay atheist"))
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("okay atheist what time is it")
        )
        // Direct STT wake-word aliases: Agents (Aegis), Aiden (Aegin), Revela (Reveila)
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Agents"))
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("Agents, what time is it")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Aiden"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Aidan"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Ayden"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Aydan"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Aden"))
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("Check my schedule"),
            matchHandsFreeWakeWord("Hey Aiden, check my schedule")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("Ayden, what time is it")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What time is it"),
            matchHandsFreeWakeWord("Aden what time is it")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Revela"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("Ravela"))
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("What's the weather"),
            matchHandsFreeWakeWord("Revela, what's the weather")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("hey agents"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("hi Egypt"))
        assertEquals("", resolveWakeConfirmedPrompt("okay atheist"))
        assertEquals("", resolveWakeConfirmedPrompt("hey agents"))
        assertEquals("", resolveWakeConfirmedPrompt("Agents"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("Agents what time is it"))
        assertEquals("", resolveWakeConfirmedPrompt("Aiden"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("Aiden what time is it"))
        assertEquals("", resolveWakeConfirmedPrompt("Revela"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("Revela what time is it"))
        assertEquals("", resolveWakeConfirmedPrompt("hi Egypt"))
        assertEquals("", resolveWakeConfirmedPrompt("the ages"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("the ages what time is it"))
        // Bare contextual words must NOT trigger ordinary sentences
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Atheist philosophers wrote about this"))
        assertEquals(WakeWordMatch.NoMatch, matchHandsFreeWakeWord("Egypt is in Africa"))
    }

    @Test
    fun wakeConfirmedPromptStripsStopAndListenCommandsCleanly() {
        assertEquals("", resolveWakeConfirmedPrompt("Aegis stop"))
        assertEquals("", resolveWakeConfirmedPrompt("Aegis listen"))
        assertEquals("", resolveWakeConfirmedPrompt("stop"))
        assertEquals("", resolveWakeConfirmedPrompt("listen"))
        assertEquals("Where is Tokyo", resolveWakeConfirmedPrompt("Aegis listen, where is Tokyo"))
        assertEquals("What time is it", resolveWakeConfirmedPrompt("listen what time is it"))
        assertEquals("Tell me about Japan", resolveWakeConfirmedPrompt("Aegis stop, tell me about Japan"))
    }

    @Test
    fun loudspeakerVoiceRecognitionBargeInTriggersWithoutSelfEcho() {
        val detector = BargeInDetector(
            isHeadsetMode = false,
            startupGraceMs = 400L,
            speechThreshold = 0.035f,
            echoBaselineMultiplier = 1.6f,
            echoBaselineMargin = 0.018f,
            requiredSustainedSpeechMs = 160L
        )
        // TTS active on VOICE_RECOGNITION with low hardware-suppressed echo (~0.002-0.010 RMS)
        repeat(20) { idx ->
            val echo = if (idx % 3 == 0) 0.010f else 0.003f
            assertFalse(detector.feed(echo, 40L, isTtsOutputActive = true))
        }
        assertFalse(detector.triggered)
        // User speaks over TTS at conversational VOICE_RECOGNITION level (~0.055 RMS) for 160ms -> triggers!
        repeat(3) { assertFalse(detector.feed(0.055f, 40L, isTtsOutputActive = true)) }
        assertTrue(detector.feed(0.055f, 40L, isTtsOutputActive = true))
        assertTrue(detector.triggered)
    }

    @Test
    fun personalWakeWordAdapterEnrollsPassivelyAdaptsPersistsAndProtectsStopPhrases() {
        PersonalWakeWordAdapter.clearAll()
        try {
            val vocab = setOf("▁HE", "Y", "▁HA", "▁A", "J", "US", "▁E", "G", "IS", "▁TH", "E", "▁OKAY", "▁NO", "▁Z", "O", "R", "K")
            // Rejects invalid tokens outside tokens.txt (JNI safety)
            val invalid = PersonalWakeWordAdapter.enrollFromRecognizerTokens(
                rawTokens = listOf(" NOPE", "BAD"),
                validTokens = vocab,
                targetLabel = "Hey_Aegis"
            )
            assertFalse(invalid.accepted)

            // Rejects common stop phrases
            val stop = PersonalWakeWordAdapter.enrollFromRecognizerTokens(
                rawTokens = listOf(" OKAY"),
                validTokens = vocab,
                targetLabel = "Hey_Aegis"
            )
            assertFalse(stop.accepted)

            // Enrolls non-native pronunciation ("HAY AJUS") converting space -> U+2581
            val enrolled = PersonalWakeWordAdapter.enrollFromRecognizerTokens(
                rawTokens = listOf(" HA", "Y", " A", "J", "US"),
                validTokens = vocab,
                targetLabel = "Hey_Aegis"
            )
            assertTrue(enrolled.accepted)
            assertTrue(enrolled.newlyAdded)
            assertEquals("▁HA Y ▁A J US", enrolled.bpeSequence)
            assertEquals("HAY AJUS", enrolled.heardText)

            // Learned STT alias immediately matches in matchHandsFreeWakeWord
            assertEquals(
                WakeWordMatch.MatchedWithPrompt("What time is it"),
                matchHandsFreeWakeWord("hay ajus what time is it")
            )

            // Passive observation requires 2 sightings for non-anchored words, then promotes
            val obs1 = PersonalWakeWordAdapter.observeConfirmedWakeTokens(
                rawTokens = listOf(" Z", "O", "R", "K"),
                validTokens = vocab,
                spottedLabel = "Reveila",
                builtInBpeKeys = emptySet()
            )
            assertFalse(obs1.newlyAdded)
            val obs2 = PersonalWakeWordAdapter.observeConfirmedWakeTokens(
                rawTokens = listOf(" Z", "O", "R", "K"),
                validTokens = vocab,
                spottedLabel = "Reveila",
                builtInBpeKeys = emptySet()
            )
            assertTrue(obs2.newlyAdded)

            // Round-trip serialization + KWS string export
            val serialized = PersonalWakeWordAdapter.exportSerialized()
            val extraKws = PersonalWakeWordAdapter.buildExtraKwsString(vocab)
            assertTrue(extraKws.contains("▁HA Y ▁A J US :2.2 #0.16 @Hey_Aegis"))
            assertTrue(extraKws.contains("▁Z O R K :2.0 #0.18 @Reveila"))

            PersonalWakeWordAdapter.clearAll()
            assertEquals(0, PersonalWakeWordAdapter.learnedCount())
            PersonalWakeWordAdapter.loadSerialized(serialized, vocab)
            assertEquals(2, PersonalWakeWordAdapter.learnedCount())
        } finally {
            PersonalWakeWordAdapter.clearAll()
        }
    }

    @Test
    fun mandarinVoiceLanguageChunkingSanitizationWakeWordsAndExitCommandsWork() {
        assertTrue(containsCjk("你好，世界"))
        assertFalse(containsCjk("Hello, world!"))
        assertEquals(VoiceLanguage.MANDARIN, VoiceLanguage.fromCode("zh-CN"))
        assertEquals(VoiceLanguage.AUTO, VoiceLanguage.fromCode("auto"))
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.fromCode(null))

        // CJK streaming chunker splits on 。！？ without trailing spaces
        val chunker = StreamingSentenceChunker()
        val first = chunker.pollCompletedSentences("今天北京天气晴朗，气温二十二度。明天可能会有小雨")
        assertEquals(listOf("今天北京天气晴朗，气温二十二度。"), first)
        val second = chunker.pollCompletedSentences("今天北京天气晴朗，气温二十二度。明天可能会有小雨，记得带伞！出门小心")
        assertEquals(listOf("明天可能会有小雨，记得带伞！"), second)
        val rest = chunker.flushRemaining("今天北京天气晴朗，气温二十二度。明天可能会有小雨，记得带伞！出门小心")
        assertEquals(listOf("出门小心"), rest)

        // Mandarin sanitization produces Chinese summaries for code/tables and keeps brand names intact
        val md = """
            这里是分析结果：
            | 项目 | 状态 |
            | --- | --- |
            | 汇报 | 完成 |
            ```python
            print("hello")
            ```
            Aegis 已为你准备好摘要。
        """.trimIndent()
        val spoken = SpeechTextSanitizer.sanitize(md, VoiceLanguage.MANDARIN)
        assertTrue(spoken.contains("屏幕上已附上表格详情。"))
        assertTrue(spoken.contains("屏幕上已附上代码块。"))
        assertTrue(spoken.contains("Aegis"))
        assertFalse(spoken.contains("Eejis"))

        // Mandarin greetings & phonetic wake words
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("今天天气怎么样？"),
            matchHandsFreeWakeWord("你好 Aegis，今天天气怎么样？")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("帮我总结一下今天的日程"),
            matchHandsFreeWakeWord("艾吉斯，帮我总结一下今天的日程")
        )
        assertEquals(
            WakeWordMatch.MatchedWithPrompt("今天天气怎么样"),
            matchHandsFreeWakeWord("艾吉斯今天天气怎么样")
        )
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("你好小盾"))
        assertEquals(WakeWordMatch.WakeWordOnly, matchHandsFreeWakeWord("瑞维拉"))

        // Mandarin exit commands
        assertTrue(isHandsFreeExitCommand("停止语音"))
        assertTrue(isHandsFreeExitCommand("退出语音模式。"))
        assertTrue(isHandsFreeExitCommand("再见！"))
        assertFalse(isHandsFreeExitCommand("帮我查一下如何停止后台任务"))

        // Wake-confirmed Mandarin prompts have no spaces and must NEVER be discarded as single-word wake words
        assertEquals("小米手机是如何下载软件的", resolveWakeConfirmedPrompt("小米手机是如何下载软件的"))
        assertEquals("你听得懂中文吗", resolveWakeConfirmedPrompt("你听得懂中文吗"))
        assertEquals("月亮和地球有多远", resolveWakeConfirmedPrompt("月亮和地球有多远"))
        assertEquals("今天天气怎么样？", resolveWakeConfirmedPrompt("你好 Aegis，今天天气怎么样？"))
        assertEquals("今天天气怎么样", resolveWakeConfirmedPrompt("艾吉斯今天天气怎么样"))
        assertEquals("", resolveWakeConfirmedPrompt("艾吉斯"))
        assertEquals("", resolveWakeConfirmedPrompt("你好小盾"))
    }
}