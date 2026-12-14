package com.reveila.tools.discovery

import com.reveila.ai.DynamicToolProvider
import com.reveila.ai.LlmTool
import com.reveila.ai.ReveilaTool
import com.reveila.safety.MetadataRegistry
import com.reveila.util.json.JsonUtil

/**
 * Meta-tool (`get_tools_for`) enabling two-tier lazy tool discovery for scalable plugin/tool pools.
 *
 * Instead of dumping hundreds or thousands of tool schemas into the initial LLM prompt,
 * AgenticFabric exposes only a small pinned core toolset plus `get_tools_for`. When the AI
 * needs a specialized capability (community plugin, built-in specialized tool, or AI-forged plugin),
 * it calls `get_tools_for(task="...")`, which performs hybrid semantic + keyword retrieval,
 * hydrates the matched tool schemas into the active session, and—if no tool matches and
 * `ai.self.improve.enabled=true`—guides the AI to `plugin_forge(action="howto")`.
 */
class ToolDiscoveryTool(
    private val metadataRegistryProvider: () -> MetadataRegistry?,
    private val dynamicToolProvider: () -> DynamicToolProvider? = { null },
    private val allLocalToolsProvider: () -> List<LlmTool> = { emptyList() },
    private val selfImproveEnabledProvider: () -> Boolean = { false },
    private val defaultLimitProvider: () -> Int = { 5 },
    private val onToolsHydrated: (List<String>) -> Unit = {}
) : ReveilaTool {

    companion object {
        const val TOOL_NAME = "get_tools_for"
    }

    override fun getName(): String = TOOL_NAME

    override fun getDescription(): String =
        "Discover and load additional specialized tools or plugins for a specific task. " +
            "Call get_tools_for(task='<task description>', category='<optional>', limit=5) whenever " +
            "the currently loaded core tools are insufficient. Matched tools are automatically hydrated " +
            "into your active session so you can invoke them immediately on the next turn."

    override fun execute(args: Map<String, Any?>): String {
        val task = (
            args["task"] ?: args["taskName"] ?: args["task.name"] ?: args["query"]
                ?: args["description"] ?: args["prompt"] ?: args["capability"]
                ?: args["keyword"] ?: args["category"] ?: args["action"]
            )?.toString()?.trim().orEmpty()
        if (task.isEmpty()) {
            return JsonUtil.toJsonString(mapOf(
                "ok" to false,
                "error" to "Parameter 'task' is required (e.g. get_tools_for(task='convert csv invoice'))."
            ))
        }

        val category = args["category"]?.toString()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val limit = (args["limit"] as? Number)?.toInt()?.coerceIn(1, 15)
            ?: defaultLimitProvider().coerceIn(1, 15)

        val candidatesByName = LinkedHashMap<String, CandidateTool>()

        // 1. Semantic Tool RAG retrieval (if DynamicToolProvider is configured)
        try {
            val ragTools = dynamicToolProvider()?.provideTools(task).orEmpty()
            ragTools.forEachIndexed { idx, llmTool ->
                val name = llmTool.name?.trim().orEmpty()
                if (name.isNotEmpty() && name != TOOL_NAME) {
                    val semanticScore = 100.0 - (idx * 5.0)
                    candidatesByName[name] = CandidateTool(
                        name = name,
                        description = llmTool.description.orEmpty(),
                        inputSchema = llmTool.parameterSchema,
                        score = semanticScore
                    )
                }
            }
        } catch (_: Exception) {
        }

        // 2. Keyword/token matching across MetadataRegistry (all plugins, community & AI-forged)
        val queryTokens = tokenize(task + if (category != null) " $category" else "")
        val mcpData = metadataRegistryProvider()?.exportToMCP()
        @Suppress("UNCHECKED_CAST")
        val mcpTools = mcpData?.get("tools") as? List<Map<String, Any?>>
        if (mcpTools != null) {
            for (toolMap in mcpTools) {
                val name = toolMap["name"]?.toString()?.trim().orEmpty()
                if (name.isEmpty() || name == TOOL_NAME) continue
                val desc = toolMap["description"]?.toString().orEmpty()
                val score = scoreKeywordMatch(name, desc, queryTokens, category)
                if (score > 0.0) {
                    @Suppress("UNCHECKED_CAST")
                    val schema = toolMap["inputSchema"] as? Map<String, Any?>
                    val existing = candidatesByName[name]
                    if (existing == null || score > existing.score) {
                        candidatesByName[name] = CandidateTool(name, desc, schema, (existing?.score ?: 0.0) + score)
                    }
                }
            }
        }

        // 3. Keyword/token matching across local coordinator tools not yet in MetadataRegistry
        for (localTool in allLocalToolsProvider()) {
            val name = localTool.name?.trim().orEmpty()
            if (name.isEmpty() || name == TOOL_NAME) continue
            val desc = localTool.description.orEmpty()
            val score = scoreKeywordMatch(name, desc, queryTokens, category)
            if (score > 0.0) {
                val existing = candidatesByName[name]
                if (existing == null) {
                    candidatesByName[name] = CandidateTool(name, desc, localTool.parameterSchema, score)
                } else {
                    candidatesByName[name] = existing.copy(score = existing.score + score)
                }
            }
        }

        val ranked = candidatesByName.values
            .sortedByDescending { it.score }
            .take(limit)

        if (ranked.isNotEmpty()) {
            onToolsHydrated(ranked.map { it.name })
        }

        val toolSummaries = ranked.map { c ->
            linkedMapOf<String, Any?>(
                "name" to c.name,
                "description" to c.description,
                "inputSchema" to c.inputSchema,
                "relevanceScore" to c.score
            )
        }

        val nextStep = when {
            ranked.isNotEmpty() ->
                "Hydrated ${ranked.size} tool(s) into your active session: ${ranked.joinToString(", ") { it.name }}. You can invoke them directly on your next turn."
            selfImproveEnabledProvider() ->
                "No existing tool matched '$task'. You may research the API/how-to with virtual_browser, then either register a zero-compile REST/MCP tool via tool_connector(action='register_http_tool' or 'connect_mcp_server'), or call plugin_forge(action='howto') then plugin_forge(action='forge') to create a new Java plugin."
            else ->
                "No additional tool matched '$task'. You may research the API/how-to with virtual_browser and recommend or register a zero-compile REST/MCP tool via tool_connector, or proceed with generic tools (http_client, data_analyzer, terminal)."
        }

        return JsonUtil.toJsonString(linkedMapOf(
            "ok" to true,
            "task" to task,
            "count" to toolSummaries.size,
            "hydratedTools" to ranked.map { it.name },
            "tools" to toolSummaries,
            "nextStep" to nextStep
        ))
    }

    private data class CandidateTool(
        val name: String,
        val description: String,
        val inputSchema: Map<String, Any?>?,
        val score: Double
    )

    private fun tokenize(text: String): Set<String> {
        return text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .toSet()
    }

    private fun scoreKeywordMatch(
        toolName: String,
        description: String,
        queryTokens: Set<String>,
        category: String?
    ): Double {
        if (queryTokens.isEmpty()) return 0.0
        val nameLower = toolName.lowercase()
        val descLower = description.lowercase()
        var score = 0.0
        for (token in queryTokens) {
            if (nameLower.contains(token)) score += 10.0
            if (descLower.contains(token)) score += 4.0
        }
        if (category != null && (nameLower.contains(category) || descLower.contains(category))) {
            score += 6.0
        }
        return score
    }

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "into", "your", "tool", "tools", "task", "need", "want"
    )
}
