package com.reveila.aegin.updates

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Local patch repository hosted by a Cluster Lead node (`<systemHome>/updates/`).
 *
 * Supports both:
 * 1. Air-gapped / enterprise staging (admin places signed `manifest.json` + binaries in `updates/`).
 * 2. Upstream mirror sync from GitHub Releases / S3 / R2 with Ed25519 + SHA-256 verification.
 */
class ClusterPatchRepository(
    val updatesDir: File
) {
    private val manifestFile: File get() = File(updatesDir, "manifest.json")

    /**
     * Optional hook invoked whenever a verified update manifest is staged on this Cluster Lead
     * (e.g., to push a lightweight [com.reveila.system.Constants.CLUSTER_CHANNEL_UPDATES] pulse).
     */
    @Volatile
    var onManifestStaged: ((AeginUpdateManifest) -> Unit)? = null

    fun ensureInitialized() {
        if (!updatesDir.exists()) updatesDir.mkdirs()
    }

    fun getStagedManifest(): AeginUpdateManifest? {
        if (!manifestFile.exists() || !manifestFile.isFile) return null
        return runCatching {
            AeginUpdateVerifier.parseManifest(manifestFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    /**
     * Returns the staged manifest with artifact download URLs rewritten to point to
     * this Cluster Lead's LAN HTTP endpoint (`/api/cluster/updates/files/{fileName}`).
     * Because [AeginUpdateVerifier.canonicalSigningPayload] excludes `downloadUrl`,
     * the original Reveila Ed25519 signature remains 100% valid for all paired nodes.
     */
    fun getManifestForLanClients(leadBaseUrl: String): AeginUpdateManifest? {
        val manifest = getStagedManifest() ?: return null
        val cleanBase = leadBaseUrl.trimEnd('/')
        val rewritten = manifest.artifacts.map { art ->
            val localFile = resolveSafeArtifactFile(art.fileName)
            if (localFile != null && localFile.exists()) {
                art.copy(
                    downloadUrl = "$cleanBase/api/cluster/downloads/updates/${art.fileName}",
                    sizeBytes = if (art.sizeBytes > 0L) art.sizeBytes else localFile.length()
                )
            } else {
                art
            }
        }
        return manifest.copy(artifacts = rewritten)
    }

    fun resolveSafeArtifactFile(fileName: String): File? {
        if (!AeginUpdateVerifier.isSafeArtifactFileName(fileName)) return null
        val candidate = File(updatesDir, fileName).canonicalFile
        val rootCanonical = updatesDir.canonicalFile
        if (!candidate.path.startsWith(rootCanonical.path + File.separator)) return null
        return candidate
    }

    fun stageManifestAndVerifyArtifacts(
        manifest: AeginUpdateManifest,
        trustedPublicKeyBase64: String? = null
    ): Boolean {
        ensureInitialized()
        if (!trustedPublicKeyBase64.isNullOrBlank()) {
            if (!AeginUpdateVerifier.verifyManifestSignature(manifest, trustedPublicKeyBase64)) {
                return false
            }
        }
        manifestFile.writeText(AeginUpdateVerifier.encodeManifest(manifest), Charsets.UTF_8)
        runCatching { onManifestStaged?.invoke(manifest) }
        return true
    }

    /**
     * Downloads a signed manifest (and any requested platform artifacts) from an upstream
     * static host (e.g. GitHub Releases / R2 / S3) into this Cluster Lead's local cache.
     */
    fun syncFromUpstream(
        upstreamManifestUrl: String,
        trustedPublicKeyBase64: String? = null,
        platformsToMirror: Set<String> = emptySet()
    ): AeginUpdateCheckResult {
        ensureInitialized()
        return try {
            val rawManifest = httpGetText(upstreamManifestUrl, clusterToken = null)
            val manifest = AeginUpdateVerifier.parseManifest(rawManifest)
            val sigOk = if (!trustedPublicKeyBase64.isNullOrBlank()) {
                AeginUpdateVerifier.verifyManifestSignature(manifest, trustedPublicKeyBase64)
            } else {
                false
            }
            if (!trustedPublicKeyBase64.isNullOrBlank() && !sigOk) {
                return AeginUpdateCheckResult(
                    updateAvailable = false,
                    latestVersion = manifest.version,
                    source = upstreamManifestUrl,
                    signatureVerified = false,
                    error = "Upstream manifest Ed25519 signature verification failed."
                )
            }

            for (art in manifest.artifacts) {
                if (platformsToMirror.isNotEmpty() && art.platform !in platformsToMirror) continue
                if (!AeginUpdateVerifier.isSafeArtifactFileName(art.fileName)) continue
                if (art.downloadUrl.isBlank()) continue
                val dest = resolveSafeArtifactFile(art.fileName) ?: continue
                if (dest.exists() && AeginUpdateVerifier.verifyArtifactChecksum(dest, art.sha256)) {
                    continue
                }
                AeginUpdateClient.downloadAndVerifyArtifact(
                    artifact = art,
                    destinationFile = dest,
                    clusterToken = null
                )
            }

            manifestFile.writeText(AeginUpdateVerifier.encodeManifest(manifest), Charsets.UTF_8)
            runCatching { onManifestStaged?.invoke(manifest) }
            AeginUpdateCheckResult(
                updateAvailable = true,
                latestVersion = manifest.version,
                source = "upstream-mirrored",
                releaseNotes = manifest.releaseNotes,
                signatureVerified = sigOk
            )
        } catch (e: Exception) {
            AeginUpdateCheckResult(
                updateAvailable = false,
                source = upstreamManifestUrl,
                error = e.message ?: "Upstream sync failed"
            )
        }
    }
}

/**
 * Client-side updater used by Desktop and Headless Server nodes (iOS/Android use App Store / Play Store).
 * Resolves update manifests in the unified 3-tier order:
 * 1. Dedicated host:   `${download.base.url}/updates/manifest.json` (or explicit `upstreamManifestUrl`, takes precedence)
 * 2. Cluster Lead:     `${cluster.leader.url}/api/cluster/downloads/updates/manifest.json` (with `/api/cluster/updates/manifest` compat)
 * 3. Single-device local folder: `${systemHome}/downloads/updates/manifest.json`
 */
object AeginUpdateClient {

    fun checkForUpdate(
        currentVersion: String,
        platformKey: String = AeginUpdateVerifier.currentJvmPlatformKey(),
        downloadBaseUrl: String? = null,
        clusterLeadUrl: String? = null,
        clusterToken: String? = null,
        upstreamManifestUrl: String? = null,
        localDownloadsDir: File? = null,
        trustedPublicKeyBase64: String? = null
    ): AeginUpdateCheckResult {
        val sources = buildList {
            val dedicated = downloadBaseUrl?.trim()?.trimEnd('/').orEmpty()
            if (dedicated.startsWith("http://", ignoreCase = true) || dedicated.startsWith("https://", ignoreCase = true)) {
                add(Triple("dedicated-host", "$dedicated/updates/manifest.json", null))
            }
            val lead = clusterLeadUrl?.trim()?.trimEnd('/').orEmpty()
            if (lead.startsWith("http://", ignoreCase = true) || lead.startsWith("https://", ignoreCase = true)) {
                add(Triple("cluster-lead", "$lead/api/cluster/downloads/updates/manifest.json", clusterToken))
                add(Triple("cluster-lead", "$lead/api/cluster/updates/manifest", clusterToken))
            }
            val upstream = upstreamManifestUrl?.trim().orEmpty()
            if (upstream.startsWith("http://", ignoreCase = true) || upstream.startsWith("https://", ignoreCase = true)) {
                add(Triple("upstream", upstream, null))
            }
        }

        val localManifestFile = localDownloadsDir?.let { File(it, "updates/manifest.json") }
        val hasLocalManifest = localManifestFile != null && localManifestFile.exists() && localManifestFile.isFile

        if (sources.isEmpty() && !hasLocalManifest) {
            return AeginUpdateCheckResult(
                updateAvailable = false,
                currentVersion = currentVersion,
                error = "No dedicated download host, Cluster Lead, or local updates/manifest.json configured."
            )
        }

        var lastError = ""
        for ((sourceLabel, url, token) in sources) {
            try {
                val raw = httpGetText(url, token)
                val manifest = AeginUpdateVerifier.parseManifest(raw)
                val sigOk = if (!trustedPublicKeyBase64.isNullOrBlank()) {
                    AeginUpdateVerifier.verifyManifestSignature(manifest, trustedPublicKeyBase64)
                } else {
                    false
                }
                if (!trustedPublicKeyBase64.isNullOrBlank() && !sigOk) {
                    lastError = "Rejected untrusted update manifest from $sourceLabel (invalid Ed25519 signature)."
                    continue
                }
                val isNewer = AeginUpdateVerifier.compareSemVer(manifest.version, currentVersion) > 0
                val matchingArtifact = manifest.artifacts.firstOrNull {
                    it.platform.equals(platformKey, ignoreCase = true)
                }
                return AeginUpdateCheckResult(
                    updateAvailable = isNewer && matchingArtifact != null,
                    currentVersion = currentVersion,
                    latestVersion = manifest.version,
                    source = sourceLabel,
                    releaseNotes = manifest.releaseNotes,
                    signatureVerified = sigOk,
                    artifact = matchingArtifact
                )
            } catch (e: Exception) {
                lastError = "${sourceLabel}: ${e.message ?: "fetch failed"}"
            }
        }

        if (hasLocalManifest && localManifestFile != null) {
            try {
                val manifest = AeginUpdateVerifier.parseManifest(localManifestFile.readText(Charsets.UTF_8))
                val sigOk = if (!trustedPublicKeyBase64.isNullOrBlank()) {
                    AeginUpdateVerifier.verifyManifestSignature(manifest, trustedPublicKeyBase64)
                } else {
                    false
                }
                if (trustedPublicKeyBase64.isNullOrBlank() || sigOk) {
                    val isNewer = AeginUpdateVerifier.compareSemVer(manifest.version, currentVersion) > 0
                    val matchingArtifact = manifest.artifacts.firstOrNull {
                        it.platform.equals(platformKey, ignoreCase = true)
                    }
                    return AeginUpdateCheckResult(
                        updateAvailable = isNewer && matchingArtifact != null,
                        currentVersion = currentVersion,
                        latestVersion = manifest.version,
                        source = "local-downloads",
                        releaseNotes = manifest.releaseNotes,
                        signatureVerified = sigOk,
                        artifact = matchingArtifact
                    )
                }
                lastError = "Rejected untrusted local update manifest (invalid Ed25519 signature)."
            } catch (e: Exception) {
                lastError = "local-downloads: ${e.message ?: "parse failed"}"
            }
        }

        return AeginUpdateCheckResult(
            updateAvailable = false,
            currentVersion = currentVersion,
            error = lastError
        )
    }

    fun downloadAndVerifyArtifact(
        artifact: AeginUpdateArtifact,
        destinationFile: File,
        clusterToken: String? = null
    ): File {
        require(artifact.downloadUrl.isNotBlank()) { "Artifact downloadUrl must not be blank." }
        destinationFile.parentFile?.mkdirs()
        val tempFile = File(destinationFile.parentFile, "${destinationFile.name}.part")
        try {
            val conn = (URL(artifact.downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 30_000
                if (!clusterToken.isNullOrBlank()) {
                    setRequestProperty("X-Reveila-Cluster-Token", clusterToken.trim())
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code downloading ${artifact.fileName}")
            }
            conn.inputStream.use { input ->
                tempFile.outputStream().use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            if (!AeginUpdateVerifier.verifyArtifactChecksum(tempFile, artifact.sha256)) {
                tempFile.delete()
                throw SecurityException("SHA-256 checksum mismatch for ${artifact.fileName}; aborted.")
            }
            if (destinationFile.exists()) destinationFile.delete()
            if (!tempFile.renameTo(destinationFile)) {
                tempFile.copyTo(destinationFile, overwrite = true)
                tempFile.delete()
            }
            return destinationFile
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }
}

private fun httpGetText(url: String, clusterToken: String?): String {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 8_000
        readTimeout = 15_000
        if (!clusterToken.isNullOrBlank()) {
            setRequestProperty("X-Reveila-Cluster-Token", clusterToken.trim())
        }
    }
    val code = conn.responseCode
    if (code !in 200..299) {
        throw IllegalStateException("HTTP $code from $url")
    }
    return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
}
