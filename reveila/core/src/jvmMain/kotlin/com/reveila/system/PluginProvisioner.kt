package com.reveila.system

import com.reveila.system.logging.PlatformLogger
import com.reveila.util.json.JsonUtil
import java.io.File
import java.security.MessageDigest

/**
 * Metadata for a community or enterprise plugin published in a Reveila Plugin Pool catalog.
 */
data class PluginCatalogEntry(
    val pluginId: String,
    val displayName: String = pluginId,
    val version: String = "1.0.0",
    val author: String = "",
    val description: String = "",
    val sha256: String? = null,
    val jarName: String = "$pluginId.jar",
    val jarUrl: String? = null,
    val manifestUrl: String? = null,
    val publishedAt: String? = null,
    val minReveilaVersion: String? = null,
    val targetClusterRoles: List<String> = emptyList(),
    val exposeAsTool: Boolean = false,
    val tags: List<String> = emptyList()
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "pluginId" to pluginId,
        "displayName" to displayName,
        "version" to version,
        "author" to author,
        "description" to description,
        "sha256" to sha256,
        "jarName" to jarName,
        "jarUrl" to jarUrl,
        "manifestUrl" to manifestUrl,
        "publishedAt" to publishedAt,
        "minReveilaVersion" to minReveilaVersion,
        "targetClusterRoles" to targetClusterRoles,
        "exposeAsTool" to exposeAsTool,
        "tags" to tags
    )

    companion object {
        fun fromMap(map: Map<String, Any?>): PluginCatalogEntry? {
            val id = (map["pluginId"] ?: map["plugin_id"] ?: map["id"] ?: map["name"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val display = (map["displayName"] ?: map["display_name"] ?: id).toString().trim().ifEmpty { id }
            val version = map["version"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.0"
            val author = map["author"]?.toString()?.trim().orEmpty()
            val description = map["description"]?.toString()?.trim().orEmpty()
            val sha = (map["sha256"] ?: map["checksum"])?.toString()?.trim()
                ?.removePrefix("SHA256:")?.removePrefix("sha256:")
                ?.takeIf { it.isNotEmpty() }
            val jarName = (map["jarName"] ?: map["jar_name"] ?: map["artifact"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "$id.jar"
            val jarUrl = (map["jarUrl"] ?: map["jar_url"] ?: map["downloadUrl"] ?: map["url"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val manifestUrl = (map["manifestUrl"] ?: map["manifest_url"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val publishedAt = (map["publishedAt"] ?: map["published_at"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val minVer = (map["minReveilaVersion"] ?: map["min_reveila_version"])
                ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val roles = (map["targetClusterRoles"] ?: map["target_cluster_roles"])?.let { raw ->
                when (raw) {
                    is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                    is String -> raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    else -> emptyList()
                }
            }.orEmpty()
            val expose = when (val raw = map["exposeAsTool"] ?: map["expose_as_tool"]) {
                is Boolean -> raw
                is String -> raw.equals("true", ignoreCase = true)
                else -> false
            }
            val tags = (map["tags"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .orEmpty()

            return PluginCatalogEntry(
                pluginId = id,
                displayName = display,
                version = version,
                author = author,
                description = description,
                sha256 = sha,
                jarName = jarName,
                jarUrl = jarUrl,
                manifestUrl = manifestUrl,
                publishedAt = publishedAt,
                minReveilaVersion = minVer,
                targetClusterRoles = roles,
                exposeAsTool = expose,
                tags = tags
            )
        }
    }
}

/**
 * Local record of an installed plugin persisted in `${plugin.local.dir}/.installed-plugins.json`.
 */
data class InstalledPluginRecord(
    val pluginId: String,
    val version: String,
    val sha256: String,
    val jarName: String,
    val sourceUrl: String? = null,
    val installedAtMs: Long = System.currentTimeMillis()
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "pluginId" to pluginId,
        "version" to version,
        "sha256" to sha256,
        "jarName" to jarName,
        "sourceUrl" to sourceUrl,
        "installedAtMs" to installedAtMs
    )
}

/**
 * Result returned when installing or reconciling a plugin from a pool.
 */
data class PluginInstallResult(
    val pluginId: String,
    val version: String,
    val jarFile: File,
    val manifestFile: File?,
    val sha256: String,
    val downloaded: Boolean,
    val perimeterEnforced: Boolean,
    val message: String
)

/**
 * Sovereign Plugin Provisioner.
 *
 * Resolves plugin catalogs and artifacts in the unified 3-tier order:
 * 1. Dedicated host:   `${download.base.url}/plugins/...` (takes precedence when configured)
 * 2. Cluster Lead:     `${cluster.leader.url}/api/cluster/downloads/plugins/...`
 * 3. Single-device local folder: `${system.home}/downloads/plugins/...`
 *
 * Only installs plugins explicitly chosen by the instance owner or assigned by the Cluster Lead,
 * verifies SHA-256, and overwrites `agency_perimeter` with `${system.home}/configs/global-perimeter.json`.
 */
class PluginProvisioner(
    private val systemHomeDir: File,
    private val pluginsDir: File,
    private val downloadBaseUrl: String? = null,
    private val clusterLeaderUrl: String? = null,
    private val httpClient: LibraryHttpClient = JvmLibraryHttpClient(),
    private val logger: PlatformLogger? = null
) {
    private val metadataFile = File(pluginsDir, ".installed-plugins.json")
    private var cachedCatalog: Map<String, PluginCatalogEntry>? = null

    /**
     * Fetches the available plugin catalog in unified 3-tier order:
     * 1. `${download.base.url}/plugins/catalog.json`
     * 2. `${cluster.leader.url}/api/cluster/downloads/plugins/catalog.json`
     * 3. `${system.home}/downloads/plugins/catalog.json`
     */
    fun fetchCatalog(forceRefresh: Boolean = false): List<PluginCatalogEntry> {
        if (!forceRefresh && cachedCatalog != null) {
            return cachedCatalog!!.values.toList()
        }

        val candidateUrls = buildCatalogCandidateUrls()
        for (url in candidateUrls) {
            val raw = httpClient.fetchText(url)
            if (!raw.isNullOrBlank()) {
                val entries = parseCatalogJson(raw, url)
                if (entries.isNotEmpty()) {
                    val map = LinkedHashMap<String, PluginCatalogEntry>()
                    entries.forEach { map[it.pluginId] = it }
                    cachedCatalog = map
                    logger?.info("Loaded ${entries.size} plugin(s) from pool catalog: $url")
                    return entries
                }
            }
        }

        // Single-device local folder fallback: ${system.home}/downloads/plugins/catalog.json
        val localCatalog = File(systemHomeDir, "downloads/plugins/catalog.json")
        if (localCatalog.exists() && localCatalog.isFile) {
            val raw = runCatching { localCatalog.readText(Charsets.UTF_8) }.getOrNull()
            if (!raw.isNullOrBlank()) {
                val entries = parseCatalogJson(raw, localCatalog.toURI().toString())
                if (entries.isNotEmpty()) {
                    val map = LinkedHashMap<String, PluginCatalogEntry>()
                    entries.forEach { map[it.pluginId] = it }
                    cachedCatalog = map
                    logger?.info("Loaded ${entries.size} plugin(s) from local catalog: ${localCatalog.absolutePath}")
                    return entries
                }
            }
        }

        cachedCatalog = emptyMap()
        return emptyList()
    }

    /**
     * Installs or updates a single plugin selected by the instance owner or assigned by the Cluster Lead.
     */
    fun installPlugin(pluginId: String, force: Boolean = false): PluginInstallResult {
        val safeId = sanitizeId(pluginId)
        val catalog = fetchCatalog()
        val entry = catalog.firstOrNull { it.pluginId.equals(safeId, ignoreCase = true) }
            ?: throw IllegalArgumentException("Plugin '$safeId' not found in any configured plugin pool catalog.")

        return installFromEntry(entry, force)
    }

    /**
     * Installs or updates a plugin directly from a resolved [PluginCatalogEntry].
     */
    fun installFromEntry(entry: PluginCatalogEntry, force: Boolean = false): PluginInstallResult {
        val safeId = sanitizeId(entry.pluginId)
        val safeJarName = sanitizeFilename(entry.jarName)
        val pluginFolder = File(pluginsDir, safeId).apply { mkdirs() }
        val targetJar = File(pluginFolder, safeJarName)
        val configsPluginsDir = File(systemHomeDir, "${Constants.CONFIGS_DIR_NAME}/${Constants.PLUGIN_DIR_NAME}").apply { mkdirs() }
        val targetManifest = File(configsPluginsDir, "$safeId.json")

        val installed = loadInstalledRecords().toMutableMap()
        val existing = installed[safeId.lowercase()]

        val alreadyUpToDate = !force &&
            targetJar.exists() && targetJar.length() > 0L &&
            existing != null &&
            existing.version == entry.version &&
            (entry.sha256.isNullOrBlank() || existing.sha256.equals(entry.sha256, ignoreCase = true))

        var downloaded = false
        val finalSha: String

        if (alreadyUpToDate) {
            finalSha = existing!!.sha256
            logger?.info("Plugin '$safeId' v${entry.version} is already installed and verified.")
        } else {
            val jarUrl = resolveArtifactUrl(entry.jarUrl, "$safeId/$safeJarName")
            val localStagedJar = File(systemHomeDir, "downloads/plugins/$safeId/$safeJarName")
            if (jarUrl == null && localStagedJar.exists() && localStagedJar.isFile) {
                val computedSha = computeSha256(localStagedJar)
                if (!entry.sha256.isNullOrBlank() && !computedSha.equals(entry.sha256.trim(), ignoreCase = true)) {
                    throw SecurityException(
                        "SHA-256 verification failed for local plugin '$safeId': expected ${entry.sha256}, got $computedSha"
                    )
                }
                localStagedJar.copyTo(targetJar, overwrite = true)
                finalSha = computedSha
                downloaded = true
            } else {
                val resolvedJarUrl = jarUrl
                    ?: throw IllegalStateException(
                        "Cannot resolve download URL for plugin '$safeId'. Configure '${Constants.DOWNLOAD_BASE_URL}', pair with a Cluster Lead, or stage in downloads/plugins/$safeId/$safeJarName."
                    )

                logger?.info("Downloading plugin '$safeId' v${entry.version} from $resolvedJarUrl")
                val partFile = File(pluginFolder, "$safeJarName.part")
                try {
                    httpClient.downloadToFile(resolvedJarUrl, partFile)
                    val computedSha = computeSha256(partFile)
                    if (!entry.sha256.isNullOrBlank() && !computedSha.equals(entry.sha256.trim(), ignoreCase = true)) {
                        partFile.delete()
                        throw SecurityException(
                            "SHA-256 verification failed for plugin '$safeId': expected ${entry.sha256}, got $computedSha"
                        )
                    }
                    if (targetJar.exists()) {
                        targetJar.delete()
                    }
                    if (!partFile.renameTo(targetJar)) {
                        partFile.copyTo(targetJar, overwrite = true)
                        partFile.delete()
                    }
                    finalSha = computedSha
                    downloaded = true
                } catch (e: Exception) {
                    partFile.delete()
                    throw e
                }
            }

            installed[safeId.lowercase()] = InstalledPluginRecord(
                pluginId = safeId,
                version = entry.version,
                sha256 = finalSha,
                jarName = safeJarName,
                sourceUrl = jarUrl,
                installedAtMs = System.currentTimeMillis()
            )
            saveInstalledRecords(installed)
        }

        // Download plugin manifest if missing or when updating
        var manifestWritten = targetManifest.exists()
        if (!targetManifest.exists() || downloaded || force) {
            val manifestUrl = resolveArtifactUrl(entry.manifestUrl, "$safeId/$safeId.json")
            val manifestText = manifestUrl?.let { httpClient.fetchText(it) }
            if (!manifestText.isNullOrBlank()) {
                targetManifest.writeText(manifestText, Charsets.UTF_8)
                manifestWritten = true
            }
        }

        // Enforce local governance security perimeter (global-perimeter.json always wins)
        val perimeterEnforced = if (manifestWritten && targetManifest.exists()) {
            enforceLocalPerimeter(targetManifest)
        } else {
            false
        }

        return PluginInstallResult(
            pluginId = safeId,
            version = entry.version,
            jarFile = targetJar,
            manifestFile = targetManifest.takeIf { it.exists() },
            sha256 = finalSha,
            downloaded = downloaded,
            perimeterEnforced = perimeterEnforced,
            message = if (downloaded) {
                "Installed plugin '$safeId' v${entry.version} (SHA-256 verified, perimeterEnforced=$perimeterEnforced)."
            } else {
                "Plugin '$safeId' v${entry.version} is already up-to-date."
            }
        )
    }

    /**
     * Ensures that a plugin declared in `configs/plugins/<pluginId>.json` has its JAR present locally
     * inside `${plugin.local.dir}/${pluginId}/`. If missing locally and found in a configured
     * plugin pool, downloads and verifies it automatically before the plugin ClassLoader is built.
     */
    fun ensurePluginArtifact(metaObject: MetaObject): File? {
        val pluginName = metaObject.getName()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val safeId = sanitizeId(pluginName)
        val pluginFolder = File(pluginsDir, safeId)
        val hasLocalJars = pluginFolder.exists() && pluginFolder.isDirectory &&
            pluginFolder.listFiles { f -> f.isFile && f.name.endsWith(".jar", ignoreCase = true) }?.isNotEmpty() == true

        if (hasLocalJars) {
            return pluginFolder
        }

        // Attempt to provision from configured pool catalog
        val entry = fetchCatalog().firstOrNull { it.pluginId.equals(safeId, ignoreCase = true) }
        if (entry != null) {
            installFromEntry(entry, force = false)
            return pluginFolder
        }

        return null
    }

    /**
     * Uninstalls a plugin locally (removes JAR directory, active config manifest, and installed record).
     */
    fun uninstallPlugin(pluginId: String): Boolean {
        val safeId = sanitizeId(pluginId)
        var removedAny = false

        val pluginFolder = File(pluginsDir, safeId)
        if (pluginFolder.exists()) {
            removedAny = pluginFolder.deleteRecursively() || removedAny
        }

        val manifestFile = File(systemHomeDir, "${Constants.CONFIGS_DIR_NAME}/${Constants.PLUGIN_DIR_NAME}/$safeId.json")
        if (manifestFile.exists()) {
            removedAny = manifestFile.delete() || removedAny
        }

        val installed = loadInstalledRecords().toMutableMap()
        if (installed.remove(safeId.lowercase()) != null) {
            saveInstalledRecords(installed)
            removedAny = true
        }

        return removedAny
    }

    fun listInstalled(): List<InstalledPluginRecord> = loadInstalledRecords().values.toList()

    /**
     * Overwrites the plugin manifest's `agency_perimeter` with `${system.home}/configs/global-perimeter.json`
     * if present, preventing untrusted community manifests from escalating permissions.
     */
    fun enforceLocalPerimeter(manifestFile: File): Boolean {
        val globalPerimeterFile = File(systemHomeDir, "${Constants.CONFIGS_DIR_NAME}/global-perimeter.json")
        if (!globalPerimeterFile.exists() || !globalPerimeterFile.isFile) {
            return false
        }
        return try {
            val perimeterMap = JsonUtil.parseJsonStringToMap(globalPerimeterFile.readText(Charsets.UTF_8))
            if (perimeterMap.isNotEmpty()) {
                PerimeterEnforcementMerger.updatePluginJson(manifestFile.absolutePath, perimeterMap)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            logger?.warning("Failed to enforce global-perimeter.json on ${manifestFile.name}: ${e.message}")
            false
        }
    }

    private fun buildCatalogCandidateUrls(): List<String> {
        val urls = LinkedHashSet<String>()
        // 1. Dedicated host (download.base.url) takes precedence
        downloadBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { base ->
            urls.add("${base.trimEnd('/')}/plugins/catalog.json")
        }
        // 2. Cluster Lead Node unified downloads endpoint
        clusterLeaderUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { leader ->
            val cleanLeader = leader.trimEnd('/')
            urls.add("$cleanLeader/api/cluster/downloads/plugins/catalog.json")
        }
        return urls.toList()
    }

    private fun resolveArtifactUrl(explicitUrl: String?, relativePath: String): String? {
        if (!explicitUrl.isNullOrBlank()) {
            if (explicitUrl.startsWith("http://", ignoreCase = true) ||
                explicitUrl.startsWith("https://", ignoreCase = true)
            ) {
                return explicitUrl
            }
            val rel = explicitUrl.trimStart('/')
            val base = deriveArtifactBaseUrl() ?: return null
            return "$base/$rel"
        }
        val base = deriveArtifactBaseUrl() ?: return null
        return "$base/${relativePath.trimStart('/')}"
    }

    private fun deriveArtifactBaseUrl(): String? {
        downloadBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { base ->
            return "${base.trimEnd('/')}/plugins"
        }
        clusterLeaderUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { leader ->
            return "${leader.trimEnd('/')}/api/cluster/downloads/plugins"
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseCatalogJson(raw: String, sourceUrl: String): List<PluginCatalogEntry> {
        return try {
            val root = JsonUtil.parseJsonStringToMap(raw)
            val listObj = root["plugins"] ?: root["items"] ?: root["catalog"]
            when (listObj) {
                is List<*> -> listObj.mapNotNull { item ->
                    (item as? Map<String, Any?>)?.let { PluginCatalogEntry.fromMap(it) }
                }
                is Map<*, *> -> listObj.entries.mapNotNull { (k, v) ->
                    val m = (v as? Map<String, Any?>)?.toMutableMap() ?: mutableMapOf()
                    if (!m.containsKey("pluginId") && !m.containsKey("name") && k != null) {
                        m["pluginId"] = k.toString()
                    }
                    PluginCatalogEntry.fromMap(m)
                }
                else -> emptyList()
            }
        } catch (e: Exception) {
            logger?.warning("Failed to parse plugin pool catalog from $sourceUrl: ${e.message}")
            emptyList()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadInstalledRecords(): Map<String, InstalledPluginRecord> {
        if (!metadataFile.exists()) return emptyMap()
        return try {
            val root = JsonUtil.parseJsonStringToMap(metadataFile.readText(Charsets.UTF_8))
            val pluginsMap = (root["plugins"] as? Map<*, *>) ?: return emptyMap()
            val out = LinkedHashMap<String, InstalledPluginRecord>()
            pluginsMap.forEach { (k, v) ->
                val key = k?.toString()?.lowercase() ?: return@forEach
                val m = v as? Map<String, Any?> ?: return@forEach
                val id = m["pluginId"]?.toString() ?: key
                out[key] = InstalledPluginRecord(
                    pluginId = id,
                    version = m["version"]?.toString() ?: "1.0.0",
                    sha256 = m["sha256"]?.toString().orEmpty(),
                    jarName = m["jarName"]?.toString() ?: "$id.jar",
                    sourceUrl = m["sourceUrl"]?.toString(),
                    installedAtMs = (m["installedAtMs"] as? Number)?.toLong() ?: 0L
                )
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun saveInstalledRecords(records: Map<String, InstalledPluginRecord>) {
        try {
            pluginsDir.mkdirs()
            val payload = linkedMapOf<String, Any?>(
                "plugins" to records.entries.associate { (k, v) -> k to v.toMap() }
            )
            metadataFile.writeText(JsonUtil.toJsonString(payload), Charsets.UTF_8)
        } catch (e: Exception) {
            logger?.warning("Failed to persist ${metadataFile.absolutePath}: ${e.message}")
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.trim().replace('\\', '/').substringAfterLast('/')
        require(cleaned.isNotEmpty() && cleaned != "." && cleaned != ".." && !cleaned.contains("..")) {
            "Unsafe plugin ID: $raw"
        }
        return cleaned
    }

    private fun sanitizeFilename(raw: String): String {
        val cleaned = raw.trim().replace('\\', '/').substringAfterLast('/')
        require(cleaned.isNotEmpty() && cleaned != "." && cleaned != ".." && !cleaned.contains("..")) {
            "Unsafe plugin artifact filename: $raw"
        }
        return cleaned
    }

    companion object {
        /**
         * Resolves the local plugins directory from Reveila [properties].
         * Properly expands `${system.home}` placeholders and falls back to `<system.home>/plugins`.
         */
        @JvmStatic
        fun resolvePluginsDir(properties: Properties): File {
            val sysHome = properties.getProperty(Constants.SYSTEM_HOME)?.takeIf { it.isNotBlank() } ?: "."
            val configured = properties.getProperty(Constants.PLUGIN_LOCAL_DIR)?.takeIf { it.isNotBlank() }
            if (configured != null) {
                val expanded = configured
                    .replace("\${${Constants.SYSTEM_HOME}}", sysHome)
                    .replace("\${system.home}", sysHome)
                return File(expanded)
            }
            return File(sysHome, Constants.PLUGIN_DIR_NAME)
        }

        /**
         * Parses comma-separated plugin IDs from `plugin.selected`.
         */
        @JvmStatic
        fun parseSelectedPluginIds(properties: Properties): List<String> {
            val raw = properties.getProperty(Constants.PLUGIN_SELECTED) ?: return emptyList()
            return raw.split(",", ";", "\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
    }
}
