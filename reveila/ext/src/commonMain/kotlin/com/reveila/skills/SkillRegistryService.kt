package com.reveila.skills

import com.reveila.ai.AgenticFabric
import com.reveila.safety.LicenseManager
import com.reveila.system.SystemComponent
import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil

/**
 * On-device / embedded Skill & Plugin Registry (`SystemComponent`) managing the full lifecycle
 * of signed `.rskill` declarative bundles, remote MCP skills, and entitlement-gated features:
 * - Verifies ECDSA P-256 signatures and SHA-256 digests via [SkillCryptoVerifier].
 * - Verifies paid skill entitlements offline via [LicenseManager] (`RVL1` tokens, including
 *   perpetual one-time purchases that survive Support Plan expiration).
 * - Hot-registers HTTP tools and MCP servers into [AgenticFabric]'s `ReveilaToolCoordinator`
 *   with zero app restart, and cleanly unregisters them on uninstall or refund revocation.
 */
open class SkillRegistryService(
    private val fs: PlatformFileSystem = PlatformFileSystem(),
    private val licenseManagerOverride: LicenseManager? = null
) : SystemComponent() {

    companion object {
        const val COMPONENT_NAME = "SkillRegistryService"
        private const val SKILLS_DIR_NAME = "skills"
        private const val INDEX_FILE_NAME = "installed.json"
        private const val BUNDLE_FILE_NAME = "bundle.rskill.json"
    }

    private val lock = PlatformLock()
    private val installed = linkedMapOf<String, InstalledSkillRecord>()
    private var signingPublicKeyBase64: String = ""
    private var requireSignedPackages: Boolean = false

    override fun onStart() {
        val props = context?.properties
        signingPublicKeyBase64 = props?.getProperty("skills.signing.public.key")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: props?.getProperty("license.public.key")?.trim().orEmpty()
        requireSignedPackages = props?.getProperty("skills.require.signature")?.trim()
            ?.equals("true", ignoreCase = true) ?: false

        loadInstalledIndex()
        rehydrateInstalledSkills()
        logger.info("SkillRegistryService started (installed=${installed.size}, requireSig=$requireSignedPackages).")
    }

    override fun onStop() {}

    fun setSigningPublicKey(publicKeyBase64: String, requireSignature: Boolean = true) {
        lock.withLock {
            signingPublicKeyBase64 = publicKeyBase64.trim()
            requireSignedPackages = requireSignature
        }
    }

    private fun resolveSkillsRoot(): String {
        val home = context?.properties?.getProperty("system.home")?.trim()?.takeIf { it.isNotEmpty() }
            ?: fs.getDefaultSystemHome()
        val dir = fs.resolve(home, SKILLS_DIR_NAME)
        if (!fs.exists(dir)) {
            try {
                fs.createDirectories(dir)
            } catch (_: Exception) {
            }
        }
        return dir
    }

    private fun resolveLicenseManager(): LicenseManager? = licenseManagerOverride ?: runCatching {
        val p = context?.getProxy(LicenseManager.COMPONENT_NAME)
        (p?.getInstance() as? LicenseManager) ?: p as? LicenseManager
    }.getOrNull()

    private fun resolveFabric(): AgenticFabric? = runCatching {
        val p = context?.getProxy("AgenticFabric")
        (p?.getInstance() as? AgenticFabric) ?: p as? AgenticFabric
    }.getOrNull()

    /**
     * Installs (or updates) a `.rskill` JSON bundle after checking entitlement and cryptographic signature,
     * then hot-registers its tools into `ReveilaToolCoordinator`.
     */
    open fun installSkillBundleJson(bundleJson: String): String {
        val bundle = SkillPackageBundle.fromJson(bundleJson)
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Invalid .rskill bundle JSON."))

        val manifest = bundle.manifest
        val audit = SkillCryptoVerifier.auditSkillSubmission(bundle)
        if (!audit.approved) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to "Skill failed security validation: ${audit.violations.joinToString("; ")}",
                    "violations" to audit.violations
                )
            )
        }

        // 1. Entitlement check for paid skills
        val lm = resolveLicenseManager()
        if (!manifest.isFree && lm != null && !lm.hasSkill(manifest.skillId)) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "entitlementRequired" to true,
                    "skillId" to manifest.skillId,
                    "playProductId" to manifest.playProductId,
                    "error" to "Purchase or active entitlement required to install '${manifest.name}'."
                )
            )
        }

        // 2. Cryptographic signature & SHA-256 verification
        val pubKey = lock.withLock { signingPublicKeyBase64 }
        val mustSign = lock.withLock { requireSignedPackages }
        val sigVerified = if (pubKey.isNotBlank() && manifest.signatureBase64.isNotBlank()) {
            SkillCryptoVerifier.verifyBundleSignature(bundle, pubKey)
        } else {
            false
        }
        if (mustSign && !sigVerified) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to "Skill signature verification failed for '${manifest.skillId}'."
                )
            )
        }
        if (manifest.sha256.isNotBlank() && !manifest.sha256.equals(audit.computedSha256, ignoreCase = true)) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to "Skill SHA-256 checksum mismatch for '${manifest.skillId}'."
                )
            )
        }

        // 3. Persist bundle to app-private skills directory
        val skillsRoot = resolveSkillsRoot()
        val skillDir = fs.toSafePath(skillsRoot, manifest.skillId)
        if (!fs.exists(skillDir)) {
            fs.createDirectories(skillDir)
        }
        val bundlePath = fs.resolve(skillDir, BUNDLE_FILE_NAME)
        fs.writeText(bundlePath, bundle.toJson(pretty = true), append = false)

        // 4. Hot-register tools into ReveilaToolCoordinator
        val registeredTools = activateBundleInCoordinator(bundle)

        val record = InstalledSkillRecord(
            skillId = manifest.skillId,
            name = manifest.name,
            version = manifest.version,
            publisher = manifest.publisher,
            deliveryType = manifest.deliveryType,
            isFree = manifest.isFree,
            enabled = true,
            installedAtMs = PlatformSystem.currentTimeMillis(),
            registeredToolNames = registeredTools,
            taskPresetCount = bundle.taskPresets.size,
            signatureVerified = sigVerified,
            entitlementStatus = if (manifest.isFree) "FREE" else "ACTIVE"
        )
        lock.withLock {
            installed[manifest.skillId] = record
            saveInstalledIndexLocked()
        }

        logger.info("Installed skill '${manifest.skillId}' v${manifest.version} (tools=${registeredTools.size}, sigVerified=$sigVerified).")
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "skill" to record.toMap(),
                "registeredTools" to registeredTools
            )
        )
    }

    /**
     * Uninstalls a skill, unregisters its dynamic tools from `ReveilaToolCoordinator`, and deletes its local files.
     */
    open fun uninstallSkill(skillId: String): String {
        val cleanId = skillId.trim().lowercase()
        if (cleanId.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "skillId is required."))
        }
        val removed = lock.withLock {
            val rec = installed.remove(cleanId)
            if (rec != null) saveInstalledIndexLocked()
            rec
        } ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "Skill '$cleanId' is not installed."))

        deactivateToolsInCoordinator(removed.registeredToolNames)

        try {
            val skillDir = fs.toSafePath(resolveSkillsRoot(), cleanId)
            if (fs.exists(skillDir)) {
                fs.delete(skillDir, recursive = true)
            }
        } catch (_: Exception) {
        }

        logger.info("Uninstalled skill '$cleanId'.")
        return JsonUtil.toJsonString(mapOf("ok" to true, "skillId" to cleanId))
    }

    /**
     * Installs an updated `RVL1` token into [LicenseManager] and reconciles installed paid skills
     * (disabling any refunded/revoked paid skills while keeping free & perpetual skills active).
     */
    open fun syncEntitlementToken(rvlToken: String): String {
        val lm = resolveLicenseManager()
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "LicenseManager unavailable."))
        val verify = lm.installLicenseKey(rvlToken)
        val disabledSkills = mutableListOf<String>()
        val reactivatedSkills = mutableListOf<String>()

        lock.withLock {
            for ((id, rec) in installed.entries.toList()) {
                if (rec.isFree) continue
                val allowed = lm.hasSkill(id)
                if (!allowed && rec.enabled) {
                    deactivateToolsInCoordinator(rec.registeredToolNames)
                    installed[id] = rec.copy(enabled = false, entitlementStatus = "REVOKED")
                    disabledSkills.add(id)
                } else if (allowed && !rec.enabled) {
                    loadBundleFromDisk(id)?.let { activateBundleInCoordinator(it) }
                    installed[id] = rec.copy(enabled = true, entitlementStatus = "ACTIVE")
                    reactivatedSkills.add(id)
                }
            }
            if (disabledSkills.isNotEmpty() || reactivatedSkills.isNotEmpty()) {
                saveInstalledIndexLocked()
            }
        }

        return JsonUtil.toJsonString(
            mapOf(
                "ok" to (verify.valid || verify.signatureVerified),
                "license" to verify.toMap(),
                "hasSupportPriority" to lm.hasSupportPriority(),
                "ownedSkills" to lm.ownedSkillIds().sorted(),
                "disabledSkills" to disabledSkills,
                "reactivatedSkills" to reactivatedSkills
            )
        )
    }

    /**
     * Returns installed skills list plus current license & support plan entitlement status as JSON.
     */
    open fun getInstalledSkillsJson(): String {
        val list = lock.withLock { installed.values.map { it.toMap() } }
        val lm = resolveLicenseManager()
        val licenseStatus = lm?.getStatus()
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "installed" to list,
                "hasSupportPriority" to (lm?.hasSupportPriority() ?: false),
                "ownedSkills" to (lm?.ownedSkillIds()?.sorted() ?: emptyList<String>()),
                "tier" to (licenseStatus?.tier?.name ?: "FREE"),
                "inGracePeriod" to (licenseStatus?.inGracePeriod ?: false),
                "expiresAtSec" to (licenseStatus?.claims?.expiresAtSec ?: 0L),
                "licenseReason" to (licenseStatus?.reason ?: "Free edition active."),
                "currentToken" to (lm?.getCurrentToken().orEmpty())
            )
        )
    }

    /**
     * Checks a remote catalog JSON against installed skills and returns skill IDs with newer versions.
     */
    open fun checkForUpdatesJson(catalogJson: String): String {
        val catalogMap = try {
            JsonUtil.parseJsonStringToMap(catalogJson)
        } catch (_: Exception) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "updates" to emptyList<Any>()))
        }
        val items = (catalogMap["skills"] as? Iterable<*>)
            ?.mapNotNull { (it as? Map<String, Any?>)?.let(SkillManifest::fromMap) }
            .orEmpty()

        val updates = mutableListOf<Map<String, Any?>>()
        lock.withLock {
            for (remote in items) {
                val local = installed[remote.skillId] ?: continue
                if (isNewerVersion(remote.version, local.version)) {
                    updates.add(
                        mapOf(
                            "skillId" to remote.skillId,
                            "installedVersion" to local.version,
                            "latestVersion" to remote.version,
                            "downloadUrl" to remote.downloadUrl
                        )
                    )
                }
            }
        }
        return JsonUtil.toJsonString(mapOf("ok" to true, "updates" to updates))
    }

    /**
     * Collects combined prompt guidance from all currently enabled installed skills.
     */
    open fun collectActiveSkillGuidance(): String {
        val activeIds = lock.withLock { installed.values.filter { it.enabled }.map { it.skillId } }
        if (activeIds.isEmpty()) return ""
        return activeIds.mapNotNull { id ->
            val bundle = loadBundleFromDisk(id) ?: return@mapNotNull null
            val g = bundle.promptGuidance.trim()
            if (g.isEmpty()) null else "[Skill: ${bundle.manifest.name}] $g"
        }.joinToString("\n")
    }

    private fun activateBundleInCoordinator(bundle: SkillPackageBundle): List<String> {
        val coordinator = resolveFabric()?.getToolCoordinator() ?: return emptyList()
        val connector = coordinator.getTool("tool_connector") ?: return emptyList()
        val registered = mutableListOf<String>()

        for (httpTool in bundle.httpTools) {
            val args = linkedMapOf<String, Any?>(
                "action" to "register_http_tool",
                "name" to httpTool.name,
                "description" to httpTool.description,
                "method" to httpTool.method,
                "urlTemplate" to httpTool.urlTemplate,
                "headers" to httpTool.headers,
                "parameters" to httpTool.parameters
            )
            if (!httpTool.bodyTemplate.isNullOrBlank()) {
                args["bodyTemplate"] = httpTool.bodyTemplate
            }
            try {
                connector.execute(args)
                registered.add(httpTool.name)
            } catch (e: Exception) {
                logger.warning("Failed to register skill HTTP tool '${httpTool.name}': ${e.message}")
            }
        }

        for (mcp in bundle.mcpServers) {
            val args = linkedMapOf<String, Any?>(
                "action" to "connect_mcp_server",
                "serverName" to mcp.serverName,
                "endpointUrl" to mcp.endpointUrl,
                "headers" to mcp.headers,
                "toolPrefix" to mcp.toolPrefix
            )
            try {
                connector.execute(args)
                registered.add(mcp.toolPrefix.ifBlank { mcp.serverName })
            } catch (e: Exception) {
                logger.warning("Failed to connect skill MCP server '${mcp.serverName}': ${e.message}")
            }
        }
        return registered
    }

    private fun deactivateToolsInCoordinator(toolNames: List<String>) {
        val coordinator = resolveFabric()?.getToolCoordinator() ?: return
        val connector = coordinator.getTool("tool_connector")
        for (name in toolNames) {
            try {
                coordinator.unregisterTool(name)
                connector?.execute(mapOf("action" to "unregister_tool", "name" to name))
            } catch (_: Exception) {
            }
        }
    }

    private fun rehydrateInstalledSkills() {
        val lm = resolveLicenseManager()
        val records = lock.withLock { installed.values.toList() }
        for (rec in records) {
            if (!rec.enabled) continue
            if (!rec.isFree && lm != null && !lm.hasSkill(rec.skillId)) continue
            loadBundleFromDisk(rec.skillId)?.let { activateBundleInCoordinator(it) }
        }
    }

    private fun loadBundleFromDisk(skillId: String): SkillPackageBundle? {
        return try {
            val path = fs.resolve(fs.toSafePath(resolveSkillsRoot(), skillId), BUNDLE_FILE_NAME)
            if (!fs.exists(path)) null else SkillPackageBundle.fromJson(fs.readText(path))
        } catch (_: Exception) {
            null
        }
    }

    private fun loadInstalledIndex() {
        val indexPath = fs.resolve(resolveSkillsRoot(), INDEX_FILE_NAME)
        if (!fs.exists(indexPath)) return
        try {
            val root = JsonUtil.parseJsonStringToMap(fs.readText(indexPath))
            val arr = root["installed"] as? Iterable<*> ?: return
            lock.withLock {
                installed.clear()
                for (item in arr) {
                    val rec = (item as? Map<String, Any?>)?.let(InstalledSkillRecord::fromMap) ?: continue
                    installed[rec.skillId] = rec
                }
            }
        } catch (e: Exception) {
            logger.warning("Failed to load installed skills index: ${e.message}")
        }
    }

    private fun saveInstalledIndexLocked() {
        try {
            val indexPath = fs.resolve(resolveSkillsRoot(), INDEX_FILE_NAME)
            val payload = mapOf("installed" to installed.values.map { it.toMap() })
            fs.writeText(indexPath, JsonUtil.toPrettyJsonString(payload), append = false)
        } catch (e: Exception) {
            logger.warning("Failed to persist installed skills index: ${e.message}")
        }
    }

    private fun isNewerVersion(remote: String, local: String): Boolean {
        val rParts = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val lParts = local.split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }
}
