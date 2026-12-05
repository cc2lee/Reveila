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
            writer.write("X-Aegin-Auto-Reply: true\r\n")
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

    actual fun fetchPendingImap(
        imapHostPort: String,
        username: String,
        password: String,
        allowedSenders: Set<String>,
        subjectPrefix: String,
        lastProcessedUid: Long,
        lastUidValidity: Long,
        maxMessages: Int
    ): ImapPollResult {
        val (host, port) = parseHostPort(imapHostPort, 993)
        if (host.isBlank() || username.isBlank() || password.isBlank()) {
            return ImapPollResult(error = "IMAP settings incomplete.")
        }
        val normalizedAllowed = allowedSenders.map { it.trim().lowercase() }.filter { it.contains("@") }.toSet()
        val cleanSubjectPrefix = subjectPrefix.trim()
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

            reader.readLine() ?: return ImapPollResult(error = "IMAP closed.")
            val loginLines = sendImapCommand(reader, writer, "T1", "LOGIN \"${escapeImap(username)}\" \"${escapeImap(password)}\"")
            if (!isImapOk(loginLines, "T1")) {
                return ImapPollResult(error = "IMAP login failed.")
            }
            val selLines = sendImapCommand(reader, writer, "T2", "SELECT INBOX")
            if (!isImapOk(selLines, "T2")) {
                return ImapPollResult(error = "IMAP SELECT INBOX failed.")
            }

            val uidValidity = extractImapLongBracketValue(selLines, "UIDVALIDITY")
            val uidNext = extractImapLongBracketValue(selLines, "UIDNEXT")
            val canUseUidRange = lastProcessedUid > 0L &&
                (lastUidValidity == 0L || uidValidity == 0L || uidValidity == lastUidValidity)

            val subjectFilterClause = if (cleanSubjectPrefix.isNotEmpty()) {
                "OR SUBJECT \"${escapeImap(cleanSubjectPrefix)}\" SUBJECT \"Re: Aegin Response:\""
            } else {
                ""
            }

            // Use UID high-water mark + UNANSWERED so reading an email in Gmail/Outlook never prevents Aegin from processing it.
            // On first baseline (no prior UID), search UNSEEN UNANSWERED so old historical emails are not flooded.
            val searchCmd = buildString {
                append("UID SEARCH ")
                if (canUseUidRange) {
                    append("UID ${lastProcessedUid + 1}:* UNANSWERED")
                } else {
                    append("UNSEEN UNANSWERED")
                }
                if (subjectFilterClause.isNotEmpty()) {
                    append(" ").append(subjectFilterClause)
                }
            }

            val searchLines = sendImapCommand(reader, writer, "T3", searchCmd)
            val candidateUids = searchLines
                .firstOrNull { it.startsWith("* SEARCH", ignoreCase = true) }
                ?.substringAfter("SEARCH")
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.mapNotNull { it.toLongOrNull() }
                ?.filter { uid -> !canUseUidRange || uid > lastProcessedUid }
                ?.sorted()
                ?.takeLast(maxMessages.coerceIn(1, 10))
                .orEmpty()

            var highestSeenUid = maxOf(
                if (canUseUidRange) lastProcessedUid else 0L,
                if (uidNext > 1L) uidNext - 1L else 0L
            )
            val results = mutableListOf<InboundEmailMessage>()
            var tagCounter = 10
            for (uid in candidateUids) {
                if (uid > highestSeenUid) highestSeenUid = uid
                val hdrTag = "T${tagCounter++}"
                val hdrLines = sendImapCommand(reader, writer, hdrTag, "UID FETCH $uid (BODY.PEEK[HEADER.FIELDS (FROM SUBJECT X-AEGIN-AUTO-REPLY)])")
                val fromLine = hdrLines.firstOrNull { it.startsWith("From:", ignoreCase = true) }?.substringAfter(":")?.trim().orEmpty()
                val subjectLine = hdrLines.firstOrNull { it.startsWith("Subject:", ignoreCase = true) }?.substringAfter(":")?.trim().orEmpty()
                val isAeginAutoReply = hdrLines.any {
                    it.startsWith("X-Aegin-Auto-Reply:", ignoreCase = true) && it.contains("true", ignoreCase = true)
                }
                val fromEmail = extractEmailAddress(fromLine).lowercase()

                // Loop-prevention: never process Aegin's own outgoing replies/alerts
                if (isAeginAutoReply ||
                    subjectLine.startsWith("Aegin Response:", ignoreCase = true) ||
                    subjectLine.contains("[Aegin]", ignoreCase = true)
                ) {
                    continue
                }
                val isReplyToAegin = subjectLine.startsWith("Re:", ignoreCase = true) && (
                    subjectLine.contains("Aegin Response:", ignoreCase = true) ||
                        (cleanSubjectPrefix.isNotEmpty() && subjectLine.contains(cleanSubjectPrefix, ignoreCase = true))
                    )
                if (cleanSubjectPrefix.isNotEmpty() &&
                    !subjectLine.startsWith(cleanSubjectPrefix, ignoreCase = true) &&
                    !isReplyToAegin
                ) {
                    continue
                }
                if (normalizedAllowed.isNotEmpty() && fromEmail !in normalizedAllowed) {
                    continue
                }

                // Fetch body with BODY.PEEK so we don't unexpectedly alter Read/Unread state, then mark \Answered
                val bodyTag = "T${tagCounter++}"
                val bodyLines = sendImapCommand(reader, writer, bodyTag, "UID FETCH $uid (BODY.PEEK[TEXT])")
                val cleanBody = extractPlainBody(bodyLines, bodyTag)
                if (cleanBody.isNotBlank() || subjectLine.isNotBlank()) {
                    val flagTag = "T${tagCounter++}"
                    runCatching {
                        sendImapCommand(reader, writer, flagTag, "UID STORE $uid +FLAGS.SILENT (\\Answered)")
                    }
                    results.add(
                        InboundEmailMessage(
                            uid = uid,
                            fromAddress = fromEmail.ifBlank { username },
                            subject = subjectLine.ifBlank { "Aegin Inquiry" },
                            body = cleanBody.ifBlank { subjectLine }
                        )
                    )
                }
            }

            runCatching { sendImapCommand(reader, writer, "T999", "LOGOUT") }
            ImapPollResult(
                messages = results,
                highestSeenUid = highestSeenUid,
                uidValidity = uidValidity,
                error = null
            )
        } catch (e: Exception) {
            ImapPollResult(error = e.message ?: "IMAP poll failed")
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun extractImapLongBracketValue(lines: List<String>, token: String): Long {
        val regex = Regex("\\[$token\\s+(\\d+)\\]", RegexOption.IGNORE_CASE)
        for (line in lines) {
            val match = regex.find(line)
            if (match != null) {
                return match.groupValues[1].toLongOrNull() ?: 0L
            }
        }
        return 0L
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
        val rawJoined = contentLines.joinToString("\n").trim()
        val extracted = extractTextFromMime(rawJoined)
        val freshText = stripQuotedReplyAndSignatures(extracted)
        return freshText.take(4000)
    }

    private fun extractTextFromMime(raw: String): String {
        // Detect multipart MIME boundary (first line starting with "--" and length >= 6)
        val boundaryLine = raw.lines()
            .map { it.trim() }
            .firstOrNull { it.startsWith("--") && it.length >= 6 && !it.startsWith("---") && !it.endsWith("--") }

        if (boundaryLine != null) {
            val parts = raw.split(boundaryLine)
                .drop(1)
                .map { it.trimStart('\r', '\n') }
                .filter { it.isNotBlank() && !it.startsWith("--") }

            var plainCandidate: String? = null
            var htmlCandidate: String? = null

            for (part in parts) {
                val sepIdx = part.indexOf("\n\n").let { if (it >= 0) it else part.indexOf("\r\n\r\n") }
                if (sepIdx < 0) continue
                val headers = part.substring(0, sepIdx)
                val bodyStart = if (part.startsWith("\r\n\r\n", sepIdx)) sepIdx + 4 else sepIdx + 2
                val partBodyRaw = part.substring(bodyStart).trim()

                val contentType = headers.lines()
                    .firstOrNull { it.startsWith("Content-Type:", ignoreCase = true) }
                    ?.lowercase()
                    .orEmpty()
                val transferEncoding = headers.lines()
                    .firstOrNull { it.startsWith("Content-Transfer-Encoding:", ignoreCase = true) }
                    ?.substringAfter(":")
                    ?.trim()
                    ?.lowercase()
                    .orEmpty()

                val decoded = decodeMimeBody(partBodyRaw, transferEncoding)
                when {
                    contentType.contains("multipart/") -> {
                        val nested = extractTextFromMime(decoded)
                        if (nested.isNotBlank() && plainCandidate == null) plainCandidate = nested
                    }
                    contentType.contains("text/plain") -> {
                        if (plainCandidate == null) plainCandidate = decoded
                    }
                    contentType.contains("text/html") -> {
                        if (htmlCandidate == null) htmlCandidate = stripHtmlTags(decoded)
                    }
                }
            }

            if (!plainCandidate.isNullOrBlank()) return plainCandidate.trim()
            if (!htmlCandidate.isNullOrBlank()) return htmlCandidate.trim()
        }

        // Non-multipart single body (plain text or HTML)
        return if (raw.contains("<html", ignoreCase = true) || raw.contains("<div", ignoreCase = true) || raw.contains("<p>", ignoreCase = true)) {
            stripHtmlTags(raw)
        } else {
            decodeQuotedPrintableIfNeeded(raw)
        }
    }

    private fun decodeMimeBody(body: String, encoding: String): String {
        return when {
            encoding.contains("base64") -> {
                try {
                    val cleaned = body.replace(Regex("\\s+"), "")
                    String(java.util.Base64.getMimeDecoder().decode(cleaned), Charsets.UTF_8)
                } catch (_: Exception) {
                    body
                }
            }
            encoding.contains("quoted-printable") -> decodeQuotedPrintable(body)
            else -> body
        }
    }

    private fun decodeQuotedPrintableIfNeeded(text: String): String {
        return if (text.contains("=\n") || text.contains("=3D") || text.contains("=20")) {
            decodeQuotedPrintable(text)
        } else {
            text
        }
    }

    private fun decodeQuotedPrintable(input: String): String {
        val unwrapped = input.replace("=\r\n", "").replace("=\n", "")
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < unwrapped.length) {
            val ch = unwrapped[i]
            if (ch == '=' && i + 2 < unwrapped.length) {
                val hex = unwrapped.substring(i + 1, i + 3)
                val value = hex.toIntOrNull(16)
                if (value != null) {
                    bytes.write(value)
                    i += 3
                    continue
                }
            }
            val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
            bytes.write(utf8)
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun stripHtmlTags(html: String): String {
        return html
            .replace(Regex("<(br|p|div|li|tr)[^>]*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    private fun stripQuotedReplyAndSignatures(text: String): String {
        val allLines = text.lines()
        val freshLines = mutableListOf<String>()
        var i = 0
        while (i < allLines.size) {
            val trimmed = allLines[i].trim()
            if (trimmed.startsWith(">")) break
            if (trimmed == "--" || trimmed.startsWith("-----Original Message-----", ignoreCase = true)) break
            if (trimmed.startsWith("On ", ignoreCase = true) && trimmed.endsWith("wrote:", ignoreCase = true)) break
            // Gmail often wraps "On Sat, Dec 5, 2026 at 2:10 AM Name\n<email> wrote:" across 2 lines
            if (trimmed.startsWith("On ", ignoreCase = true) && i + 1 < allLines.size &&
                allLines[i + 1].trim().endsWith("wrote:", ignoreCase = true)
            ) break
            if (trimmed.startsWith("From:", ignoreCase = true) && i + 1 < allLines.size &&
                (allLines[i + 1].trim().startsWith("Sent:", ignoreCase = true) ||
                    allLines[i + 1].trim().startsWith("Date:", ignoreCase = true))
            ) break
            freshLines.add(allLines[i])
            i++
        }
        return freshLines.joinToString("\n").trim().ifBlank { text.trim() }
    }
}
