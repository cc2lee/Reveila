package com.reveila.aegin.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock

/**
 * App-scoped coordinator for non-blocking chat turns across Spaces.
 *
 * Key invariants:
 * 1. Same-space Tier 1 inline turns execute strictly FIFO so follow-up prompts never race on context.
 * 2. Turns survive UI navigation (switching between Home, Tasks, Settings) because execution is
 *    hosted in the coordinator's [SupervisorJob] scope rather than a composable scope.
 * 3. Resource concurrency is delegated to [InferenceLaneScheduler] (`LOCAL_GGUF` = 1 priority-ordered,
 *    `CLOUD_NETWORK` = 3 parallel).
 * 4. Queued or long-running turns can be cancelled individually or promoted to durable Tier 2
 *    background tasks without blocking subsequent prompts.
 */
class ChatTurnCoordinator(
    private val scheduler: InferenceLaneScheduler = InferenceLaneScheduler.Default,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clockMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val onCancelActiveInference: () -> Unit = {}
) {
    private data class QueuedEntry(
        val turnId: String,
        val executor: TurnExecutor,
        val onTurnUpdated: (ChatTurnState) -> Unit,
        val onTurnFinished: (ChatTurnState) -> Unit
    )

    private val lock = Mutex()
    private val pendingBySpace = mutableMapOf<String, ArrayDeque<QueuedEntry>>()
    private val activeJobBySpace = mutableMapOf<String, Pair<String, Job>>()
    private val pumpJobBySpace = mutableMapOf<String, Job>()
    private val enqueueChannel = Channel<Pair<ChatTurnState, QueuedEntry>>(Channel.UNLIMITED)

    private val _turnsBySpace = MutableStateFlow<Map<String, List<ChatTurnState>>>(emptyMap())
    val turnsBySpace: StateFlow<Map<String, List<ChatTurnState>>> = _turnsBySpace.asStateFlow()

    init {
        scope.launch {
            for ((initial, entry) in enqueueChannel) {
                lock.withLock {
                    val deque = pendingBySpace.getOrPut(initial.spaceId) { ArrayDeque() }
                    deque.addLast(entry)
                    upsertTurnLocked(initial)
                    recomputeQueuePositionsLocked(initial.spaceId)
                    ensurePumpRunningLocked(initial.spaceId)
                }
            }
        }
    }

    fun turnsForSpace(spaceId: String): Flow<List<ChatTurnState>> =
        turnsBySpace.map { it[spaceId].orEmpty() }

    fun currentTurnsForSpace(spaceId: String): List<ChatTurnState> =
        _turnsBySpace.value[spaceId].orEmpty()

    /**
     * Enqueues a prompt for non-blocking execution in [request.spaceId].
     * Returns immediately with the initial [ChatTurnState] (`QUEUED`).
     */
    fun enqueue(
        request: ChatTurnRequest,
        executor: TurnExecutor,
        onTurnUpdated: (ChatTurnState) -> Unit = {},
        onTurnFinished: (ChatTurnState) -> Unit = {}
    ): ChatTurnState {
        val now = clockMs()
        val initial = ChatTurnState(
            turnId = request.turnId,
            spaceId = request.spaceId,
            spaceName = request.spaceName,
            sessionId = request.sessionId,
            userMsgId = request.userMsgId,
            agentMsgId = request.agentMsgId,
            rawPrompt = request.rawPrompt,
            wirePrompt = request.wirePrompt,
            assistantMode = request.assistantMode,
            modeBadge = request.modeBadge,
            vaultScopePaths = request.vaultScopePaths,
            tier = request.tier,
            lane = request.lane,
            status = TurnStatus.QUEUED,
            queuePosition = 1,
            createdAtMs = now
        )

        enqueueChannel.trySend(initial to QueuedEntry(request.turnId, executor, onTurnUpdated, onTurnFinished))
        return initial
    }

    /**
     * Cancels a specific turn (either queued or currently active) in [spaceId].
     * Returns true if the turn was found and cancelled.
     */
    suspend fun cancelTurn(spaceId: String, turnId: String): Boolean {
        var cancelledTurn: ChatTurnState? = null
        var finishedCallback: ((ChatTurnState) -> Unit)? = null
        var jobToCancel: Job? = null

        lock.withLock {
            val deque = pendingBySpace[spaceId]
            val pendingIdx = deque?.indexOfFirst { it.turnId == turnId } ?: -1
            if (pendingIdx >= 0 && deque != null) {
                val entry = deque.removeAt(pendingIdx)
                finishedCallback = entry.onTurnFinished
                cancelledTurn = updateTurnLocked(spaceId, turnId) {
                    it.copy(
                        status = TurnStatus.CANCELLED,
                        queuePosition = 0,
                        stepLabel = "",
                        completedAtMs = clockMs()
                    )
                }
                recomputeQueuePositionsLocked(spaceId)
            } else {
                val active = activeJobBySpace[spaceId]
                if (active != null && active.first == turnId) {
                    jobToCancel = active.second
                    cancelledTurn = updateTurnLocked(spaceId, turnId) {
                        it.copy(
                            status = TurnStatus.CANCELLED,
                            queuePosition = 0,
                            stepLabel = "",
                            completedAtMs = clockMs()
                        )
                    }
                }
            }
        }

        if (jobToCancel != null) {
            try {
                onCancelActiveInference()
            } catch (_: Exception) {
            }
            jobToCancel?.cancel(CancellationException("Turn cancelled by user"))
            return true
        }
        if (cancelledTurn != null) {
            finishedCallback?.invoke(cancelledTurn!!)
            return true
        }
        return false
    }

    /**
     * Cancels the currently active (ROUTING / STREAMING) turn in [spaceId], if any.
     * Queued turns behind it remain queued unless cancelled individually.
     */
    suspend fun cancelActiveTurn(spaceId: String): Boolean {
        val activeTurnId = lock.withLock { activeJobBySpace[spaceId]?.first } ?: return false
        return cancelTurn(spaceId, activeTurnId)
    }

    /**
     * Promotes either a QUEUED or currently active turn into a durable Tier 2 background task.
     * Immediately frees the space's inline queue so subsequent turns can run.
     */
    suspend fun promoteToBackgroundTask(
        spaceId: String,
        turnId: String,
        createAndRunTask: suspend (ChatTurnState) -> String?
    ): ChatTurnState? {
        var targetTurn: ChatTurnState? = null
        var jobToCancel: Job? = null
        var finishedCallback: ((ChatTurnState) -> Unit)? = null

        lock.withLock {
            val existing = _turnsBySpace.value[spaceId]?.firstOrNull { it.turnId == turnId }
                ?: return null
            if (existing.status.isTerminal()) return existing
            targetTurn = existing

            val deque = pendingBySpace[spaceId]
            val pendingIdx = deque?.indexOfFirst { it.turnId == turnId } ?: -1
            if (pendingIdx >= 0 && deque != null) {
                val entry = deque.removeAt(pendingIdx)
                finishedCallback = entry.onTurnFinished
                recomputeQueuePositionsLocked(spaceId)
            } else {
                val active = activeJobBySpace[spaceId]
                if (active != null && active.first == turnId) {
                    jobToCancel = active.second
                }
            }
        }

        // Launch the durable task before/while detaching the inline turn.
        val taskId = try {
            createAndRunTask(targetTurn!!)
        } catch (_: Exception) {
            null
        } ?: return null

        val promoted = lock.withLock {
            updateTurnLocked(spaceId, turnId) {
                it.copy(
                    tier = ExecutionTier.BACKGROUND_TASK,
                    status = TurnStatus.PROMOTED_TO_TASK,
                    queuePosition = 0,
                    promotedTaskId = taskId,
                    stepLabel = "Running in background",
                    completedAtMs = clockMs()
                )
            }
        }

        if (jobToCancel != null) {
            try {
                onCancelActiveInference()
            } catch (_: Exception) {
            }
            jobToCancel?.cancel(CancellationException("Promoted to background task $taskId"))
        } else if (promoted != null) {
            finishedCallback?.invoke(promoted)
        }

        return promoted
    }

    private fun ensurePumpRunningLocked(spaceId: String) {
        val existingPump = pumpJobBySpace[spaceId]
        if (existingPump != null && existingPump.isActive) return

        pumpJobBySpace[spaceId] = scope.launch {
            while (true) {
                val nextEntry = lock.withLock {
                    val deque = pendingBySpace[spaceId]
                    val head = deque?.removeFirstOrNull()
                    if (head == null) {
                        pumpJobBySpace.remove(spaceId)
                        null
                    } else {
                        recomputeQueuePositionsLocked(spaceId)
                        head
                    }
                } ?: break

                executeEntry(spaceId, nextEntry)
            }
        }
    }

    private suspend fun executeEntry(spaceId: String, entry: QueuedEntry) {
        val startState = lock.withLock {
            updateTurnLocked(spaceId, entry.turnId) {
                it.copy(
                    status = TurnStatus.ROUTING,
                    queuePosition = 0,
                    startedAtMs = clockMs(),
                    stepLabel = if (it.lane == InferenceLane.LOCAL_GGUF) {
                        "Waiting for local model..."
                    } else {
                        "Routing request..."
                    }
                )
            }
        } ?: return
        entry.onTurnUpdated(startState)

        val turnJob = scope.launch {
            val priority = if (startState.tier == ExecutionTier.BACKGROUND_TASK) {
                InferenceLaneScheduler.PRIORITY_BACKGROUND_TASK
            } else {
                InferenceLaneScheduler.PRIORITY_INTERACTIVE
            }

            try {
                val result = scheduler.withLane(startState.lane, priority) {
                    val streamingState = lock.withLock {
                        updateTurnLocked(spaceId, entry.turnId) {
                            if (it.status.isTerminal()) it
                            else it.copy(
                                status = TurnStatus.STREAMING,
                                stepLabel = if (it.lane == InferenceLane.LOCAL_GGUF) {
                                    "Preparing local context..."
                                } else {
                                    "Reasoning..."
                                }
                            )
                        }
                    }
                    if (streamingState != null) entry.onTurnUpdated(streamingState)

                    val sink = object : TurnProgressSink {
                        override fun onStep(label: String) {
                            scope.launch {
                                val updated = lock.withLock {
                                    updateTurnLocked(spaceId, entry.turnId) {
                                        if (it.status.isTerminal()) it else it.copy(stepLabel = label)
                                    }
                                }
                                if (updated != null) entry.onTurnUpdated(updated)
                            }
                        }

                        override fun onStreamText(accumulatedText: String, tokensPerSecond: Float) {
                            scope.launch {
                                val updated = lock.withLock {
                                    updateTurnLocked(spaceId, entry.turnId) {
                                        if (it.status.isTerminal()) it
                                        else it.copy(
                                            status = TurnStatus.STREAMING,
                                            streamedText = accumulatedText,
                                            stepLabel = "Streaming response..."
                                        )
                                    }
                                }
                                if (updated != null) entry.onTurnUpdated(updated)
                            }
                        }
                    }

                    val currentSnapshot = currentTurnsForSpace(spaceId).firstOrNull { it.turnId == entry.turnId }
                        ?: startState
                    entry.executor.execute(currentSnapshot, sink)
                }

                val finalState = lock.withLock {
                    updateTurnLocked(spaceId, entry.turnId) {
                        if (it.status == TurnStatus.PROMOTED_TO_TASK || it.status == TurnStatus.CANCELLED) {
                            it
                        } else {
                            it.copy(
                                status = if (result.retryable) TurnStatus.FAILED_RETRYABLE else TurnStatus.COMPLETED,
                                queuePosition = 0,
                                stepLabel = "",
                                streamedText = result.text,
                                toolAttachment = result.toolAttachment ?: it.toolAttachment,
                                isRetryableError = result.retryable,
                                governancePromptMessage = result.governanceConfirmationMessage,
                                completedAtMs = clockMs()
                            )
                        }
                    }
                }
                if (finalState != null) {
                    entry.onTurnUpdated(finalState)
                    entry.onTurnFinished(finalState)
                }
            } catch (ce: CancellationException) {
                val cancelledState = lock.withLock {
                    updateTurnLocked(spaceId, entry.turnId) {
                        if (it.status == TurnStatus.PROMOTED_TO_TASK || it.status == TurnStatus.CANCELLED) {
                            it
                        } else {
                            it.copy(
                                status = TurnStatus.CANCELLED,
                                queuePosition = 0,
                                stepLabel = "",
                                completedAtMs = clockMs()
                            )
                        }
                    }
                }
                if (cancelledState != null) {
                    entry.onTurnUpdated(cancelledState)
                    entry.onTurnFinished(cancelledState)
                }
            } catch (e: Exception) {
                val failedState = lock.withLock {
                    updateTurnLocked(spaceId, entry.turnId) {
                        if (it.status.isTerminal()) it
                        else it.copy(
                            status = TurnStatus.FAILED_RETRYABLE,
                            queuePosition = 0,
                            stepLabel = "",
                            streamedText = "Connection error: ${e.message ?: "LLM request failed or timed out"}. Please check your Internet or Reveila Cluster connectivity and retry.",
                            isRetryableError = true,
                            completedAtMs = clockMs()
                        )
                    }
                }
                if (failedState != null) {
                    entry.onTurnUpdated(failedState)
                    entry.onTurnFinished(failedState)
                }
            }
        }

        lock.withLock {
            activeJobBySpace[spaceId] = entry.turnId to turnJob
        }
        try {
            turnJob.join()
        } finally {
            lock.withLock {
                if (activeJobBySpace[spaceId]?.first == entry.turnId) {
                    activeJobBySpace.remove(spaceId)
                }
                pruneTerminalTurnsLocked(spaceId)
            }
        }
    }

    private fun upsertTurnLocked(turn: ChatTurnState) {
        _turnsBySpace.update { current ->
            val list = current[turn.spaceId].orEmpty().toMutableList()
            val idx = list.indexOfFirst { it.turnId == turn.turnId }
            if (idx >= 0) list[idx] = turn else list.add(turn)
            current + (turn.spaceId to list)
        }
    }

    private fun updateTurnLocked(
        spaceId: String,
        turnId: String,
        transform: (ChatTurnState) -> ChatTurnState
    ): ChatTurnState? {
        var result: ChatTurnState? = null
        _turnsBySpace.update { current ->
            val list = current[spaceId].orEmpty().toMutableList()
            val idx = list.indexOfFirst { it.turnId == turnId }
            if (idx < 0) return@update current
            val updated = transform(list[idx])
            list[idx] = updated
            result = updated
            current + (spaceId to list)
        }
        return result
    }

    private fun recomputeQueuePositionsLocked(spaceId: String) {
        val pendingIds = pendingBySpace[spaceId]?.map { it.turnId } ?: emptyList()
        if (pendingIds.isEmpty()) return
        val posById = pendingIds.withIndex().associate { (idx, id) -> id to (idx + 1) }
        _turnsBySpace.update { current ->
            val list = current[spaceId].orEmpty().map { turn ->
                val newPos = posById[turn.turnId]
                if (newPos != null && turn.status == TurnStatus.QUEUED) {
                    turn.copy(queuePosition = newPos)
                } else if (newPos == null && turn.queuePosition != 0) {
                    turn.copy(queuePosition = 0)
                } else {
                    turn
                }
            }
            current + (spaceId to list)
        }
    }

    private fun pruneTerminalTurnsLocked(spaceId: String, keepLast: Int = MAX_TERMINAL_TURNS_PER_SPACE) {
        _turnsBySpace.update { current ->
            val list = current[spaceId] ?: return@update current
            val terminal = list.filter { it.status.isTerminal() }
            if (terminal.size <= keepLast) return@update current
            val dropIds = terminal.dropLast(keepLast).map { it.turnId }.toSet()
            current + (spaceId to list.filterNot { it.turnId in dropIds })
        }
    }

    companion object {
        const val BACKGROUND_PROMOTION_THRESHOLD_MS = 10_000L
        private const val MAX_TERMINAL_TURNS_PER_SPACE = 20

        val Default: ChatTurnCoordinator = ChatTurnCoordinator(
            scheduler = InferenceLaneScheduler.Default,
            onCancelActiveInference = { AeginBridge.cancelActiveInference() }
        )

        /**
         * Determines the [InferenceLane] for a given UI selection mode.
         */
        fun resolveLane(assistantMode: String, isLocalMode: Boolean, isAutoMode: Boolean): InferenceLane {
            if (isLocalMode) return InferenceLane.LOCAL_GGUF
            if (isAutoMode && assistantMode.equals("On-Device Model", ignoreCase = true)) {
                return InferenceLane.LOCAL_GGUF
            }
            return InferenceLane.CLOUD_NETWORK
        }

        /**
         * Returns true when a running turn has exceeded [thresholdMs] and should display the
         * "Move to background" promotion chip.
         */
        fun shouldOfferBackgroundPromotion(
            turn: ChatTurnState,
            nowMs: Long,
            thresholdMs: Long = BACKGROUND_PROMOTION_THRESHOLD_MS
        ): Boolean = turn.status.isActive() &&
            turn.tier == ExecutionTier.INLINE_TURN &&
            turn.elapsedActiveMs(nowMs) >= thresholdMs
    }
}
