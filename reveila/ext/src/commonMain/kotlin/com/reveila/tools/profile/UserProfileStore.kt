package com.reveila.tools.profile

import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class UserProfileData(
    val tenantId: String = "default-tenant",
    val userId: String = "local-user",
    val fields: Map<String, String> = emptyMap(),
    val updatedAtMs: Long = 0L
)

/**
 * Per-tenant, per-user persistent store for reusable non-secret profile facts and form answers
 * (e.g. full_name, email, phone, location, linkedin_url, work_authorization, resume_summary,
 * salary_expectation, custom application Q&A).
 *
 * Passwords and API keys MUST NEVER be stored here — those belong exclusively in PasswordManager
 * and SecretManager.
 */
class UserProfileStore(
    private val systemHome: String
) {
    private val fs = PlatformFileSystem()
    private val lock = PlatformLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val cache = mutableMapOf<String, UserProfileData>()

    private fun profilesDir(): String {
        val dir = fs.resolve(fs.resolve(systemHome, "data"), "profiles")
        try {
            if (!fs.exists(dir)) fs.createDirectories(dir)
        } catch (_: Exception) {
        }
        return dir
    }

    private fun sanitize(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }

    private fun normalizeFieldKey(raw: String): String =
        raw.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')

    private fun cacheKey(tenantId: String, userId: String): String =
        "${sanitize(tenantId)}__${sanitize(userId)}"

    private fun filePath(tenantId: String, userId: String): String =
        fs.resolve(profilesDir(), "${cacheKey(tenantId, userId)}.json")

    fun getProfile(tenantId: String = "default-tenant", userId: String = "local-user"): UserProfileData {
        val key = cacheKey(tenantId, userId)
        val cached = lock.withLock { cache[key] }
        if (cached != null) return cached
        val path = filePath(tenantId, userId)
        if (!fs.exists(path)) {
            return UserProfileData(tenantId = tenantId, userId = userId)
        }
        return try {
            val loaded = json.decodeFromString<UserProfileData>(fs.readText(path))
            lock.withLock { cache[key] = loaded }
            loaded
        } catch (_: Exception) {
            UserProfileData(tenantId = tenantId, userId = userId)
        }
    }

    fun getField(
        fieldKey: String,
        tenantId: String = "default-tenant",
        userId: String = "local-user"
    ): String? {
        val norm = normalizeFieldKey(fieldKey)
        if (norm.isBlank()) return null
        return getProfile(tenantId, userId).fields[norm]
    }

    fun saveField(
        fieldKey: String,
        value: String,
        tenantId: String = "default-tenant",
        userId: String = "local-user"
    ): UserProfileData = saveFields(mapOf(fieldKey to value), tenantId, userId)

    fun saveFields(
        entries: Map<String, String>,
        tenantId: String = "default-tenant",
        userId: String = "local-user"
    ): UserProfileData {
        val existing = getProfile(tenantId, userId)
        val merged = existing.fields.toMutableMap()
        for ((k, v) in entries) {
            val normKey = normalizeFieldKey(k)
            val cleanVal = v.trim()
            if (normKey.isNotBlank() && cleanVal.isNotBlank() && !isForbiddenSecretKey(normKey)) {
                merged[normKey] = cleanVal
            }
        }
        val updated = existing.copy(
            tenantId = tenantId,
            userId = userId,
            fields = merged,
            updatedAtMs = PlatformSystem.currentTimeMillis()
        )
        val key = cacheKey(tenantId, userId)
        lock.withLock { cache[key] = updated }
        try {
            fs.writeText(filePath(tenantId, userId), json.encodeToString(updated))
        } catch (_: Exception) {
        }
        return updated
    }

    fun deleteField(
        fieldKey: String,
        tenantId: String = "default-tenant",
        userId: String = "local-user"
    ): UserProfileData {
        val norm = normalizeFieldKey(fieldKey)
        val existing = getProfile(tenantId, userId)
        if (!existing.fields.containsKey(norm)) return existing
        val updated = existing.copy(
            fields = existing.fields - norm,
            updatedAtMs = PlatformSystem.currentTimeMillis()
        )
        val key = cacheKey(tenantId, userId)
        lock.withLock { cache[key] = updated }
        try {
            fs.writeText(filePath(tenantId, userId), json.encodeToString(updated))
        } catch (_: Exception) {
        }
        return updated
    }

    private fun isForbiddenSecretKey(normKey: String): Boolean =
        normKey.contains("password") ||
            normKey.contains("passwd") ||
            normKey.contains("secret_key") ||
            normKey.contains("api_key") ||
            normKey.contains("access_token") ||
            normKey.contains("ssn") ||
            normKey.contains("credit_card")
}
