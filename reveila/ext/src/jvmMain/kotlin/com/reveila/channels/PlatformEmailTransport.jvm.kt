package com.reveila.channels

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

actual object PlatformEmailTransport {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    private fun parseHostPort(raw: String, defaultPort: Int): Pair<String, Int> {
        val cleaned = raw.trim()
            .removePrefix("smtps://")
            .removePrefix("smtp://")
            .removePrefix("imaps://")
            .removePrefix("imap://")
            .substringBefore('/')
        val idx = cleaned.lastIndexOf(':')
        return if (idx > 0) {
            val host = cleaned.substring(0, idx).trim()
            val port = cleaned.substring(idx + 1).trim().toIntOrNull() ?: defaultPort
            host to port
        } else {
            cleaned to defaultPort
        }
    }

    actual fun sendSmtp(
        smtpHostPort: String,
        username: String,
        password: String,
        recipients: List<String>,
        subject: String,
        body: String
    ): Pair<Boolean, String> {
        val (host, port) = parseHostPort(smtpHostPort, 587)
        if (host.isBlank()) return false to "SMTP host is required."
        if (username.isBlank() || password.isBlank()) return false to "SMTP username and password are required."
        val cleanRecipients = recipients.map { it.trim() }.filter { it.contains("@") }
        if (cleanRecipients.isEmpty()) return false to "At least one valid recipient email address is required."

        var socket: Socket? = null
        return try {
            val useImplicitTls = port == 465 || smtpHostPort.trim().startsWith("smtps://", ignoreCase = true)
            val baseSocket = Socket()
            baseSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            baseSocket.soTimeout = READ_TIMEOUT_MS

            socket = if (useImplicitTls) {
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (sslFactory.createSocket(baseSocket, host, port, true) as SSLSocket).apply {
                    soTimeout = READ_TIMEOUT_MS
                    startHandshake()
                }
            } else {
                baseSocket
            }

            var reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            var writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

            fun readSmtpResponse(): Pair<Int, String> {
                val lines = mutableListOf<String>()
                var code = -1
                while (true) {
                    val line = reader.readLine() ?: break
                    lines.add(line)
                    if (line.length >= 3) {
                        code = line.substring(0, 3).toIntOrNull() ?: code
                    }
                    if (line.length < 4 || line[3] == ' ') break
                }
                return code to lines.joinToString("\n")
            }

            fun sendCmd(cmd: String): Pair<Int, String> {
                writer.write(cmd)
                writer.write("\r\n")
                writer.flush()
                return readSmtpResponse()
            }

            val (greetCode, greetMsg) = readSmtpResponse()
            if (greetCode !in 200..299) {
                return false to "SMTP greeting failed ($greetCode): $greetMsg"
            }

            val (ehloCode, ehloResp) = sendCmd("EHLO aegin.local")
            if (ehloCode !in 200..299) {
                return false to "SMTP EHLO failed ($ehloCode): $ehloResp"
            }

            if (!useImplicitTls && ehloResp.contains("STARTTLS", ignoreCase = true)) {
                val (tlsCode, tlsMsg) = sendCmd("STARTTLS")
                if (tlsCode !in 200..299) {
                    return false to "SMTP STARTTLS failed ($tlsCode): $tlsMsg"
                }
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val sslSocket = (sslFactory.createSocket(socket, host, port, true) as SSLSocket).apply {
                    soTimeout = READ_TIMEOUT_MS
                    startHandshake()
                }
                socket = sslSocket
                reader = BufferedReader(InputStreamReader(sslSocket.getInputStream(), Charsets.UTF_8))
                writer = BufferedWriter(OutputStreamWriter(sslSocket.getOutputStream(), Charsets.UTF_8))
                val (ehlo2Code, ehlo2Msg) = sendCmd("EHLO aegin.local")
                if (ehlo2Code !in 200..299) {
                    return false to "SMTP post-TLS EHLO failed ($ehlo2Code): $ehlo2Msg"
                }
            }

            // AUTH LOGIN
            val (authCode, authMsg) = sendCmd("AUTH LOGIN")
            if (authCode != 334) {
                return false to "SMTP AUTH LOGIN rejected ($authCode): $authMsg"
            }
            val userB64 = Base64.getEncoder().encodeToString(username.toByteArray(Charsets.UTF_8))
            val (userCode, userMsg) = sendCmd(userB64)
            if (userCode != 334) {
                return false to "SMTP username rejected ($userCode): $userMsg"
            }
            val passB64 = Base64.getEncoder().encodeToString(password.toByteArray(Charsets.UTF_8))
            val (passCode, passMsg) = sendCmd(passB64)
            if (passCode !in 200..299) {
                return false to "SMTP authentication failed ($passCode): $passMsg"
            }

            val (fromCode, fromMsg) = sendCmd("MAIL FROM:<$username>")
            if (fromCode !in 200..299) {
                return false to "SMTP MAIL FROM failed ($fromCode): $fromMsg"
            }
            for (rcpt in cleanRecipients) {
                val (rcptCode, rcptMsg) = sendCmd("RCPT TO:<$rcpt>")
                if (rcptCode !in 200..299) {
                    return false to "SMTP RCPT TO <$rcpt> failed ($rcptCode): $rcptMsg"
                }
            }

            val (dataCode, dataMsg) = sendCmd("DATA")
            if (dataCode != 354) {
                return false to "SMTP DATA rejected ($dataCode): $dataMsg"
            }

            val safeSubject = subject.replace("\r", "").replace("\n", " ").trim()
            val normalizedBody = body.replace("\r\n", "\n").replace("\r", "\n")
                .lines()
                .joinToString("\r\n") { line -> if (line.startsWith(".")) ".$line" else line }

            writer.write("From: $username\r\n")
            writer.write("To: ${cleanRecipients.joinToString(", ")}\r\n")
            writer.write("Subject: $safeSubject\r\n")
            writer.write("MIME-Version: 1.0\r\n")
            writer.write("Content-Type: text/plain; charset=UTF-8\r\n")
            writer.write("\r\n")
            writer.write(normalizedBody)
            writer.write("\r\n.\r\n")
            writer.flush()

            val (endCode, endMsg) = readSmtpResponse()
            runCatching { sendCmd("QUIT") }
            if (endCode in 200..299) {
                true to "Email sent via $host:$port to ${cleanRecipients.joinToString(", ")}."
            } else {
                false to "SMTP delivery failed ($endCode): $endMsg"
            }
        } catch (e: Exception) {
            false to "SMTP error ($host:$port): ${e.message ?: "connection failed"}"
        } finally {
            runCatching { socket?.close() }
        }
    }

    actual fun testImapConnection(
        imapHostPort: String,
        username: String,
        password: String
    ): Pair<Boolean, String> {
        val (host, port) = parseHostPort(imapHostPort, 993)
        if (host.isBlank()) return false to "IMAP host is required."
        var socket: SSLSocket? = null
        return try {
            val base = Socket()
            base.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            base.soTimeout = READ_TIMEOUT_MS
            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            socket = (sslFactory.createSocket(base, host, port, true) as SSLSocket).apply {
                soTimeout = READ_TIMEOUT_MS
                startHandshake()
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

            val greeting = reader.readLine() ?: return false to "IMAP server closed connection."
            if (!greeting.startsWith("* OK", ignoreCase = true)) {
                return false to "Unexpected IMAP greeting: $greeting"
            }

            val loginLines = sendImapCommand(reader, writer, "A1", "LOGIN \"${escapeImap(username)}\" \"${escapeImap(password)}\"")
            if (!isImapOk(loginLines, "A1")) {
                return false to "IMAP login failed: ${loginLines.lastOrNull().orEmpty()}"
            }

            val selLines = sendImapCommand(reader, writer, "A2", "SELECT INBOX")
            runCatching { sendImapCommand(reader, writer, "A3", "LOGOUT") }
            if (isImapOk(selLines, "A2")) {
                true to "IMAP connected to $host:$port (INBOX ready)."
            } else {
                false to "IMAP SELECT INBOX failed: ${selLines.lastOrNull().orEmpty()}"
            }
        } catch (e: Exception) {
            false to "IMAP error ($host:$port): ${e.message ?: "connection failed"}"
        } finally {
            runCatching { socket?.close() }
        }
    }

    actual fun fetchUnreadImap(
        imapHostPort: String,
        username: String,
        password: String,
        allowedSenders: Set<String>,
        maxMessages: Int
    ): Pair<List<InboundEmailMessage>, String?> {
        val (host, port) = parseHostPort(imapHostPort, 993)
        if (host.isBlank() || username.isBlank() || password.isBlank()) {
            return emptyList<InboundEmailMessage>() to "IMAP settings incomplete."
        }
        val normalizedAllowed = allowedSenders.map { it.trim().lowercase() }.filter { it.contains("@") }.toSet()
        var socket: SSLSocket? = null
        return try {
            val base = Socket()
            base.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            base.soTimeout = READ_TIMEOUT_MS
            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            socket = (sslFactory.createSocket(base, host, port, true) as SSLSocket).apply {
                soTimeout = READ_TIMEOUT_MS
                startHandshake()
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

            reader.readLine() ?: return emptyList<InboundEmailMessage>() to "IMAP closed."
            val loginLines = sendImapCommand(reader, writer, "T1", "LOGIN \"${escapeImap(username)}\" \"${escapeImap(password)}\"")
            if (!isImapOk(loginLines, "T1")) {
                return emptyList<InboundEmailMessage>() to "IMAP login failed."
            }
            val selLines = sendImapCommand(reader, writer, "T2", "SELECT INBOX")
            if (!isImapOk(selLines, "T2")) {
                return emptyList<InboundEmailMessage>() to "IMAP SELECT INBOX failed."
            }

            val searchLines = sendImapCommand(reader, writer, "T3", "SEARCH UNSEEN")
            val seqNums = searchLines
                .firstOrNull { it.startsWith("* SEARCH", ignoreCase = true) }
                ?.substringAfter("SEARCH")
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.filter { it.all(Char::isDigit) && it.isNotEmpty() }
                ?.takeLast(maxMessages.coerceIn(1, 10))
                .orEmpty()

            val results = mutableListOf<InboundEmailMessage>()
            var tagCounter = 10
            for (seq in seqNums) {
                val hdrTag = "T${tagCounter++}"
                val hdrLines = sendImapCommand(reader, writer, hdrTag, "FETCH $seq (BODY.PEEK[HEADER.FIELDS (FROM SUBJECT)])")
                val fromLine = hdrLines.firstOrNull { it.startsWith("From:", ignoreCase = true) }?.substringAfter(":")?.trim().orEmpty()
                val subjectLine = hdrLines.firstOrNull { it.startsWith("Subject:", ignoreCase = true) }?.substringAfter(":")?.trim().orEmpty()
                val fromEmail = extractEmailAddress(fromLine).lowercase()

                // Loop-prevention: ignore Aegin's own outgoing replies/alerts
                if (subjectLine.contains("[Aegin]", ignoreCase = true) ||
                    subjectLine.startsWith("Re: [Aegin]", ignoreCase = true)
                ) {
                    continue
                }
                if (normalizedAllowed.isNotEmpty() && fromEmail !in normalizedAllowed) {
                    continue
                }

                // Fetch body (this marks the message as \Seen in INBOX so it isn't processed twice)
                val bodyTag = "T${tagCounter++}"
                val bodyLines = sendImapCommand(reader, writer, bodyTag, "FETCH $seq (BODY[TEXT])")
                val cleanBody = extractPlainBody(bodyLines, bodyTag)
                if (cleanBody.isNotBlank() || subjectLine.isNotBlank()) {
                    results.add(
                        InboundEmailMessage(
                            messageSeq = seq,
                            fromAddress = fromEmail.ifBlank { username },
                            subject = subjectLine.ifBlank { "Aegin Inquiry" },
                            body = cleanBody.ifBlank { subjectLine }
                        )
                    )
                }
            }

            runCatching { sendImapCommand(reader, writer, "T999", "LOGOUT") }
            results to null
        } catch (e: Exception) {
            emptyList<InboundEmailMessage>() to (e.message ?: "IMAP poll failed")
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun escapeImap(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun sendImapCommand(
        reader: BufferedReader,
        writer: BufferedWriter,
        tag: String,
        command: String
    ): List<String> {
        writer.write("$tag $command\r\n")
        writer.flush()
        val lines = mutableListOf<String>()
        while (true) {
            val line = reader.readLine() ?: break
            lines.add(line)
            if (line.startsWith("$tag ", ignoreCase = true)) break
        }
        return lines
    }

    private fun isImapOk(lines: List<String>, tag: String): Boolean {
        val last = lines.lastOrNull { it.startsWith("$tag ", ignoreCase = true) } ?: return false
        return last.startsWith("$tag OK", ignoreCase = true)
    }

    private fun extractEmailAddress(rawHeader: String): String {
        val lt = rawHeader.indexOf('<')
        val gt = rawHeader.indexOf('>', lt + 1)
        return if (lt >= 0 && gt > lt) {
            rawHeader.substring(lt + 1, gt).trim()
        } else {
            rawHeader.trim()
        }
    }

    private fun extractPlainBody(lines: List<String>, tag: String): String {
        val contentLines = lines.drop(1).dropLastWhile {
            it.startsWith("$tag ", ignoreCase = true) || it.trim() == ")"
        }
        val joined = contentLines.joinToString("\n").trim()
        // Strip basic HTML tags if the email body is HTML-only
        val stripped = if (joined.contains("<html", ignoreCase = true) || joined.contains("<div", ignoreCase = true)) {
            joined.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
        } else {
            joined
        }
        return stripped.take(4000)
    }
}
