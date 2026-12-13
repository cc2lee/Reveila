package com.reveila.tools.http

import com.reveila.ai.ReveilaTool
import com.reveila.safety.SecretManager
import com.reveila.service.PlatformHttpEngine
import com.reveila.util.json.JsonUtil

/**
 * Generic multiplatform HTTP / REST / GraphQL client tool (`http_client`).
 *
 * Allows the AI agent to invoke any HTTP/HTTPS API directly without falling back to `terminal`
 * (`curl`/PowerShell). Supports `SEC:<key>` and `{{SEC:<key>}}` secret-reference substitution
 * via [SecretManager] so API keys and Bearer tokens never enter LLM prompts, logs, or responses.
 */
class HttpClientTool(
    private val secretManagerProvider: () -> SecretManager? = { null },
    private val httpEngineProvider: () -> PlatformHttpEngine = { PlatformHttpEngine() }
) : ReveilaTool {

    override fun getName(): String = TOOL_NAME

    override fun getDescription(): String =
        "Make direct HTTP/HTTPS REST or GraphQL API requests (GET, POST, PUT, PATCH, DELETE, HEAD) with custom " +
            "headers, query parameters, and JSON/text bodies. Use 'SEC:<secretKey>' or '{{SEC:<secretKey>}}' " +
            "placeholders in headers, queryParams, or body to inject encrypted API keys/tokens from secret_manager " +
            "without exposing plaintext secrets. Arguments: action/method ('get'|'post'|'put'|'patch'|'delete'|'head'|'request'), " +
            "url, headers?, queryParams?, body?, contentType?, timeoutSeconds?, maxResponseChars?."

    override fun execute(args: Map<String, Any?>): String {
        val rawUrl = (args["url"] ?: args["endpoint"])?.toString()?.trim().orEmpty()
        if (rawUrl.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'url' is required for http_client."))
        }

        val method = resolveMethod(args)
        if (method !in ALLOWED_METHODS) {
            return JsonUtil.toJsonString(
                mapOf("ok" to false, "error" to "Unsupported HTTP method '$method'. Allowed: ${ALLOWED_METHODS.joinToString(", ")}.")
            )
        }

        val sm = secretManagerProvider()
        val resolvedSecrets = mutableListOf<String>()

        return try {
            val substitutedUrl = substituteSecrets(rawUrl, sm, resolvedSecrets)
            if (!substitutedUrl.startsWith("http://", ignoreCase = true) &&
                !substitutedUrl.startsWith("https://", ignoreCase = true)
            ) {
                return JsonUtil.toJsonString(
                    mapOf("ok" to false, "error" to "Only http:// and https:// URLs are permitted.")
                )
            }

            val queryParams = extractStringMap(args["queryParams"] ?: args["params"])
            val finalUrl = appendQueryParams(substitutedUrl, queryParams, sm, resolvedSecrets)

            val rawHeaders = extractStringMap(args["headers"])
            val resolvedHeaders = linkedMapOf<String, String>()
            for ((k, v) in rawHeaders) {
                resolvedHeaders[k] = substituteSecrets(v, sm, resolvedSecrets)
            }

            val rawBody = args["body"] ?: args["payload"] ?: args["data"]
            val bodyString: String? = when (rawBody) {
                null -> null
                is String -> substituteSecrets(rawBody, sm, resolvedSecrets)
                is Map<*, *>, is List<*> -> substituteSecrets(JsonUtil.toJsonString(rawBody), sm, resolvedSecrets)
                else -> substituteSecrets(rawBody.toString(), sm, resolvedSecrets)
            }

            val contentType = (args["contentType"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: resolvedHeaders.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
                ?: if (bodyString != null) "application/json; charset=utf-8" else null

            val timeoutSeconds = ((args["timeoutSeconds"] as? Number)?.toLong() ?: 30L).coerceIn(1L, 120L)
            val maxResponseChars = ((args["maxResponseChars"] as? Number)?.toInt() ?: 12_000).coerceIn(500, 32_000)

            val engine = httpEngineProvider()
            val resp = engine.execute(
                url = finalUrl,
                method = method,
                payload = bodyString,
                contentType = contentType,
                headers = resolvedHeaders.ifEmpty { null },
                timeoutSeconds = timeoutSeconds
            )

            val safeBodyRaw = redactSecrets(resp.body.orEmpty(), resolvedSecrets)
            val truncated = safeBodyRaw.length > maxResponseChars
            val safeBody = if (truncated) safeBodyRaw.take(maxResponseChars) else safeBodyRaw
            val respContentType = resp.headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value?.firstOrNull().orEmpty()

            val resultMap = linkedMapOf<String, Any?>(
                "ok" to (resp.statusCode in 200..299),
                "statusCode" to resp.statusCode,
                "method" to method,
                "url" to redactSecrets(finalUrl, resolvedSecrets),
                "contentType" to respContentType,
                "truncated" to truncated,
                "body" to safeBody
            )

            val trimmed = safeBody.trim()
            if (!truncated && (trimmed.startsWith("{") && trimmed.endsWith("}"))) {
                runCatching {
                    resultMap["json"] = JsonUtil.parseJsonStringToMap(trimmed)
                }
            }
            JsonUtil.toJsonString(resultMap)
        } catch (e: MissingSecretException) {
            JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "missingSecret" to e.secretKey,
                    "error" to "Secret '${e.secretKey}' was not found in secret_manager."
                )
            )
        } catch (e: Exception) {
            JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to redactSecrets(e.message ?: "HTTP request failed.", resolvedSecrets)
                )
            )
        }
    }

    private fun resolveMethod(args: Map<String, Any?>): String {
        val explicitMethod = (args["method"] as? String)?.trim()?.uppercase().orEmpty()
        if (explicitMethod.isNotEmpty()) return explicitMethod
        val action = (args["action"] as? String)?.trim()?.uppercase().orEmpty()
        if (action in ALLOWED_METHODS) return action
        return if (args.containsKey("body") || args.containsKey("payload") || args.containsKey("data")) {
            "POST"
        } else {
            "GET"
        }
    }

    private fun extractStringMap(raw: Any?): Map<String, String> {
        return when (raw) {
            is Map<*, *> -> raw.entries.associateTo(linkedMapOf()) { (k, v) ->
                k.toString().trim() to (v?.toString() ?: "")
            }.filterKeys { it.isNotEmpty() }
            is String -> raw.trim().takeIf { it.startsWith("{") }?.let {
                runCatching {
                    JsonUtil.parseJsonStringToMap(it).mapValues { (_, v) -> v?.toString() ?: "" }
                }.getOrDefault(emptyMap())
            } ?: emptyMap()
            else -> emptyMap()
        }
    }

    private fun appendQueryParams(
        baseUrl: String,
        params: Map<String, String>,
        sm: SecretManager?,
        resolvedSecrets: MutableList<String>
    ): String {
        if (params.isEmpty()) return baseUrl
        val sep = if (baseUrl.contains("?")) "&" else "?"
        val encoded = params.entries.joinToString("&") { (k, v) ->
            val resolvedVal = substituteSecrets(v, sm, resolvedSecrets)
            "${percentEncode(k)}=${percentEncode(resolvedVal)}"
        }
        return "$baseUrl$sep$encoded"
    }

    private fun percentEncode(input: String): String {
        val sb = StringBuilder(input.length)
        for (byte in input.encodeToByteArray()) {
            val c = byte.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%')
                sb.append("0123456789ABCDEF"[(c shr 4) and 0x0F])
                sb.append("0123456789ABCDEF"[c and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun substituteSecrets(
        input: String,
        sm: SecretManager?,
        resolvedSecrets: MutableList<String>
    ): String {
        if (!input.contains("SEC:", ignoreCase = false)) return input
        var out = BRACED_SECRET_REGEX.replace(input) { m ->
            val key = m.groupValues[1].trim()
            val secretVal = sm?.resolveSecretReference("SEC:$key")
                ?: throw MissingSecretException(key)
            if (secretVal.isNotEmpty()) resolvedSecrets.add(secretVal)
            secretVal
        }
        out = BARE_SECRET_REGEX.replace(out) { m ->
            val key = m.groupValues[1].trim()
            val secretVal = sm?.resolveSecretReference("SEC:$key")
                ?: throw MissingSecretException(key)
            if (secretVal.isNotEmpty()) resolvedSecrets.add(secretVal)
            secretVal
        }
        return out
    }

    private fun redactSecrets(text: String, secrets: List<String>): String {
        var result = text
        for (secret in secrets) {
            if (secret.length >= 4 && result.contains(secret)) {
                result = result.replace(secret, "[REDACTED_SECRET]")
            }
        }
        return result
    }

    private class MissingSecretException(val secretKey: String) : RuntimeException("Missing secret: $secretKey")

    companion object {
        const val TOOL_NAME = "http_client"
        val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
        private val BRACED_SECRET_REGEX = Regex("\\{\\{\\s*SEC:([A-Za-z0-9._:/-]+)\\s*\\}\\}")
        private val BARE_SECRET_REGEX = Regex("SEC:([A-Za-z0-9._:/-]+)")

        /**
         * Scans tool arguments for any `SEC:<key>` placeholders so [com.reveila.ai.ReveilaToolCoordinator]
         * can proactively prompt the user for missing API keys before execution.
         */
        fun findSecretReferences(args: Map<String, Any?>): List<String> {
            val found = linkedSetOf<String>()
            fun scan(value: Any?) {
                when (value) {
                    is String -> {
                        BRACED_SECRET_REGEX.findAll(value).forEach { found.add(it.groupValues[1].trim()) }
                        BARE_SECRET_REGEX.findAll(value).forEach { found.add(it.groupValues[1].trim()) }
                    }
                    is Map<*, *> -> value.values.forEach { scan(it) }
                    is List<*> -> value.forEach { scan(it) }
                }
            }
            scan(args["url"])
            scan(args["endpoint"])
            scan(args["headers"])
            scan(args["queryParams"])
            scan(args["params"])
            scan(args["body"])
            scan(args["payload"])
            scan(args["data"])
            return found.toList()
        }
    }
}
