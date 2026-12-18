package com.reveila.service

import java.net.HttpURLConnection
import java.net.URL

class AndroidPlatformHttpEngine : PlatformHttpEngine {
    override fun execute(
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>?,
        timeoutSeconds: Long
    ): PlatformHttpResponse = execute(
        url = url,
        method = method,
        payload = payload,
        contentType = contentType,
        headers = headers,
        timeoutSeconds = timeoutSeconds,
        connectTimeoutSeconds = minOf(timeoutSeconds, 15L)
    )

    override fun execute(
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>?,
        timeoutSeconds: Long,
        connectTimeoutSeconds: Long
    ): PlatformHttpResponse {
        val u = URL(url)
        val conn = u.openConnection() as HttpURLConnection
        conn.requestMethod = method.uppercase()
        conn.connectTimeout = (connectTimeoutSeconds.coerceAtLeast(1L) * 1000).toInt()
        conn.readTimeout = (timeoutSeconds.coerceAtLeast(1L) * 1000).toInt()
        if (contentType != null) {
            conn.setRequestProperty("Content-Type", contentType)
        }
        headers?.forEach { (k, v) -> conn.setRequestProperty(k, v) }

        val m = method.uppercase()
        if (!payload.isNullOrEmpty() && (m == "POST" || m == "PUT" || m == "PATCH" || m == "DELETE")) {
            conn.doOutput = true
            conn.outputStream.use { os ->
                os.write(payload.toByteArray(Charsets.UTF_8))
            }
        }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        return PlatformHttpResponse(code, body)
    }

    override fun executeStreaming(
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>?,
        timeoutSeconds: Long,
        connectTimeoutSeconds: Long,
        onLine: (String) -> Unit
    ): PlatformHttpResponse {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method.uppercase()
            conn.connectTimeout = (connectTimeoutSeconds.coerceAtLeast(1L) * 1000).toInt()
            conn.readTimeout = (timeoutSeconds.coerceAtLeast(1L) * 1000).toInt()
            if (contentType != null) {
                conn.setRequestProperty("Content-Type", contentType)
            }
            headers?.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val m = method.uppercase()
            if (!payload.isNullOrEmpty() && (m == "POST" || m == "PUT" || m == "PATCH" || m == "DELETE")) {
                conn.doOutput = true
                conn.outputStream.use { os -> os.write(payload.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                return PlatformHttpResponse(code, errBody)
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(line)
                }
            }
            return PlatformHttpResponse(code, null)
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}

actual fun createPlatformHttpEngine(): PlatformHttpEngine = AndroidPlatformHttpEngine()
