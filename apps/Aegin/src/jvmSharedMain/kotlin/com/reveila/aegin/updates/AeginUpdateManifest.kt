package com.reveila.aegin.updates

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

@Serializable
data class AeginUpdateArtifact(
    val platform: String,
    val fileName: String,
    val downloadUrl: String = "",
    val sha256: String,
    val sizeBytes: Long = 0L
)

@Serializable
data class AeginUpdateManifest(
    val version: String,
    val channel: String = "stable",
    val releasedAt: String = "",
    val releaseNotes: String = "",
    val minRequiredVersion: String = "1.0.0",
    val artifacts: List<AeginUpdateArtifact> = emptyList(),
    val signatureEd25519Base64: String = ""
)

@Serializable
data class AeginUpdateCheckResult(
    val updateAvailable: Boolean = false,
    val currentVersion: String = "",
    val latestVersion: String = "",
    val source: String = "",
    val releaseNotes: String = "",
    val signatureVerified: Boolean = false,
    val artifact: AeginUpdateArtifact? = null,
    val error: String = ""
)

/**
 * Cryptographic verification (Ed25519 + SHA-256) and semantic version comparison
 * for Aegin Desktop, Mobile, and Headless Server patch manifests.
 */
object AeginUpdateVerifier {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun parseManifest(rawJson: String): AeginUpdateManifest =
        json.decodeFromString(AeginUpdateManifest.serializer(), rawJson)

    fun encodeManifest(manifest: AeginUpdateManifest): String =
        json.encodeToString(AeginUpdateManifest.serializer(), manifest)

    /**
     * Produces a deterministic signing payload over release metadata and artifact SHA-256 hashes.
     * Deliberately excludes [AeginUpdateArtifact.downloadUrl] so a Cluster Lead mirror can
     * rewrite download URLs to LAN addresses without invalidating Reveila's upstream signature.
     */
    fun canonicalSigningPayload(manifest: AeginUpdateManifest): ByteArray {
        val sortedArtifacts = manifest.artifacts
            .sortedWith(compareBy({ it.platform }, { it.fileName }))
            .joinToString("\n") { a ->
                "${a.platform.trim()}|${a.fileName.trim()}|${a.sha256.trim().lowercase()}|${a.sizeBytes}"
            }
        val canonical = buildString {
            append("aegin-update-v1\n")
            append("version=").append(manifest.version.trim()).append('\n')
            append("channel=").append(manifest.channel.trim()).append('\n')
            append("releasedAt=").append(manifest.releasedAt.trim()).append('\n')
            append("minRequiredVersion=").append(manifest.minRequiredVersion.trim()).append('\n')
            append(sortedArtifacts)
        }
        return canonical.toByteArray(Charsets.UTF_8)
    }

    fun signManifest(manifest: AeginUpdateManifest, privateKey: PrivateKey): AeginUpdateManifest {
        val sig = Signature.getInstance("Ed25519")
        sig.initSign(privateKey)
        sig.update(canonicalSigningPayload(manifest))
        val encoded = Base64.getEncoder().encodeToString(sig.sign())
        return manifest.copy(signatureEd25519Base64 = encoded)
    }

    fun verifyManifestSignature(manifest: AeginUpdateManifest, publicKeyBase64: String): Boolean {
        val sigB64 = manifest.signatureEd25519Base64.trim()
        val keyB64 = publicKeyBase64.trim()
        if (sigB64.isEmpty() || keyB64.isEmpty()) return false
        return runCatching {
            val keyBytes = Base64.getDecoder().decode(keyB64)
            val pubKey: PublicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(keyBytes))
            val sigBytes = Base64.getDecoder().decode(sigB64)
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(pubKey)
            verifier.update(canonicalSigningPayload(manifest))
            verifier.verify(sigBytes)
        }.getOrDefault(false)
    }

    fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verifyArtifactChecksum(file: File, expectedSha256: String): Boolean {
        if (!file.exists() || !file.isFile) return false
        val expected = expectedSha256.trim().lowercase()
        if (expected.length != 64) return false
        return computeFileSha256(file).equals(expected, ignoreCase = true)
    }

    fun compareSemVer(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isSafeArtifactFileName(fileName: String): Boolean {
        val clean = fileName.trim()
        if (clean.isEmpty() || clean.length > 180) return false
        if (clean.contains("..") || clean.contains('/') || clean.contains('\\') || clean.contains('\u0000')) {
            return false
        }
        return clean.all { it.isLetterOrDigit() || it in setOf('.', '-', '_') }
    }

    fun currentJvmPlatformKey(): String {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        val isArm = arch.contains("aarch64") || arch.contains("arm")
        return when {
            os.contains("win") -> if (isArm) "windows-arm64" else "windows-x64"
            os.contains("mac") -> if (isArm) "macos-arm64" else "macos-x64"
            else -> if (isArm) "linux-arm64" else "linux-x64"
        }
    }
}
