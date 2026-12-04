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

    actual fun fetchPendingImap(
        imapHostPort: String,
        username: String,
        password: String,
        allowedSenders: Set<String>,
        subjectPrefix: String,
        lastProcessedUid: Long,
        lastUidValidity: Long,
        maxMessages: Int
    ): ImapPollResult = ImapPollResult(error = "IMAP transport is only supported on JVM and Android.")
}
