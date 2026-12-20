package com.reveila.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock

/** Observable, UI-framework-agnostic snapshot of the hands-free conversation. */
data class HandsFreeUiState(
    val phase: HandsFreePhase = HandsFreePhase.INACTIVE,
    val userTranscript: String = "",
    val spokenCaption: String = "",
    val wakeWordEnabled: Boolean = false,
    val bargeInEnabled: Boolean = false,
    val awaitingFollowUp: Boolean = false,
    /** Neural (Silero) voice detection is active for continuous listening. */
    val neuralVadEnabled: Boolean = false,
    /** The neural VAD model is being prepared/downloaded. */
    val neuralVadPreparing: Boolean = false,
    val consecutiveTimeouts: Int = 0,
    /** True while active speech is being captured inside [HandsFreePhase.LISTENING] (vs. waiting/standby). */
    val isCapturingSpeech: Boolean = false,
    /** Non-empty briefly when the user starts talking while Aegin is still transcribing/thinking. */
    val busySpeechWarning: String = "",
    /** Short non-verbal audio cues (earcons) on turn transitions. */
    val audioCuesEnabled: Boolean = true,
    /** Number of completed user prompts in this session (used to fade out first-turn pacing hints). */
    val completedTurns: Int = 0,
    /** Sub-status shown during [HandsFreePhase.THINKING] (e.g. "Routing request…", "Drafting reply…"). */
    val thinkingDetail: String = ""
) {
    val isActive: Boolean get() = phase != HandsFreePhase.INACTIVE
}

/**
 * Platform- and app-independent hands-free voice conversation state machine
 * (listen → transcribe → think → speak → listen, plus wake word, barge-in and interrupt).
 *
 * Talks to the OS only through [VoicePlatform] and to the chat engine only through [HandsFreeHost].
 * Not thread-safe: all calls and platform callbacks must happen on the thread [scope] dispatches to (UI/main).
 *
 * @param followUpWindowMs when > 0, after each reply prompts are accepted without repeating the wake word
 * for this many ms. Default 0 = the wake word is always required (protects against side conversations).
 */
/** Nominal "cycle" length reported to the silence tracker for each continuous-mode idle timeout. */
private const val CONTINUOUS_IDLE_CYCLE_MS = 8_000L

/** After a wake-word-only utterance, how long to wait for the request before saying "Yes?". */
private const val WAKE_ONLY_ACK_DELAY_MS = 1_200L

