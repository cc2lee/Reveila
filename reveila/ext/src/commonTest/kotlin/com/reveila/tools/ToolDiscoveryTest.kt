package com.reveila.tools

import com.reveila.ai.LlmTool
import com.reveila.tools.discovery.ToolDiscoveryTool
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToolDiscoveryTest {

    private fun sampleTool(name: String, desc: String): LlmTool = LlmTool().apply {
        this.name = name
        this.description = desc
        this.parameterSchema = mapOf("type" to "object", "properties" to emptyMap<String, Any>())
    }

    @Test
    fun getToolsFor_retrievesMatchingToolsAndTriggersHydration() {
        val hydrated = mutableListOf<String>()
        val pool = listOf(
            sampleTool("quickbooks_invoice", "Convert CSV invoices into QuickBooks IIF ledger format"),
            sampleTool("jira_burndown", "Generate Jira sprint burndown charts and velocity metrics"),
            sampleTool("slack_digest", "Summarize daily Slack channel messages")
        )

        val discoveryTool = ToolDiscoveryTool(
            metadataRegistryProvider = { null },
            allLocalToolsProvider = { pool },
            selfImproveEnabledProvider = { false },
            onToolsHydrated = { hydrated.addAll(it) }
        )

        val resultJson = discoveryTool.execute(mapOf("task" to "convert csv invoice to quickbooks"))
        assertTrue(resultJson.contains("quickbooks_invoice"))
        assertEquals(listOf("quickbooks_invoice"), hydrated)
        assertTrue(resultJson.contains("Hydrated 1 tool(s)"))
    }

    @Test
    fun getToolsFor_whenNoMatchAndSelfImproveEnabled_suggestsPluginForge() {
        val discoveryTool = ToolDiscoveryTool(
            metadataRegistryProvider = { null },
            allLocalToolsProvider = { listOf(sampleTool("weather_lookup", "Get weather forecasts")) },
            selfImproveEnabledProvider = { true }
        )

        val resultJson = discoveryTool.execute(mapOf("task" to "parse hl7 fhir medical records"))
        assertTrue(resultJson.contains("\"count\":0") || resultJson.contains("\"count\": 0"))
        assertTrue(resultJson.contains("plugin_forge(action='howto')"))
    }
}
