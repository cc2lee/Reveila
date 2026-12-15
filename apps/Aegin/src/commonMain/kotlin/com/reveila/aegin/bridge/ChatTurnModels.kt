package com.reveila.aegin.bridge

import kotlinx.serialization.Serializable

/**
 * Execution tier for a user prompt, balancing UX responsiveness with mobile runtime efficiency.
 */
@Serializable
enum class ExecutionTier {
    /** Tier 0: Instant deterministic or slash-command reply (no task, no queue). */
    FAST_PATH,

    /** Tier 1: Lightweight inline turn in the chat timeline (KV-cache friendly). */
    INLINE_TURN,

    /** Tier 2: Durable background task persisted in TasksScreen / TaskExecutionSandbox. */
    BACKGROUND_TASK
}

/**
 * Resource-oriented inference lane used to arbitrate concurrency across local GGUF and cloud calls.
 */
@Serializable
enum class InferenceLane {
    /** Strictly serialized (concurrency = 1) with interactive-first priority to prevent mobile OOM/throttling. */
    LOCAL_GGUF,

    /** Bounded parallel I/O lane (default concurrency = 3) for cloud / cluster / network requests. */
    CLOUD_NETWORK
}

/**
 * Lifecycle state of an individual non-blocking chat turn.
 */
@Serializable
enum class TurnStatus {
    QUEUED,
    ROUTING,
    STREAMING,
    PROMOTED_TO_TASK,
    COMPLETED,
    FAILED_RETRYABLE,
    CANCELLED;

    fun isActive(): Boolean = this == ROUTING || this == STREAMING
    fun isPendingOrActive(): Boolean = this == QUEUED || this == ROUTING || this == STREAMING
    fun isTerminal(): Boolean = this == PROMOTED_TO_TASK || this == COMPLETED || this == FAILED_RETRYABLE || this == CANCELLED
}

/**
 * Observable state of a single chat turn managed by [ChatTurnCoordinator].
 */
@Serializable
data class ChatTurnState(
    val turnId: String,
    val spaceId: String,
    val spaceName: String = "Assistant",
    val sessionId: String? = null,
    val userMsgId: String,
    val agentMsgId: String,
    val rawPrompt: String,
    val wirePrompt: String,
    val assistantMode: String,
    val modeBadge: String,
    val vaultScopePaths: List<String> = emptyList(),
    val tier: ExecutionTier = ExecutionTier.INLINE_TURN,
    val lane: InferenceLane = InferenceLane.LOCAL_GGUF,
    val status: TurnStatus = TurnStatus.QUEUED,
    val queuePosition: Int = 0,
    val promotedTaskId: String? = null,
    val stepLabel: String = "",
    val streamedText: String = "",
    val toolAttachment: ChatToolAttachment? = null,
    val isRetryableError: Boolean = false,
    val governancePromptMessage: String? = null,
    val createdAtMs: Long = 0L,
    val startedAtMs: Long = 0L,
    val completedAtMs: Long = 0L
) {
    fun elapsedActiveMs(nowMs: Long): Long {
        if (!status.isActive() || startedAtMs <= 0L) return 0L
        return (nowMs - startedAtMs).coerceAtLeast(0L)
    }
}

/**
 * Immutable request submitted to [ChatTurnCoordinator.enqueue].
 */
data class ChatTurnRequest(
    val turnId: String,
    val spaceId: String,
    val spaceName: String = "Assistant",
    val sessionId: String? = null,
    val userMsgId: String,
    val agentMsgId: String,
    val rawPrompt: String,
    val wirePrompt: String,
    val assistantMode: String,
    val modeBadge: String,
    val vaultScopePaths: List<String> = emptyList(),
    val confirmGovernanceOverride: Boolean = false,
    val tier: ExecutionTier = ExecutionTier.INLINE_TURN,
    val lane: InferenceLane = InferenceLane.LOCAL_GGUF
)

/**
 * Outcome returned by a [TurnExecutor] after executing a single turn on its assigned lane.
 */
data class TurnExecutionResult(
    val text: String,
    val toolAttachment: ChatToolAttachment? = null,
    val retryable: Boolean = false,
    val governanceConfirmationMessage: String? = null
)

/**
 * Callbacks provided to a [TurnExecutor] for streaming updates without coupling to UI state.
 */
interface TurnProgressSink {
    fun onStep(label: String)
    fun onStreamText(accumulatedText: String, tokensPerSecond: Float = 0f)
}

/**
 * Pluggable turn execution strategy (production uses [AeginBridge]; tests supply deterministic fakes).
 */
fun interface TurnExecutor {
    suspend fun execute(turn: ChatTurnState, sink: TurnProgressSink): TurnExecutionResult
}
