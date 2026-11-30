package com.reveila.aegin.updates

import com.reveila.aegin.cluster.DesktopClusterHttpServer
import com.reveila.system.Reveila
import com.reveila.system.Subject
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ClusterPatchServerTest {

    @Test
    fun testSignedManifestLanMirrorAndVerifiedDownload() {
        val tempRoot = Files.createTempDirectory("aegin-patch-test").toFile()
        val updatesDir = File(tempRoot, "updates").apply { mkdirs() }
        val downloadDir = File(tempRoot, "downloads").apply { mkdirs() }

        // 1. Create a test binary artifact & compute SHA-256
        val artifactFile = File(updatesDir, "Aegin-1.2.0-windows-x64.msi")
        artifactFile.writeText("REVEILA-SIGNED-INSTALLER-PAYLOAD-V1.2.0", Charsets.UTF_8)
        val expectedSha = AeginUpdateVerifier.computeFileSha256(artifactFile)

        // 2. Generate ephemeral Ed25519 signing keypair and sign manifest
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val pubKeyB64 = Base64.getEncoder().encodeToString(kp.public.encoded)

        val unsignedManifest = AeginUpdateManifest(
            version = "1.2.0",
            channel = "stable",
            releasedAt = "2026-11-30T00:00:00Z",
            releaseNotes = "Embedded browser and security update",
            artifacts = listOf(
                AeginUpdateArtifact(
                    platform = "windows-x64",
                    fileName = artifactFile.name,
                    downloadUrl = "https://github.com/reveila/aegin/releases/download/v1.2.0/${artifactFile.name}",
                    sha256 = expectedSha,
                    sizeBytes = artifactFile.length()
                )
            )
        )
        val signedManifest = AeginUpdateVerifier.signManifest(unsignedManifest, kp.private)
        assertTrue(AeginUpdateVerifier.verifyManifestSignature(signedManifest, pubKeyB64))

        // Verify tampering invalidates Ed25519 signature
        val tampered = signedManifest.copy(version = "9.9.9")
        assertFalse(AeginUpdateVerifier.verifyManifestSignature(tampered, pubKeyB64))

        // 3. Stage signed manifest in Cluster Lead patch repository
        val repo = ClusterPatchRepository(updatesDir)
        assertTrue(repo.stageManifestAndVerifyArtifacts(signedManifest, pubKeyB64))

        // 4. Start DesktopClusterHttpServer on an ephemeral port with a cluster token
        val freePort = ServerSocket(0).use { it.localPort }
        val token = "test-cluster-secret-42"
        val server = DesktopClusterHttpServer(Reveila(), Subject(), repo)
        server.start(port = freePort, secret = token)

        try {
            val leadUrl = "http://127.0.0.1:$freePort"

            // 5. Client checks Cluster Lead for update — LAN URL rewrite preserves upstream Ed25519 signature!
            val check = AeginUpdateClient.checkForUpdate(
                currentVersion = "1.0.0",
                platformKey = "windows-x64",
                clusterLeadUrl = leadUrl,
                clusterToken = token,
                trustedPublicKeyBase64 = pubKeyB64
            )
            assertTrue(check.updateAvailable, "Expected updateAvailable=true, got: $check")
            assertTrue(check.signatureVerified)
            assertEquals("cluster-lead", check.source)
            assertEquals("1.2.0", check.latestVersion)
            val art = check.artifact
            assertNotNull(art)
            assertTrue(art.downloadUrl.startsWith(leadUrl), "Expected LAN rewritten URL, got: ${art.downloadUrl}")

            // 6. Download artifact from Cluster Lead & verify SHA-256
            val downloaded = AeginUpdateClient.downloadAndVerifyArtifact(
                artifact = art,
                destinationFile = File(downloadDir, art.fileName),
                clusterToken = token
            )
            assertTrue(downloaded.exists())
            assertTrue(AeginUpdateVerifier.verifyArtifactChecksum(downloaded, expectedSha))

            // 7. Reject path traversal attempts
            val badConn = (URL("$leadUrl/api/cluster/updates/files/..%2Fsecret.txt").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("X-Reveila-Cluster-Token", token)
            }
            assertTrue(badConn.responseCode in listOf(400, 404))
        } finally {
            server.stop()
            tempRoot.deleteRecursively()
        }
    }
}
