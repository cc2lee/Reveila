package com.reveila.tools

import com.reveila.ai.AgentSession
import com.reveila.ai.ReveilaToolCoordinator
import com.reveila.crypto.Cryptographer
import com.reveila.safety.MetadataRegistry
import com.reveila.safety.SecretManager
import com.reveila.service.DataService
import com.reveila.service.PlatformHttpEngine
import com.reveila.service.PlatformHttpResponse
import com.reveila.system.BasePlatformAdapter
import com.reveila.system.Context
import com.reveila.system.PlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Proxy
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.logging.PlatformLogger
import com.reveila.system.platform.PlatformSystem
import com.reveila.tools.connector.DynamicToolConnectorTool
import com.reveila.tools.data.DataAnalyzerTool
import com.reveila.tools.http.HttpClientTool
import com.reveila.util.json.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GenericAndDynamicToolsTest {

    private fun freshTestDir(tag: String): String {
        val fs = PlatformFileSystem()
        val dir = fs.resolve(fs.getDefaultSystemHome(), "temp-test-generic-$tag-${PlatformSystem.currentTimeMillis()}")
        if (fs.exists(dir)) {
            fs.delete(dir, recursive = true)
        }
        fs.createDirectories(dir)
        return dir
    }

    private class FakeHttpEngine(
        private val handler: (url: String, method: String, payload: String?, headers: Map<String, String>?) -> PlatformHttpResponse
    ) : PlatformHttpEngine {
        val requests = mutableListOf<Map<String, Any?>>()
        override fun execute(
            url: String,
            method: String,
            payload: String?,
            contentType: String?,
            headers: Map<String, String>?,
            timeoutSeconds: Long
        ): PlatformHttpResponse {
            requests.add(mapOf("url" to url, "method" to method, "payload" to payload, "headers" to headers))
            return handler(url, method, payload, headers)
        }
    }

    private fun buildSecretManager(dir: String): SecretManager {
        val fs = PlatformFileSystem()
        val configsDir = fs.resolve(dir, "configs")
        fs.createDirectories(configsDir)
        fs.writeText(fs.resolve(configsDir, "reveila.properties"), "system.name=GenericToolTest\n", append = false)
        val props = Properties(mapOf("system.home" to dir, "data.dir" to fs.resolve(dir, "data")))
        val adapter = BasePlatformAdapter(props)
        val dataService = DataService()
        val secretManager = SecretManager()
        val dsProxy = object : Proxy {
            override fun getName(): String = "DataService"
            override fun getRequiredRoles(): List<String> = emptyList()
            override fun invoke(methodName: String, args: Array<out Any?>?): Any? {
                return when (methodName) {
                    "getRepository" -> dataService.getRepository(args?.firstOrNull()?.toString().orEmpty())
                    else -> null
                }
            }
            override fun getInstance(): Any = dataService
        }
        val ctx = object : Context {
            override fun getLogger(): PlatformLogger? = null
            override fun getProxy(name: String): Proxy = when (name) {
                "DataService" -> dsProxy
                else -> throw IllegalArgumentException("Unknown proxy: $name")
            }
            override val properties: Properties = props
            override val platformAdapter: PlatformAdapter = adapter
            override val cryptographer: Cryptographer? = adapter.getCryptographer()
        }
        dataService.setContext(ctx)
        dataService.start()
        secretManager.setContext(ctx)
        secretManager.start()
        return secretManager
    }

    @Test
    fun httpClientSubstitutesAndRedactsSecretsAndParsesJson() {
        val dir = freshTestDir("http-secrets")
        val sm = buildSecretManager(dir)
        sm.storeSecret("github_pat", "ghp_super_secret_token_987654")

        val fakeEngine = FakeHttpEngine { url, method, payload, headers ->
            assertEquals("GET", method)
            assertTrue(url.contains("state=open"), "Query param should be appended: $url")
            assertEquals("Bearer ghp_super_secret_token_987654", headers?.get("Authorization"))
            // Deliberately echo secret back in response to verify redaction!
            PlatformHttpResponse(
                statusCode = 200,
                body = """{"count":2,"echo":"ghp_super_secret_token_987654"}""",
                headers = mapOf("Content-Type" to listOf("application/json"))
            )
        }

        val tool = HttpClientTool(
            secretManagerProvider = { sm },
            httpEngineProvider = { fakeEngine }
        )

        val raw = tool.execute(
            mapOf(
                "action" to "get",
                "url" to "https://api.github.com/repos/reveila/suite/issues",
                "queryParams" to mapOf("state" to "open"),
                "headers" to mapOf("Authorization" to "Bearer {{SEC:github_pat}}")
            )
        )
        val res = JsonUtil.parseJsonStringToMap(raw)
        assertEquals(true, res["ok"])
        assertEquals(200, (res["statusCode"] as? Number)?.toInt())
        assertFalse(raw.contains("ghp_super_secret_token_987654"), "Secret must be redacted from tool output")
        assertTrue(res["body"].toString().contains("[REDACTED_SECRET]"))
    }

    @Test
    fun httpClientMutatingRequestsRequireCoordinatorApprovalWhileGetIsReadOnly() {
        val dir = freshTestDir("http-auth")
        val fakeEngine = FakeHttpEngine { _, _, _, _ ->
            PlatformHttpResponse(statusCode = 200, body = """{"status":"ok"}""")
        }
        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { null },
            downloadManagerProvider = { null },
            httpEngineProvider = { fakeEngine }
        )
        val session = AgentSession(sessionId = "s-http", parentTraceId = "t-http")

        // GET is read-only -> auto-allowed
        val getRaw = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "http_client",
                "arguments" to mapOf("action" to "get", "url" to "https://api.example.com/health")
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )
        assertEquals(true, JsonUtil.parseJsonStringToMap(getRaw)["ok"])

        // POST is mutating -> requires interactive approval
        val ex = assertFailsWith<com.reveila.error.SecurityException> {
            coordinator.authorizeAndExecute(
                toolCallObj = mapOf(
                    "name" to "http_client",
                    "arguments" to mapOf(
                        "action" to "post",
                        "url" to "https://api.example.com/items",
                        "body" to mapOf("name" to "widget")
                    )
                ),
                session = session,
                actorId = "alice",
                preferredProviderName = null
            )
        }
        assertTrue(ex.message.orEmpty().startsWith("APPROVAL_REQUIRED|"))
    }

    @Test
    fun dataAnalyzerInspectsQueriesAggregatesAndExportsCsvInVaultSandbox() {
        val dir = freshTestDir("data-analyzer")
        val fs = PlatformFileSystem()
        val vaultDir = fs.resolve(dir, "vault")
        fs.createDirectories(vaultDir)

        val csvPath = fs.resolve(vaultDir, "expenses.csv")
        fs.writeText(
            csvPath,
            """
            Category,Vendor,Amount
            Cloud,"AWS, Inc.","$1,200.50"
            Travel,Delta,$450.00
            Cloud,GCP,$800.50
            Software,JetBrains,$250.00
            """.trimIndent(),
            append = false
        )

        val tool = DataAnalyzerTool(vaultRootProvider = { vaultDir })

        // 1. Inspect schema & numeric stats
        val inspectRes = JsonUtil.parseJsonStringToMap(
            tool.execute(mapOf("action" to "inspect", "filePath" to csvPath))
        )
        assertEquals(true, inspectRes["ok"])
        assertEquals(4, (inspectRes["rowCount"] as? Number)?.toInt())

        // 2. Query filtered + sorted
        val queryRes = JsonUtil.parseJsonStringToMap(
            tool.execute(
                mapOf(
                    "action" to "query",
                    "filePath" to csvPath,
                    "filters" to listOf(mapOf("column" to "Category", "op" to "eq", "value" to "Cloud")),
                    "sortBy" to "Amount",
                    "sortOrder" to "desc"
                )
            )
        )
        assertEquals(true, queryRes["ok"])
        assertEquals(2, (queryRes["matchedRows"] as? Number)?.toInt())

        // 3. Aggregate by Category
        val aggRes = JsonUtil.parseJsonStringToMap(
            tool.execute(
                mapOf(
                    "action" to "aggregate",
                    "filePath" to csvPath,
                    "groupBy" to "Category",
                    "metrics" to listOf(
                        mapOf("column" to "*", "fn" to "count", "as" to "tx_count"),
                        mapOf("column" to "Amount", "fn" to "sum", "as" to "total_usd")
                    ),
                    "sortBy" to "total_usd",
                    "sortOrder" to "desc"
                )
            )
        )
        assertEquals(true, aggRes["ok"])
        @Suppress("UNCHECKED_CAST")
        val aggRows = aggRes["rows"] as List<Map<String, Any?>>
        assertEquals("Cloud", aggRows.first()["Category"])
        assertEquals("2001", aggRows.first()["total_usd"])

        // 4. Export aggregated summary safely into AI-Generated
        val exportRes = JsonUtil.parseJsonStringToMap(
            tool.execute(
                mapOf(
                    "action" to "export",
                    "filePath" to csvPath,
                    "groupBy" to "Category",
                    "metrics" to listOf(mapOf("column" to "Amount", "fn" to "sum", "as" to "total_usd")),
                    "filename" to "category_totals.csv"
                )
            )
        )
        assertEquals(true, exportRes["ok"])
        val savedPath = exportRes["savedPath"].toString()
        assertTrue(fs.exists(savedPath))
        assertTrue(fs.readText(savedPath).contains("Cloud,2001"))

        // 5. Reject path traversal outside vault
        val blockedRes = JsonUtil.parseJsonStringToMap(
            tool.execute(mapOf("action" to "inspect", "filePath" to "../outside-secret.csv"))
        )
        assertEquals(false, blockedRes["ok"])
        assertEquals(true, blockedRes["blocked"])
    }

    @Test
    fun dynamicToolConnectorRegistersHttpToolAndConnectsExternalMcpServer() {
        val dir = freshTestDir("connector")
        val registry = MetadataRegistry().apply { start() }
        val fakeEngine = FakeHttpEngine { url, method, payload, _ ->
            when {
                url.contains("api.weather.test") -> PlatformHttpResponse(
                    statusCode = 200,
                    body = """{"city":"Austin","tempF":78}"""
                )
                url.contains("mcp.partner.test") && payload?.contains("tools/list") == true -> PlatformHttpResponse(
                    statusCode = 200,
                    body = """{"jsonrpc":"2.0","id":"1","result":{"tools":[{"name":"search_tickets","description":"Search partner support tickets","inputSchema":{"type":"object","properties":{"query":{"type":"string"}}}}]}}"""
                )
                url.contains("mcp.partner.test") && payload?.contains("tools/call") == true -> PlatformHttpResponse(
                    statusCode = 200,
                    body = """{"jsonrpc":"2.0","id":"2","result":{"content":[{"type":"text","text":"Ticket #402: Billing Sync"}]}}"""
                )
                else -> PlatformHttpResponse(statusCode = 404, body = """{"error":"not found ($method $url)"}""")
            }
        }

        val coordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { null },
            downloadManagerProvider = { null },
            metadataRegistryProvider = { registry },
            httpEngineProvider = { fakeEngine }
        )

        // 1. Register a zero-compile declarative HTTP tool
        val regHttpRaw = coordinator.dynamicToolConnectorTool.execute(
            mapOf(
                "action" to "register_http_tool",
                "name" to "weather_lookup",
                "description" to "Look up weather by city",
                "method" to "GET",
                "urlTemplate" to "https://api.weather.test/v1/current?city={{city}}"
            )
        )
        val regHttpRes = JsonUtil.parseJsonStringToMap(regHttpRaw)
        assertEquals(true, regHttpRes["ok"])
        assertTrue(coordinator.isRegisteredTool("weather_lookup"))

        val weatherRaw = coordinator.getTool("weather_lookup")!!.execute(mapOf("city" to "Austin"))
        val weatherRes = JsonUtil.parseJsonStringToMap(weatherRaw)
        assertEquals(true, weatherRes["ok"])
        assertTrue(weatherRes["body"].toString().contains("Austin"))

        // 2. Connect an external MCP server (JSON-RPC tools/list -> auto-register proxy -> tools/call)
        val mcpRaw = coordinator.dynamicToolConnectorTool.execute(
            mapOf(
                "action" to "connect_mcp_server",
                "serverName" to "partner_support",
                "endpointUrl" to "https://mcp.partner.test/rpc",
                "toolPrefix" to "support"
            )
        )
        val mcpRes = JsonUtil.parseJsonStringToMap(mcpRaw)
        assertEquals(true, mcpRes["ok"])
        assertEquals(1, (mcpRes["toolCount"] as? Number)?.toInt())
        assertTrue(coordinator.isRegisteredTool("support_search_tickets"))

        val ticketRaw = coordinator.getTool("support_search_tickets")!!.execute(mapOf("query" to "billing"))
        val ticketRes = JsonUtil.parseJsonStringToMap(ticketRaw)
        assertEquals(true, ticketRes["ok"])
        assertTrue(ticketRaw.contains("Ticket #402"))

        // 3. Persistence across restart: new coordinator loads persisted tools from dynamic-tools.json
        val reloadedCoordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { null },
            downloadManagerProvider = { null },
            metadataRegistryProvider = { registry },
            httpEngineProvider = { fakeEngine }
        )
        reloadedCoordinator.loadPersistedDynamicTools()
        assertTrue(reloadedCoordinator.isRegisteredTool("weather_lookup"))
        assertTrue(reloadedCoordinator.isRegisteredTool("support_search_tickets"))
        assertNotNull(reloadedCoordinator.getAllLlmTools().firstOrNull { it.name == "weather_lookup" })

        // 4. Remove MCP server unregisters its proxy tool
        val remRes = JsonUtil.parseJsonStringToMap(
            reloadedCoordinator.dynamicToolConnectorTool.execute(
                mapOf("action" to "remove", "serverName" to "partner_support")
            )
        )
        assertEquals(true, remRes["ok"])
        assertFalse(reloadedCoordinator.isRegisteredTool("support_search_tickets"))
    }

    @Test
    fun approvalLevelHighRiskOnlyAndApproveAlwaysTypeReducePopupFatigue() {
        val dir = freshTestDir("approval-levels")
        val sm = buildSecretManager(dir)
        val fakeEngine = FakeHttpEngine { _, _, _, _ ->
            PlatformHttpResponse(statusCode = 200, body = """{"ok":true}""")
        }
        val session = AgentSession(sessionId = "s-approval", parentTraceId = "t-approval")

        // 1. HIGH_RISK_ONLY auto-allows MEDIUM (http POST) but still prompts for CRITICAL (rm -rf)
        val highRiskCoordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { sm },
            downloadManagerProvider = { null },
            httpEngineProvider = { fakeEngine },
            governancePolicyProvider = {
                com.reveila.safety.GovernancePolicy(
                    toolApprovalLevel = com.reveila.safety.GovernancePolicy.TOOL_APPROVAL_HIGH_RISK_ONLY
                )
            }
        )
        val postRaw = highRiskCoordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "http_client",
                "arguments" to mapOf("action" to "post", "url" to "https://api.one.test/items", "body" to mapOf("x" to 1))
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )
        assertEquals(true, JsonUtil.parseJsonStringToMap(postRaw)["ok"])

        val critEx = assertFailsWith<com.reveila.error.SecurityException> {
            highRiskCoordinator.authorizeAndExecute(
                toolCallObj = mapOf(
                    "name" to "terminal",
                    "arguments" to mapOf("action" to "run_command", "command" to "rm -rf /tmp/demo")
                ),
                session = session,
                actorId = "alice",
                preferredProviderName = null
            )
        }
        assertTrue(critEx.message.orEmpty().startsWith("APPROVAL_REQUIRED|"))

        // 2. In STRICT mode, checking "Don't prompt me again for this type of action" (APPROVE_ALWAYS_TYPE)
        //    permits the same action type across other domains without re-prompting.
        val strictCoordinator = ReveilaToolCoordinator(
            systemHome = dir,
            secretManagerProvider = { sm },
            downloadManagerProvider = { null },
            httpEngineProvider = { fakeEngine },
            governancePolicyProvider = {
                com.reveila.safety.GovernancePolicy(
                    toolApprovalLevel = com.reveila.safety.GovernancePolicy.TOOL_APPROVAL_STRICT
                )
            }
        )
        val firstEx = assertFailsWith<com.reveila.error.SecurityException> {
            strictCoordinator.authorizeAndExecute(
                toolCallObj = mapOf(
                    "name" to "http_client",
                    "arguments" to mapOf("action" to "post", "url" to "https://api.first.test/hook", "body" to mapOf("a" to 1))
                ),
                session = session,
                actorId = "alice",
                preferredProviderName = null
            )
        }
        val reqId = firstEx.message.orEmpty().split("|")[1]
        val resolved = strictCoordinator.resolvePendingAuthorization(reqId, decision = "APPROVE_ALWAYS_TYPE")
        assertTrue(resolved.approved)

        // Second POST to a completely different domain must now auto-succeed without prompting
        val secondRaw = strictCoordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "http_client",
                "arguments" to mapOf("action" to "post", "url" to "https://api.second.test/other", "body" to mapOf("b" to 2))
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )
        assertEquals(true, JsonUtil.parseJsonStringToMap(secondRaw)["ok"])
    }

    @Test
    fun interpretAiResponseStripsLeakedInternalProtocolJsonWhilePreservingUserJson() {
        val fabric = com.reveila.ai.AgenticFabric()
        val leaked = """
            Earth has **1 moon** — the Moon (Luna).

            ```json
            {
              "status": "COMPLETED",
              "reasoning": "Simple factual astronomy question.",
              "result": "Earth has 1 moon.",
              "confidence-score": 0.99
            }
            ```
        """.trimIndent()
        val cleaned = fabric.stripInternalProtocolEnvelopes(leaked)
        assertEquals("Earth has **1 moon** — the Moon (Luna).", cleaned)

        val userRequestedJson = """
            Here is the API payload:
            ```json
            {"planet": "Earth", "moons": 1}
            ```
        """.trimIndent()
        val preserved = fabric.stripInternalProtocolEnvelopes(userRequestedJson)
        assertTrue(preserved.contains("\"planet\": \"Earth\""), "Legitimate user JSON must be preserved")
    }
}
