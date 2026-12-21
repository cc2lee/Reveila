package com.reveila.server.ktor

import com.reveila.safety.LicenseManager
import com.reveila.safety.LicenseSigner
import com.reveila.server.ktor.marketplace.GooglePlayReceiptVerifier
import com.reveila.server.ktor.marketplace.LiveStripeBillingGateway
import com.reveila.server.ktor.marketplace.MarketplaceConfig
import com.reveila.server.ktor.marketplace.MarketplaceService
import com.reveila.server.ktor.marketplace.S3V4SkillPresigner
import com.reveila.server.ktor.marketplace.SupportTicketNotifier
import com.reveila.server.ktor.marketplace.VerifiedPlayPurchase
import com.reveila.server.ktor.marketplace.registerMarketplaceRoutes
import com.reveila.skills.SkillCryptoVerifier
import com.reveila.skills.SkillHttpToolSpec
import com.reveila.skills.SkillManifest
import com.reveila.skills.SkillPackageBundle
import com.reveila.util.json.JsonUtil
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.jackson.jackson
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class MarketplaceRoutesTest {

    private fun computeStripeSigHeader(payload: String, secret: String, timestamp: Long = 1700000000L): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        val hex = mac.doFinal("$timestamp.$payload".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "t=$timestamp,v1=$hex"
    }

    @Test
    fun fullLifecyclePlayBillingRtdnStripeSyncSkillsCdnCommunityAndSupport() = testApplication {
        val tmpDir = Files.createTempDirectory("reveila-marketplace-test").toFile()
        val kp = LicenseSigner.generateEcdsaP256KeyPair()
        val stripeSecret = "whsec_test_reveila_123"
        val dispatchedTickets = mutableListOf<Map<String, Any?>>()

        val fakePlayVerifier = object : GooglePlayReceiptVerifier {
            var activeSub = true
            override fun verifySubscription(packageName: String, productId: String, purchaseToken: String): VerifiedPlayPurchase {
                return VerifiedPlayPurchase(
                    valid = true,
                    isSubscription = true,
                    productId = productId.ifBlank { MarketplaceService.SKU_SUPPORT_MONTHLY },
                    purchaseToken = purchaseToken,
                    orderId = "GPA.1234-5678",
                    active = activeSub,
                    expiresAtSec = Instant.now().epochSecond + 30L * 24 * 3600,
                    reason = if (activeSub) "SUBSCRIPTION_STATE_ACTIVE" else "SUBSCRIPTION_STATE_EXPIRED"
                )
            }

            override fun verifyOneTimeProduct(packageName: String, productId: String, purchaseToken: String): VerifiedPlayPurchase {
                return VerifiedPlayPurchase(
                    valid = true,
                    isSubscription = false,
                    productId = productId,
                    purchaseToken = purchaseToken,
                    orderId = "GPA.SKILL-0001",
                    active = true,
                    reason = "PURCHASED"
                )
            }
        }

        val config = MarketplaceConfig(
            publicBaseUrl = "https://api.reveila.com",
            dataDir = tmpDir,
            licensePrivateKeyBase64 = kp.privateKeyPkcs8Base64,
            licensePublicKeyBase64 = kp.publicKeyX509Base64,
            googlePlayPackageName = "com.reveila.aegin",
            googlePlayServiceAccountJson = null,
            stripeSecretKey = null,
            stripeWebhookSecret = stripeSecret,
            stripeSuccessUrl = "https://reveila.com/success",
            stripeCancelUrl = "https://reveila.com/cancel",
            r2Endpoint = "https://account123.r2.cloudflarestorage.com",
            r2Bucket = "reveila-skills",
            r2AccessKeyId = "AKIA_TEST",
            r2SecretAccessKey = "SECRET_TEST",
            r2Region = "auto",
            supportWebhookUrl = null
        )

        val service = MarketplaceService(
            config = config,
            playVerifier = fakePlayVerifier,
            stripeGateway = LiveStripeBillingGateway(null, stripeSecret),
            storagePresigner = S3V4SkillPresigner(
                endpoint = config.r2Endpoint!!,
                bucket = config.r2Bucket!!,
                accessKeyId = config.r2AccessKeyId!!,
                secretAccessKey = config.r2SecretAccessKey!!
            ),
            supportNotifier = object : SupportTicketNotifier {
                override fun notify(ticket: Map<String, Any?>) {
                    dispatchedTickets.add(ticket)
                }
            }
        )

        application {
            install(ContentNegotiation) { jackson() }
            routing {
                registerMarketplaceRoutes(
                    service = service,
                    requireAdmin = { true }
                )
            }
        }

        try {
            // 1. Fetch catalog
            val catalogResp = client.get("/v1/skills/catalog")
            assertEquals(HttpStatusCode.OK, catalogResp.status)
            val catalogMap = JsonUtil.parseJsonStringToMap(catalogResp.bodyAsText())
            val skills = catalogMap["skills"] as List<*>
            assertTrue(skills.size >= 6)

            // 2. Paid skill blocked before purchase (403); free skill succeeds (200)
            val unpaidDownload = client.get("/v1/skills/job_hunter/download")
            assertEquals(HttpStatusCode.Forbidden, unpaidDownload.status)

            val freeDownload = client.get("/v1/skills/open_meteo_weather/download")
            assertEquals(HttpStatusCode.OK, freeDownload.status)
            val freeDlMap = JsonUtil.parseJsonStringToMap(freeDownload.bodyAsText())
            val freePresigned = freeDlMap["presignedUrl"]?.toString().orEmpty()
            assertTrue(freePresigned.contains("X-Amz-Signature="))
            assertTrue(freePresigned.contains("reveila-skills/skills/open_meteo_weather/1.0.0/open_meteo_weather.rskill.json"))

            // 3. Verify Google Play one-time skill purchase -> mints signed RVL1 token -> unlocks download
            val playSkillResp = client.post("/v1/billing/google-play/verify") {
                contentType(ContentType.Application.Json)
                setBody(
                    JsonUtil.toJsonString(
                        mapOf(
                            "deviceId" to "phone-s23",
                            "productId" to "skill_job_hunter",
                            "purchaseToken" to "tok_skill_001",
                            "isSubscription" to false
                        )
                    )
                )
            }
            assertEquals(HttpStatusCode.OK, playSkillResp.status)
            val skillVerifyMap = JsonUtil.parseJsonStringToMap(playSkillResp.bodyAsText())
            val skillToken = skillVerifyMap["licenseToken"]?.toString().orEmpty()
            assertTrue(skillToken.startsWith("RVL1."))

            val paidDownload = client.get("/v1/skills/job_hunter/download") {
                header(HttpHeaders.Authorization, "Bearer $skillToken")
            }
            assertEquals(HttpStatusCode.OK, paidDownload.status)
            val paidDlMap = JsonUtil.parseJsonStringToMap(paidDownload.bodyAsText())
            assertTrue(paidDlMap["signatureBase64"].toString().isNotBlank())

            // 4. Priority Support ticket rejected without Support Plan (403)
            val ticketDenied = client.post("/v1/support/tickets") {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Authorization, "Bearer $skillToken")
                setBody(JsonUtil.toJsonString(mapOf("subject" to "Need help", "message" to "Test")))
            }
            assertEquals(HttpStatusCode.Forbidden, ticketDenied.status)

            // 5. Stripe webhook grants Support Plan on Desktop -> link phone & desktop to same email -> both get Support + Skills!
            val stripePayload = JsonUtil.toJsonString(
                mapOf(
                    "type" to "checkout.session.completed",
                    "data" to mapOf(
                        "object" to mapOf(
                            "client_reference_id" to "alice@reveila.com",
                            "metadata" to mapOf(
                                "deviceId" to "desktop-win",
                                "accountId" to "alice@reveila.com",
                                "productId" to MarketplaceService.SKU_SUPPORT_ANNUAL
                            )
                        )
                    )
                )
            )
            val stripeResp = client.post("/v1/billing/stripe/webhook") {
                contentType(ContentType.Application.Json)
                header("Stripe-Signature", computeStripeSigHeader(stripePayload, stripeSecret))
                setBody(stripePayload)
            }
            assertEquals(HttpStatusCode.OK, stripeResp.status)

            val linkResp = client.post("/v1/entitlements/link-account") {
                contentType(ContentType.Application.Json)
                setBody(JsonUtil.toJsonString(mapOf("deviceId" to "phone-s23", "accountId" to "alice@reveila.com")))
            }
            assertEquals(HttpStatusCode.OK, linkResp.status)
            val linkedMap = JsonUtil.parseJsonStringToMap(linkResp.bodyAsText())
            assertEquals(true, linkedMap["hasSupportPriority"])
            assertEquals(listOf("job_hunter"), linkedMap["ownedSkills"])
            val mergedToken = linkedMap["licenseToken"].toString()

            // Verify merged token offline via LicenseManager
            val lm = LicenseManager(publicKeyBase64 = kp.publicKeyX509Base64, enforceLicenseGating = true)
            assertTrue(lm.installLicenseKey(mergedToken).valid)
            assertTrue(lm.hasSupportPriority())
            assertTrue(lm.hasSkill("job_hunter"))

            // 6. Priority Support ticket now succeeds (201) and strips sensitive keys from diagnostics
            val ticketOk = client.post("/v1/support/tickets") {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Authorization, "Bearer $mergedToken")
                setBody(
                    JsonUtil.toJsonString(
                        mapOf(
                            "subject" to "Sync issue",
                            "message" to "Please check diagnostic log",
                            "contactEmail" to "alice@reveila.com",
                            "diagnostics" to mapOf(
                                "appVersion" to "1.0.0",
                                "apiKey" to "MUST_BE_STRIPPED"
                            )
                        )
                    )
                )
            }
            assertEquals(HttpStatusCode.Created, ticketOk.status)
            assertEquals(1, dispatchedTickets.size)
            val diag = dispatchedTickets.first()["diagnostics"] as Map<*, *>
            assertEquals("1.0.0", diag["appVersion"])
            assertFalse(diag.containsKey("apiKey"))

            // 7. Google Play RTDN refund revokes one-time skill
            val rtdnInner = JsonUtil.toJsonString(
                mapOf(
                    "oneTimeProductNotification" to mapOf(
                        "notificationType" to 2, // CANCELED / refunded
                        "purchaseToken" to "tok_skill_001",
                        "sku" to "skill_job_hunter"
                    )
                )
            )
            val rtdnResp = client.post("/v1/billing/google-play/rtdn") {
                contentType(ContentType.Application.Json)
                setBody(
                    JsonUtil.toJsonString(
                        mapOf("message" to mapOf("data" to Base64.getEncoder().encodeToString(rtdnInner.toByteArray())))
                    )
                )
            }
            assertEquals(HttpStatusCode.OK, rtdnResp.status)
            val refreshed = JsonUtil.parseJsonStringToMap(
                client.post("/v1/entitlements/refresh") {
                    contentType(ContentType.Application.Json)
                    setBody(JsonUtil.toJsonString(mapOf("deviceId" to "phone-s23")))
                }.bodyAsText()
            )
            assertEquals(emptyList<String>(), refreshed["ownedSkills"])

            // 8. Phase 3 Community Skill submission + automated audit + Reveila countersign publish
            val commBundle = SkillPackageBundle(
                manifest = SkillManifest(
                    skillId = "hackernews_digest",
                    name = "Hacker News Digest",
                    version = "1.0.0",
                    publisher = "Community Dev",
                    description = "Fetches top Hacker News stories.",
                    isFree = true,
                    permissions = listOf("HTTPS access to hacker-news.firebaseio.com")
                ),
                httpTools = listOf(
                    SkillHttpToolSpec(
                        name = "hn_top_stories",
                        description = "Get top Hacker News story IDs",
                        urlTemplate = "https://hacker-news.firebaseio.com/v0/topstories.json"
                    )
                )
            )
            val subResp = client.post("/v1/skills/submit") {
                contentType(ContentType.Application.Json)
                setBody(JsonUtil.toJsonString(mapOf("bundleJson" to commBundle.toJson(), "submitterEmail" to "dev@example.com")))
            }
            assertEquals(HttpStatusCode.Created, subResp.status)
            val subId = JsonUtil.parseJsonStringToMap(subResp.bodyAsText())["submissionId"].toString()
            assertNotNull(subId)

            val approveResp = client.post("/v1/skills/submissions/$subId/approve")
            assertEquals(HttpStatusCode.OK, approveResp.status)

            // Verify newly countersigned community skill is now in live catalog and signature verifies!
            val commDl = client.get("/v1/skills/hackernews_digest/download")
            assertEquals(HttpStatusCode.OK, commDl.status)
            val commDlMap = JsonUtil.parseJsonStringToMap(commDl.bodyAsText())
            @Suppress("UNCHECKED_CAST")
            val publishedBundle = SkillPackageBundle.fromMap(commDlMap["bundle"] as Map<String, Any?>)!!
            assertTrue(SkillCryptoVerifier.verifyBundleSignature(publishedBundle, kp.publicKeyX509Base64))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
