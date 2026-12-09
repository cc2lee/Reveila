package com.reveila.ai.forge

import com.reveila.ai.DeclarativeTaskInterpreter
import com.reveila.event.EventManager
import com.reveila.system.Constants
import com.reveila.system.DefaultPlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.SystemContext
import com.reveila.system.logging.PlatformLogger
import com.reveila.tools.forge.PluginForgeTool
import com.reveila.util.json.JsonUtil
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BabyPluginEndToEndTest {

    @Test
    fun forgeBabyPlugin_approveHotLoadAndInvokeFromDeclarativeTask() {
        val tempDir = Files.createTempDirectory("reveila-baby-plugin-e2e").toFile()
        try {
            val configsDir = File(tempDir, "configs").apply { mkdirs() }
            val tasksDir = File(tempDir, "tasks").apply { mkdirs() }
            File(configsDir, "reveila.properties").writeText(
                """
                ${Constants.AI_SELF_IMPROVE_ENABLED}=true
                ${Constants.AI_SELF_IMPROVE_MODE}=${Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL}
                """.trimIndent()
            )

            val props = Properties().apply {
                setProperty(Constants.SYSTEM_HOME, tempDir.absolutePath)
                setProperty(Constants.AI_SELF_IMPROVE_ENABLED, "true")
                setProperty(Constants.AI_SELF_IMPROVE_MODE, Constants.AI_SELF_IMPROVE_MODE_USER_APPROVAL)
            }
            val adapter = DefaultPlatformAdapter(props)
            val ctx = SystemContext(props, EventManager(), PlatformLogger("e2e"), null, adapter)

            // Wire live hot-loader that loads the freshly forged JAR and invokes its method
            var loadedJarFile: File? = null
            ctx.localPluginHotLoader = { _, jarPath, _ ->
                loadedJarFile = File(jarPath)
                loadedJarFile!!.exists()
            }

            val forgeService = PluginForgeService().apply {
                context = ctx
                start()
            }
            val forgeTool = PluginForgeTool { forgeService }

            // 1. AI calls plugin_forge(action="howto") first
            val howto = forgeTool.execute(mapOf("action" to "howto"))
            assertTrue(howto.contains("com.reveila.forged"))

            // 2. AI synthesizes and submits BabyPlugin via plugin_forge(action="forge")
            val babySource = """
                package com.reveila.forged;

                public class BabyPlugin {
                    public String greet() {
                        return "Hello! I'm the new baby plugin.";
                    }
                }
            """.trimIndent()

            val forgeRespRaw = forgeTool.execute(mapOf(
                "action" to "forge",
                "pluginId" to "BabyPlugin",
                "displayName" to "Baby Plugin",
                "description" to "Outputs a friendly greeting from the newly forged baby plugin.",
                "className" to "com.reveila.forged.BabyPlugin",
                "sourceCode" to babySource,
                "smokeTestMethod" to "greet",
                "smokeTestArgs" to emptyList<Any?>()
            ))
            val forgeResp = JsonUtil.parseJsonStringToMap(forgeRespRaw)
            assertEquals(true, forgeResp["ok"], "Forge failed: $forgeRespRaw")
            assertEquals("PENDING_APPROVAL", forgeResp["status"])

            // 3. User approves & hot-loads BabyPlugin
            val approveResp = forgeService.approvePlugin("BabyPlugin")
            assertEquals(true, approveResp["ok"])
            assertEquals("ACTIVE", approveResp["status"])
            val jar = requireNotNull(loadedJarFile) { "Expected hot-loaded JAR file" }
            assertTrue(jar.exists())

            // 4. Create a simple Declarative Task JSON on disk that invokes BabyPlugin
            val taskDef = linkedMapOf<String, Any?>(
                "taskId" to "baby-greeting-task",
                "title" to "Baby Plugin Greeting Task",
                "prompt" to "Run BabyPlugin and output its greeting.",
                "frequency" to "once",
                "executionMode" to "DECLARATIVE",
                "steps" to listOf(
                    mapOf("op" to "call_tool", "tool" to "BabyPlugin", "args" to mapOf("method" to "greet"), "output" to "greeting"),
                    mapOf("op" to "template", "template" to "{{greeting}}", "output" to "finalOutput")
                )
            )
            val taskFile = File(tasksDir, "baby-greeting-task.json")
            taskFile.writeText(JsonUtil.toPrettyJsonString(taskDef))
            assertTrue(taskFile.exists())

            // 5. Execute the saved Declarative Task, invoking the live compiled BabyPlugin JAR
            @Suppress("UNCHECKED_CAST")
            val loadedTask = JsonUtil.parseJsonStringToMap(taskFile.readText())
            val steps = (loadedTask["steps"] as List<*>).map { it as Map<String, Any?> }

            val taskResult = DeclarativeTaskInterpreter.execute(
                steps = steps,
                mode = DeclarativeTaskInterpreter.ExecutionMode.DECLARATIVE,
                toolInvoker = { toolName, _ ->
                    assertEquals("BabyPlugin", toolName)
                    URLClassLoader(arrayOf(jar.toURI().toURL()), this::class.java.classLoader).use { loader ->
                        val clazz = loader.loadClass("com.reveila.forged.BabyPlugin")
                        val instance = clazz.getDeclaredConstructor().newInstance()
                        clazz.getMethod("greet").invoke(instance).toString()
                    }
                }
            )

            println("[E2E OUTPUT] BabyPlugin via Declarative Task => ${taskResult.output}")
            assertTrue(taskResult.ok, "Task execution failed: ${taskResult.error}")
            assertEquals(0, taskResult.llmStepsExecuted)
            assertEquals("Hello! I'm the new baby plugin.", taskResult.output)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
