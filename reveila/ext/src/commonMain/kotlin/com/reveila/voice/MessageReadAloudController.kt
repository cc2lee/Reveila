package com.reveila.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Observable playback state for on-demand per-message read-aloud ("Listen" on chat bubbles). */
data class MessageReadAloudState(
    val messageId: String? = null,
    val isPaused: Boolean = false
) {
    val isActive: Boolean get() = messageId != null
    val isSpeaking: Boolean get() = messageId != null && !isPaused
}

/**
 * Platform-independent controller for reading an individual chat message aloud with sentence-level
 * Pause / Resume / Stop support. All calls and [VoicePlatform] callbacks must run on the UI/main thread.
 */
class MessageReadAloudController(
    private val platform: VoicePlatform
) {
    private val _state = MutableStateFlow(MessageReadAloudState())
    val state: StateFlow<MessageReadAloudState> = _state.asStateFlow()

    private val pendingQueue = ArrayDeque<String>()
    private var activeSentence: String? = null
    private var dispatchSeq = 0L
    private var pumping = false

    /** Starts reading [text] for [messageId] from the beginning (stopping any previously playing message). */
    fun play(messageId: String, text: String) {
        val wasAudioActive = activeSentence != null
        clearInternal()
        if (wasAudioActive) {
            platform.stopSpeaking()
        }
        val chunker = StreamingSentenceChunker()
        val sentences = (chunker.pollCompletedSentences(text) + chunker.flushRemaining(text))
            .filter { it.isNotBlank() }
        if (sentences.isEmpty()) {
            _state.value = MessageReadAloudState()
            platform.setPlaybackAudioFocusActive(false)
            return
        }
        sentences.forEach { pendingQueue.addLast(it) }
        _state.value = MessageReadAloudState(messageId = messageId, isPaused = false)
        platform.setPlaybackAudioFocusActive(true) {
            pause()
        }
        pumpQueue()
    }

    /** Pauses the currently reading message, preserving the interrupted sentence so [resume] continues cleanly. */
    fun pause() {
        val current = _state.value
        if (current.messageId == null || current.isPaused) return
        dispatchSeq++
        activeSentence?.let { pendingQueue.addFirst(it) }
        activeSentence = null
        _state.value = current.copy(isPaused = true)
        platform.stopSpeaking()
        platform.setPlaybackAudioFocusActive(false)
    }

    /** Continues reading the paused message from the interrupted sentence. */
    fun resume() {
        val current = _state.value
        if (current.messageId == null || !current.isPaused) return
        if (pendingQueue.isEmpty()) {
            _state.value = MessageReadAloudState()
            platform.setPlaybackAudioFocusActive(false)
            return
        }
        _state.value = current.copy(isPaused = false)
        platform.setPlaybackAudioFocusActive(true) {
            pause()
        }
        pumpQueue()
    }

    /**
     * Single-button toggle for a specific message bubble:
     * - Idle (or another message active): starts reading [messageId].
     * - Currently reading [messageId]: pauses reading.
     * - Currently paused on [messageId]: resumes reading.
     */
    fun togglePlayPause(messageId: String, text: String) {
        val current = _state.value
        when {
            current.messageId == messageId && !current.isPaused -> pause()
            current.messageId == messageId && current.isPaused -> resume()
            else -> play(messageId, text)
        }
    }

    /** Stops playback completely and resets the active message back to idle ("Listen"). */
    fun stop() {
        val hadAudio = activeSentence != null || _state.value.isSpeaking
        clearInternal()
        _state.value = MessageReadAloudState()
        if (hadAudio) {
            platform.stopSpeaking()
        }
        platform.setPlaybackAudioFocusActive(false)
    }

    /**
     * Resets state and invalidates pending callbacks without calling [VoicePlatform.stopSpeaking].
     * Use when another voice subsystem (e.g. hands-free conversation) is taking over audio output.
     */
    fun detach() {
        clearInternal()
        _state.value = MessageReadAloudState()
        platform.setPlaybackAudioFocusActive(false)
    }

    private fun clearInternal() {
        dispatchSeq++
        pendingQueue.clear()
        activeSentence = null
    }

    private fun pumpQueue() {
        if (pumping) return
        pumping = true
        try {
            while (_state.value.isSpeaking && activeSentence == null) {
                val next = pendingQueue.removeFirstOrNull()
                if (next != null) {
                    activeSentence = next
                    val seq = ++dispatchSeq
                    var completedSync = false
                    platform.speakQueued(next) {
                        if (seq != dispatchSeq) return@speakQueued
                        activeSentence = null
                        if (pumping) {
                            completedSync = true
                        } else if (_state.value.isSpeaking) {
                            pumpQueue()
                        }
                    }
                    if (!completedSync) break
                } else {
                    _state.value = MessageReadAloudState()
                    platform.setPlaybackAudioFocusActive(false)
                    break
                }
            }
        } finally {
            pumping = false
        }
    }
}
