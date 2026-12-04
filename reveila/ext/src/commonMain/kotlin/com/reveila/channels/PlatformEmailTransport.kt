package com.reveila.channels

/**
 * Represents a single unread inbound email fetched via IMAP for two-way Aegin chat.
 */
data class InboundEmailMessage(
    val messageSeq: String,
    val fromAddress: String,
    val subject: String,
    val body: String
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

    fun fetchUnreadImap(
        imapHostPort: String,
        username: String,
        password: String,
        allowedSenders: Set<String>,
        maxMessages: Int = 5
    ): Pair<List<InboundEmailMessage>, String?>
}
