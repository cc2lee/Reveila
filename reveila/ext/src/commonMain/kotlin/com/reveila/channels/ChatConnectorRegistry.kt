package com.reveila.channels

import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.io.createPlatformFileSystem
import com.reveila.util.json.JsonUtil

/**
 * Standard contract for third-party and built-in Reveila Chat Connector plugins (`"type": "chat-connector"`).
 *
 * Developers package a standard Reveila Plugin whose manifest (`configs/plugins/<PluginName>.json`)
 * sets `"type": "chat-connector"` and declares user-configurable `"configFields"`. Aegin automatically
 * discovers all installed `chat-connector` plugins and renders their configuration forms dynamically.
 */
interface ChatConnectorPlugin {
    fun getConnectorId(): String
    fun configure(config: Map<String, String>)
    fun sendMessage(recipient: String, subject: String, body: String): Pair<Boolean, String>
    fun testConnection(): Pair<Boolean, String>
}

data class ChatConnectorFieldSpec(
    val name: String,
    val label: String,
    val type: String = "text", // "text" | "url" | "password" | "number" | "boolean"
    val required: Boolean = false,
    val secret: Boolean = false,
    val placeholder: String = "",
    val defaultValue: String = ""
)

data class ChatConnectorPluginSpec(
    val pluginId: String,
    val displayName: String,
    val version: String = "1.0.0",
    val description: String = "",
    val author: String = "Reveila",
    val enabled: Boolean = false,
    val configFields: List<ChatConnectorFieldSpec> = emptyList(),
    val values: Map<String, String> = emptyMap(),
    val isBuiltInDefault: Boolean = false
)

/**
 * Discovers installed Reveila plugins with `"type": "chat-connector"` from
 * `<system.home>/configs/plugins/` JSON manifests, merges persisted user configuration from
 * `<system.home>/configs/settings/chat-connectors.json`, and encrypts secret fields
 * via a provided [secretWriter] callback (backed by SecretManager).
 */
