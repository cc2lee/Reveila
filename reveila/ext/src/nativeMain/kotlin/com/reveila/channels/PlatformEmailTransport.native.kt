package com.reveila.channels

actual object PlatformEmailTransport {
    actual fun sendSmtp(
        smtpHostPort: String,
        username: String,
        password: String,
        recipients: List<String>,
        subject: String,
        body: String
    ): Pair<Boolean, String> = false to "SMTP transport is only supported on JVM and Android."

    actual fun testImapConnection(
        imapHostPort: String,
        username: String,
        password: String
    ): Pair<Boolean, String> = false to "IMAP transport is only supported on JVM and Android."

    actual fun fetchUnreadImap(
        imapHostPort: String,
        username: String,
        password: String,
        allowedSenders: Set<String>,
        maxMessages: Int
    ): Pair<List<InboundEmailMessage>, String?> = emptyList<InboundEmailMessage>() to "IMAP transport is only supported on JVM and Android."
}
