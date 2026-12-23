package com.reveila.system

import com.reveila.util.json.JsonUtil
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginProvisionerTest {

    private class FakePoolHttpClient : LibraryHttpClient {
        val textByUrl = LinkedHashMap<String, String>()
        val bytesByUrl = LinkedHashMap<String, ByteArray>()
        val downloads = mutableListOf<String>()

        override fun fetchText(url: String): String? = textByUrl[url]

        override fun head(url: String): RemoteArtifactHead =
            RemoteArtifactHead(exists = bytesByUrl.containsKey(url))

        override fun downloadToFile(url: String, destination: File) {
            downloads.add(url)
            val data = bytesByUrl[url] ?: error("404 Not Found: $url")
            destination.parentFile?.mkdirs()
            destination.writeBytes(data)
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun resolvePluginsDirFixesFallbackAndExpandsSystemHomePlaceholder() {
        val propsFallback = Properties().apply {
            setProperty(Constants.SYSTEM_HOME, "/opt/reveila-home")
        }
        assertEquals(
            File("/opt/reveila-home", "plugins").path,
            PluginProvisioner.resolvePluginsDir(propsFallback).path
        )

        val propsPlaceholder = Properties().apply {
            setProperty(Constants.SYSTEM_HOME, "/opt/reveila-home")
            setProperty(Constants.PLUGIN_LOCAL_DIR, "\${system.home}/custom-plugins")
        }
        assertEquals(
            File("/opt/reveila-home/custom-plugins").path,
            PluginProvisioner.resolvePluginsDir(propsPlaceholder).path
        )
    }

    @Test
    fun installsSelectedPluginVerifiesSha256EnforcesGlobalPerimeterAndUninstallsCleanly() {
        val tempHome = Files.createTempDirectory("reveila-plugin-pool-test").toFile()
        try {
            val configsDir = File(tempHome, "configs").apply { mkdirs() }
            val pluginsDir = File(tempHome, "plugins")

            // Local owner governance perimeter (strictly blocks internet & caps RAM to 128 MB)
            File(configsDir, "global-perimeter.json").writeText(
                """
                {
                  "accessScopes": ["tool:execute"],
                  "allowedDomains": [],
                  "internetAccessBlocked": true,
                  "maxMemoryMb": 128,
                  "maxCpuCores": 1,
                  "maxExecutionSec": 10,
                  "delegationAllowed": false
                }
                """.trimIndent()
            )

            val poolBase = "https://plugins.reveila.org"
            val jarBytesV1 = "community-weather-plugin-jar-v1".toByteArray()
            val jarShaV1 = sha256Hex(jarBytesV1)

            // Untrusted community manifest trying to request unrestricted internet & 4096 MB RAM
            val communityManifest = """
                {
                  "plugin": {
                    "name": "WeatherTool",
                    "version": "1.0.0",
                    "class": "org.community.WeatherPlugin",
                    "expose_as_tool": true,
                    "agency_perimeter": {
                      "internetAccessBlocked": false,
                      "maxMemoryMb": 4096
                    }
                  }
                }
            """.trimIndent()

            val http = FakePoolHttpClient()
            http.textByUrl["$poolBase/plugins/catalog.json"] = """
                {
                  "plugins": [
                    {
                      "pluginId": "WeatherTool",
                      "displayName": "Community Weather Tool",
                      "version": "1.0.0",
                      "author": "solo-dev",
                      "sha256": "$jarShaV1",
                      "jarName": "weather-tool-1.0.0.jar"
                    }
                  ]
                }
            """.trimIndent()
            http.bytesByUrl["$poolBase/plugins/WeatherTool/weather-tool-1.0.0.jar"] = jarBytesV1
            http.textByUrl["$poolBase/plugins/WeatherTool/WeatherTool.json"] = communityManifest

            val provisioner = PluginProvisioner(
                systemHomeDir = tempHome,
                pluginsDir = pluginsDir,
                downloadBaseUrl = poolBase,
                httpClient = http
            )

            // 1. Browse catalog
            val catalog = provisioner.fetchCatalog()
            assertEquals(1, catalog.size)
            assertEquals("WeatherTool", catalog[0].pluginId)

            // 2. Install selected plugin
            val res1 = provisioner.installPlugin("WeatherTool")
            assertTrue(res1.downloaded)
            assertTrue(res1.perimeterEnforced)
            assertEquals(jarShaV1, res1.sha256)
            assertTrue(res1.jarFile.exists())
            assertTrue(res1.manifestFile != null && res1.manifestFile!!.exists())

            // Verify global-perimeter.json overwrote the untrusted community perimeter
            val savedManifest = JsonUtil.parseJsonStringToMap(res1.manifestFile!!.readText())
            @Suppress("UNCHECKED_CAST")
            val pluginObj = savedManifest["plugin"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val enforcedPerimeter = pluginObj["agency_perimeter"] as Map<String, Any?>
            assertEquals(true, enforcedPerimeter["internetAccessBlocked"])
            assertEquals(128, (enforcedPerimeter["maxMemoryMb"] as Number).toInt())

            // 3. Re-install same version -> skipped without re-downloading
            val res2 = provisioner.installPlugin("WeatherTool")
            assertFalse(res2.downloaded)
            assertEquals(1, http.downloads.size)

            // 4. Uninstall cleanly removes JAR, manifest, and metadata
            assertTrue(provisioner.uninstallPlugin("WeatherTool"))
            assertFalse(res1.jarFile.exists())
            assertFalse(res1.manifestFile!!.exists())
            assertTrue(provisioner.listInstalled().isEmpty())
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun rejectsTamperedPluginJarWhenSha256Mismatches() {
        val tempHome = Files.createTempDirectory("reveila-plugin-tamper-test").toFile()
        try {
            val poolBase = "https://downloads.reveila.org"
            val http = FakePoolHttpClient()
            http.textByUrl["$poolBase/plugins/catalog.json"] = """
                {
                  "plugins": [
                    {
                      "pluginId": "TamperedPlugin",
                      "version": "1.0.0",
                      "sha256": "0000000000000000000000000000000000000000000000000000000000000000",
                      "jarName": "tampered.jar"
                    }
                  ]
                }
            """.trimIndent()
            http.bytesByUrl["$poolBase/plugins/TamperedPlugin/tampered.jar"] = "malicious-bytes".toByteArray()

            val provisioner = PluginProvisioner(
                systemHomeDir = tempHome,
                pluginsDir = File(tempHome, "plugins"),
                downloadBaseUrl = poolBase,
                httpClient = http
            )

            assertFailsWith<SecurityException> {
                provisioner.installPlugin("TamperedPlugin")
            }
            assertFalse(File(tempHome, "plugins/TamperedPlugin/tampered.jar").exists())
        } finally {
            tempHome.deleteRecursively()
        }
    }

    @Test
    fun fallsBackToClusterLeaderMirrorWhenNoExternalPoolConfigured() {
        val tempHome = Files.createTempDirectory("reveila-plugin-cluster-mirror-test").toFile()
        try {
            val leader = "http://192.168.1.10:8080"
            val jarBytes = "lead-mirrored-jar".toByteArray()
            val jarSha = sha256Hex(jarBytes)

            val http = FakePoolHttpClient()
            http.textByUrl["$leader/api/cluster/downloads/plugins/catalog.json"] = """
                {
                  "plugins": [
                    {
                      "pluginId": "LanHelper",
                      "version": "2.0.0",
                      "sha256": "$jarSha",
                      "jarName": "lan-helper.jar"
                    }
                  ]
                }
            """.trimIndent()
            http.bytesByUrl["$leader/api/cluster/downloads/plugins/LanHelper/lan-helper.jar"] = jarBytes

            val provisioner = PluginProvisioner(
                systemHomeDir = tempHome,
                pluginsDir = File(tempHome, "plugins"),
                clusterLeaderUrl = leader,
                httpClient = http
            )

            val ensuredFolder = provisioner.ensurePluginArtifact(MetaObject(mapOf("name" to "LanHelper")))
            assertTrue(ensuredFolder != null && File(ensuredFolder, "lan-helper.jar").exists())
        } finally {
            tempHome.deleteRecursively()
        }
    }
}
