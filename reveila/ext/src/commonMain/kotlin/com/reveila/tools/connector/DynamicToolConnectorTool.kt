package com.reveila.tools.connector

import com.reveila.ai.ReveilaTool
import com.reveila.safety.MetadataRegistry
import com.reveila.safety.SecretManager
import com.reveila.service.PlatformHttpEngine
import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.tools.http.HttpClientTool
import com.reveila.util.Uuid
import com.reveila.util.json.JsonUtil

/**
 * Zero-compile dynamic tool & external MCP server connector (`tool_connector`).
 *
 * Enables the AI agent (with user governance approval) to extend Reveila's capabilities at runtime
 * across Mobile, Desktop, and Server without requiring Java compilation:
 * 1. `register_http_tool` — registers a reusable declarative HTTP/REST tool from a researched API
 *    spec (`urlTemplate`, `method`, `headers`, `bodyTemplate`, `parameters`).
 * 2. `connect_mcp_server` — connects to an external HTTP JSON-RPC 2.0 MCP server, calls `tools/list`,
 *    and dynamically registers & hydrates every discovered remote tool into the active session.
 * 3. `list` / `remove` — inspect or unregister persisted dynamic tools and MCP connections.
 */
class DynamicToolConnectorTool(
    private val systemHome: String,
    private val secretManagerProvider: () -> SecretManager? = { null },
    private val metadataRegistryProvider: () -> MetadataRegistry? = { null },
    private val httpEngineProvider: () -> PlatformHttpEngine = { PlatformHttpEngine() },
    private val onRegisterTool: (tool: ReveilaTool, schema: Map<String, Any?>, registry: MetadataRegistry?) -> Unit,
    private val onUnregisterTool: (toolName: String) -> Unit = {},
    private val onToolsHydrated: (List<String>) -> Unit = {},
    private val fs: PlatformFileSystem = PlatformFileSystem()
) : ReveilaTool {

    data class HttpToolSpec(
        val name: String,
        val description: String,
        val method: String,
        val urlTemplate: String,
        val headers: Map<String, String> = emptyMap(),
        val bodyTemplate: String = "",
        val parameters: Map<String, Any?> = emptyMap()
    ) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "kind" to "HTTP_TOOL",
            "name" to name,
            "description" to description,
            "method" to method,
            "urlTemplate" to urlTemplate,
            "headers" to headers,
            "bodyTemplate" to bodyTemplate,
            "parameters" to parameters
        )
    }

    data class McpServerSpec(
        val serverName: String,
        val endpointUrl: String,
        val headers: Map<String, String> = emptyMap(),
        val toolPrefix: String = "",
        val registeredToolNames: List<String> = emptyList(),
        val discoveredTools: List<Map<String, Any?>> = emptyList()
    ) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "kind" to "MCP_SERVER",
            "serverName" to serverName,
            "endpointUrl" to endpointUrl,
            "headers" to headers,
            "toolPrefix" to toolPrefix,
            "registeredToolNames" to registeredToolNames,
            "discoveredTools" to discoveredTools
        )
    }

    private val lock = PlatformLock()
    private val httpTools = linkedMapOf<String, HttpToolSpec>()
    private val mcpServers = linkedMapOf<String, McpServerSpec>()
    private val httpClientTool = HttpClientTool(
        secretManagerProvider = secretManagerProvider,
        httpEngineProvider = httpEngineProvider
    )

    override fun getName(): String = TOOL_NAME

    override fun getDescription(): String =
        "Dynamically register reusable declarative HTTP/REST tools or connect external HTTP MCP servers " +
            "(JSON-RPC 2.0 tools/list + tools/call) at runtime with zero compilation across Mobile, Desktop, and Server. " +
            "Actions: register_http_tool, connect_mcp_server, list, remove. " +
            "For register_http_tool: {name, description, method, urlTemplate, headers?, bodyTemplate?, parameters?}. " +
            "For connect_mcp_server: {serverName, endpointUrl, headers?, toolPrefix?}. " +
            "Use 'SEC:<secretKey>' placeholders in headers/URLs for encrypted credentials."

    /**
     * Loads any previously persisted declarative HTTP tools and MCP server proxies from disk
     * and registers them into the coordinator.
     */
    fun loadPersistedTools() {
        val path = resolveConfigPath()
        if (!fs.exists(path)) return
        try {
            val root = JsonUtil.parseJsonStringToMap(fs.readText(path))
            val rawHttp = (root["httpTools"] as? List<*>).orEmpty()
            for (item in rawHttp) {
                val m = item as? Map<*, *> ?: continue
                val spec = parseHttpToolSpec(m) ?: continue
                lock.withLock { httpTools[spec.name] = spec }
                registerHttpToolInstance(spec)
            }
            val rawMcp = (root["mcpServers"] as? List<*>).orEmpty()
            for (item in rawMcp) {
                val m = item as? Map<*, *> ?: continue
                val spec = parseMcpServerSpec(m) ?: continue
                lock.withLock { mcpServers[spec.serverName] = spec }
                registerMcpServerTools(spec)
            }
        } catch (_: Exception) {
        }
    }

    override fun execute(args: Map<String, Any?>): String {
        val action = (args["action"] as? String)?.trim()?.lowercase()
            ?: when {
                args.containsKey("endpointUrl") -> "connect_mcp_server"
                args.containsKey("urlTemplate") -> "register_http_tool"
                else -> "list"
            }

        return try {
            when (action) {
                "register_http_tool", "register_http", "register_api", "add_http_tool" -> handleRegisterHttpTool(args)
                "connect_mcp_server", "connect_mcp", "add_mcp_server", "register_mcp" -> handleConnectMcpServer(args)
                "list", "show", "all" -> handleList()
                "remove", "unregister", "delete", "disconnect" -> handleRemove(args)
                else -> JsonUtil.toJsonString(
                    mapOf("ok" to false, "error" to "Unsupported action '$action'. Use register_http_tool, connect_mcp_server, list, or remove.")
                )
            }
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "Dynamic tool connector error.")))
        }
    }

    private fun handleRegisterHttpTool(args: Map<String, Any?>): String {
        val rawName = (args["name"] ?: args["toolName"])?.toString()?.trim().orEmpty()
        val safeName = sanitizeToolName(rawName)
        if (safeName.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "A valid alphanumeric/underscore tool 'name' is required."))
        }
        val urlTemplate = (args["urlTemplate"] ?: args["url"])?.toString()?.trim().orEmpty()
        if (!urlTemplate.startsWith("http://", ignoreCase = true) && !urlTemplate.startsWith("https://", ignoreCase = true)) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'urlTemplate' must be a valid http:// or https:// URL."))
        }
        val method = (args["method"] as? String)?.trim()?.uppercase().orEmpty().ifBlank { "GET" }
        if (method !in HttpClientTool.ALLOWED_METHODS) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Unsupported HTTP method '$method'."))
        }
        val description = (args["description"] as? String)?.trim().orEmpty()
            .ifBlank { "Dynamic HTTP $method tool for $urlTemplate" }
        val headers = extractStringMap(args["headers"])
        val bodyTemplate = when (val rawBody = args["bodyTemplate"] ?: args["body"]) {
            null -> ""
            is String -> rawBody
            is Map<*, *>, is List<*> -> JsonUtil.toJsonString(rawBody)
            else -> rawBody.toString()
        }
        @Suppress("UNCHECKED_CAST")
        val parameters = (args["parameters"] as? Map<String, Any?>)
            ?: (args["inputSchema"] as? Map<String, Any?>)
            ?: inferParameterSchema(urlTemplate, bodyTemplate, headers)

        val spec = HttpToolSpec(
            name = safeName,
            description = description,
            method = method,
            urlTemplate = urlTemplate,
            headers = headers,
            bodyTemplate = bodyTemplate,
            parameters = parameters
        )

        lock.withLock { httpTools[safeName] = spec }
        registerHttpToolInstance(spec)
        persistConfig()
        onToolsHydrated(listOf(safeName))

        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "http_tool_registered",
                "toolName" to safeName,
                "description" to description,
                "method" to method,
                "urlTemplate" to urlTemplate,
                "hydrated" to true,
                "message" to "Registered and hydrated dynamic HTTP tool '$safeName'. You can call it directly on the next turn."
            )
        )
    }

    private fun handleConnectMcpServer(args: Map<String, Any?>): String {
        val rawServerName = (args["serverName"] ?: args["name"])?.toString()?.trim().orEmpty()
        val serverName = sanitizeToolName(rawServerName)
        if (serverName.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'serverName' is required."))
        }
        val endpointUrl = (args["endpointUrl"] ?: args["url"])?.toString()?.trim().orEmpty()
        if (!endpointUrl.startsWith("http://", ignoreCase = true) && !endpointUrl.startsWith("https://", ignoreCase = true)) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'endpointUrl' must be a valid http:// or https:// URL."))
        }
        val headers = extractStringMap(args["headers"])
        val toolPrefix = sanitizeToolName((args["toolPrefix"] as? String)?.trim().orEmpty())

        // Discover remote tools via MCP JSON-RPC 2.0 tools/list
        val rpcRequest = JsonUtil.toJsonString(
            linkedMapOf(
                "jsonrpc" to "2.0",
                "id" to "list-${Uuid.randomUuid().take(6)}",
                "method" to "tools/list",
                "params" to emptyMap<String, Any?>()
            )
        )
        val reqHeaders = linkedMapOf<String, String>("Accept" to "application/json").apply { putAll(headers) }
        val rawResp = httpClientTool.execute(
            mapOf(
                "method" to "POST",
                "url" to endpointUrl,
                "headers" to reqHeaders,
                "body" to rpcRequest,
                "contentType" to "application/json; charset=utf-8"
            )
        )
        val respMap = JsonUtil.parseJsonStringToMap(rawResp)
        if (respMap["ok"] != true) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to "Failed to connect to MCP server '$serverName' at $endpointUrl: ${respMap["error"] ?: "HTTP ${respMap["statusCode"]}"}"
                )
            )
        }

        val bodyText = respMap["body"]?.toString().orEmpty()
        val rpcBody = runCatching { JsonUtil.parseJsonStringToMap(bodyText) }.getOrElse {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "MCP server returned invalid JSON for tools/list."))
        }
        if (rpcBody["error"] != null) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "MCP tools/list error: ${rpcBody["error"]}"))
        }

        @Suppress("UNCHECKED_CAST")
        val resultObj = rpcBody["result"] as? Map<String, Any?> ?: rpcBody
        @Suppress("UNCHECKED_CAST")
        val remoteTools = (resultObj["tools"] as? List<*>)
            ?.mapNotNull { it as? Map<String, Any?> }
            .orEmpty()

        if (remoteTools.isEmpty()) {
            return JsonUtil.toJsonString(
                mapOf("ok" to false, "error" to "MCP server '$serverName' returned no tools from tools/list.")
            )
        }

        val registeredNames = mutableListOf<String>()
        val normalizedDiscovered = mutableListOf<Map<String, Any?>>()
        for (rt in remoteTools) {
            val remoteName = rt["name"]?.toString()?.trim().orEmpty()
            if (remoteName.isEmpty()) continue
            val localName = if (toolPrefix.isNotEmpty()) "${toolPrefix}_${sanitizeToolName(remoteName)}" else sanitizeToolName(remoteName)
            if (localName.isEmpty()) continue
            registeredNames.add(localName)
            normalizedDiscovered.add(
                linkedMapOf(
                    "localName" to localName,
                    "remoteName" to remoteName,
                    "description" to (rt["description"]?.toString().orEmpty().ifBlank { "Remote MCP tool '$remoteName' from $serverName" }),
                    "inputSchema" to (rt["inputSchema"] ?: mapOf("type" to "object", "properties" to emptyMap<String, Any?>()))
                )
            )
        }

        val spec = McpServerSpec(
            serverName = serverName,
            endpointUrl = endpointUrl,
            headers = headers,
            toolPrefix = toolPrefix,
            registeredToolNames = registeredNames,
            discoveredTools = normalizedDiscovered
        )

        lock.withLock { mcpServers[serverName] = spec }
        registerMcpServerTools(spec)
        persistConfig()
        onToolsHydrated(registeredNames)

        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "mcp_server_connected",
                "serverName" to serverName,
                "endpointUrl" to endpointUrl,
                "toolCount" to registeredNames.size,
                "tools" to registeredNames,
                "hydrated" to true,
                "message" to "Connected MCP server '$serverName' and registered ${registeredNames.size} tools (${registeredNames.joinToString(", ")}). You can invoke them directly now."
            )
        )
    }

    private fun handleList(): String {
        val (httpList, mcpList) = lock.withLock {
            httpTools.values.map { it.toMap() } to mcpServers.values.map { it.toMap() }
        }
        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "list",
                "httpToolCount" to httpList.size,
                "mcpServerCount" to mcpList.size,
                "httpTools" to httpList,
                "mcpServers" to mcpList
            )
        )
    }

    private fun handleRemove(args: Map<String, Any?>): String {
        val target = sanitizeToolName((args["name"] ?: args["toolName"] ?: args["serverName"])?.toString()?.trim().orEmpty())
        if (target.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Specify 'name' or 'serverName' to remove."))
        }
        val removedHttp = lock.withLock { httpTools.remove(target) }
        if (removedHttp != null) {
            onUnregisterTool(removedHttp.name)
            persistConfig()
            return JsonUtil.toJsonString(mapOf("ok" to true, "action" to "removed", "kind" to "HTTP_TOOL", "name" to removedHttp.name))
        }
        val removedMcp = lock.withLock { mcpServers.remove(target) }
        if (removedMcp != null) {
            for (tName in removedMcp.registeredToolNames) {
                onUnregisterTool(tName)
            }
            persistConfig()
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to true,
                    "action" to "removed",
                    "kind" to "MCP_SERVER",
                    "serverName" to removedMcp.serverName,
                    "removedTools" to removedMcp.registeredToolNames
                )
            )
        }
        return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "No dynamic HTTP tool or MCP server found named '$target'."))
    }

    private fun registerHttpToolInstance(spec: HttpToolSpec) {
        val tool = object : ReveilaTool {
            override fun getName(): String = spec.name
            override fun getDescription(): String = spec.description
            override fun execute(args: Map<String, Any?>): String {
                val resolvedUrl = interpolateTemplate(spec.urlTemplate, args)
                val resolvedHeaders = spec.headers.mapValues { (_, v) -> interpolateTemplate(v, args) }
                val resolvedBody = if (spec.bodyTemplate.isNotBlank()) {
                    interpolateTemplate(spec.bodyTemplate, args)
                } else if (spec.method in setOf("POST", "PUT", "PATCH") && args.isNotEmpty()) {
                    val cleanArgs = args.filterKeys { !it.startsWith("_") }
                    if (cleanArgs.isNotEmpty()) JsonUtil.toJsonString(cleanArgs) else null
                } else {
                    null
                }
                val callArgs = linkedMapOf<String, Any?>(
                    "method" to spec.method,
                    "url" to resolvedUrl,
                    "headers" to resolvedHeaders
                )
                if (resolvedBody != null) {
                    callArgs["body"] = resolvedBody
                }
                return httpClientTool.execute(callArgs)
            }
        }
        val schema = if (spec.parameters.containsKey("type") && spec.parameters.containsKey("properties")) {
            spec.parameters
        } else {
            mapOf("type" to "object", "properties" to spec.parameters)
        }
        onRegisterTool(tool, schema, metadataRegistryProvider())
    }

    @Suppress("UNCHECKED_CAST")
    private fun registerMcpServerTools(spec: McpServerSpec) {
        for (toolEntry in spec.discoveredTools) {
            val localName = toolEntry["localName"]?.toString().orEmpty()
            val remoteName = toolEntry["remoteName"]?.toString().orEmpty()
            val desc = toolEntry["description"]?.toString().orEmpty()
            val schema = (toolEntry["inputSchema"] as? Map<String, Any?>)
                ?: mapOf("type" to "object", "properties" to emptyMap<String, Any?>())
            if (localName.isEmpty() || remoteName.isEmpty()) continue

            val proxyTool = object : ReveilaTool {
                override fun getName(): String = localName
                override fun getDescription(): String = desc
                override fun execute(args: Map<String, Any?>): String {
                    val cleanArgs = args.filterKeys { !it.startsWith("_") }
                    val rpcPayload = JsonUtil.toJsonString(
                        linkedMapOf(
                            "jsonrpc" to "2.0",
                            "id" to "call-${Uuid.randomUuid().take(8)}",
                            "method" to "tools/call",
                            "params" to linkedMapOf(
                                "name" to remoteName,
                                "arguments" to cleanArgs
                            )
                        )
                    )
                    val reqHeaders = linkedMapOf("Accept" to "application/json").apply { putAll(spec.headers) }
                    val rawResp = httpClientTool.execute(
                        mapOf(
                            "method" to "POST",
                            "url" to spec.endpointUrl,
                            "headers" to reqHeaders,
                            "body" to rpcPayload,
                            "contentType" to "application/json; charset=utf-8"
                        )
                    )
                    val respMap = JsonUtil.parseJsonStringToMap(rawResp)
                    if (respMap["ok"] != true) return rawResp
                    val bodyText = respMap["body"]?.toString().orEmpty()
                    val rpcBody = runCatching { JsonUtil.parseJsonStringToMap(bodyText) }.getOrNull()
                        ?: return rawResp
                    if (rpcBody["error"] != null) {
                        return JsonUtil.toJsonString(mapOf("ok" to false, "error" to rpcBody["error"]))
                    }
                    return JsonUtil.toJsonString(
                        linkedMapOf(
                            "ok" to true,
                            "serverName" to spec.serverName,
                            "tool" to remoteName,
                            "result" to rpcBody["result"]
                        )
                    )
                }
            }
            onRegisterTool(proxyTool, schema, metadataRegistryProvider())
        }
    }

    private fun interpolateTemplate(template: String, args: Map<String, Any?>): String {
        if (!template.contains("{{")) return template
        return PLACEHOLDER_REGEX.replace(template) { m ->
            val key = m.groupValues[1].trim()
            if (key.startsWith("SEC:")) {
                m.value // Preserve SEC: references for HttpClientTool secret substitution
            } else {
                args[key]?.toString() ?: ""
            }
        }
    }

    private fun inferParameterSchema(
        urlTemplate: String,
        bodyTemplate: String,
        headers: Map<String, String>
    ): Map<String, Any?> {
        val props = linkedMapOf<String, Any?>()
        fun scan(s: String) {
            PLACEHOLDER_REGEX.findAll(s).forEach { m ->
                val key = m.groupValues[1].trim()
                if (key.isNotEmpty() && !key.startsWith("SEC:")) {
                    props[key] = mapOf("type" to "string")
                }
            }
        }
        scan(urlTemplate)
        scan(bodyTemplate)
        headers.values.forEach { scan(it) }
        return mapOf("type" to "object", "properties" to props)
    }

    private fun sanitizeToolName(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .take(64)
    }

    private fun extractStringMap(raw: Any?): Map<String, String> = when (raw) {
        is Map<*, *> -> raw.entries.associateTo(linkedMapOf()) { (k, v) -> k.toString().trim() to (v?.toString() ?: "") }
            .filterKeys { it.isNotEmpty() }
        else -> emptyMap()
    }

    private fun resolveConfigPath(): String {
        val configsDir = fs.resolve(systemHome, "configs")
        runCatching { if (!fs.exists(configsDir)) fs.createDirectories(configsDir) }
        return fs.resolve(configsDir, "dynamic-tools.json")
    }

    private fun persistConfig() {
        try {
            val payload = lock.withLock {
                linkedMapOf(
                    "httpTools" to httpTools.values.map { it.toMap() },
                    "mcpServers" to mcpServers.values.map { it.toMap() }
                )
            }
            fs.writeText(resolveConfigPath(), JsonUtil.toPrettyJsonString(payload), append = false)
        } catch (_: Exception) {
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseHttpToolSpec(m: Map<*, *>): HttpToolSpec? {
        val name = m["name"]?.toString()?.trim().orEmpty()
        val url = m["urlTemplate"]?.toString()?.trim().orEmpty()
        if (name.isEmpty() || url.isEmpty()) return null
        return HttpToolSpec(
            name = name,
            description = m["description"]?.toString().orEmpty(),
            method = m["method"]?.toString().orEmpty().ifBlank { "GET" },
            urlTemplate = url,
            headers = extractStringMap(m["headers"]),
            bodyTemplate = m["bodyTemplate"]?.toString().orEmpty(),
            parameters = (m["parameters"] as? Map<String, Any?>) ?: emptyMap()
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseMcpServerSpec(m: Map<*, *>): McpServerSpec? {
        val name = m["serverName"]?.toString()?.trim().orEmpty()
        val url = m["endpointUrl"]?.toString()?.trim().orEmpty()
        if (name.isEmpty() || url.isEmpty()) return null
        return McpServerSpec(
            serverName = name,
            endpointUrl = url,
            headers = extractStringMap(m["headers"]),
            toolPrefix = m["toolPrefix"]?.toString().orEmpty(),
            registeredToolNames = (m["registeredToolNames"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(),
            discoveredTools = (m["discoveredTools"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty()
        )
    }

    companion object {
        const val TOOL_NAME = "tool_connector"
        private val PLACEHOLDER_REGEX = Regex("\\{\\{\\s*([A-Za-z0-9._:/-]+)\\s*\\}\\}")
    }
}
