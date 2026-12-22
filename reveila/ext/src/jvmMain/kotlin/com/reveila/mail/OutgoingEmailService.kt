package com.reveila.mail

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * SMTP configuration loaded from `reveila.properties` (`outgoing.email.*`, with fallback to
 * legacy `notification.email.*` keys for backward compatibility).
 */
data class OutgoingEmailConfig(
    val host: String,
    val port: Int = 587,
    val auth: Boolean = true,
    val startTls: Boolean = true,
    val implicitTls: Boolean = false,
    val username: String = "",
    val password: String = "",
    val fromAddress: String = ""
) {
    val effectiveFrom: String
        get() = fromAddress.ifBlank { username }.ifBlank { "noreply@reveila.local" }

    /**
     * True only when a real SMTP host is set AND either auth is disabled (internal enterprise relay)
     * or real non-placeholder credentials were resolved.
     */
    val isConfigured: Boolean
        get() = host.isNotBlank() &&
            port in 1..65535 &&
            (!auth || (username.isNotBlank() && password.isNotBlank()))

    companion object {
        private val envPlaceholderRegex = Regex("""\$\{([A-Za-z0-9_.\-]+)\}""")

        fun resolveValue(raw: String?, env: (String) -> String? = System::getenv): String {
            if (raw.isNullOrBlank()) return ""
            var unresolved = false
            val replaced = envPlaceholderRegex.replace(raw.trim()) { match ->
                val key = match.groupValues[1]
                val resolved = env(key)?.trim().orEmpty()
                if (resolved.isEmpty()) {
                    unresolved = true
                    ""
                } else {
                    resolved
                }
            }.trim()
            return if (unresolved && replaced.isEmpty()) "" else replaced
        }

        fun fromProperties(
            props: Properties,
            env: (String) -> String? = System::getenv
        ): OutgoingEmailConfig {
            fun get(primary: String, legacy: String? = null): String {
                val pVal = resolveValue(props.getProperty(primary), env)
                if (pVal.isNotEmpty()) return pVal
                if (legacy != null) {
                    val lVal = resolveValue(props.getProperty(legacy), env)
                    if (lVal.isNotEmpty()) return lVal
                }
                return ""
            }

            val host = get("outgoing.email.smtp.server", "notification.email.smtp.server")
            val port = get("outgoing.email.smtp.port", "notification.email.smtp.port").toIntOrNull() ?: 587
            val authStr = get("outgoing.email.smtp.auth", "notification.email.smtp.auth")
            val auth = if (authStr.isEmpty()) true else authStr.equals("true", ignoreCase = true)
            val startTlsStr = get("outgoing.email.smtp.starttls", "notification.email.smtp.starttls")
            val startTls = if (startTlsStr.isEmpty()) port == 587 else startTlsStr.equals("true", ignoreCase = true)
            val sslStr = get("outgoing.email.smtp.ssl", "notification.email.smtp.ssl")
            val implicitTls = if (sslStr.isEmpty()) port == 465 else sslStr.equals("true", ignoreCase = true)
            val username = get("outgoing.email.smtp.username", "notification.email.smtp.username")
            val password = get("outgoing.email.smtp.password", "notification.email.smtp.password")
            val from = get("outgoing.email.from", "notification.email.from")

            return OutgoingEmailConfig(
                host = host,
                port = port,
                auth = auth,
                startTls = startTls,
                implicitTls = implicitTls,
                username = username,
                password = password,
                fromAddress = from
            )
        }

        fun loadFromFile(
            file: File,
            env: (String) -> String? = System::getenv
        ): OutgoingEmailConfig? {
            if (!file.isFile) return null
            return runCatching {
                val props = Properties()
                file.inputStream().use { props.load(it) }
                fromProperties(props, env)
            }.getOrNull()
        }
    }
}

data class OutgoingEmailAttachment(
    val fileName: String,
    val contentType: String = "text/plain; charset=UTF-8",
    val bytes: ByteArray
)

/**
 * Lightweight, dependency-free SMTP client supporting STARTTLS (587), implicit TLS (465),
 * AUTH PLAIN / AUTH LOGIN, UTF-8 headers/bodies, and MIME file attachments.
 * Shared across Reveila Enterprise alerts/reports and Aegin support delivery.
 */
object OutgoingEmailService {