class HandsFreeConversationController(
    private val platform: VoicePlatform,
    private val host: HandsFreeHost,
    private val scope: CoroutineScope,
    private val followUpWindowMs: Long = 0L,
    private val wakeWordPhrase: String = "Aegin"
) {
    private val _state = MutableStateFlow(HandsFreeUiState())
    val state: StateFlow<HandsFreeUiState> = _state.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    /** Microphone level 0..1 for level meters. Collect only inside leaf UI to avoid parent recomposition. */
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _silenceProgress = MutableStateFlow(0f)
    /** Trailing-silence countdown 0..1 during active speech capture. Collect only inside leaf UI. */
    val silenceProgress: StateFlow<Float> = _silenceProgress.asStateFlow()

    private val silenceTracker = HandsFreeSilenceTracker()
    private val chunker = StreamingSentenceChunker()

    private var activeTurnId: String? = null
    private var lastSeenTurnCount = 0
    private var hasQueuedAnyTts = false
    private var turnCompleted = false
    private var forceLocalWhisper = false
    private var osErrorStreak = 0
    private var followUpDeadlineMs = 0L
    private var listeningStartedAtMs = 0L
    private var pendingTransitionJob: Job? = null
    private var busyWarningJob: Job? = null
    private var lastBusyCueAtMs = 0L
    private var latestTurns: List<HandsFreeTurnSnapshot> = emptyList()
    private var observers: Job? = null
    /** Set when the platform's continuous engine failed; the session then uses classic per-utterance listening. */
    private var continuousFailed = false
    private var continuousActive = false
    /**
     * True only between submitting a recognized prompt and returning to listening. Prevents the turn driver from
     * adopting (and re-speaking) an older completed turn when the phase is SPEAKING for other reasons
     * (e.g. the "Yes?" acknowledgement or the exit confirmation).
     */
    private var awaitingTurnResponse = false
    /** Set when speech starts; lets the wake-word-only path skip the spoken "Yes?" if the user keeps talking. */
    private var speechStartedSinceWakeOnly = false
    /** The current listening cycle began because the wake word interrupted Aegin's speech. */
    private var listeningAfterBargeIn = false

    private val phase: HandsFreePhase get() = _state.value.phase
    private val wakeWordEnabled: Boolean get() = _state.value.wakeWordEnabled
    private val awaitingFollowUp: Boolean get() = _state.value.awaitingFollowUp

    private inline fun update(block: (HandsFreeUiState) -> HandsFreeUiState) {
        _state.value = block(_state.value)
    }

    private fun setPhase(p: HandsFreePhase) = update { it.copy(phase = p) }
    private fun setCaption(c: String) = update { it.copy(spokenCaption = c) }
    private fun setTranscript(t: String) = update { it.copy(userTranscript = t) }
    private fun setAwaitingFollowUp(v: Boolean) = update { it.copy(awaitingFollowUp = v) }
    private fun setTimeouts(n: Int) = update { it.copy(consecutiveTimeouts = n) }

    init {
        observers = scope.launch {
            launch {
                _state.map { Triple(it.phase, it.bargeInEnabled, it.wakeWordEnabled) }
                    .distinctUntilChanged()
                    .collect { syncBargeInMonitor() }
            }
            launch {
                _state.map { it.phase }
                    .distinctUntilChanged()
                    .collect { driveTurns() }
            }
        }
    }

    // ------------------------------------------------------------------ public API

    fun setWakeWordEnabled(enabled: Boolean) {
        update { it.copy(wakeWordEnabled = enabled, awaitingFollowUp = false) }
        followUpDeadlineMs = 0L
        if (phase == HandsFreePhase.LISTENING) {
            setCaption(if (enabled) "Standby • Say \"Hey Aegis\", \"Reveila\", or \"$wakeWordPhrase\"" else "Your turn — speak at a steady pace")
        }
    }

    fun setBargeInEnabled(enabled: Boolean) = update { it.copy(bargeInEnabled = enabled) }

    /** Invoked when audio cues setting changes (persist it from the host). */
    var onAudioCuesSettingChanged: ((Boolean) -> Unit)? = null

    fun setAudioCuesEnabled(enabled: Boolean) {
        update { it.copy(audioCuesEnabled = enabled) }
        onAudioCuesSettingChanged?.invoke(enabled)
    }

    /** Immediately locks in and transcribes the utterance currently being spoken (skips remaining silence wait). */
    fun sendCurrentUtteranceNow() {
        if (phase == HandsFreePhase.LISTENING && _state.value.isCapturingSpeech) {
            platform.finishCurrentUtterance()
        }
    }

    private fun playCue(cue: VoiceCue) {
        if (_state.value.audioCuesEnabled) {
            platform.playVoiceCue(cue)
        }
    }

    private fun showBusySpeechWarning() {
        val now = Clock.System.now().toEpochMilliseconds()
        if (now - lastBusyCueAtMs >= 2_500L) {
            lastBusyCueAtMs = now
            playCue(VoiceCue.BUSY)
        }
        busyWarningJob?.cancel()
        update { it.copy(busySpeechWarning = "Finishing your previous message — one moment…") }
        busyWarningJob = scope.launch {
            delay(2_600L)
            update { it.copy(busySpeechWarning = "") }
            busyWarningJob = null
        }
    }

    private fun clearBusySpeechWarning() {
        busyWarningJob?.cancel()
        busyWarningJob = null
        if (_state.value.busySpeechWarning.isNotEmpty()) {
            update { it.copy(busySpeechWarning = "") }
        }
    }

    /** Invoked with the effective setting once a neural VAD toggle settles (persist it from the host). */
    var onNeuralVadSettingChanged: ((Boolean) -> Unit)? = null

    val isNeuralVadSupported: Boolean get() = platform.isNeuralVadSupported

    /**
     * Silently prepares and activates Silero neural voice detection in the background (with automatic fallback
     * to the energy endpointer if offline or unavailable). Safe to call repeatedly; never overwrites captions.
     */
    fun prepareNeuralVadSilently() {
        if (!platform.isNeuralVadSupported || _state.value.neuralVadEnabled || _state.value.neuralVadPreparing) return
        update { it.copy(neuralVadPreparing = true) }
        platform.prepareNeuralVad(
            onStatus = { /* silent background prep */ },
            onDone = { ok, _ ->
                platform.setNeuralVadEnabled(ok)
                update { it.copy(neuralVadEnabled = ok, neuralVadPreparing = false) }
            }
        )
    }

    /**
     * Turns neural voice detection on/off. Turning it on prepares the model first (downloading it on first use);
     * on failure the setting reverts to the energy detector and the reason is shown in the caption.
     */
    fun setNeuralVadEnabled(enabled: Boolean) {
        if (!enabled) {
            platform.setNeuralVadEnabled(false)
            update { it.copy(neuralVadEnabled = false, neuralVadPreparing = false) }
            onNeuralVadSettingChanged?.invoke(false)
            return
        }
        if (_state.value.neuralVadPreparing) return
        update { it.copy(neuralVadPreparing = true) }
        platform.prepareNeuralVad(
            onStatus = { status -> if (_state.value.isActive) setCaption(status) },
            onDone = { ok, error ->
                platform.setNeuralVadEnabled(ok)
                update { it.copy(neuralVadEnabled = ok, neuralVadPreparing = false) }
                onNeuralVadSettingChanged?.invoke(ok)
                if (_state.value.isActive) {
                    setCaption(if (ok) "Neural voice detection on" else (error ?: "Neural voice detection unavailable"))
                }
            }
        )
    }

    /** For non-hands-free mic features (push-to-talk) that want to drive the same level meter. */
    fun publishRmsLevel(level: Float) {
        _rmsLevel.value = level
    }

    /** Starts a session. Returns a user-facing error message, or null on success. */
    fun start(): String? {
        if (!platform.isVoiceInputSupported) {
            return "Hands-free mode requires microphone input on this device."
        }
        cancelPendingTransition()
        silenceTracker.reset()
        setTimeouts(0)
        forceLocalWhisper = false
        osErrorStreak = 0
        continuousFailed = false
        awaitingTurnResponse = false
        activeTurnId = null
        lastSeenTurnCount = latestTurns.size
        setTranscript("")
        _silenceProgress.value = 0f
        clearBusySpeechWarning()
        update { it.copy(phase = HandsFreePhase.LISTENING, isCapturingSpeech = false, completedTurns = 0, thinkingDetail = "") }
        platform.setHandsFreeActive(true) {
            pause("Paused for audio interruption — tap Resume")
        }
        prepareNeuralVadSilently()
        startListeningCycle(announceReadyCue = !wakeWordEnabled)
        return null
    }

    fun stop() {
        cancelPendingTransition()
        clearBusySpeechWarning()
        awaitingTurnResponse = false
        activeTurnId = null
        silenceTracker.reset()
        hasQueuedAnyTts = false
        turnCompleted = false
        forceLocalWhisper = false
        osErrorStreak = 0
        followUpDeadlineMs = 0L
        chunker.reset()
        _rmsLevel.value = 0f
        _silenceProgress.value = 0f
        update {
            it.copy(
                phase = HandsFreePhase.INACTIVE,
                userTranscript = "",
                awaitingFollowUp = false,
                consecutiveTimeouts = 0,
                isCapturingSpeech = false,
                busySpeechWarning = "",
                completedTurns = 0,
                thinkingDetail = ""
            )
        }
        stopContinuous()
        platform.stopBargeInMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        platform.setHandsFreeActive(false)
    }

    /** Releases platform resources when the owning UI is disposed. */
    fun dispose() {
        pendingTransitionJob?.cancel()
        pendingTransitionJob = null
        busyWarningJob?.cancel()
        busyWarningJob = null
        observers?.cancel()
        stopContinuous()
        platform.stopBargeInMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        platform.setHandsFreeActive(false)
    }

    fun pause(reason: String) {
        if (phase == HandsFreePhase.INACTIVE) return
        cancelPendingTransition()
        clearBusySpeechWarning()
        awaitingTurnResponse = false
        silenceTracker.reset()
        _rmsLevel.value = 0f
        _silenceProgress.value = 0f
        update {
            it.copy(
                phase = HandsFreePhase.PAUSED,
                spokenCaption = reason,
                consecutiveTimeouts = 0,
                isCapturingSpeech = false,
                thinkingDetail = ""
            )
        }
        stopContinuous()
        platform.stopBargeInMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        // Release the microphone and audio focus while paused; resume() re-acquires them.
        platform.setHandsFreeActive(false)
    }

    /** Resume from [HandsFreePhase.PAUSED]. */
    fun resume() {
        setTimeouts(0)
        silenceTracker.reset()
        forceLocalWhisper = false
        osErrorStreak = 0
        platform.setHandsFreeActive(true) {
            pause("Paused for audio interruption — tap Resume")
        }
        prepareNeuralVadSilently()
        startListeningCycle(announceReadyCue = !wakeWordEnabled)
    }

    /** The app needs on-screen confirmation (e.g. model switch) while a turn is being submitted. */
    fun pauseForExternalConfirmation(caption: String) {
        if (phase == HandsFreePhase.THINKING) {
            update { it.copy(phase = HandsFreePhase.PAUSED, spokenCaption = caption) }
        }
    }

    /** Stops speech/turn, then listens immediately (Interrupt & Speak button, barge-in, wake word). */
    fun interruptAndListen(triggeredByWakeWord: Boolean = false, customCaption: String? = null) {
        if (phase == HandsFreePhase.INACTIVE) return
        cancelPendingTransition()
        platform.stopBargeInMonitor()
        platform.stopSpeaking()
        host.cancelTurn(activeTurnId)
        awaitingTurnResponse = false
        hasQueuedAnyTts = false
        turnCompleted = false
        silenceTracker.reset()
        forceLocalWhisper = false
        osErrorStreak = 0
        followUpDeadlineMs = 0L
        chunker.reset()
        activeTurnId = null
        update { it.copy(awaitingFollowUp = triggeredByWakeWord, consecutiveTimeouts = 0) }
        listeningAfterBargeIn = triggeredByWakeWord
        setCaption(if (!customCaption.isNullOrBlank()) customCaption else "Interrupted — go ahead, I'm listening…")
        startListeningCycle(preserveCaption = true, clearTranscript = true)
    }

    /** Host pushes the latest turns of the active conversation whenever they change. */
    fun onTurnsChanged(turns: List<HandsFreeTurnSnapshot>) {
        latestTurns = turns
        driveTurns()
    }

    // ------------------------------------------------------------------ transitions

    private fun cancelPendingTransition() {
        pendingTransitionJob?.cancel()
        pendingTransitionJob = null
    }

    private fun scheduleTransition(delayMs: Long, action: () -> Unit) {
        cancelPendingTransition()
        pendingTransitionJob = scope.launch {
            delay(delayMs)
            pendingTransitionJob = null
            action()
        }
    }

    private fun isListeningOrTranscribing() =
        phase == HandsFreePhase.LISTENING || phase == HandsFreePhase.TRANSCRIBING

    private fun restartListeningLater(delayMs: Long, preserveCaption: Boolean = false, clearTranscript: Boolean = true) {
        scheduleTransition(delayMs) {
            if (isListeningOrTranscribing()) {
                startListeningCycle(preserveCaption = preserveCaption, clearTranscript = clearTranscript)
            }
        }
    }

    private fun scheduleResumeAfterSpeech() {
        if (wakeWordEnabled && followUpWindowMs > 0L) {
            setAwaitingFollowUp(true)
            followUpDeadlineMs = Clock.System.now().toEpochMilliseconds() + followUpWindowMs
        }
        scheduleTransition(180L) {
            if (phase == HandsFreePhase.SPEAKING) {
                startListeningCycle(announceReadyCue = !wakeWordEnabled || awaitingFollowUp)
            }
        }
    }

    private fun startListeningCycle(
        preserveCaption: Boolean = false,
        clearTranscript: Boolean = !preserveCaption,
        announceReadyCue: Boolean = false
    ) {
        if (phase == HandsFreePhase.INACTIVE) return
        val nowMs = Clock.System.now().toEpochMilliseconds()
        if (followUpDeadlineMs > 0L && nowMs > followUpDeadlineMs) {
            setAwaitingFollowUp(false)
            followUpDeadlineMs = 0L
        }
        cancelPendingTransition()
        clearBusySpeechWarning()
        platform.stopBargeInMonitor()
        platform.stopSpeaking()
        awaitingTurnResponse = false
        _rmsLevel.value = 0f
        _silenceProgress.value = 0f
        listeningStartedAtMs = nowMs
        update { it.copy(phase = HandsFreePhase.LISTENING, isCapturingSpeech = false, thinkingDetail = "") }
        if (clearTranscript) setTranscript("")
        if (announceReadyCue) playCue(VoiceCue.READY)
        if (!preserveCaption) {
            setCaption(
                when {
                    wakeWordEnabled && awaitingFollowUp -> "Your turn — listening for your request…"
                    wakeWordEnabled -> "Standby • Say \"Hey Aegis\", \"Reveila\", or \"$wakeWordPhrase\""
                    else -> "Your turn — speak at a steady pace"
                }
            )
        }
        val continuousMode = when {
            wakeWordEnabled && awaitingFollowUp -> ContinuousListenMode.WAKE_CONFIRMED
            wakeWordEnabled -> ContinuousListenMode.WAKE_WORD
            else -> ContinuousListenMode.OPEN_MIC
        }
        if (!continuousFailed && !forceLocalWhisper && platform.isContinuousListeningSupported(continuousMode)) {
            continuousActive = true
            platform.startContinuousListening(continuousMode, continuousListener)
            return
        }
        stopContinuous()
        val captureMode = if (!forceLocalWhisper && platform.isOsSpeechRecognizerAvailable) {
            VoiceCaptureMode.OS_SPEECH_RECOGNIZER
        } else {
            VoiceCaptureMode.WHISPER_LOCAL_PCM
        }
        platform.startListening(
            mode = captureMode,
            autoStopOnSilence = true,
            preferWakeWordCandidate = wakeWordEnabled && !awaitingFollowUp,
            onPartial = { partial ->
                if (phase == HandsFreePhase.LISTENING) setTranscript(partial)
            },
            onFinal = { finalText -> handleFinal(finalText) },
            onNoSpeechTimeout = { handleNoSpeechTimeout() },
            onError = { err -> handleError(err, captureMode) },
            onRmsLevel = { level ->
                if (phase == HandsFreePhase.LISTENING) _rmsLevel.value = level
            },
            onStatusUpdate = { statusMsg ->
                if (isListeningOrTranscribing()) {
                    if (statusMsg.contains("Transcribing", ignoreCase = true)) {
                        setPhase(HandsFreePhase.TRANSCRIBING)
                    }
                    setCaption(statusMsg)
                }
            }
        )
    }

    private fun handleFinal(finalText: String) {
        if (!isListeningOrTranscribing()) return
        cancelPendingTransition()
        _rmsLevel.value = 0f
        osErrorStreak = 0
        val cleaned = stripNonSpeechTranscriptArtifacts(finalText)
        if (cleaned.isBlank()) {
            // Filtered noise/blank audio (e.g. HVAC vent) — silently restart without burning a turn
            update { it.copy(phase = HandsFreePhase.LISTENING, isCapturingSpeech = false) }
            restartListeningLater(450L, clearTranscript = true)
            return
        }
        setTimeouts(0)
        silenceTracker.reset()
        val effectivePrompt: String
        if (wakeWordEnabled && !awaitingFollowUp) {
            when (val wakeMatch = matchHandsFreeWakeWord(cleaned)) {
                WakeWordMatch.NoMatch -> {
                    // Ignore side conversation that does not begin with the wake word,
                    // while showing what STT heard so the user gets transparent feedback.
                    val heardPreview = cleaned.take(40).let { if (cleaned.length > 40) "$it…" else it }
                    update {
                        it.copy(
                            phase = HandsFreePhase.LISTENING,
                            isCapturingSpeech = false,
                            userTranscript = cleaned,
                            spokenCaption = "Ignored: \"$heardPreview\" • Start with \"Hey Aegis\", \"Reveila\", or \"$wakeWordPhrase\""
                        )
                    }
                    restartListeningLater(450L, preserveCaption = true, clearTranscript = false)
                    return
                }
                WakeWordMatch.WakeWordOnly -> {
                    stopContinuous()
                    setAwaitingFollowUp(true)
                    setTranscript(cleaned)
                    setPhase(HandsFreePhase.SPEAKING)
                    setCaption("Yes? Go ahead…")
                    platform.speak("Yes?") {
                        scheduleTransition(180L) {
                            if (phase == HandsFreePhase.SPEAKING) startListeningCycle()
                        }
                    }
                    return
                }
                is WakeWordMatch.MatchedWithPrompt -> effectivePrompt = wakeMatch.strippedPrompt
            }
        } else {
            // Keep a timed follow-up window open across turns; otherwise one-shot follow-up after the wake word
            if (followUpDeadlineMs == 0L) setAwaitingFollowUp(false)
            effectivePrompt = cleaned
        }
        submitRecognizedPrompt(effectivePrompt)
    }

    /** Common tail for an accepted spoken request: exit command check, then submit to the chat engine. */
    private fun submitRecognizedPrompt(effectivePrompt: String) {
        stopContinuous()
        clearBusySpeechWarning()
        _silenceProgress.value = 0f
        setTranscript(effectivePrompt)
        if (isHandsFreeExitCommand(effectivePrompt)) {
            setPhase(HandsFreePhase.SPEAKING)
            setCaption("Ending hands-free mode.")
            platform.speak("Ending hands-free mode.") { stop() }
            return
        }
        chunker.reset()
        hasQueuedAnyTts = false
        turnCompleted = false
        activeTurnId = null
        lastSeenTurnCount = latestTurns.size
        awaitingTurnResponse = true
        update {
            it.copy(
                phase = HandsFreePhase.THINKING,
                isCapturingSpeech = false,
                completedTurns = it.completedTurns + 1,
                thinkingDetail = "Thinking…",
                spokenCaption = "Thinking — hold on a moment…"
            )
        }
        host.submitPrompt(effectivePrompt) { turnId ->
            if (phase == HandsFreePhase.THINKING || phase == HandsFreePhase.SPEAKING) {
                activeTurnId = turnId
                driveTurns()
            }
        }
    }

    private fun handleNoSpeechTimeout() {
        if (!isListeningOrTranscribing()) return
        _rmsLevel.value = 0f
        val isWakeIdle = wakeWordEnabled && !awaitingFollowUp
        val shouldPause = silenceTracker.recordTimeout(
            nowMs = Clock.System.now().toEpochMilliseconds(),
            cycleStartedAtMs = listeningStartedAtMs,
            isWakeWordIdle = isWakeIdle
        )
        setTimeouts(silenceTracker.consecutiveValidTimeouts)
        if (shouldPause) {
            pause("Paused after silence — tap Resume to continue")
        } else {
                    setCaption(
                        if (isWakeIdle) "Standby • Say \"Hey Aegis\", \"Reveila\", or \"$wakeWordPhrase\"" else "Still listening… speak anytime"
                    )
            restartListeningLater(450L, preserveCaption = true, clearTranscript = true)
        }
    }

    private fun handleError(err: String, captureMode: VoiceCaptureMode) {
        if (!isListeningOrTranscribing()) return
        _rmsLevel.value = 0f
        val isPermissionErr = err.contains("permission", ignoreCase = true)
        if (captureMode == VoiceCaptureMode.OS_SPEECH_RECOGNIZER && !isPermissionErr) {
            osErrorStreak++
            if (osErrorStreak < 3) {
                // Retry fast OS speech recognizer first before falling back to slower local Whisper
                setCaption("Reconnecting voice listener…")
                restartListeningLater(600L)
            } else if (platform.isWhisperLocalAvailable) {
                // Persistent OS recognizer outage (e.g. offline without language pack) -> local Whisper
                forceLocalWhisper = true
                setCaption("Switching to offline voice capture…")
                restartListeningLater(350L)
            } else {
                pause(err.ifBlank { "Voice error — tap Resume to try again" })
            }
        } else {
            pause(err.ifBlank { "Voice error — tap Resume to try again" })
        }
    }

    // ------------------------------------------------------------------ continuous listening

    private fun stopContinuous() {
        if (continuousActive) {
            continuousActive = false
            platform.stopContinuousListening()
        }
    }

    private fun wakeStandbyCaption() = "Standby • Say \"Hey Aegis\", \"Reveila\", or \"$wakeWordPhrase\""

    private val continuousListener = object : ContinuousListeningListener {
        override fun onWakeWordDetected(keyword: String) {
            if (phase != HandsFreePhase.LISTENING) return
            clearBusySpeechWarning()
            _silenceProgress.value = 0f
            playCue(VoiceCue.READY)
            update {
                it.copy(
                    awaitingFollowUp = true,
                    isCapturingSpeech = false,
                    userTranscript = "",
                    spokenCaption = "Heard \"${keyword.replace('_', ' ')}\" — listening, go ahead…"
                )
            }
        }

        override fun onSpeechStarted() {
            speechStartedSinceWakeOnly = true
            clearBusySpeechWarning()
            _silenceProgress.value = 0f
            if (phase == HandsFreePhase.LISTENING) {
                update {
                    it.copy(
                        isCapturingSpeech = true,
                        spokenCaption = "Hearing you — pause a beat when finished"
                    )
                }
            }
        }

        override fun onSilenceProgress(fraction: Float) {
            if (phase == HandsFreePhase.LISTENING && _state.value.isCapturingSpeech) {
                _silenceProgress.value = fraction.coerceIn(0f, 1f)
            } else if (_silenceProgress.value != 0f) {
                _silenceProgress.value = 0f
            }
        }

        override fun onTranscribing() {
            if (phase != HandsFreePhase.LISTENING) return
            _rmsLevel.value = 0f
            _silenceProgress.value = 0f
            playCue(VoiceCue.CAPTURED)
            update {
                it.copy(
                    phase = HandsFreePhase.TRANSCRIBING,
                    isCapturingSpeech = false,
                    spokenCaption = "Got it — transcribing your words…"
                )
            }
        }

        override fun onSpeechWhileBusy() {
            if (phase == HandsFreePhase.TRANSCRIBING || phase == HandsFreePhase.THINKING) {
                showBusySpeechWarning()
            }
        }

        override fun onPartialTranscript(text: String) {
            if (isListeningOrTranscribing()) setTranscript(text)
        }

        override fun onUtterance(transcript: String, wakeWordConfirmed: Boolean) {
            if (!isListeningOrTranscribing()) return
            cancelPendingTransition()
            clearBusySpeechWarning()
            _rmsLevel.value = 0f
            _silenceProgress.value = 0f
            update { it.copy(isCapturingSpeech = false) }
            setTimeouts(0)
            silenceTracker.reset()
            val cleaned = stripNonSpeechTranscriptArtifacts(transcript)
            if (!wakeWordConfirmed) {
                if (cleaned.isBlank()) onUtteranceDiscarded() else handleFinal(cleaned)
                return
            }
            if (cleaned.isBlank()) {
                // Nothing intelligible (noise or a recognizer no-match): keep listening silently.
                onUtteranceDiscarded()
                return
            }
            val prompt = resolveWakeConfirmedPrompt(cleaned)
            if (prompt.isBlank()) {
                // Only the wake word so far ("Hey Aegin… what's…"): keep the same stream open and capture the request
                // without needing the wake word again. Speak "Yes?" only if the user does not continue on their own,
                // so the acknowledgement never talks over the question.
                update {
                    it.copy(
                        phase = HandsFreePhase.LISTENING,
                        awaitingFollowUp = true,
                        isCapturingSpeech = false,
                        userTranscript = "",
                        spokenCaption = "Yes? Go ahead…"
                    )
                }
                speechStartedSinceWakeOnly = false
                platform.startContinuousListening(ContinuousListenMode.WAKE_CONFIRMED, this)
                if (listeningAfterBargeIn || _state.value.audioCuesEnabled) {
                    // Already acknowledged by stopping speech or by the READY chime + green Listening state;
                    // stay continuously listening without interrupting the mic to speak "Yes?".
                    listeningAfterBargeIn = false
                    setCaption("Your turn — listening for your request…")
                    return
                }
                scheduleTransition(WAKE_ONLY_ACK_DELAY_MS) {
                    if (phase != HandsFreePhase.LISTENING || speechStartedSinceWakeOnly || !awaitingFollowUp) return@scheduleTransition
                    stopContinuous()
                    setPhase(HandsFreePhase.SPEAKING)
                    platform.speak("Yes?") {
                        scheduleTransition(180L) {
                            if (phase == HandsFreePhase.SPEAKING) startListeningCycle(preserveCaption = true)
                        }
                    }
                }
                return
            }
            setAwaitingFollowUp(false)
            listeningAfterBargeIn = false
            submitRecognizedPrompt(prompt)
        }

        override fun onUtteranceDiscarded() {
            if (!isListeningOrTranscribing()) return
            _silenceProgress.value = 0f
            clearBusySpeechWarning()
            update {
                it.copy(
                    phase = HandsFreePhase.LISTENING,
                    isCapturingSpeech = false,
                    spokenCaption = when {
                        wakeWordEnabled && awaitingFollowUp -> "Your turn — listening for your request…"
                        wakeWordEnabled -> wakeStandbyCaption()
                        else -> "Your turn — speak at a steady pace"
                    }
                )
            }
        }

        override fun onFollowUpWindowExpired() {
            setAwaitingFollowUp(false)
            followUpDeadlineMs = 0L
            if (phase == HandsFreePhase.LISTENING) setCaption(wakeStandbyCaption())
        }

        override fun onIdleTimeout() {
            if (phase != HandsFreePhase.LISTENING) return
            val now = Clock.System.now().toEpochMilliseconds()
            val shouldPause = silenceTracker.recordTimeout(
                nowMs = now,
                cycleStartedAtMs = now - CONTINUOUS_IDLE_CYCLE_MS,
                isWakeWordIdle = false
            )
            setTimeouts(silenceTracker.consecutiveValidTimeouts)
            if (shouldPause) pause("Paused after silence — tap Resume to continue")
            else setCaption("Still listening… speak anytime")
        }

        override fun onRmsLevel(level: Float) {
            if (phase == HandsFreePhase.LISTENING) _rmsLevel.value = level
        }

        override fun onError(message: String, recoverable: Boolean) {
            if (recoverable) return
            continuousActive = false
            continuousFailed = true
            if (isListeningOrTranscribing()) {
                setCaption("Switching voice listener…")
                restartListeningLater(300L, preserveCaption = true)
            }
        }
    }

    // ------------------------------------------------------------------ barge-in

    // Full-duplex voice barge-in while the assistant is speaking:
    // - Wake word ON + KWS available: spots ONLY the wake word and ignores side conversations.
    // - Wake word OFF + Barge-In ON: adaptive peak-echo RMS barge-in (platform decides if safe, e.g. headset only).
    private fun syncBargeInMonitor() {
        val s = _state.value
        val speaking = s.phase == HandsFreePhase.SPEAKING
        val useKws = speaking && s.wakeWordEnabled && platform.isWakeWordInterruptSupported
        val useOpenMic = speaking && !s.wakeWordEnabled && s.bargeInEnabled && platform.isVoiceBargeInSupported
        when {
            useKws -> {
                var lastSpottedKeyword = ""
                platform.startBargeInMonitor(
                    requireWakeWord = true,
                    onBargeInDetected = {
                        if (phase == HandsFreePhase.SPEAKING) {
                            val caption = if (lastSpottedKeyword.isNotEmpty()) {
                                "Heard \"${lastSpottedKeyword.replace('_', ' ')}\" — listening…"
                            } else {
                                "Listening for your request…"
                            }
                            interruptAndListen(triggeredByWakeWord = true, customCaption = caption)
                        }
                    },
                    onWakeWordDetected = { kw ->
                        lastSpottedKeyword = kw
                        setCaption("Heard \"${kw.replace('_', ' ')}\" — listening…")
                    },
                    onRmsLevel = { level ->
                        if (phase == HandsFreePhase.SPEAKING) _rmsLevel.value = level
                    }
                )
            }
            useOpenMic -> {
                platform.startBargeInMonitor(
                    requireWakeWord = false,
                    onBargeInDetected = {
                        if (phase == HandsFreePhase.SPEAKING) interruptAndListen(triggeredByWakeWord = false)
                    },
                    onRmsLevel = { level ->
                        if (phase == HandsFreePhase.SPEAKING) _rmsLevel.value = level
                    }
                )
            }
            else -> platform.stopBargeInMonitor()
        }
    }

    // ------------------------------------------------------------------ turn driving (streaming TTS)

    private fun driveTurns() {
        if (!awaitingTurnResponse) return
        if (phase != HandsFreePhase.THINKING && phase != HandsFreePhase.SPEAKING) return
        val turns = latestTurns
        val currentId = activeTurnId
        val trackedTurn = if (currentId != null) {
            turns.firstOrNull { it.turnId == currentId }
        } else {
            val newest = if (turns.size > lastSeenTurnCount) {
                turns.lastOrNull()
            } else {
                val transcript = _state.value.userTranscript.trim()
                turns.lastOrNull { turn ->
                    !turn.status.isTerminal && turn.rawPrompt.trim().equals(transcript, ignoreCase = true)
                }
            }
            if (newest != null) activeTurnId = newest.turnId
            newest
        } ?: return

        when (trackedTurn.status) {
            HandsFreeTurnStatus.IN_PROGRESS -> {
                if (phase == HandsFreePhase.THINKING && trackedTurn.stageHint.isNotBlank()) {
                    update { it.copy(thinkingDetail = trackedTurn.stageHint, spokenCaption = trackedTurn.stageHint) }
                }
            }
            HandsFreeTurnStatus.STREAMING -> {
                val chunks = chunker.pollCompletedSentences(trackedTurn.streamedText)
                if (chunks.isEmpty() && phase == HandsFreePhase.THINKING) {
                    val hint = trackedTurn.stageHint.ifBlank { "Drafting reply…" }
                    if (_state.value.thinkingDetail != hint) {
                        update { it.copy(thinkingDetail = hint, spokenCaption = hint) }
                    }
                }
                for (sentence in chunks) {
                    update { it.copy(phase = HandsFreePhase.SPEAKING, spokenCaption = sentence, thinkingDetail = "") }
                    hasQueuedAnyTts = true
                    platform.speakQueued(sentence) {
                        if (turnCompleted && phase == HandsFreePhase.SPEAKING) scheduleResumeAfterSpeech()
                    }
                }
            }
            HandsFreeTurnStatus.COMPLETED -> {
                if (turnCompleted) return
                turnCompleted = true
                if (trackedTurn.hasGovernancePrompt) {
                    setPhase(HandsFreePhase.SPEAKING)
                    setCaption("Please confirm the action on screen.")
                    platform.speak("Please confirm the action on screen.") {
                        pause("Waiting for your confirmation on screen")
                    }
                    return
                }
                val remaining = chunker.flushRemaining(trackedTurn.streamedText)
                if (remaining.isNotEmpty()) {
                    setPhase(HandsFreePhase.SPEAKING)
                    setCaption(remaining.last())
                    hasQueuedAnyTts = true
                    for (chunk in remaining) {
                        platform.speakQueued(chunk) {
                            if (phase == HandsFreePhase.SPEAKING) scheduleResumeAfterSpeech()
                        }
                    }
                } else if (hasQueuedAnyTts) {
                    // Attach final completion callback to whatever chunks are still playing
                    platform.speakQueued("") {
                        if (phase == HandsFreePhase.SPEAKING) scheduleResumeAfterSpeech()
                    }
                } else {
                    setPhase(HandsFreePhase.SPEAKING)
                    scheduleResumeAfterSpeech()
                }
            }
            HandsFreeTurnStatus.PROMOTED_TO_TASK -> {
                if (turnCompleted) return
                turnCompleted = true
                setPhase(HandsFreePhase.SPEAKING)
                setCaption("Moved to background task. What else can I help with?")
                platform.speak("Moved to background task. What else can I help with?") {
                    scheduleResumeAfterSpeech()
                }
            }
            HandsFreeTurnStatus.FAILED_RETRYABLE -> {
                if (turnCompleted) return
                turnCompleted = true
                setPhase(HandsFreePhase.SPEAKING)
                setCaption("I ran into a connection issue.")
                platform.speak("I ran into a connection issue. Please try again.") {
                    scheduleResumeAfterSpeech()
                }
            }
            HandsFreeTurnStatus.CANCELLED -> {
                if (turnCompleted) return
                turnCompleted = true
                pause("Cancelled — tap Resume to continue")
            }
            else -> {}
        }
    }
}
