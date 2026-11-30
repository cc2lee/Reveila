package com.reveila.tools.profile

import com.reveila.ai.ReveilaTool
import com.reveila.util.json.JsonUtil

/**
 * Tool for reading/saving reusable user profile facts & form answers (name, email, phone,
 * work authorization, resume details, etc.) and interactively prompting the user for any
 * missing non-password information with automatic save-for-later-use.
 */
class UserProfileTool(
    private val store: UserProfileStore,
    private val identityProvider: () -> Pair<String, String> = { "default-tenant" to "local-user" }
) : ReveilaTool {

    override fun getName(): String = "user_profile"

    override fun getDescription(): String = """
        Read or save reusable user profile facts and form-fill answers (e.g., full_name, email, phone, location, linkedin_url, work_authorization, salary_expectation, years_of_experience, resume_summary), or ask the user for a missing form field via an interactive input card.
        NEVER use this tool for passwords or API keys (use virtual_browser login / password_manager / secret_manager for secrets).
        Arguments:
        - action: "get_profile" | "get_field" | "save_field" | "save_fields" | "ask_user" | "delete_field"
        - fieldKey: (for get_field / save_field / ask_user / delete_field) Normalized key like "phone", "work_authorization", "linkedin_url".
        - value: (for save_field) Value to save.
        - fields: (for save_fields) Map of fieldKey -> value to save (e.g., extracted from the user's resume).
        - question: (for ask_user) Clear human-friendly prompt to display in the Input Required card.
        - saveForLater: (for ask_user, default true) Whether to save the user's answer into their profile for future forms.
    """.trimIndent()

    override fun execute(args: Map<String, Any?>): String {
        val action = (args["action"] as? String)?.trim()?.lowercase().orEmpty().ifBlank { "get_profile" }
        val (tenantId, userId) = identityProvider()

        return when (action) {
            "get_profile", "list", "get" -> {
                val profile = store.getProfile(tenantId = tenantId, userId = userId)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "fieldCount" to profile.fields.size,
                        "fields" to profile.fields
                    )
                )
            }

            "get_field" -> {
                val key = (args["fieldKey"] as? String ?: args["key"] as? String)?.trim().orEmpty()
                if (key.isBlank()) return "Error: 'fieldKey' is required for get_field."
                val value = store.getField(key, tenantId = tenantId, userId = userId)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "fieldKey" to key,
                        "found" to (value != null),
                        "value" to (value ?: "")
                    )
                )
            }

            "save_field", "save" -> {
                val key = (args["fieldKey"] as? String ?: args["key"] as? String)?.trim().orEmpty()
                val value = (args["value"] as? String ?: args["providedValue"] as? String)?.trim().orEmpty()
                if (key.isBlank() || value.isBlank()) return "Error: 'fieldKey' and 'value' are required for save_field."
                val updated = store.saveField(key, value, tenantId = tenantId, userId = userId)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "saved" to true,
                        "fieldKey" to key,
                        "totalFields" to updated.fields.size
                    )
                )
            }

            "save_fields" -> {
                val rawMap = args["fields"] as? Map<*, *>
                    ?: return "Error: 'fields' map is required for save_fields."
                val entries = rawMap.entries
                    .mapNotNull { (k, v) ->
                        val ks = k?.toString()?.trim().orEmpty()
                        val vs = v?.toString()?.trim().orEmpty()
                        if (ks.isNotBlank() && vs.isNotBlank()) ks to vs else null
                    }
                    .toMap()
                val updated = store.saveFields(entries, tenantId = tenantId, userId = userId)
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "savedCount" to entries.size,
                        "totalFields" to updated.fields.size
                    )
                )
            }

            "ask_user", "prompt_user" -> {
                val key = (args["fieldKey"] as? String ?: args["key"] as? String)?.trim().orEmpty()
                    .ifBlank { "user_answer" }
                val provided = (args["providedValue"] as? String)?.trim().orEmpty()
                if (provided.isBlank()) {
                    // Check if already saved in profile so we don't bother the user twice
                    val existing = store.getField(key, tenantId = tenantId, userId = userId)
                    if (!existing.isNullOrBlank()) {
                        return JsonUtil.toJsonString(
                            mapOf(
                                "ok" to true,
                                "fieldKey" to key,
                                "value" to existing,
                                "source" to "saved_profile"
                            )
                        )
                    }
                    return "Error: User input required for '$key' (no providedValue supplied)."
                }
                val saveForLater = when (val raw = args["saveForLater"]) {
                    is Boolean -> raw
                    is String -> !raw.equals("false", ignoreCase = true)
                    else -> true
                }
                if (saveForLater) {
                    store.saveField(key, provided, tenantId = tenantId, userId = userId)
                }
                JsonUtil.toJsonString(
                    mapOf(
                        "ok" to true,
                        "fieldKey" to key,
                        "value" to provided,
                        "savedForLater" to saveForLater,
                        "source" to "user_input"
                    )
                )
            }

            "delete_field", "delete" -> {
                val key = (args["fieldKey"] as? String ?: args["key"] as? String)?.trim().orEmpty()
                if (key.isBlank()) return "Error: 'fieldKey' is required for delete_field."
                store.deleteField(key, tenantId = tenantId, userId = userId)
                JsonUtil.toJsonString(mapOf("ok" to true, "deleted" to key))
            }

            else -> "Error: Unsupported user_profile action '$action'."
        }
    }
}
