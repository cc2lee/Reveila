package com.reveila.channels

/**
 * Represents a single inbound email fetched via IMAP for two-way Aegin chat.
 */
data class InboundEmailMessage(
    val uid: Long,
    val fromAddress: String,
    val subject: String,
    val body: String
)

/**
 * Result of a single IMAP poll using UID high-water mark + UNANSWERED tracking.
 */
data class ImapPollResult(
    val messages: List<InboundEmailMessage> = emptyList(),
    val highestSeenUid: Long = 0L,
    val uidValidity: Long = 0L,
    val error: String? = null
)

/**
 * Multiplatform SMTP (outgoing) & IMAP (incoming pull) transport for [EmailChatConnectorPlugin].
 * Implemented with zero external dependencies on JVM and Android using standard TLS sockets.
 */
expect object PlatformEmailTransport {
    fun sendSmtp(
        smtpHostPort: String,
        username: String,
        password: String,
        recipients: List<String>,
        subject: String,
        body: String
    ): Pair<Boolean, String>

    fun testImapConnection(
        imapHostPort: String,
        username: String,
        password: String
    ): Pair<Boolean, String>

    fun fetchPendingImap(
        imapHostPort: String,
        username: String,
        password: String,
        allowedSenders: Set<String>,
        subjectPrefix: String = "",
        lastProcessedUid: Long = 0L,
        lastUidValidity: Long = 0L,
        maxMessages: Int = 5
    ): ImapPollResult
}
