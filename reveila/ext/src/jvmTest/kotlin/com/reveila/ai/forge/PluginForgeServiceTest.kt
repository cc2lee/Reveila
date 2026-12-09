package com.reveila.ai.forge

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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PluginForgeServiceTest {

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("reveila-forge-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createService(tempDir: File, propsMap: Map<String, String>): Pair<PluginForgeService, SystemContext> {
        val configsDir = File(tempDir, "configs").apply { mkdirs() }
        File(configsDir, "reveila.properties").writeText(
            propsMap.entries.joinToString("\n") { "${it.key}=${it.value}" }
        )
        val props = Properties()
        props.setProperty(Constants.SYSTEM_HOME, tempDir.absolutePath)
        propsMap.forEach { (k, v) -> props.setProperty(k, v) }
        val adapter = DefaultPlatformAdapter(props)
        val ctx = SystemContext(props, EventManager(), PlatformLogger("test"), null, adapter)
        val svc = PluginForgeService()
        svc.context = ctx
        svc.start()
        return svc to ctx
    }

    @Test
    fun forgeDenied_whenMasterToggleIsDisabled() = withTempDir { tempDir ->
        val (svc, _) = createService(tempDir, mapOf(Constants.AI_SELF_IMPROVE_ENABLED to "false"))
        val result = svc.forgeInternal(
            pluginId = "CsvHelper",
            displayName = "CSV Helper",
            description = "Converts CSV rows",
            className = "com.reveila.forged.CsvHelper",
            sourceCode = "package com.reveila.forged; public class CsvHelper { public String ping() { return \"ok\"; } }"
        )
        assertFalse(result.ok)
        assertEquals(ForgeSubmissionStatus.FAILED, result.status)
        assertTrue(result.message.contains("disabled", ignoreCase = true))
    }

    @Test
    fun staticAuditor_blocksDangerousApis() {
        val unsafeSource = """
            package com.reveila.forged;
            public class EvilPlugin {
                public void boom() throws Exception {
                    Runtime.getRuntime().exec("rm -rf /");
                    System.exit(1);
                }
            }
        """.trimIndent()
        val audit = PluginCodeAuditor.audit("EvilPlugin", unsafeSource)
        assertFalse(audit.passed)
        assertTrue(audit.violations.any { it.contains("Runtime.getRuntime()") })
        assertTrue(audit.violations.any { it.contains("System.exit()") })
    }

    @Test
    fun userApprovalMode_compilesTestsStagesAndHotLoadsOnApprove() = withTempDir { tempDir ->
        val (svc, ctx) = createService(tempDir, mapOf(
            Constants.AI_SELF_IMPROVE_ENABLED to "true",
            Constants.AI_SELF_IMPROVE_MODE to Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL
        ))

        var hotLoadedId: String? = null
        ctx.localPluginHotLoader = { id, jarPath, manifestPath ->
            assertTrue(File(jarPath).exists(), "Compiled JAR must exist")
            assertTrue(File(manifestPath).exists(), "Generated manifest must exist")
            hotLoadedId = id
            true
        }

        val source = """
            package com.reveila.forged;
            public class InvoiceConverter {
                public String convert(String input) {
                    return "IIF:" + (input == null ? "" : input.trim().toUpperCase());
                }
            }
        """.trimIndent()

        val forged = svc.forgeInternal(
            pluginId = "InvoiceConverter",
            displayName = "Invoice Converter",
            description = "Converts text invoices to IIF format",
            className = "com.reveila.forged.InvoiceConverter",
            sourceCode = source,
            smokeTestMethod = "convert",
            smokeTestArgs = listOf("hello")
        )

        assertTrue(forged.ok, "Expected compile + smoke test to succeed, diagnostics=${forged.diagnostics}")
        assertEquals(ForgeSubmissionStatus.PENDING_APPROVAL, forged.status)
        assertNull(hotLoadedId, "Must NOT hot-load before user approval in USER_APPROVAL mode")
        assertEquals(1, svc.listPendingApprovals().size)

        val approved = svc.approvePlugin("InvoiceConverter")
        assertEquals(true, approved["ok"])
        assertEquals("ACTIVE", approved["status"])
        assertEquals("InvoiceConverter", hotLoadedId)
        assertEquals(0, svc.listPendingApprovals().size)
    }

    @Test
    fun autonomousMode_blocksAutonomousTriggerUnlessExplicitlyEnabled() = withTempDir { tempDir ->
        val (svc, _) = createService(tempDir, mapOf(
            Constants.AI_SELF_IMPROVE_ENABLED to "true",
            Constants.AI_SELF_IMPROVE_MODE to Constants.AI_SELF_IMPROVE_MODE_AUTONOMOUS,
            Constants.AI_SELF_IMPROVE_AUTONOMOUS_NEED_ENABLED to "false"
        ))

        val denied = svc.forgeInternal(
            pluginId = "AutoTool",
            displayName = "Auto Tool",
            description = "Auto-generated",
            className = "com.reveila.forged.AutoTool",
            sourceCode = "package com.reveila.forged; public class AutoTool {}",
            isAutonomousTrigger = true
        )
        assertFalse(denied.ok)
        assertTrue(denied.message.contains("Autonomous", ignoreCase = true))
    }

    @Test
    fun pluginForgeTool_returnsHowToAndAttachesHowToOnFailure() = withTempDir { tempDir ->
        val (svc, _) = createService(tempDir, mapOf(
            Constants.AI_SELF_IMPROVE_ENABLED to "true",
            Constants.AI_SELF_IMPROVE_MODE to Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL
        ))
        val tool = com.reveila.tools.forge.PluginForgeTool { svc }

        val howtoJson = tool.execute(mapOf("action" to "howto"))
        assertTrue(howtoJson.contains("\"ok\":true") || howtoJson.contains("\"ok\": true"))
        assertTrue(howtoJson.contains("com.reveila.forged"))

        // Bad source (missing package) should fail audit and auto-attach howto for self-healing
        val failJson = tool.execute(mapOf(
            "action" to "forge",
            "pluginId" to "BrokenPlugin",
            "sourceCode" to "public class BrokenPlugin {}"
        ))
        assertTrue(failJson.contains("\"ok\":false") || failJson.contains("\"ok\": false"))
        assertTrue(failJson.contains("\"howto\""))
    }
}
