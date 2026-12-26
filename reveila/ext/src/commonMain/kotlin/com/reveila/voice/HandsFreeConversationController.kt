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
    /**
     * When true (default), a finished spoken transcript is submitted automatically.
     * When false, the transcript is placed into the editable composer so the user can review, correct,
     * or extend it (especially useful for non-native speakers) and submit it manually with Send.
     */
    val autoSendEnabled: Boolean = true,
    /** Number of completed user prompts in this session (used to fade out first-turn pacing hints). */
    val completedTurns: Int = 0,
    /** Sub-status shown during [HandsFreePhase.THINKING] (e.g. "Routing request…", "Drafting reply…"). */
    val thinkingDetail: String = "",
    /** True while [HandsFreePhase.PAUSED] is holding Aegis's reading aloud so [HandsFreeConversationController.resume] continues from where it left off. */
    val isReadingPaused: Boolean = false,
    /** Active language preference for voice chat labels, STT, and TTS. */
    val voiceLanguage: VoiceLanguage = VoiceLanguage.ENGLISH
) {
    val isActive: Boolean get() = phase != HandsFreePhase.INACTIVE
    val isUserSpeaking: Boolean get() = phase == HandsFreePhase.LISTENING && isCapturingSpeech
    val isWakeGated: Boolean get() = phase == HandsFreePhase.LISTENING && wakeWordEnabled && !awaitingFollowUp && !isCapturingSpeech
    val canTapSpeak: Boolean get() =
        phase == HandsFreePhase.SPEAKING ||
            phase == HandsFreePhase.THINKING ||
            phase == HandsFreePhase.TRANSCRIBING ||
            isWakeGated ||
            (phase == HandsFreePhase.PAUSED && isReadingPaused)

    /**
     * Single alternating status string for unified voice-composer headers.
     * Reserves "Speaking…" for user speech and "<assistantName> is reading…" for TTS output.
     */
    fun statusLabel(assistantName: String = "Aegis"): String {
        if (voiceLanguage == VoiceLanguage.MANDARIN) {
            return when (phase) {
                HandsFreePhase.LISTENING -> when {
                    isUserSpeaking -> "说话中…"
                    isWakeGated -> "等待唤醒词…"
                    else -> "聆听中…"
                }
                HandsFreePhase.TRANSCRIBING -> "正在转写…"
                HandsFreePhase.THINKING -> thinkingDetail.ifBlank { "思考中…" }
                HandsFreePhase.SPEAKING -> "$assistantName 正在朗读…"
                HandsFreePhase.PAUSED -> if (isReadingPaused) "朗读已暂停" else "已暂停"
                HandsFreePhase.INACTIVE -> ""
            }
        }
        return when (phase) {
            HandsFreePhase.LISTENING -> when {
                isUserSpeaking -> "Speaking…"
                isWakeGated -> "Listening for wake word…"
                else -> "Listening…"
            }
            HandsFreePhase.TRANSCRIBING -> "Transcribing…"
            HandsFreePhase.THINKING -> thinkingDetail.ifBlank { "Thinking…" }
            HandsFreePhase.SPEAKING -> "$assistantName is reading…"
            HandsFreePhase.PAUSED -> if (isReadingPaused) "Reading paused" else "Paused"
            HandsFreePhase.INACTIVE -> ""
        }
    }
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

/**
 * If the wake-free listening state ("Listening…") sees neither speech onset nor any capture callback for
 * this long, the audio path is considered stuck (e.g. a Bluetooth/car mic route delivering silence) and
 * the controller recovers it: reopen the mic with a fallback source and restart the listening cycle.
 * Wake-gated standby is exempt — it is supposed to wait indefinitely for the wake command.
 */
private const val LISTEN_STUCK_WATCHDOG_MS = 10_000L

class HandsFreeConversationController(
    private val platform: VoicePlatform,
    private val host: HandsFreeHost,
    private val scope: CoroutineScope,
    private val followUpWindowMs: Long = 0L,
    private val wakeWordPhrase: String = "Aegin",
    private val listenWatchdogMs: Long = LISTEN_STUCK_WATCHDOG_MS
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
    private val pendingSpeechQueue = ArrayDeque<String>()
    private var activeSpokenSentence: String? = null
    private var speechDispatchSeq = 0L
    private var speechPaused = false
    private var pumpingSpeech = false
    private var pauseCaptionAfterSpeech: String? = null

    private var activeTurnId: String? = null
    private var lastSeenTurnCount = 0
    private var hasQueuedAnyTts = false
    private var turnCompleted = false
    private var forceLocalWhisper = false
    private var osErrorStreak = 0
    private var followUpDeadlineMs = 0L
    private var listeningStartedAtMs = 0L
    private var pendingTransitionJob: Job? = null
    private var listenWatchdogJob: Job? = null
    private var listenWatchdogSilentFires = 0
    private var listenWatchdogPeakRms = 0f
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
                _state.map { it.phase to it.wakeWordEnabled }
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
        val changed = _state.value.wakeWordEnabled != enabled
        update { it.copy(wakeWordEnabled = enabled, awaitingFollowUp = false) }
        followUpDeadlineMs = 0L
        if (phase == HandsFreePhase.LISTENING) {
            if (changed) {
                startListeningCycle(announceReadyCue = !enabled)
            } else {
                setCaption(if (enabled) wakeListeningCaption() else "Your turn — speak at a steady pace")
            }
        }
    }

    /** Invoked when audio cues setting changes (persist it from the host). */
    var onAudioCuesSettingChanged: ((Boolean) -> Unit)? = null

    fun setAudioCuesEnabled(enabled: Boolean) {
        update { it.copy(audioCuesEnabled = enabled) }
        onAudioCuesSettingChanged?.invoke(enabled)
    }

    /** Invoked when the manual/auto send setting changes (persist it from the host). */
    var onAutoSendSettingChanged: ((Boolean) -> Unit)? = null

    /**
     * Switches between auto-send (default: a finished spoken transcript is submitted immediately) and
     * manual-send (the transcript stays in the editable composer until the user taps Send).
     */
    fun setAutoSendEnabled(enabled: Boolean) {
        update { it.copy(autoSendEnabled = enabled) }
        onAutoSendSettingChanged?.invoke(enabled)
    }

    fun setVoiceLanguage(language: VoiceLanguage) {
        if (_state.value.voiceLanguage != language) {
            update { it.copy(voiceLanguage = language) }
        }
        platform.setVoiceLanguage(language)
    }

    private val isMandarin: Boolean get() = _state.value.voiceLanguage == VoiceLanguage.MANDARIN

    /** Invoked when voice transcription updates or clears the shared editable composer input field. */
    var onDraftTextChanged: ((String) -> Unit)? = null
    /** Supplies the current text inside the editable composer input field (including manual edits). */
    var draftTextProvider: (() -> String)? = null

    /** Snapshot of any existing draft text in the input field when a new spoken utterance begins. */
    private var utteranceBaseDraft: String = ""

    private fun joinVoiceDraft(base: String, addition: String): String {
        val b = base.trim()
        val a = addition.trim()
        return when {
            b.isEmpty() -> a
            a.isEmpty() -> b
            else -> "$b $a"
        }
    }

    /**
     * Wake commands (Reveila/Aegin/Aegis Listen | Stop | Resume) are the default in EVERY audio mode —
     * built-in loudspeaker, wired headset, Bluetooth headset and car audio — whenever the keyword spotter
     * is available. Headset connection no longer toggles wake mode.
     */
    private fun syncWakeWordMode() {
        val enable = platform.isWakeWordKwsAvailable
        if (_state.value.wakeWordEnabled != enable) {
            setWakeWordEnabled(enable)
        }
    }

    /** Immediately locks in and transcribes the utterance currently being spoken (skips remaining silence wait). */
    fun sendCurrentUtteranceNow() {
        if (phase == HandsFreePhase.LISTENING && _state.value.isCapturingSpeech) {
            platform.finishCurrentUtterance()
        }
    }

    /**
     * Pauses Aegis while reading aloud so [resume] continues from the interrupted sentence and
     * any remaining (or still-streaming) sentences later.
     */
    fun pauseReading(reason: String = "Reading paused — tap Resume to continue") {
        if (phase != HandsFreePhase.SPEAKING) return
        cancelListenWatchdog()
        diag("pauseReading: $reason")
        val hasResumableSpeech = activeSpokenSentence != null ||
            pendingSpeechQueue.isNotEmpty() ||
            (awaitingTurnResponse && !turnCompleted)
        if (!hasResumableSpeech) {
            pause("Paused — tap Resume")
            return
        }
        cancelPendingTransition()
        clearBusySpeechWarning()
        speechDispatchSeq++
        activeSpokenSentence?.let { current ->
            pendingSpeechQueue.addFirst(current)
        }
        activeSpokenSentence = null
        speechPaused = true
        silenceTracker.reset()
        _rmsLevel.value = 0f
        _silenceProgress.value = 0f
        // Tear down capture/speech/audio focus BEFORE flipping to PAUSED, so the PAUSED-state observer
        // (which arms the paused command monitor) always runs after the teardown and never races it.
        stopContinuous()
        stopCommandMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        // Release audio focus while paused; resume() re-acquires it.
        platform.setHandsFreeActive(false)
        update {
            it.copy(
                phase = HandsFreePhase.PAUSED,
                isReadingPaused = true,
                spokenCaption = reason,
                consecutiveTimeouts = 0,
                isCapturingSpeech = false,
                thinkingDetail = ""
            )
        }
        // In wake-word mode keep a KWS-only monitor armed so "Reveila/Aegin/Aegis Resume" (or Listen/Stop)
        // can be spoken while paused.
        syncBargeInMonitor()
    }

    /**
     * Single-button toggle for Pause / Resume across both reading aloud and voice dictation.
     */
    fun togglePause() {
        when (phase) {
            HandsFreePhase.SPEAKING -> pauseReading()
            HandsFreePhase.LISTENING -> pauseForEditing()
            HandsFreePhase.PAUSED -> resume()
            else -> {}
        }
    }

    /**
     * Stops active voice capture/transcription immediately while keeping any already-transcribed text
     * inside the editable chat input field so the user can edit, attach files, Clear, Send, or Resume.
     */
    fun pauseForEditing() {
        if (phase == HandsFreePhase.INACTIVE || phase == HandsFreePhase.PAUSED) return
        val hasTextOrSpeech = _state.value.isCapturingSpeech || draftTextProvider?.invoke().orEmpty().isNotBlank()
        platform.cancelCurrentUtterance()
        pause(if (hasTextOrSpeech) "Paused — edit text, tap Send, or tap Resume" else "Paused — tap Resume to continue")
    }

    /**
     * Erases the current spoken text from the input field and discards any in-progress utterance,
     * immediately restarting fresh listening if the session is active and not paused.
     */
    fun clearCurrentSpeech() {
        if (phase == HandsFreePhase.INACTIVE) return
        utteranceBaseDraft = ""
        setTranscript("")
        onDraftTextChanged?.invoke("")
        _silenceProgress.value = 0f
        if (phase == HandsFreePhase.LISTENING || phase == HandsFreePhase.TRANSCRIBING) {
            if (continuousActive) {
                platform.cancelCurrentUtterance()
                update {
                    it.copy(
                        phase = HandsFreePhase.LISTENING,
                        isCapturingSpeech = false,
                        userTranscript = "",
                        spokenCaption = if (wakeWordEnabled && !awaitingFollowUp) wakeListeningCaption() else "Listening…"
                    )
                }
            } else {
                platform.cancelListening()
                startListeningCycle(clearTranscript = true, announceReadyCue = false)
            }
        }
    }

    /**
     * Submits manually typed/edited text (and any attached files via host) directly through the active
     * voice session so Aegis processes the prompt and reads the response aloud, then returns to listening.
     */
    fun submitDraftPrompt(text: String) {
        if (phase == HandsFreePhase.INACTIVE) return
        val clean = text.trim()
        cancelPendingTransition()
        clearBusySpeechWarning()
        resetSpeechQueue()
        platform.cancelCurrentUtterance()
        stopCommandMonitor()
        platform.stopSpeaking()
        utteranceBaseDraft = ""
        onDraftTextChanged?.invoke("")
        if (phase == HandsFreePhase.PAUSED) {
            // Re-acquire audio focus/hands-free hooks if user tapped Send after Pause.
            acquireHandsFreeAudioHooks()
            syncWakeWordMode()
        }
        update { it.copy(isReadingPaused = false) }
        // Explicit manual submission (Send button) must always submit, regardless of the auto-send setting.
        submitRecognizedPrompt(clean, autoSubmit = false)
    }

    private fun acquireHandsFreeAudioHooks() {
        platform.setHandsFreeActive(true) {
            pauseForAudioInterruption()
        }
        platform.setHeadsetConnectionListener { _ -> syncWakeWordMode() }
    }

    private fun pauseForAudioInterruption() {
        val msg = "Paused for audio interruption — tap Resume"
        if (phase == HandsFreePhase.SPEAKING) {
            pauseReading(msg)
        } else {
            pause(msg)
        }
    }

    private fun resetSpeechQueue() {
        speechDispatchSeq++
        pendingSpeechQueue.clear()
        activeSpokenSentence = null
        speechPaused = false
        pauseCaptionAfterSpeech = null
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
        resetSpeechQueue()
        silenceTracker.reset()
        setTimeouts(0)
        forceLocalWhisper = false
        osErrorStreak = 0
        continuousFailed = false
        awaitingTurnResponse = false
        activeTurnId = null
        lastSeenTurnCount = latestTurns.size
        setTranscript("")
        utteranceBaseDraft = draftTextProvider?.invoke().orEmpty().trim()
        _silenceProgress.value = 0f
        clearBusySpeechWarning()
        // Wake commands are the default in every audio mode (loudspeaker, wired, Bluetooth) when KWS is available.
        val wakeCommandsEnabled = platform.isWakeWordKwsAvailable
        listenWatchdogSilentFires = 0
        diag(
            "session start: wakeCommands=$wakeCommandsEnabled, headset=${platform.isHeadsetConnected}, " +
                "neuralVad=${platform.isNeuralVadSupported}, whisper=${platform.isWhisperLocalAvailable}"
        )
        update {
            it.copy(
                phase = HandsFreePhase.LISTENING,
                wakeWordEnabled = wakeCommandsEnabled,
                awaitingFollowUp = false,
                isCapturingSpeech = false,
                completedTurns = 0,
                thinkingDetail = "",
                isReadingPaused = false
            )
        }
        acquireHandsFreeAudioHooks()
        prepareNeuralVadSilently()
        startListeningCycle(announceReadyCue = !wakeCommandsEnabled)
        return null
    }

    fun stop() {
        cancelListenWatchdog()
        listenWatchdogSilentFires = 0
        diag("stop session")
        cancelPendingTransition()
        clearBusySpeechWarning()
        resetSpeechQueue()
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
                thinkingDetail = "",
                isReadingPaused = false
            )
        }
        stopContinuous()
        platform.setHeadsetConnectionListener(null)
        commandMonitorMode = CommandMonitorMode.NONE
        stopCommandMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        platform.setHandsFreeActive(false)
    }

    /** Releases platform resources when the owning UI is disposed. */
    fun dispose() {
        pendingTransitionJob?.cancel()
        pendingTransitionJob = null
        listenWatchdogJob?.cancel()
        listenWatchdogJob = null
        busyWarningJob?.cancel()
        busyWarningJob = null
        resetSpeechQueue()
        observers?.cancel()
        stopContinuous()
        platform.setHeadsetConnectionListener(null)
        commandMonitorMode = CommandMonitorMode.NONE
        stopCommandMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        platform.setHandsFreeActive(false)
    }

    fun pause(reason: String) {
        if (phase == HandsFreePhase.INACTIVE) return
        cancelListenWatchdog()
        diag("pause: $reason")
        cancelPendingTransition()
        clearBusySpeechWarning()
        resetSpeechQueue()
        awaitingTurnResponse = false
        silenceTracker.reset()
        _rmsLevel.value = 0f
        _silenceProgress.value = 0f
        // Tear down capture/speech/audio focus BEFORE flipping to PAUSED, so the PAUSED-state observer
        // (which arms the paused command monitor) always runs after the teardown and never races it.
        stopContinuous()
        stopCommandMonitor()
        platform.cancelListening()
        platform.stopSpeaking()
        // Release the microphone and audio focus while paused; resume() re-acquires them.
        platform.setHandsFreeActive(false)
        update {
            it.copy(
                phase = HandsFreePhase.PAUSED,
                isReadingPaused = false,
                spokenCaption = reason,
                consecutiveTimeouts = 0,
                isCapturingSpeech = false,
                thinkingDetail = ""
            )
        }
        // In wake-word mode keep a KWS-only monitor armed so "Reveila/Aegin/Aegis Resume" (or Listen/Stop)
        // can be spoken while paused.
        syncBargeInMonitor()
    }

    /** Resume from [HandsFreePhase.PAUSED]. Continues reading aloud if paused mid-reply, or resumes listening. */
    fun resume() {
        if (phase != HandsFreePhase.PAUSED) return
        diag("resume")
        setTimeouts(0)
        silenceTracker.reset()
        forceLocalWhisper = false
        osErrorStreak = 0
        val wasSpeechPaused = speechPaused
        speechPaused = false
        // Wake commands stay enabled in every audio mode (loudspeaker, wired, Bluetooth) when KWS is available.
        val wakeCommandsEnabled = platform.isWakeWordKwsAvailable
        acquireHandsFreeAudioHooks()
        prepareNeuralVadSilently()
        if (wasSpeechPaused) {
            val hasMoreToRead = pendingSpeechQueue.isNotEmpty() || (awaitingTurnResponse && !turnCompleted)
            if (hasMoreToRead) {
                update {
                    it.copy(
                        phase = HandsFreePhase.SPEAKING,
                        isReadingPaused = false,
                        wakeWordEnabled = wakeCommandsEnabled,
                        thinkingDetail = ""
                    )
                }
                pumpSpeechQueue()
                return
            }
        }
        utteranceBaseDraft = draftTextProvider?.invoke().orEmpty().trim()
        update {
            it.copy(
                isReadingPaused = false,
                wakeWordEnabled = wakeCommandsEnabled,
                awaitingFollowUp = utteranceBaseDraft.isNotEmpty() && wakeCommandsEnabled
            )
        }
        startListeningCycle(announceReadyCue = !wakeCommandsEnabled || utteranceBaseDraft.isNotEmpty())
    }

    /** The app needs on-screen confirmation (e.g. model switch) while a turn is being submitted. */
    fun pauseForExternalConfirmation(caption: String) {
        if (phase == HandsFreePhase.THINKING) {
            update { it.copy(phase = HandsFreePhase.PAUSED, isReadingPaused = false, spokenCaption = caption) }
        }
    }

    /**
     * Stops speech/turn and returns immediately into the active Listening loop without requiring
     * a wake word and with no auto-timeout (stays listening until the user speaks, pauses, or ends).
     */
    fun interruptAndListen(
        triggeredByWakeWord: Boolean = false,
        customCaption: String? = null
    ) {
        if (phase == HandsFreePhase.INACTIVE) return
        cancelListenWatchdog()
        diag("interruptAndListen (triggeredByWakeWord=$triggeredByWakeWord)")
        val wasPaused = phase == HandsFreePhase.PAUSED
        val shouldCancelTurn = activeTurnId != null ||
            awaitingTurnResponse ||
            phase == HandsFreePhase.THINKING ||
            phase == HandsFreePhase.SPEAKING
        cancelPendingTransition()
        resetSpeechQueue()
        stopCommandMonitor()
        platform.stopSpeaking()
        if (shouldCancelTurn) {
            host.cancelTurn(activeTurnId)
        }
        awaitingTurnResponse = false
        hasQueuedAnyTts = false
        turnCompleted = false
        silenceTracker.reset()
        forceLocalWhisper = false
        osErrorStreak = 0
        followUpDeadlineMs = 0L
        chunker.reset()
        activeTurnId = null
        if (wasPaused) {
            acquireHandsFreeAudioHooks()
            syncWakeWordMode()
            prepareNeuralVadSilently()
        }
        // Enter wake-free listening immediately (WAKE_CONFIRMED if wake word is on, OPEN_MIC if off).
        update {
            it.copy(
                isReadingPaused = false,
                awaitingFollowUp = wakeWordEnabled || triggeredByWakeWord,
                consecutiveTimeouts = 0
            )
        }
        listeningAfterBargeIn = triggeredByWakeWord
        setCaption(if (!customCaption.isNullOrBlank()) customCaption else "Listening…")
        startListeningCycle(preserveCaption = true, clearTranscript = true, announceReadyCue = true)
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

    /** Writes a line to the platform's voice diagnostics log (Android persists a rolling session log). */
    private fun diag(message: String) {
        runCatching { platform.logVoiceDiag(message) }
    }

    private fun cancelListenWatchdog() {
        listenWatchdogJob?.cancel()
        listenWatchdogJob = null
    }

    /**
     * Watchdog for the wake-free "Listening…" state: if neither speech onset nor a capture callback arrives
     * within [LISTEN_STUCK_WATCHDOG_MS], recover the audio path (platform reopens the mic with a fallback
     * source, then the listening cycle restarts) and tell the user instead of hanging silently forever.
     */
    private fun armListenWatchdog() {
        cancelListenWatchdog()
        listenWatchdogPeakRms = 0f
        val s = _state.value
        if (s.phase != HandsFreePhase.LISTENING || s.isWakeGated) return
        listenWatchdogJob = scope.launch {
            delay(listenWatchdogMs)
            listenWatchdogJob = null
            val cur = _state.value
            if (cur.phase == HandsFreePhase.LISTENING && !cur.isWakeGated && !cur.isCapturingSpeech) {
                listenWatchdogSilentFires++
                // Mic level is scaled ×5: a healthy quiet room peaks around 0.005-0.01; < 0.004 over the whole
                // silent window means the capture is delivering (near) digital silence (dead/muted route).
                val micLooksSilent = listenWatchdogPeakRms < 0.004f
                diag(
                    "listen watchdog: stuck in LISTENING (awaitingFollowUp=${cur.awaitingFollowUp}, " +
                        "continuous=$continuousActive, wakeEnabled=${cur.wakeWordEnabled}, rms=${_rmsLevel.value}, " +
                        "peakRms=$listenWatchdogPeakRms, fires=$listenWatchdogSilentFires, reopenMic=$micLooksSilent)"
                )
                if (micLooksSilent) platform.recoverListeningAudio()
                setCaption("Voice input restarted — listening…")
                restartListeningLater(350L, preserveCaption = true, clearTranscript = true)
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
        stopCommandMonitor()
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
                    wakeWordEnabled && awaitingFollowUp -> "Listening…"
                    wakeWordEnabled -> wakeListeningCaption()
                    else -> "Listening…"
                }
            )
        }
        val continuousMode = when {
            awaitingFollowUp -> ContinuousListenMode.WAKE_CONFIRMED
            wakeWordEnabled -> ContinuousListenMode.WAKE_WORD
            else -> ContinuousListenMode.OPEN_MIC
        }
        if (!continuousFailed && !forceLocalWhisper && platform.isContinuousListeningSupported(continuousMode)) {
            continuousActive = true
            platform.startContinuousListening(continuousMode, continuousListener)
            diag("listening cycle started: continuous mode=$continuousMode (awaitingFollowUp=$awaitingFollowUp)")
            armListenWatchdog()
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
                if (phase == HandsFreePhase.LISTENING) {
                    val cleaned = stripNonSpeechTranscriptArtifacts(partial)
                    if (cleaned.isNotBlank()) {
                        val merged = joinVoiceDraft(utteranceBaseDraft, cleaned)
                        update { it.copy(isCapturingSpeech = true, userTranscript = merged, spokenCaption = "Speaking…") }
                        onDraftTextChanged?.invoke(merged)
                    }
                }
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
        diag("listening cycle started: classic mode=$captureMode (awaitingFollowUp=$awaitingFollowUp)")
        armListenWatchdog()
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
        // Pure voice command recognised from the STT transcript (KWS-miss fallback): "<Brand> Listen/Stop/Resume".
        if (wakeWordEnabled) {
            val transcriptCommand = voiceCommandFromTranscript(cleaned)
            if (transcriptCommand != null) {
                executeVoiceCommand(transcriptCommand)
                return
            }
        }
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
                            spokenCaption = "Ignored: \"$heardPreview\" • Say \"$wakeWordPhrase Listen\" to talk"
                        )
                    }
                    restartListeningLater(450L, preserveCaption = true, clearTranscript = false)
                    return
                }
                WakeWordMatch.WakeWordOnly -> {
                    val isZh = _state.value.voiceLanguage == VoiceLanguage.MANDARIN
                    stopContinuous()
                    setAwaitingFollowUp(true)
                    setTranscript(cleaned)
                    setPhase(HandsFreePhase.SPEAKING)
                    setCaption(if (isZh) "请说…" else "Yes? Go ahead…")
                    platform.speak(if (isZh) "请说？" else "Yes?") {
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
        val combinedPrompt = joinVoiceDraft(utteranceBaseDraft, effectivePrompt)
        utteranceBaseDraft = ""
        onDraftTextChanged?.invoke("")
        submitRecognizedPrompt(combinedPrompt)
    }

    /**
     * Common tail for an accepted spoken request: exit command check, then submit to the chat engine.
     *
     * @param autoSubmit true for a finished spoken transcript (honours the Auto Send setting),
     *   false when the user explicitly submitted the draft via Send.
     */
    private fun submitRecognizedPrompt(effectivePrompt: String, autoSubmit: Boolean = true) {
        cancelListenWatchdog()
        listenWatchdogSilentFires = 0
        diag("submit prompt: len=${effectivePrompt.length}, autoSubmit=$autoSubmit")
        stopContinuous()
        clearBusySpeechWarning()
        _silenceProgress.value = 0f
        setTranscript(effectivePrompt)
        if (isHandsFreeExitCommand(effectivePrompt)) {
            val exitMsg = if (isMandarin || containsCjk(effectivePrompt)) "正在结束语音聊天。" else "Ending hands-free mode."
            setPhase(HandsFreePhase.SPEAKING)
            setCaption(exitMsg)
            platform.speak(exitMsg) { stop() }
            return
        }
        if (autoSubmit && !_state.value.autoSendEnabled) {
            // Manual-send mode: keep the finished transcript in the editable composer so the user can
            // review, correct, or extend it and submit it themselves with Send (or tap Resume to talk again).
            onDraftTextChanged?.invoke(effectivePrompt)
            pause(if (isMandarin) "可编辑后点击发送" else "Review or edit, then tap Send")
            return
        }
        chunker.reset()
        resetSpeechQueue()
        hasQueuedAnyTts = false
        turnCompleted = false
        activeTurnId = null
        lastSeenTurnCount = latestTurns.size
        awaitingTurnResponse = true
        update {
            it.copy(
                phase = HandsFreePhase.THINKING,
                isCapturingSpeech = false,
                isReadingPaused = false,
                completedTurns = it.completedTurns + 1,
                thinkingDetail = "Thinking…",
                spokenCaption = "Thinking — hold on a moment…"
            )
        }
        host.submitPrompt(effectivePrompt) { turnId ->
            if (phase == HandsFreePhase.THINKING || phase == HandsFreePhase.SPEAKING || (phase == HandsFreePhase.PAUSED && speechPaused)) {
                activeTurnId = turnId
                driveTurns()
            }
        }
    }

    private fun handleNoSpeechTimeout() {
        if (!isListeningOrTranscribing()) return
        _rmsLevel.value = 0f
        val isWakeIdle = wakeWordEnabled && !awaitingFollowUp
        diag("no speech timeout (isWakeIdle=$isWakeIdle, continuous=$continuousActive)")
        // Stay continuously in the listening loop until the user ends or pauses voice chat (no auto-timeout).
        setCaption(
            if (isWakeIdle) wakeListeningCaption() else "Listening — speak anytime"
        )
        restartListeningLater(450L, preserveCaption = true, clearTranscript = true)
    }

    private fun handleError(err: String, captureMode: VoiceCaptureMode) {
        if (!isListeningOrTranscribing()) return
        diag("voice error: $err (mode=$captureMode, streak=$osErrorStreak)")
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

    private fun wakeListeningCaption() =
        "Listening • Say \"$wakeWordPhrase Listen\", \"$wakeWordPhrase Stop\", or \"$wakeWordPhrase Resume\""

    private val continuousListener = object : ContinuousListeningListener {
        override fun onWakeWordDetected(keyword: String) {
            if (phase != HandsFreePhase.LISTENING) return
            diag("wake command heard: $keyword -> ${voiceCommandFromKeyword(keyword)}")
            when (voiceCommandFromKeyword(keyword)) {
                VoiceCommand.LISTEN -> {
                    // Activation command ("Reveila/Aegin/Aegis Listen"): arm wake-free listening for the request.
                    clearBusySpeechWarning()
                    _silenceProgress.value = 0f
                    followUpDeadlineMs = 0L
                    playCue(VoiceCue.READY)
                    update {
                        it.copy(
                            awaitingFollowUp = true,
                            isCapturingSpeech = false,
                            userTranscript = "",
                            spokenCaption = "Listening — go ahead…"
                        )
                    }
                    armListenWatchdog()
                }
                VoiceCommand.STOP -> pause("Paused — say \"Resume\" or tap Resume")
                VoiceCommand.RESUME -> { /* Nothing is paused while listening: no-op. */ }
                null -> { /* Bare/legacy labels are no longer wake words: ignore. */ }
            }
        }

        override fun onSpeechStarted() {
            cancelListenWatchdog()
            listenWatchdogSilentFires = 0
            diag("speech detected (continuous capture)")
            speechStartedSinceWakeOnly = true
            utteranceBaseDraft = draftTextProvider?.invoke().orEmpty().trim()
            clearBusySpeechWarning()
            _silenceProgress.value = 0f
            if (phase == HandsFreePhase.LISTENING) {
                update {
                    it.copy(
                        isCapturingSpeech = true,
                        spokenCaption = "Speaking…"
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
            cancelListenWatchdog()
            diag("utterance ended — transcribing")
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
            if (!isListeningOrTranscribing()) return
            val cleaned = stripNonSpeechTranscriptArtifacts(text)
            val display = if (awaitingFollowUp) resolveWakeConfirmedPrompt(cleaned) else cleaned
            if (display.isNotBlank()) {
                val merged = joinVoiceDraft(utteranceBaseDraft, display)
                setTranscript(merged)
                onDraftTextChanged?.invoke(merged)
            }
        }

        override fun onUtterance(transcript: String, wakeWordConfirmed: Boolean) {
            if (!isListeningOrTranscribing()) return
            cancelListenWatchdog()
            listenWatchdogSilentFires = 0
            cancelPendingTransition()
            clearBusySpeechWarning()
            _rmsLevel.value = 0f
            _silenceProgress.value = 0f
            update { it.copy(isCapturingSpeech = false) }
            setTimeouts(0)
            silenceTracker.reset()
            val cleaned = stripNonSpeechTranscriptArtifacts(transcript)
            diag("utterance transcribed: wakeConfirmed=$wakeWordConfirmed len=${cleaned.length}")
            if (!wakeWordConfirmed) {
                if (cleaned.isBlank()) onUtteranceDiscarded() else handleFinal(cleaned)
                return
            }
            if (cleaned.isBlank()) {
                // Nothing intelligible after confirmed wake word (e.g. short pause or OS-STT no-match):
                // stay cleanly in active Listening mode (WAKE_CONFIRMED) instead of falling back to Standby.
                val isZh = _state.value.voiceLanguage == VoiceLanguage.MANDARIN
                followUpDeadlineMs = 0L
                update {
                    it.copy(
                        phase = HandsFreePhase.LISTENING,
                        awaitingFollowUp = true,
                        isCapturingSpeech = false,
                        userTranscript = "",
                        spokenCaption = if (isZh) "请说，正在聆听您的请求…" else "Your turn — listening for your request…"
                    )
                }
                platform.startContinuousListening(ContinuousListenMode.WAKE_CONFIRMED, this)
                armListenWatchdog()
                return
            }
            val prompt = resolveWakeConfirmedPrompt(cleaned)
            if (prompt.isBlank()) {
                // Only the wake word so far ("Hey Aegin… what's…"): keep the same stream open and capture the request
                // without needing the wake word again. Speak "Yes?" only if the user does not continue on their own,
                // so the acknowledgement never talks over the question.
                val isZh = _state.value.voiceLanguage == VoiceLanguage.MANDARIN
                update {
                    it.copy(
                        phase = HandsFreePhase.LISTENING,
                        awaitingFollowUp = true,
                        isCapturingSpeech = false,
                        userTranscript = "",
                        spokenCaption = if (isZh) "请说…" else "Yes? Go ahead…"
                    )
                }
                speechStartedSinceWakeOnly = false
                platform.startContinuousListening(ContinuousListenMode.WAKE_CONFIRMED, this)
                armListenWatchdog()
                if (listeningAfterBargeIn || _state.value.audioCuesEnabled) {
                    // Already acknowledged by stopping speech or by the READY chime + green Listening state;
                    // stay continuously listening without interrupting the mic to speak "Yes?".
                    listeningAfterBargeIn = false
                    setCaption(if (isZh) "请说，正在聆听您的请求…" else "Your turn — listening for your request…")
                    return
                }
                scheduleTransition(WAKE_ONLY_ACK_DELAY_MS) {
                    if (phase != HandsFreePhase.LISTENING || speechStartedSinceWakeOnly || !awaitingFollowUp) return@scheduleTransition
                    stopContinuous()
                    setPhase(HandsFreePhase.SPEAKING)
                    platform.speak(if (isZh) "请说？" else "Yes?") {
                        scheduleTransition(180L) {
                            if (phase == HandsFreePhase.SPEAKING) startListeningCycle(preserveCaption = true)
                        }
                    }
                }
                return
            }
            setAwaitingFollowUp(false)
            listeningAfterBargeIn = false
            val combined = joinVoiceDraft(utteranceBaseDraft, prompt)
            utteranceBaseDraft = ""
            onDraftTextChanged?.invoke("")
            submitRecognizedPrompt(combined)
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
                        awaitingFollowUp -> "Your turn — listening for your request…"
                        wakeWordEnabled -> wakeListeningCaption()
                        else -> "Your turn — speak at a steady pace"
                    }
                )
            }
            diag("utterance discarded — back to listening (awaitingFollowUp=$awaitingFollowUp)")
            // A discarded capture (noise-only capture, explicit cancel, or a capture dropped by a mode switch) can
            // leave the engine silent with nobody speaking. onSpeechStarted() cancelled the stuck-listening
            // watchdog for that capture, so re-arm it here — otherwise "Listening…" could hang forever.
            armListenWatchdog()
        }

        override fun onFollowUpWindowExpired() {
            // Stay continuously in the listening loop with no auto-timeout until the user ends voice chat.
            if (phase == HandsFreePhase.LISTENING) {
                setCaption("Listening — speak anytime")
            }
        }

        override fun onIdleTimeout() {
            // Stay continuously in the listening loop until the user ends or manually pauses voice chat.
            if (phase != HandsFreePhase.LISTENING) return
            setCaption("Listening — speak anytime")
        }

        override fun onRmsLevel(level: Float) {
            if (level > listenWatchdogPeakRms) listenWatchdogPeakRms = level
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

    /** Which voice-command monitor is currently armed, so repeated sync calls never restart a live one. */
    private enum class CommandMonitorMode { NONE, SPEAKING, PAUSED }
    private var commandMonitorMode = CommandMonitorMode.NONE
    /** Bumped every time a monitor is actually armed; lets a command handler detect whether it re-armed. */
    private var commandMonitorGeneration = 0L

    /** Stops the command monitor and clears the armed-state cache so the next syncBargeInMonitor() re-arms. */
    private fun stopCommandMonitor() {
        commandMonitorMode = CommandMonitorMode.NONE
        platform.stopBargeInMonitor()
    }

    // Full-duplex voice-command monitor: armed while Aegis is reading aloud (barge-in) and while the
    // session is paused, whenever the keyword spotter is available (any audio output — loudspeaker,
    // wired, Bluetooth or car audio). It hears the three wake commands: Listen (stop reading + listen),
    // Stop (pause), Resume (resume the paused state).
    private fun syncBargeInMonitor() {
        val s = _state.value
        val speaking = s.phase == HandsFreePhase.SPEAKING
        val paused = s.phase == HandsFreePhase.PAUSED
        val supported = if (speaking) platform.isWakeWordInterruptSupported else platform.isWakeWordKwsAvailable
        val desired = when {
            (speaking || paused) && s.wakeWordEnabled && supported ->
                if (speaking) CommandMonitorMode.SPEAKING else CommandMonitorMode.PAUSED
            else -> CommandMonitorMode.NONE
        }
        // Never restart a monitor that is already armed for the same phase: restarts create a deaf gap
        // (e.g. when the state observer and pause()/resume() both sync right after a transition).
        if (desired == commandMonitorMode) return
        commandMonitorMode = desired
        if (desired != CommandMonitorMode.NONE) {
            commandMonitorGeneration++
            var lastSpottedKeyword = ""
            platform.startBargeInMonitor(
                requireWakeWord = true,
                onBargeInDetected = {
                    val genBefore = commandMonitorGeneration
                    if (lastSpottedKeyword.isEmpty()) {
                        // Open-mic (energy) barge-in carries no command keyword: keep legacy interrupt-and-listen.
                        if (phase == HandsFreePhase.SPEAKING) {
                            interruptAndListen(triggeredByWakeWord = true, customCaption = "Listening…")
                        }
                    } else {
                        voiceCommandFromKeyword(lastSpottedKeyword)?.let { executeVoiceCommand(it) }
                    }
                    // The detector disarms itself after any keyword hit. If the command was a no-op (e.g.
                    // "Resume" while already reading, "Stop" while already paused, or an ignored label) and
                    // no new monitor was armed by the action, force a re-arm for the current phase.
                    if ((phase == HandsFreePhase.SPEAKING || phase == HandsFreePhase.PAUSED) &&
                        commandMonitorGeneration == genBefore
                    ) {
                        commandMonitorMode = CommandMonitorMode.NONE
                        syncBargeInMonitor()
                    }
                },
                onWakeWordDetected = { kw ->
                    diag("barge-in monitor heard command: $kw")
                    lastSpottedKeyword = kw
                    val suffix = when (voiceCommandFromKeyword(kw)) {
                        VoiceCommand.LISTEN -> "listening…"
                        VoiceCommand.STOP -> "pausing…"
                        VoiceCommand.RESUME -> "resuming…"
                        null -> null
                    }
                    if (suffix != null) setCaption("Heard \"${kw.replace('_', ' ')}\" — $suffix")
                },
                onRmsLevel = { level ->
                    if (phase == HandsFreePhase.SPEAKING) _rmsLevel.value = level
                }
            )
        } else {
            stopCommandMonitor()
        }
    }

    /**
     * Executes one of the three wake commands:
     *  - [VoiceCommand.LISTEN]: stop reading aloud (if reading) and activate listening.
     *  - [VoiceCommand.STOP]: pause the voice chat (not ending the session).
     *  - [VoiceCommand.RESUME]: resume the previously paused state (no-op when nothing is paused).
     */
    private fun executeVoiceCommand(command: VoiceCommand) {
        diag("executeVoiceCommand: $command in phase $phase")
        when (command) {
            VoiceCommand.LISTEN -> when (phase) {
                HandsFreePhase.SPEAKING, HandsFreePhase.PAUSED ->
                    interruptAndListen(triggeredByWakeWord = true, customCaption = "Listening…")
                HandsFreePhase.LISTENING -> update {
                    it.copy(
                        awaitingFollowUp = true,
                        isCapturingSpeech = false,
                        spokenCaption = "Listening — go ahead…"
                    )
                }
                else -> {}
            }
            VoiceCommand.STOP -> when (phase) {
                HandsFreePhase.SPEAKING -> pauseReading()
                HandsFreePhase.INACTIVE, HandsFreePhase.PAUSED -> {}
                else -> pause("Paused — say \"Resume\" or tap Resume")
            }
            VoiceCommand.RESUME -> {
                if (phase == HandsFreePhase.PAUSED) resume()
            }
        }
    }

    // ------------------------------------------------------------------ turn driving (streaming TTS)

    private fun enqueueTurnSpeech(sentences: List<String>, pauseCaptionWhenDone: String? = null) {
        if (pauseCaptionWhenDone != null) {
            pauseCaptionAfterSpeech = pauseCaptionWhenDone
        }
        for (s in sentences) {
            if (s.isNotBlank()) {
                pendingSpeechQueue.addLast(s)
                hasQueuedAnyTts = true
            }
        }
        if (speechPaused) return
        if (phase == HandsFreePhase.THINKING || phase == HandsFreePhase.SPEAKING) {
            if (pendingSpeechQueue.isNotEmpty() || activeSpokenSentence != null) {
                if (phase != HandsFreePhase.SPEAKING) {
                    update { it.copy(phase = HandsFreePhase.SPEAKING, thinkingDetail = "") }
                }
                pumpSpeechQueue()
            } else if (turnCompleted) {
                if (phase != HandsFreePhase.SPEAKING) {
                    update { it.copy(phase = HandsFreePhase.SPEAKING, thinkingDetail = "") }
                }
                finishTurnSpeech()
            }
        }
    }

    private fun pumpSpeechQueue() {
        if (pumpingSpeech) return
        pumpingSpeech = true
        try {
            while (!speechPaused && phase == HandsFreePhase.SPEAKING && activeSpokenSentence == null) {
                val next = pendingSpeechQueue.removeFirstOrNull()
                if (next != null) {
                    activeSpokenSentence = next
                    update { it.copy(spokenCaption = next, thinkingDetail = "") }
                    val seq = ++speechDispatchSeq
                    var completedSync = false
                    platform.speakQueued(next) {
                        if (seq != speechDispatchSeq) return@speakQueued
                        activeSpokenSentence = null
                        if (pumpingSpeech) {
                            completedSync = true
                        } else if (phase == HandsFreePhase.SPEAKING && !speechPaused) {
                            pumpSpeechQueue()
                        }
                    }
                    if (!completedSync) break
                } else {
                    if (turnCompleted) finishTurnSpeech()
                    break
                }
            }
        } finally {
            pumpingSpeech = false
        }
    }

    private fun finishTurnSpeech() {
        val pauseCaption = pauseCaptionAfterSpeech
        pauseCaptionAfterSpeech = null
        if (pauseCaption != null) {
            pause(pauseCaption)
        } else {
            scheduleResumeAfterSpeech()
        }
    }

    private fun driveTurns() {
        if (!awaitingTurnResponse) return
        if (phase != HandsFreePhase.THINKING && phase != HandsFreePhase.SPEAKING && !(phase == HandsFreePhase.PAUSED && speechPaused)) return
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
                if (chunks.isNotEmpty()) {
                    enqueueTurnSpeech(chunks)
                }
            }
            HandsFreeTurnStatus.COMPLETED -> {
                if (turnCompleted) return
                turnCompleted = true
                if (trackedTurn.hasGovernancePrompt) {
                    val confirmMsg = if (isMandarin) "请在屏幕上确认此操作。" else "Please confirm the action on screen."
                    enqueueTurnSpeech(
                        sentences = listOf(confirmMsg),
                        pauseCaptionWhenDone = if (isMandarin) "等待您在屏幕上确认" else "Waiting for your confirmation on screen"
                    )
                    return
                }
                val remaining = chunker.pollCompletedSentences(trackedTurn.streamedText) +
                    chunker.flushRemaining(trackedTurn.streamedText)
                enqueueTurnSpeech(remaining)
            }
            HandsFreeTurnStatus.PROMOTED_TO_TASK -> {
                if (turnCompleted) return
                turnCompleted = true
                enqueueTurnSpeech(
                    listOf(
                        if (isMandarin) "已转为后台任务。还有什么我可以帮您？"
                        else "Moved to background task. What else can I help with?"
                    )
                )
            }
            HandsFreeTurnStatus.FAILED_RETRYABLE -> {
                if (turnCompleted) return
                turnCompleted = true
                enqueueTurnSpeech(
                    listOf(
                        if (isMandarin) "遇到连接问题，请重试。"
                        else "I ran into a connection issue. Please try again."
                    )
                )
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
