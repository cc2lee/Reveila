package com.reveila.ai.heal

import com.reveila.ai.forge.PluginForgeService
import com.reveila.event.EventManager
import com.reveila.system.Constants
import com.reveila.system.DefaultPlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.SystemContext
import com.reveila.system.logging.PlatformLogger
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SelfHealingServiceTest {

    private fun withContext(
        propsMap: Map<String, String>,
        block: (File, SystemContext, SelfHealingService, PluginForgeService) -> Unit
    ) {
        val tempDir = Files.createTempDirectory("reveila-heal-test").toFile()
        try {
            val configsDir = File(tempDir, "configs").apply { mkdirs() }
            File(configsDir, "reveila.properties").writeText(
                propsMap.entries.joinToString("\n") { "${it.key}=${it.value}" }
            )
            val props = Properties().apply {
                setProperty(Constants.SYSTEM_HOME, tempDir.absolutePath)
                propsMap.forEach { (k, v) -> setProperty(k, v) }
            }
            val adapter = DefaultPlatformAdapter(props)
            val ctx = SystemContext(props, EventManager(), PlatformLogger("heal-test"), null, adapter)
            val forge = PluginForgeService().apply { context = ctx; start() }
            val heal = SelfHealingService().apply { context = ctx; start() }
            block(tempDir, ctx, heal, forge)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun disabledByDefault_blocksErrorReporting() = withContext(mapOf(Constants.AI_SELF_HEAL_ENABLED to "false")) { _, _, heal, _ ->
        val resp = heal.reportError("DECLARATIVE_TASK", "daily-market", "Division by zero")
        assertEquals(false, resp["ok"])
        assertTrue(resp["error"].toString().contains("disabled", ignoreCase = true))
    }

    @Test
    fun forgedPluginIncident_verifiesCompileAndSmokeTestThenHotPatchesOnApprove() = withContext(
        mapOf(
            Constants.AI_SELF_HEAL_ENABLED to "true",
            Constants.AI_SELF_HEAL_MODE to Constants.AI_SELF_HEAL_MODE_USER_APPROVAL,
            Constants.AI_SELF_IMPROVE_ENABLED to "true",
            Constants.AI_SELF_IMPROVE_MODE to Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL
        )
    ) { _, ctx, heal, forge ->
        var hotPatchedPluginId: String? = null
        ctx.localPluginHotLoader = { id, jarPath, _ ->
            assertTrue(File(jarPath).exists())
            hotPatchedPluginId = id
            true
        }

        // 1. Report runtime NullPointerException from a forged plugin
        val reported = heal.reportError(
            targetType = "FORGED_PLUGIN",
            targetId = "SafeDivider",
            errorMessage = "ArithmeticException: / by zero"
        )
        assertEquals(true, reported["ok"])
        @Suppress("UNCHECKED_CAST")
        val incidentId = (reported["incident"] as Map<String, Any?>)["incidentId"].toString()

        // 2. AI proposes fixed Java source -> audited, compiled, and smoke-tested
        val fixedSource = """
            package com.reveila.forged;
            public class SafeDivider {
                public double divide(double a, double b) {
                    return b == 0.0 ? 0.0 : a / b;
                }
            }
        """.trimIndent()

        val proposed = heal.proposePluginPatch(
            incidentId = incidentId,
            rootCauseDiagnosis = "Missing zero-denominator guard in divide()",
            patchSummary = "Return 0.0 safely when denominator is 0.0",
            className = "com.reveila.forged.SafeDivider",
            patchedSourceCode = fixedSource,
            smokeTestMethod = "divide",
            smokeTestArgs = listOf(10.0, 0.0),
            forgeServiceOverride = forge
        )
        assertEquals(true, proposed["ok"], "Proposed patch failed: $proposed")
        assertEquals(1, heal.listPendingHeals().size)
        assertEquals(null, hotPatchedPluginId, "Must wait for user approval in USER_APPROVAL mode")

        // 3. User clicks Approve & Hot-Patch in Aegin
        val approved = heal.approveHeal(incidentId, forgeServiceOverride = forge)
        assertEquals(true, approved["ok"])
        assertEquals("SafeDivider", hotPatchedPluginId)
        assertEquals(0, heal.listPendingHeals().size)
        assertEquals(1, heal.getStatus()["healedCount"])
    }

    @Test
    fun declarativeTaskIncident_dryRunsPatchedStepsThenHealsOnApprove() = withContext(
        mapOf(
            Constants.AI_SELF_HEAL_ENABLED to "true",
            Constants.AI_SELF_HEAL_MODE to Constants.AI_SELF_HEAL_MODE_USER_APPROVAL
        )
    ) { _, _, heal, _ ->
        val reported = heal.reportError(
            targetType = "DECLARATIVE_TASK",
            targetId = "market-alert",
            errorMessage = "Step #2 (json_extract) returned empty price"
        )
        @Suppress("UNCHECKED_CAST")
        val incidentId = (reported["incident"] as Map<String, Any?>)["incidentId"].toString()

        val patchedSteps = listOf(
            mapOf("op" to "json_extract", "input" to "{{raw}}", "path" to "data.lastPrice", "output" to "price"),
            mapOf("op" to "template", "template" to "Price is {{price}}", "output" to "msg")
        )

        val proposed = heal.proposeTaskStepPatch(
            incidentId = incidentId,
            rootCauseDiagnosis = "Upstream API renamed field from quote.price to data.lastPrice",
            patchSummary = "Updated json_extract path to data.lastPrice",
            executionMode = "DECLARATIVE",
            patchedSteps = patchedSteps,
            dryRunInitialVars = mapOf("raw" to """{"data":{"lastPrice":142.5}}""")
        )
        assertEquals(true, proposed["ok"])
        assertEquals(1, heal.listPendingHeals().size)

        val approved = heal.approveHeal(incidentId)
        assertEquals(true, approved["ok"])
        assertEquals(0, heal.listPendingHeals().size)
        assertEquals(1, heal.getStatus()["healedCount"])
    }
}