    fun sendEmail(
        config: OutgoingEmailConfig,
        to: String,
        subject: String,
        body: String,
        replyTo: String? = null,
        attachments: List<OutgoingEmailAttachment> = emptyList(),
        connectTimeoutMs: Int = 5_000,
        readTimeoutMs: Int = 10_000
    ): Pair<Boolean, String> {
        if (!config.isConfigured) {
            return false to "Outgoing SMTP is not configured."
        }
        val cleanTo = sanitizeHeaderAddress(to)
        if (cleanTo.isEmpty() || !cleanTo.contains("@")) {
            return false to "Invalid recipient email address."
        }
        val cleanFrom = sanitizeHeaderAddress(config.effectiveFrom)
        val cleanReplyTo = replyTo?.let(::sanitizeHeaderAddress)?.takeIf { it.contains("@") }

        var rawSocket: Socket? = null
        var activeSocket: Socket? = null
        return try {
            val base = Socket()
            base.connect(InetSocketAddress(config.host, config.port), connectTimeoutMs)
            base.soTimeout = readTimeoutMs
            rawSocket = base

            var sock: Socket = if (config.implicitTls) {
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = sslFactory.createSocket(base, config.host, config.port, true) as SSLSocket
                ssl.soTimeout = readTimeoutMs
                ssl.startHandshake()
                ssl
            } else {
                base
            }
            activeSocket = sock

            var reader = BufferedReader(InputStreamReader(BufferedInputStream(sock.getInputStream()), StandardCharsets.US_ASCII))
            var writer = OutputStreamWriter(BufferedOutputStream(sock.getOutputStream()), StandardCharsets.US_ASCII)

            fun readResponse(): Pair<Int, String> {
                val sb = StringBuilder()
                var code = -1
                while (true) {
                    val line = reader.readLine() ?: break
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                    if (line.length >= 3) {
                        code = line.substring(0, 3).toIntOrNull() ?: code
                    }
                    if (line.length < 4 || line[3] == ' ') break
                }
                return code to sb.toString()
            }

            fun sendCommand(cmd: String): Pair<Int, String> {
                writer.write(cmd)
                writer.write("\r\n")
                writer.flush()
                return readResponse()
            }

            val (greetCode, greetMsg) = readResponse()
            if (greetCode !in 200..299) {
                return false to "SMTP greeting failed ($greetCode): $greetMsg"
            }

            var (ehloCode, ehloMsg) = sendCommand("EHLO reveila.local")
            if (ehloCode !in 200..299) {
                val (heloCode, heloMsg) = sendCommand("HELO reveila.local")
                if (heloCode !in 200..299) {
                    return false to "SMTP EHLO/HELO failed ($heloCode): $heloMsg"
                }
                ehloMsg = heloMsg
            }

            if (config.startTls && !config.implicitTls) {
                val (tlsCode, tlsMsg) = sendCommand("STARTTLS")
                if (tlsCode !in 200..299) {
                    return false to "SMTP STARTTLS failed ($tlsCode): $tlsMsg"
                }
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = sslFactory.createSocket(sock, config.host, config.port, true) as SSLSocket
                ssl.soTimeout = readTimeoutMs
                ssl.startHandshake()
                sock = ssl
                activeSocket = ssl
                reader = BufferedReader(InputStreamReader(BufferedInputStream(sock.getInputStream()), StandardCharsets.US_ASCII))
                writer = OutputStreamWriter(BufferedOutputStream(sock.getOutputStream()), StandardCharsets.US_ASCII)

                val (ehlo2Code, ehlo2Msg) = sendCommand("EHLO reveila.local")
                if (ehlo2Code !in 200..299) {
                    return false to "SMTP post-TLS EHLO failed ($ehlo2Code): $ehlo2Msg"
                }
                ehloMsg = ehlo2Msg
            }

            if (config.auth) {
                val plainToken = Base64.getEncoder().encodeToString(
                    "\u0000${config.username}\u0000${config.password}".toByteArray(StandardCharsets.UTF_8)
                )
                val (plainCode, plainMsg) = sendCommand("AUTH PLAIN $plainToken")
                if (plainCode !in 200..299) {
                    // Fallback to AUTH LOGIN for servers that only advertise LOGIN
                    val (loginInitCode, loginInitMsg) = sendCommand("AUTH LOGIN")
                    if (loginInitCode != 334) {
                        return false to "SMTP authentication failed ($plainCode/$loginInitCode): $plainMsg / $loginInitMsg"
                    }
                    val (uCode, uMsg) = sendCommand(
                        Base64.getEncoder().encodeToString(config.username.toByteArray(StandardCharsets.UTF_8))
                    )
                    if (uCode != 334) {
                        return false to "SMTP username rejected ($uCode): $uMsg"
                    }
                    val (pCode, pMsg) = sendCommand(
                        Base64.getEncoder().encodeToString(config.password.toByteArray(StandardCharsets.UTF_8))
                    )
                    if (pCode !in 200..299) {
                        return false to "SMTP password rejected ($pCode): $pMsg"
                    }
                }
            }

            val (fromCode, fromMsg) = sendCommand("MAIL FROM:<$cleanFrom>")
            if (fromCode !in 200..299) {
                return false to "SMTP MAIL FROM rejected ($fromCode): $fromMsg"
            }
            val (rcptCode, rcptMsg) = sendCommand("RCPT TO:<$cleanTo>")
            if (rcptCode !in 200..299) {
                return false to "SMTP RCPT TO rejected ($rcptCode): $rcptMsg"
            }
            val (dataCode, dataMsg) = sendCommand("DATA")
            if (dataCode != 354) {
                return false to "SMTP DATA rejected ($dataCode): $dataMsg"
            }

            val mimePayload = buildMimeMessage(
                from = cleanFrom,
                to = cleanTo,
                replyTo = cleanReplyTo,
                subject = subject,
                body = body,
                attachments = attachments
            )
            // RFC 5321 dot-stuffing
            val dotStuffed = mimePayload.replace("\r\n.", "\r\n..")
            writer.write(dotStuffed)
            if (!dotStuffed.endsWith("\r\n")) writer.write("\r\n")
            writer.write(".\r\n")
            writer.flush()

            val (doneCode, doneMsg) = readResponse()
            runCatching { sendCommand("QUIT") }
            if (doneCode !in 200..299) {
                return false to "SMTP message delivery failed ($doneCode): $doneMsg"
            }
            true to "Support message sent via SMTP."
        } catch (e: Exception) {
            false to "SMTP error: ${e.message ?: e::class.simpleName}"
        } finally {
            runCatching { activeSocket?.close() }
            if (rawSocket !== activeSocket) runCatching { rawSocket?.close() }
        }
    }

