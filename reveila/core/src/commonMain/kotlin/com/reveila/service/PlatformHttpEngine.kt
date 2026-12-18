package com.reveila.service

data class PlatformHttpResponse(
    val statusCode: Int,
    val body: String?,
    val headers: Map<String, List<String>> = emptyMap()
)

/**
 * Multiplatform HTTP engine abstraction for sovereign outbound network requests.
 */
interface PlatformHttpEngine {
    fun execute(
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>?,
        timeoutSeconds: Long
    ): PlatformHttpResponse

    fun execute(
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>?,
        timeoutSeconds: Long,
        connectTimeoutSeconds: Long
    ): PlatformHttpResponse = execute(url, method, payload, contentType, headers, timeoutSeconds)

    /**
     * Executes a request and delivers a successful (2xx) response body line-by-line to [onLine] as it arrives
     * (e.g. Server-Sent Events). For non-2xx responses the full error body is returned in [PlatformHttpResponse.body]
     * and [onLine] is not called. The default implementation buffers the whole body (no incremental delivery);
     * platforms with streaming I/O override it.
     */
    fun executeStreaming(
        url: String,
        method: String,
        payload: String?,
        contentType: String?,
        headers: Map<String, String>?,
        timeoutSeconds: Long,
        connectTimeoutSeconds: Long,
        onLine: (String) -> Unit
    ): PlatformHttpResponse {
        val resp = execute(url, method, payload, contentType, headers, timeoutSeconds, connectTimeoutSeconds)
        if (resp.statusCode in 200..299) {
            resp.body?.lineSequence()?.forEach(onLine)
            return PlatformHttpResponse(resp.statusCode, null, resp.headers)
        }
        return resp
    }

    companion object {
        operator fun invoke(): PlatformHttpEngine = createPlatformHttpEngine()
    }
}

expect fun createPlatformHttpEngine(): PlatformHttpEngine
