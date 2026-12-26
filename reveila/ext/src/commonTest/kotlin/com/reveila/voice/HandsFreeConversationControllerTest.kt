package com.reveila.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HandsFreeConversationControllerTest {

    private class FakeVoicePlatform(
        override val isWakeWordKwsAvailable: Boolean = false,
        override val isHeadsetConnected: Boolean = false,
        private val continuousSupported: Boolean = false
    ) : VoicePlatform {
        override val isVoiceInputSupported: Boolean = true
        override val isTtsSupported: Boolean = true
        override val isWhisperLocalAvailable: Boolean = false
        override val isOsSpeechRecognizerAvailable: Boolean = true
        override val isVoiceBargeInSupported: Boolean = false

        val spokenSentences = mutableListOf<String>()
        var pendingSpeakDone: (() -> Unit)? = null
        var stopSpeakingCalls = 0
        var handsFreeActive = false
        var audioFocusLostCb: (() -> Unit)? = null
        var playbackFocusActive = false
        var playbackFocusLostCb: (() -> Unit)? = null
        var listeningStarts = 0
        var activeLanguage: VoiceLanguage = VoiceLanguage.ENGLISH
        val continuousModesStarted = mutableListOf<ContinuousListenMode>()
        var continuousListener: ContinuousListeningListener? = null

        override fun setVoiceLanguage(language: VoiceLanguage) {
            activeLanguage = language
        }

        override fun isContinuousListeningSupported(mode: ContinuousListenMode): Boolean = continuousSupported

        override fun startContinuousListening(mode: ContinuousListenMode, listener: ContinuousListeningListener) {
            continuousModesStarted.add(mode)
            continuousListener = listener
        }

        override fun startListening(
            mode: VoiceCaptureMode,
            autoStopOnSilence: Boolean,
            preferWakeWordCandidate: Boolean,
            onPartial: (String) -> Unit,
            onFinal: (String) -> Unit,
            onAudioRecorded: (wavFilePath: String) -> Unit,
            onNoSpeechTimeout: () -> Unit,
            onError: (String) -> Unit,
            onRmsLevel: (Float) -> Unit,
            onStatusUpdate: (String) -> Unit
        ) {
            listeningStarts++
        }

        override fun stopListening() {}
        override fun cancelListening() {}

        override fun speak(text: String, onDone: () -> Unit) {
            spokenSentences.add(text)
            pendingSpeakDone = onDone
        }

        override fun speakQueued(text: String, onAllDone: () -> Unit) {
            spokenSentences.add(text)
            pendingSpeakDone = onAllDone
        }

        override fun stopSpeaking() {
            stopSpeakingCalls++
        }

        override fun setHandsFreeActive(active: Boolean, onAudioFocusLost: () -> Unit) {
            handsFreeActive = active
            audioFocusLostCb = if (active) onAudioFocusLost else null
        }

        override fun setPlaybackAudioFocusActive(active: Boolean, onAudioFocusLost: () -> Unit) {
            playbackFocusActive = active
            playbackFocusLostCb = if (active) onAudioFocusLost else null
        }

        class BargeMonitor(
            val requireWakeWord: Boolean,
            val onBargeInDetected: () -> Unit,
            val onWakeWordDetected: (String) -> Unit,
            val onRmsLevel: (Float) -> Unit
        )

        var bargeMonitor: BargeMonitor? = null
        var bargeMonitorStarts = 0
        var bargeMonitorStops = 0

        override fun startBargeInMonitor(
            requireWakeWord: Boolean,
            onBargeInDetected: () -> Unit,
            onWakeWordDetected: (String) -> Unit,
            onRmsLevel: (Float) -> Unit
        ) {
            bargeMonitorStarts++
            bargeMonitor = BargeMonitor(requireWakeWord, onBargeInDetected, onWakeWordDetected, onRmsLevel)
        }

        override fun stopBargeInMonitor() {
            bargeMonitorStops++
            bargeMonitor = null
        }

        var headsetListener: ((Boolean) -> Unit)? = null

        override fun setHeadsetConnectionListener(listener: ((Boolean) -> Unit)?) {
            headsetListener = listener
        }

        @Volatile var recoverListeningCalls = 0
        val diagMessages = mutableListOf<String>()

        override fun logVoiceDiag(message: String) {
            diagMessages.add(message)
        }

        override fun recoverListeningAudio() {
            recoverListeningCalls++
        }

        /** Simulates the keyword spotter hitting [keyword] and the monitor reporting barge-in. */
        fun spotCommand(keyword: String) {
            val monitor = bargeMonitor ?: error("No barge-in / command monitor is armed")
            monitor.onWakeWordDetected(keyword)
            monitor.onBargeInDetected()
        }

        fun completeCurrentUtterance() {
            val cb = pendingSpeakDone
            pendingSpeakDone = null
            cb?.invoke()
        }
    }

    private class FakeHost : HandsFreeHost {
        var nextTurnId = "turn-1"
        val submittedPrompts = mutableListOf<String>()
        val cancelledTurnIds = mutableListOf<String?>()

        override fun submitPrompt(prompt: String, onTurnEnqueued: (turnId: String) -> Unit) {
            submittedPrompts.add(prompt)
            onTurnEnqueued(nextTurnId)
        }

        override fun cancelTurn(turnId: String?) {
            cancelledTurnIds.add(turnId)
        }
    }

    @Test
    fun togglePauseDuringReadingPausesAndResumesFromInterruptedSentence() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform()
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            controller.submitDraftPrompt("Tell me three facts.")
            val reply = "First sentence is complete and clear. Second sentence explains the details. Third sentence wraps it all up."
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.COMPLETED,
                        rawPrompt = "Tell me three facts.",
                        streamedText = reply
                    )
                )
            )

            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertEquals("Aegis is reading…", controller.state.value.statusLabel("Aegis"))
            assertEquals(1, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[0].startsWith("First sentence"))

            // Finish sentence 1 -> sentence 2 starts playing
            platform.completeCurrentUtterance()
            assertEquals(2, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[1].startsWith("Second sentence"))

            // Tap Pause while sentence 2 is playing
            val staleOnDone = platform.pendingSpeakDone
            controller.togglePause()
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertTrue(controller.state.value.isReadingPaused)
            assertEquals("Reading paused", controller.state.value.statusLabel("Aegis"))
            assertTrue(controller.state.value.canTapSpeak)
            assertFalse(platform.handsFreeActive)
            assertTrue(platform.stopSpeakingCalls >= 1)

            // Late/stale onDone from the stopped utterance must be ignored
            staleOnDone?.invoke()
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertEquals(2, platform.spokenSentences.size)

            // Tap Resume (same single toggle button) -> resumes from sentence 2, then sentence 3
            controller.togglePause()
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertFalse(controller.state.value.isReadingPaused)
            assertTrue(platform.handsFreeActive)
            assertEquals(3, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[2].startsWith("Second sentence"))

            // Finish sentence 2 -> plays sentence 3
            platform.completeCurrentUtterance()
            assertEquals(4, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[3].startsWith("Third sentence"))
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun pausingWhileStreamingBuffersRemainingSentencesUntilResumed() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform()
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            controller.submitDraftPrompt("Explain photosynthesis.")

            // Stream first sentence -> starts reading aloud
            val s1 = "Photosynthesis converts sunlight into chemical energy. "
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.STREAMING,
                        rawPrompt = "Explain photosynthesis.",
                        streamedText = s1
                    )
                )
            )
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertEquals(1, platform.spokenSentences.size)

            // Pause while sentence 1 is playing and LLM is still streaming
            controller.pauseReading()
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertTrue(controller.state.value.isReadingPaused)

            // More sentences stream in and turn completes while paused -> must buffer silently
            val fullText = s1 + "Plants absorb carbon dioxide through their leaves. Oxygen is released back into the air."
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.COMPLETED,
                        rawPrompt = "Explain photosynthesis.",
                        streamedText = fullText
                    )
                )
            )
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertEquals(1, platform.spokenSentences.size)

            // Resume -> replays interrupted sentence 1, then reads buffered sentences 2 & 3
            controller.resume()
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertEquals(2, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[1].startsWith("Photosynthesis"))

            platform.completeCurrentUtterance()
            assertEquals(3, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[2].startsWith("Plants absorb"))

            platform.completeCurrentUtterance()
            assertEquals(4, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[3].startsWith("Oxygen is released"))
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun interruptAndListenFromPausedReadingReacquiresAudioFocusAndStartsListening() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform()
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            controller.submitDraftPrompt("Give me a summary.")
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.COMPLETED,
                        rawPrompt = "Give me a summary.",
                        streamedText = "Here is sentence one of the summary. Here is sentence two of the summary."
                    )
                )
            )
            controller.pauseReading()
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertFalse(platform.handsFreeActive)

            val prevListens = platform.listeningStarts
            controller.interruptAndListen()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertFalse(controller.state.value.isReadingPaused)
            assertTrue(platform.handsFreeActive)
            assertTrue(platform.listeningStarts > prevListens)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun audioFocusLossDuringReadingPreservesReadingForResume() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform()
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            controller.submitDraftPrompt("Read the briefing.")
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.COMPLETED,
                        rawPrompt = "Read the briefing.",
                        streamedText = "Briefing point number one is ready. Briefing point number two follows."
                    )
                )
            )
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)

            // Simulate incoming phone call losing audio focus
            platform.audioFocusLostCb?.invoke()
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertTrue(controller.state.value.isReadingPaused)

            // Resume after call -> continues reading point 1 then point 2
            controller.resume()
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertEquals(2, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[1].startsWith("Briefing point number one"))

            platform.completeCurrentUtterance()
            assertEquals(3, platform.spokenSentences.size)
            assertTrue(platform.spokenSentences[2].startsWith("Briefing point number two"))
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun messageReadAloudTogglesPauseResumeContinuesFromInterruptedSentenceAndResetsOnCompletion() {
        val platform = FakeVoicePlatform()
        val reader = MessageReadAloudController(platform)
        val text = "First message sentence is ready. Second message sentence holds the core idea. Third sentence finishes nicely."

        // Start listening
        reader.togglePlayPause("msg-1", text)
        assertEquals("msg-1", reader.state.value.messageId)
        assertTrue(reader.state.value.isSpeaking)
        assertFalse(reader.state.value.isPaused)
        assertEquals(1, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[0].startsWith("First message"))

        // Sentence 1 completes -> sentence 2 starts
        platform.completeCurrentUtterance()
        assertEquals(2, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[1].startsWith("Second message"))

        // Tap Pause mid-sentence 2
        val staleOnDone = platform.pendingSpeakDone
        reader.togglePlayPause("msg-1", text)
        assertEquals("msg-1", reader.state.value.messageId)
        assertTrue(reader.state.value.isPaused)
        assertFalse(reader.state.value.isSpeaking)
        assertEquals(1, platform.stopSpeakingCalls)

        // Stale onDone from stopped sentence must be ignored
        staleOnDone?.invoke()
        assertTrue(reader.state.value.isPaused)
        assertEquals(2, platform.spokenSentences.size)

        // Tap Resume -> replays sentence 2, then plays sentence 3, then returns to idle
        reader.togglePlayPause("msg-1", text)
        assertTrue(reader.state.value.isSpeaking)
        assertEquals(3, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[2].startsWith("Second message"))

        platform.completeCurrentUtterance()
        assertEquals(4, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[3].startsWith("Third sentence"))

        platform.completeCurrentUtterance()
        assertEquals(null, reader.state.value.messageId)
        assertFalse(reader.state.value.isActive)
        assertFalse(reader.state.value.isPaused)
    }

    @Test
    fun messageReadAloudSwitchingMessagesStopAndDetachBehaveCleanly() {
        val platform = FakeVoicePlatform()
        val reader = MessageReadAloudController(platform)

        reader.togglePlayPause("msg-1", "Message one first sentence. Message one second sentence.")
        assertEquals("msg-1", reader.state.value.messageId)
        assertEquals(1, platform.spokenSentences.size)

        // Switching to msg-2 stops msg-1 and immediately begins msg-2
        reader.togglePlayPause("msg-2", "Message two starts right away. Message two ends here.")
        assertEquals("msg-2", reader.state.value.messageId)
        assertTrue(reader.state.value.isSpeaking)
        assertEquals(1, platform.stopSpeakingCalls)
        assertEquals(2, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[1].startsWith("Message two starts"))

        // detach() clears state without calling platform.stopSpeaking()
        val stopsBeforeDetach = platform.stopSpeakingCalls
        reader.detach()
        assertEquals(null, reader.state.value.messageId)
        assertEquals(stopsBeforeDetach, platform.stopSpeakingCalls)

        // stop() calls platform.stopSpeaking() when audio is active and clears state
        reader.togglePlayPause("msg-3", "Message three speaking now.")
        reader.stop()
        assertEquals(null, reader.state.value.messageId)
        assertEquals(stopsBeforeDetach + 1, platform.stopSpeakingCalls)

        // Blank/URL-only text does not stick in active state
        reader.togglePlayPause("msg-empty", "https://example.com")
        assertEquals(null, reader.state.value.messageId)
        assertFalse(reader.state.value.isActive)
    }

    @Test
    fun messageReadAloudSurvivesIncomingCallFocusLossAndResumesCleanly() {
        val platform = FakeVoicePlatform()
        val reader = MessageReadAloudController(platform)
        val text = "Call test sentence one is playing. Call test sentence two is interrupted. Call test sentence three finishes."

        reader.togglePlayPause("msg-call", text)
        assertTrue(platform.playbackFocusActive)
        platform.completeCurrentUtterance()
        assertEquals(2, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[1].startsWith("Call test sentence two"))

        // Simulate incoming call taking audio focus while sentence 2 is reading
        platform.playbackFocusLostCb?.invoke()
        assertEquals("msg-call", reader.state.value.messageId)
        assertTrue(reader.state.value.isPaused)
        assertFalse(platform.playbackFocusActive)
        assertEquals(1, platform.stopSpeakingCalls)

        // After hanging up, tap Resume -> re-acquires focus and continues from sentence 2, then sentence 3
        reader.togglePlayPause("msg-call", text)
        assertTrue(reader.state.value.isSpeaking)
        assertTrue(platform.playbackFocusActive)
        assertEquals(3, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[2].startsWith("Call test sentence two"))

        platform.completeCurrentUtterance()
        assertEquals(4, platform.spokenSentences.size)
        assertTrue(platform.spokenSentences[3].startsWith("Call test sentence three"))

        // Finishing the message releases playback audio focus
        platform.completeCurrentUtterance()
        assertFalse(reader.state.value.isActive)
        assertFalse(platform.playbackFocusActive)
    }

    @Test
    fun bluetoothHeadsetWakeGatedListeningAllowsBothWakeWordAndSpeakOrPauseButtons() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = true,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(controller.state.value.wakeWordEnabled)
            assertTrue(controller.state.value.isWakeGated)
            assertEquals("Listening for wake word…", controller.state.value.statusLabel("Aegis"))
            assertTrue(controller.state.value.canTapSpeak)
            assertEquals(listOf(ContinuousListenMode.WAKE_WORD), platform.continuousModesStarted)

            // Tap "Speak" while wake-gated -> switches immediately to wake-free listening without cancelling turns
            controller.interruptAndListen()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertFalse(controller.state.value.isWakeGated)
            assertTrue(controller.state.value.awaitingFollowUp)
            assertEquals("Listening…", controller.state.value.statusLabel("Aegis"))
            assertTrue(host.cancelledTurnIds.isEmpty())
            assertEquals(
                listOf(ContinuousListenMode.WAKE_WORD, ContinuousListenMode.WAKE_CONFIRMED),
                platform.continuousModesStarted
            )

            // Tap "Pause" then "Resume" -> pauses mic cleanly and returns to wake-word listening
            controller.togglePause()
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertFalse(platform.handsFreeActive)

            controller.togglePause()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(controller.state.value.isWakeGated)
            assertTrue(controller.state.value.canTapSpeak)
            assertTrue(platform.handsFreeActive)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun setVoiceLanguageToMandarinPropagatesToPlatformAndLocalizesStatusAndSpokenReplies() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = true,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.setVoiceLanguage(VoiceLanguage.MANDARIN)
            assertEquals(VoiceLanguage.MANDARIN, platform.activeLanguage)
            assertEquals(VoiceLanguage.MANDARIN, controller.state.value.voiceLanguage)

            controller.start()
            assertEquals("等待唤醒词…", controller.state.value.statusLabel("Aegis"))

            controller.submitDraftPrompt("介绍一下今天的天气。")
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.COMPLETED,
                        rawPrompt = "介绍一下今天的天气。",
                        streamedText = "今天上海多云转晴，气温二十四度。傍晚微风舒适，适合散步。"
                    )
                )
            )
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertEquals("Aegis 正在朗读…", controller.state.value.statusLabel("Aegis"))
            assertEquals(1, platform.spokenSentences.size)
            assertEquals("今天上海多云转晴，气温二十四度。", platform.spokenSentences[0])

            controller.pauseReading()
            assertEquals("朗读已暂停", controller.state.value.statusLabel("Aegis"))
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun wakeConfirmedMandarinUtteranceShowsPartialsAndSubmitsInsteadOfSayingYes() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = true,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.setVoiceLanguage(VoiceLanguage.MANDARIN)
            controller.start()
            // Switch into WAKE_CONFIRMED follow-up mode (same state after tapping Speak or after wake-word)
            controller.interruptAndListen()
            val listener = platform.continuousListener!!

            listener.onPartialTranscript("你听得懂中文")
            assertEquals("你听得懂中文", controller.state.value.userTranscript)

            listener.onUtterance("你听得懂中文吗", wakeWordConfirmed = true)
            assertEquals(listOf("你听得懂中文吗"), host.submittedPrompts)
            assertEquals(HandsFreePhase.THINKING, controller.state.value.phase)
            assertTrue(platform.spokenSentences.isEmpty())
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun autoSendDisabledKeepsTranscriptInEditableComposerUntilManualSend() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(continuousSupported = true)
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            var persistedSetting: Boolean? = null
            controller.onAutoSendSettingChanged = { persistedSetting = it }
            assertTrue(controller.state.value.autoSendEnabled)

            val drafts = mutableListOf<String>()
            controller.onDraftTextChanged = { drafts.add(it) }
            controller.setAutoSendEnabled(false)
            assertEquals(false, persistedSetting)
            assertFalse(controller.state.value.autoSendEnabled)

            controller.start()
            val listener = platform.continuousListener!!
            listener.onUtterance("please check my calendar for today", wakeWordConfirmed = false)

            // Manual-send mode: nothing is submitted automatically; the transcript stays editable in the composer.
            assertTrue(host.submittedPrompts.isEmpty())
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertFalse(controller.state.value.isReadingPaused)
            assertEquals("please check my calendar for today", drafts.last())
            assertEquals("please check my calendar for today", controller.state.value.userTranscript)
            assertFalse(platform.handsFreeActive)

            // User edits the text and taps Send -> exactly the edited draft is submitted.
            val edited = "please check my calendar for today, then summarize it"
            controller.submitDraftPrompt(edited)
            assertEquals(listOf(edited), host.submittedPrompts)
            assertEquals(HandsFreePhase.THINKING, controller.state.value.phase)
            assertEquals(edited, controller.state.value.userTranscript)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun autoSendEnabledByDefaultSubmitsFinishedTranscriptImmediately() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(continuousSupported = true)
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            assertTrue(controller.state.value.autoSendEnabled)
            controller.start()
            val listener = platform.continuousListener!!
            listener.onUtterance("what is the weather today", wakeWordConfirmed = false)
            assertEquals(listOf("what is the weather today"), host.submittedPrompts)
            assertEquals(HandsFreePhase.THINKING, controller.state.value.phase)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun bargeInCommandsRouteListenStopAndResume() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = true,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            controller.submitDraftPrompt("Tell me three facts.")
            val reply = "First sentence is complete and clear. Second sentence explains the details. Third sentence wraps it all up."
            controller.onTurnsChanged(
                listOf(
                    HandsFreeTurnSnapshot(
                        turnId = "turn-1",
                        status = HandsFreeTurnStatus.COMPLETED,
                        rawPrompt = "Tell me three facts.",
                        streamedText = reply
                    )
                )
            )
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertNotNull(platform.bargeMonitor, "command monitor must be armed while Aegis reads")
            // Sentence 1 finishes -> sentence 2 is playing.
            platform.completeCurrentUtterance()
            assertTrue(platform.spokenSentences.last().startsWith("Second sentence"))

            // A bare legacy wake word is no longer a wake word: reading continues untouched.
            val spokenBeforeBare = platform.spokenSentences.size
            platform.spotCommand("Hey_Aegis")
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertEquals(spokenBeforeBare, platform.spokenSentences.size)

            // "<Brand> Stop" pauses the voice chat (NOT ending it) and keeps the interrupted sentence.
            platform.spotCommand("Reveila_Stop")
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertTrue(controller.state.value.isReadingPaused)
            assertFalse(platform.handsFreeActive)
            assertNotNull(platform.bargeMonitor, "paused command monitor must be armed for Resume")

            // "<Brand> Resume" resumes from the interrupted sentence.
            val spokenBeforeResume = platform.spokenSentences.size
            platform.spotCommand("Aegin_Resume")
            assertEquals(HandsFreePhase.SPEAKING, controller.state.value.phase)
            assertFalse(controller.state.value.isReadingPaused)
            assertTrue(platform.spokenSentences.size > spokenBeforeResume)
            assertTrue(platform.spokenSentences.last().startsWith("Second sentence"))

            // "<Brand> Listen" stops reading and activates listening.
            platform.spotCommand("Aegis_Listen")
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertFalse(controller.state.value.isReadingPaused)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun standbyWakeCommandsRouteListenStopAndResume() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = true,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(controller.state.value.wakeWordEnabled)
            val listener = platform.continuousListener!!

            // "…Listen" is the activation command in standby: arms wake-free listening for the request.
            listener.onWakeWordDetected("Reveila_Listen")
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(controller.state.value.awaitingFollowUp)

            // "…Stop" pauses the voice chat while listening.
            listener.onWakeWordDetected("Aegin_Stop")
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertFalse(platform.handsFreeActive)
            assertNotNull(platform.bargeMonitor, "paused command monitor must be armed for Resume")

            // "…Resume" spoken while paused resumes listening.
            platform.spotCommand("Aegis_Resume")
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(platform.handsFreeActive)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun wakeCommandsAreEnabledByDefaultOnLoudspeakerWithoutHeadset() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = false,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(controller.state.value.wakeWordEnabled, "wake commands must be default without a headset")
            assertTrue(controller.state.value.isWakeGated)
            assertEquals(ContinuousListenMode.WAKE_WORD, platform.continuousModesStarted.first())

            // Connecting / disconnecting a headset never toggles wake mode.
            platform.headsetListener?.invoke(true)
            assertTrue(controller.state.value.wakeWordEnabled)
            platform.headsetListener?.invoke(false)
            assertTrue(controller.state.value.wakeWordEnabled)

            // The three commands route normally with no headset connected.
            val listener = platform.continuousListener!!
            listener.onWakeWordDetected("Reveila_Listen")
            assertTrue(controller.state.value.awaitingFollowUp)

            listener.onWakeWordDetected("Aegin_Stop")
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertFalse(platform.handsFreeActive)

            platform.spotCommand("Aegis_Resume")
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            assertTrue(platform.handsFreeActive)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun pausedCommandMonitorIsArmedOnceAndOnlyReArmsAfterAHit() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = false,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope)
        try {
            controller.start()
            val startsBefore = platform.bargeMonitorStarts

            controller.pause("Paused")
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            // Pause arms the paused command monitor exactly once (no restart when the state observer and
            // pause() both sync, which used to create a deaf gap that swallowed "Resume").
            assertEquals(startsBefore + 1, platform.bargeMonitorStarts)
            assertNotNull(platform.bargeMonitor)

            // A no-op command while paused ("Stop" again) disarms the detector, so it must be re-armed once.
            val startsWhilePaused = platform.bargeMonitorStarts
            platform.spotCommand("Aegis_Stop")
            assertEquals(HandsFreePhase.PAUSED, controller.state.value.phase)
            assertEquals(startsWhilePaused + 1, platform.bargeMonitorStarts)

            // "Resume" from the paused monitor resumes listening.
            platform.spotCommand("Aegis_Resume")
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun wakeFreeListeningRecoversWhenAudioGoesSilent() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = false,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope, listenWatchdogMs = 40L)
        try {
            controller.start()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            // Wake-gated standby waits indefinitely: the watchdog must not fire there.
            Thread.sleep(180)
            assertEquals(0, platform.recoverListeningCalls)

            // "Reveila Listen" arms wake-free listening ("Listening…") — now the watchdog is armed.
            val listener = platform.continuousListener!!
            listener.onWakeWordDetected("Reveila_Listen")
            assertTrue(controller.state.value.awaitingFollowUp)
            Thread.sleep(260)
            assertTrue(platform.recoverListeningCalls >= 1, "watchdog must recover the audio path when listening goes silent")
            assertTrue(platform.diagMessages.any { it.contains("listen watchdog") })
            assertTrue(controller.state.value.spokenCaption.contains("Voice input restarted"))
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun listenWatchdogOnlyReopensMicWhenItLooksDeadOnFirstFire() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = false,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope, listenWatchdogMs = 40L)
        try {
            controller.start()
            val listener = platform.continuousListener!!
            listener.onWakeWordDetected("Reveila_Listen")
            // Healthy quiet-room mic level (scaled x5): the silent watchdog only restarts the cycle, no mic rotation.
            listener.onRmsLevel(0.01f)
            Thread.sleep(120)
            assertEquals(0, platform.recoverListeningCalls, "a healthy mic must not be rotated on the first silent watchdog fire")
            assertTrue(controller.state.value.spokenCaption.contains("Voice input restarted"))
            assertTrue(platform.diagMessages.any { it.contains("reopenMic=false") })
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun discardedCaptureReArmsTheListenWatchdog() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = false, // wake word off: "Listening…" (not wake-gated standby)
            isHeadsetConnected = false,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope, listenWatchdogMs = 60L)
        try {
            controller.start()
            assertEquals(HandsFreePhase.LISTENING, controller.state.value.phase)
            val listener = platform.continuousListener!!
            // A vent gust false-starts a capture that produces no transcript, so the engine discards it:
            // onSpeechStarted cancelled the watchdog and nothing else would re-arm it.
            listener.onRmsLevel(0.02f)
            listener.onSpeechStarted()
            assertTrue(controller.state.value.isCapturingSpeech)
            listener.onUtteranceDiscarded()
            assertFalse(controller.state.value.isCapturingSpeech)
            Thread.sleep(220)
            assertTrue(
                platform.diagMessages.any { it.contains("listen watchdog") },
                "a discarded capture must re-arm the stuck-listening watchdog"
            )
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }

    @Test
    fun speechOnsetDisarmsTheListenWatchdog() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val platform = FakeVoicePlatform(
            isWakeWordKwsAvailable = true,
            isHeadsetConnected = false,
            continuousSupported = true
        )
        val host = FakeHost()
        val controller = HandsFreeConversationController(platform, host, scope, listenWatchdogMs = 60L)
        try {
            controller.start()
            val listener = platform.continuousListener!!
            listener.onWakeWordDetected("Reveila_Listen")
            listener.onSpeechStarted()
            Thread.sleep(220)
            assertEquals(0, platform.recoverListeningCalls, "speech onset must cancel the stuck-listening watchdog")
        } finally {
            controller.dispose()
            scope.cancel()
        }
    }
}