class ChatConnectorRegistry(
    private val systemHomeProvider: () -> String?,
    private val fs: PlatformFileSystem = createPlatformFileSystem(),
    private val secretWriter: (secretKey: String, rawValue: String) -> Boolean = { _, _ -> false }
) {
    companion object {
        const val CONNECTOR_PLUGIN_TYPE = "chat-connector"
        const val DEFAULT_EMAIL_PLUGIN_ID = "EmailConnector"

        fun defaultEmailConnectorSpec(): ChatConnectorPluginSpec = ChatConnectorPluginSpec(
            pluginId = DEFAULT_EMAIL_PLUGIN_ID,
            displayName = "Email (SMTP / IMAP)",
            version = "1.0.0",
            description = "Default reference two-way chat & alert connector using SMTP (outgoing) and IMAP (incoming polling).",
            author = "Reveila",
            enabled = false,
            isBuiltInDefault = true,
            configFields = listOf(
                ChatConnectorFieldSpec(
                    name = "smtpHost",
                    label = "SMTP Server (host:port)",
                    type = "text",
                    required = true,
                    secret = false,
                    placeholder = "smtp.gmail.com:587"
                ),
                ChatConnectorFieldSpec(
                    name = "imapHost",
                    label = "IMAP Server (host:port — optional two-way chat)",
                    type = "text",
                    required = false,
                    secret = false,
                    placeholder = "imap.gmail.com:993"
                ),
                ChatConnectorFieldSpec(
                    name = "username",
                    label = "Username / Email Address",
                    type = "text",
                    required = true,
                    secret = false,
                    placeholder = "you@gmail.com"
                ),
                ChatConnectorFieldSpec(
                    name = "password",
                    label = "Password / App Password",
                    type = "password",
                    required = true,
                    secret = true,
                    placeholder = "Paste email password or 16-char App Password"
                ),
                ChatConnectorFieldSpec(
                    name = "allowedSender",
                    label = "Allowed Sender / Recipient Email(s)",
                    type = "text",
                    required = true,
                    secret = false,
                    placeholder = "you@gmail.com (comma-separated allowlist)"
                ),
                ChatConnectorFieldSpec(
                    name = "filterSubject",
                    label = "Filter Subject Prefix (blank for dedicated inbox)",
                    type = "text",
                    required = false,
                    secret = false,
                    placeholder = "Aegin Prompt:",
                    defaultValue = "Aegin Prompt:"
                )
            )
        )
    }

    private fun resolvePluginsDir(): String? {
        val home = systemHomeProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return fs.resolve(home, "configs/plugins")
    }

    private fun resolveConnectorsConfigPath(): String? {
        val home = systemHomeProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return fs.resolve(home, "configs/settings/chat-connectors.json")
    }

    fun listConnectors(): List<ChatConnectorPluginSpec> {
        val discovered = linkedMapOf<String, ChatConnectorPluginSpec>()

        // 1. Scan <system.home>/configs/plugins/*.json for type="chat-connector"
        val pluginsDir = resolvePluginsDir()
        if (pluginsDir != null && fs.exists(pluginsDir) && fs.isDirectory(pluginsDir)) {
            val files = try {
                fs.listRelativePaths(pluginsDir, ".json")
            } catch (_: Exception) {
                emptyList()
            }
            for (rel in files) {
                val fullPath = fs.resolve(pluginsDir, rel)
                parseConnectorManifest(fullPath)?.let { spec ->
                    discovered[spec.pluginId] = spec
                }
            }
        }

        // 2. Always guarantee the default Email reference connector is available
        if (!discovered.containsKey(DEFAULT_EMAIL_PLUGIN_ID)) {
            val existing = linkedMapOf(DEFAULT_EMAIL_PLUGIN_ID to defaultEmailConnectorSpec())
            existing.putAll(discovered)
            discovered.clear()
            discovered.putAll(existing)
        }

        // 3. Merge saved user configuration from configs/settings/chat-connectors.json
        val savedConfigs = loadSavedConfigs()
        return discovered.values.map { spec ->
            val saved = savedConfigs[spec.pluginId]
            if (saved != null) {
                val enabled = (saved["enabled"] as? Boolean) ?: spec.enabled
                val savedValues = (saved["values"] as? Map<*, *>)
                    ?.entries
                    ?.associate { (k, v) -> k.toString() to (v?.toString() ?: "") }
                    .orEmpty()
                spec.copy(enabled = enabled, values = savedValues)
            } else {
                spec
            }
        }
    }

    fun listConnectorsJson(): String {
        val items = listConnectors().map { spec ->
            mapOf(
                "pluginId" to spec.pluginId,
                "displayName" to spec.displayName,
                "type" to CONNECTOR_PLUGIN_TYPE,
                "version" to spec.version,
                "description" to spec.description,
                "author" to spec.author,
                "enabled" to spec.enabled,
                "isBuiltInDefault" to spec.isBuiltInDefault,
                "configFields" to spec.configFields.map { f ->
                    mapOf(
                        "name" to f.name,
                        "label" to f.label,
                        "type" to f.type,
                        "required" to f.required,
                        "secret" to f.secret,
                        "placeholder" to f.placeholder,
                        "defaultValue" to f.defaultValue
                    )
                },
                "values" to spec.values
            )
        }
        return JsonUtil.toJsonString(mapOf("connectors" to items))
    }

    fun saveConnectorConfig(
        pluginId: String,
        enabled: Boolean,
        rawValues: Map<String, String>
    ): Pair<Boolean, String> {
        val cleanId = pluginId.trim()
        if (cleanId.isEmpty()) return false to "Connector plugin ID is required."

        val spec = listConnectors().firstOrNull { it.pluginId.equals(cleanId, ignoreCase = true) }
            ?: return false to "Chat connector plugin '$cleanId' not found."

        val secretFieldNames = spec.configFields.filter { it.secret }.map { it.name }.toSet()
        val persistedValues = linkedMapOf<String, String>()
        for ((key, value) in rawValues) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) continue
            if (key in secretFieldNames && !trimmed.startsWith("REF:") && !trimmed.startsWith("SEC:")) {
                val secretKey = "CONNECTOR_${spec.pluginId.uppercase().replace(Regex("[^A-Z0-9]+"), "_")}_${key.uppercase()}"
                val stored = secretWriter(secretKey, trimmed)
                persistedValues[key] = if (stored) "REF:$secretKey" else trimmed
            } else {
                persistedValues[key] = trimmed
            }
        }

        val allSaved = loadSavedConfigs().toMutableMap()
        allSaved[spec.pluginId] = mapOf(
            "enabled" to enabled,
            "values" to persistedValues
        )
        return writeSavedConfigs(allSaved)
    }

    private fun parseConnectorManifest(filePath: String): ChatConnectorPluginSpec? {
        return try {
            val raw = fs.readText(filePath)
            if (raw.isBlank()) return null
            val root = JsonUtil.parseJsonStringToMap(raw)
            val pluginMap = (root["plugin"] as? Map<*, *>) ?: root
            val type = pluginMap["type"]?.toString()?.trim().orEmpty()
            if (!type.equals(CONNECTOR_PLUGIN_TYPE, ignoreCase = true)) return null

            val pluginId = pluginMap["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val displayName = pluginMap["displayName"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: pluginId
            val version = pluginMap["version"]?.toString()?.trim()?.ifEmpty { "1.0.0" } ?: "1.0.0"
            val description = pluginMap["description"]?.toString()?.trim().orEmpty()
            val author = pluginMap["author"]?.toString()?.trim()?.ifEmpty { "Community" } ?: "Community"

            val fieldsList = (pluginMap["configFields"] as? List<*>)
                ?.filterIsInstance<Map<*, *>>()
                ?.mapNotNull { fm ->
                    val name = fm["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    ChatConnectorFieldSpec(
                        name = name,
                        label = fm["label"]?.toString()?.trim()?.ifEmpty { name } ?: name,
                        type = fm["type"]?.toString()?.trim()?.lowercase()?.ifEmpty { "text" } ?: "text",
                        required = (fm["required"] as? Boolean) ?: false,
                        secret = (fm["secret"] as? Boolean) ?: (fm["type"]?.toString()?.equals("password", ignoreCase = true) == true),
                        placeholder = fm["placeholder"]?.toString()?.trim().orEmpty(),
                        defaultValue = fm["defaultValue"]?.toString()?.trim().orEmpty()
                    )
                }.orEmpty()

            ChatConnectorPluginSpec(
                pluginId = pluginId,
                displayName = displayName,
                version = version,
                description = description,
                author = author,
                configFields = fieldsList,
                isBuiltInDefault = pluginId.equals(DEFAULT_EMAIL_PLUGIN_ID, ignoreCase = true)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun loadSavedConfigs(): Map<String, Map<String, Any?>> {
        val path = resolveConnectorsConfigPath() ?: return emptyMap()
        if (!fs.exists(path)) return emptyMap()
        return try {
            val raw = fs.readText(path)
            if (raw.isBlank()) return emptyMap()
            val root = JsonUtil.parseJsonStringToMap(raw)
            val connectors = root["connectors"] as? Map<*, *> ?: return emptyMap()
            connectors.entries.mapNotNull { (k, v) ->
                val id = k?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val cfg = v as? Map<*, *> ?: return@mapNotNull null
                id to cfg.entries.associate { (ck, cv) -> ck.toString() to cv }
            }.toMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun writeSavedConfigs(configs: Map<String, Map<String, Any?>>): Pair<Boolean, String> {
        val path = resolveConnectorsConfigPath() ?: return false to "System home is not configured."
        return try {
            val parent = path.substringBeforeLast('/').substringBeforeLast('\\')
            if (parent.isNotBlank()) fs.createDirectories(parent)
            val payload = mapOf("connectors" to configs)
            fs.writeText(path, JsonUtil.toPrettyJsonString(payload), append = false)
            true to "Connector configuration saved securely."
        } catch (e: Exception) {
            false to "Failed to save connector configuration: ${e.message}"
        }
    }
}
