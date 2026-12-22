package com.reveila.mail

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OutgoingEmailServiceTest {

    @Test
    fun configReadsOutgoingEmailKeysFallsBackToLegacyAndRejectsUnresolvedPlaceholders() {
        val unresolvedProps = Properties().apply {
            setProperty("outgoing.email.smtp.server", "smtp.gmail.com")
            setProperty("outgoing.email.smtp.port", "587")
            setProperty("outgoing.email.smtp.auth", "true")
            setProperty("outgoing.email.smtp.username", "\${REVEILA_OUTGOING_SMTP_USERNAME}")
            setProperty("outgoing.email.smtp.password", "\${REVEILA_OUTGOING_SMTP_PASSWORD}")
        }
        val unresolved = OutgoingEmailConfig.fromProperties(unresolvedProps, env = { null })
        assertFalse(unresolved.isConfigured, "Unresolved env placeholders must NOT mark SMTP configured")

        val resolved = OutgoingEmailConfig.fromProperties(
            unresolvedProps,
            env = { key ->
                when (key) {
                    "REVEILA_OUTGOING_SMTP_USERNAME" -> "alerts@reveila.com"
                    "REVEILA_OUTGOING_SMTP_PASSWORD" -> "app-pass-123"
                    else -> null
                }
            }
        )
        assertTrue(resolved.isConfigured)
        assertEquals("smtp.gmail.com", resolved.host)
        assertEquals(587, resolved.port)
        assertTrue(resolved.startTls)
        assertEquals("alerts@reveila.com", resolved.effectiveFrom)

        // Legacy notification.email.smtp.* fallback still works
        val legacyProps = Properties().apply {
            setProperty("notification.email.smtp.server", "relay.corp.local")
            setProperty("notification.email.smtp.port", "25")
            setProperty("notification.email.smtp.auth", "false")
        }
        val legacy = OutgoingEmailConfig.fromProperties(legacyProps, env = { null })
        assertTrue(legacy.isConfigured)
        assertEquals("relay.corp.local", legacy.host)
        assertEquals(25, legacy.port)
        assertFalse(legacy.auth)
        assertFalse(legacy.startTls)
    }

    @Test
    fun sendEmailDeliversMultipartMessageWithAttachmentOverMockSmtp() {
        val capturedData = AtomicReference("")
        val commands = mutableListOf<String>()
        val server = ServerSocket(0)
        val serverThread = thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII))
                    val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.US_ASCII)
                    fun reply(line: String) {
                        writer.write("$line\r\n")
                        writer.flush()
                    }
                    reply("220 mock.reveila.local ESMTP ready")
                    while (true) {
                        val line = reader.readLine() ?: break
                        commands.add(line)
                        when {
                            line.startsWith("EHLO") -> {
                                reply("250-mock.reveila.local")
                                reply("250 AUTH PLAIN LOGIN")
                            }
                            line.startsWith("AUTH PLAIN") -> reply("235 Authentication successful")
                            line.startsWith("MAIL FROM") -> reply("250 OK")
                            line.startsWith("RCPT TO") -> reply("250 OK")
                            line == "DATA" -> {
                                reply("354 Start mail input")
                                val body = StringBuilder()
                                while (true) {
                                    val dataLine = reader.readLine() ?: break
                                    if (dataLine == ".") break
                                    body.append(dataLine).append('\n')
                                }
                                capturedData.set(body.toString())
                                reply("250 Queued")
                            }
                            line == "QUIT" -> {
                                reply("221 Bye")
                                break
                            }
                            else -> reply("250 OK")
                        }
                    }
                }
            }
        }

        val config = OutgoingEmailConfig(
            host = "127.0.0.1",
            port = server.localPort,
            auth = true,
            startTls = false,
            implicitTls = false,
            username = "aegin@reveila.com",
            password = "secret",
            fromAddress = "aegin@reveila.com"
        )
        val (ok, msg) = OutgoingEmailService.sendEmail(
            config = config,
            to = "support@reveila.com",
            replyTo = "user@example.com",
            subject = "测试 Support Ticket",
            body = "Voice chat test report",
            attachments = listOf(
                OutgoingEmailAttachment(
                    fileName = "aegin-diagnostics.txt",
                    bytes = "=== Aegin Sanitized Diagnostic Report ===\nOK".toByteArray(StandardCharsets.UTF_8)
                )
            )
        )
        serverThread.join(3000)

        assertTrue(ok, "Expected SMTP send to succeed, got: $msg")
        assertTrue(commands.any { it.startsWith("AUTH PLAIN ") })
        assertTrue(commands.contains("MAIL FROM:<aegin@reveila.com>"))
        assertTrue(commands.contains("RCPT TO:<support@reveila.com>"))
        val mime = capturedData.get()
        assertTrue(mime.contains("Reply-To: user@example.com"))
        assertTrue(mime.contains("multipart/mixed"))
        assertTrue(mime.contains("filename=\"aegin-diagnostics.txt\""))
    }
}