    internal fun buildMimeMessage(
        from: String,
        to: String,
        replyTo: String?,
        subject: String,
        body: String,
        attachments: List<OutgoingEmailAttachment>
    ): String {
        val dateStr = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
        val msgId = "<${UUID.randomUUID()}@reveila.local>"
        val encodedSubject = "=?UTF-8?B?${Base64.getEncoder().encodeToString(subject.replace("\r", "").replace("\n", " ").toByteArray(StandardCharsets.UTF_8))}?="
        val mimeEncoder = Base64.getMimeEncoder(76, "\r\n".toByteArray(StandardCharsets.US_ASCII))

        val sb = StringBuilder()
        sb.append("From: ").append(from).append("\r\n")
        sb.append("To: ").append(to).append("\r\n")
        if (!replyTo.isNullOrBlank()) {
            sb.append("Reply-To: ").append(replyTo).append("\r\n")
        }
        sb.append("Date: ").append(dateStr).append("\r\n")
        sb.append("Message-ID: ").append(msgId).append("\r\n")
        sb.append("Subject: ").append(encodedSubject).append("\r\n")
        sb.append("MIME-Version: 1.0\r\n")

        if (attachments.isEmpty()) {
            sb.append("Content-Type: text/plain; charset=UTF-8\r\n")
            sb.append("Content-Transfer-Encoding: base64\r\n\r\n")
            sb.append(mimeEncoder.encodeToString(body.toByteArray(StandardCharsets.UTF_8)))
            sb.append("\r\n")
        } else {
            val boundary = "----=_ReveilaPart_${UUID.randomUUID().toString().replace("-", "")}"
            sb.append("Content-Type: multipart/mixed; boundary=\"").append(boundary).append("\"\r\n\r\n")
            sb.append("--").append(boundary).append("\r\n")
            sb.append("Content-Type: text/plain; charset=UTF-8\r\n")
            sb.append("Content-Transfer-Encoding: base64\r\n\r\n")
            sb.append(mimeEncoder.encodeToString(body.toByteArray(StandardCharsets.UTF_8)))
            sb.append("\r\n")

            for (att in attachments) {
                val safeName = att.fileName.replace(Regex("""["\r\n\\]"""), "_")
                sb.append("--").append(boundary).append("\r\n")
                sb.append("Content-Type: ").append(att.contentType).append("; name=\"").append(safeName).append("\"\r\n")
                sb.append("Content-Disposition: attachment; filename=\"").append(safeName).append("\"\r\n")
                sb.append("Content-Transfer-Encoding: base64\r\n\r\n")
                sb.append(mimeEncoder.encodeToString(att.bytes))
                sb.append("\r\n")
            }
            sb.append("--").append(boundary).append("--\r\n")
        }
        return sb.toString()
    }

    private fun sanitizeHeaderAddress(raw: String): String =
        raw.trim().replace("\r", "").replace("\n", "").replace("<", "").replace(">", "")
}
