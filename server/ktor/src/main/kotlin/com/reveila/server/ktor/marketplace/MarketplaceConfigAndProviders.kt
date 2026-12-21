package com.reveila.server.ktor.marketplace

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.reveila.safety.LicenseSigner
import com.reveila.util.json.JsonUtil
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Date
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private val log = LoggerFactory.getLogger("MarketplaceProviders")

data class MarketplaceConfig(
    val publicBaseUrl: String,
    val dataDir: File,
    val licensePrivateKeyBase64: String,
    val licensePublicKeyBase64: String,
    val googlePlayPackageName: String,
    val googlePlayServiceAccountJson: String?,
    val stripeSecretKey: String?,
    val stripeWebhookSecret: String?,
    val stripeSuccessUrl: String,
    val stripeCancelUrl: String,
    val r2Endpoint: String?,
    val r2Bucket: String?,
    val r2AccessKeyId: String?,
    val r2SecretAccessKey: String?,
    val r2Region: String = "auto",
    val supportWebhookUrl: String?
) {
    val hasR2Storage: Boolean
        get() = !r2Endpoint.isNullOrBlank() && !r2Bucket.isNullOrBlank() &&
            !r2AccessKeyId.isNullOrBlank() && !r2SecretAccessKey.isNullOrBlank()

    companion object {
        fun fromEnv(systemHomeDir: File): MarketplaceConfig {
            fun env(name: String, default: String? = null): String? =
                System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: System.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: default

            val dataDir = File(env("MARKETPLACE_DATA_DIR") ?: File(systemHomeDir, "marketplace").absolutePath)
            if (!dataDir.exists()) dataDir.mkdirs()

            // Load or generate persistent ECDSA P-256 signing keypair for RVL1 tokens & .rskill bundles
            val keyFile = File(dataDir, "signing-keypair.json")
            var privKey = env("REVEILA_LICENSE_PRIVATE_KEY")
            var pubKey = env("REVEILA_LICENSE_PUBLIC_KEY")
            if (privKey.isNullOrBlank() || pubKey.isNullOrBlank()) {
                if (keyFile.exists()) {
                    runCatching {
                        val map = JsonUtil.parseJsonStringToMap(keyFile.readText())
                        privKey = map["privateKeyPkcs8Base64"]?.toString()
                        pubKey = map["publicKeyX509Base64"]?.toString()
                    }
                }
            }
            if (privKey.isNullOrBlank() || pubKey.isNullOrBlank()) {
                val kp = LicenseSigner.generateEcdsaP256KeyPair()
                privKey = kp.privateKeyPkcs8Base64
                pubKey = kp.publicKeyX509Base64
                runCatching {
                    keyFile.writeText(
                        JsonUtil.toPrettyJsonString(
                            mapOf(
                                "privateKeyPkcs8Base64" to privKey,
                                "publicKeyX509Base64" to pubKey
                            )
                        )
                    )
                }
                log.info("Generated development ECDSA P-256 signing keypair at ${keyFile.absolutePath}. Set REVEILA_LICENSE_PRIVATE_KEY / REVEILA_LICENSE_PUBLIC_KEY in production.")
            }

            return MarketplaceConfig(
                publicBaseUrl = (env("REVEILA_MARKETPLACE_BASE_URL", "http://localhost:8080")!!).trimEnd('/'),
                dataDir = dataDir,
                licensePrivateKeyBase64 = privKey!!,
                licensePublicKeyBase64 = pubKey!!,
                googlePlayPackageName = env("GOOGLE_PLAY_PACKAGE_NAME", "com.reveila.aegin")!!,
                googlePlayServiceAccountJson = env("GOOGLE_PLAY_SERVICE_ACCOUNT_JSON"),
                stripeSecretKey = env("STRIPE_SECRET_KEY"),
                stripeWebhookSecret = env("STRIPE_WEBHOOK_SECRET"),
                stripeSuccessUrl = env("STRIPE_SUCCESS_URL", "https://reveila.com/aegin/checkout-success")!!,
                stripeCancelUrl = env("STRIPE_CANCEL_URL", "https://reveila.com/aegin/checkout-cancel")!!,
                r2Endpoint = env("R2_ENDPOINT"),
                r2Bucket = env("R2_BUCKET"),
                r2AccessKeyId = env("R2_ACCESS_KEY_ID"),
                r2SecretAccessKey = env("R2_SECRET_ACCESS_KEY"),
                r2Region = env("R2_REGION", "auto")!!,
                supportWebhookUrl = env("SUPPORT_WEBHOOK_URL")
            )
        }
    }
}

data class VerifiedPlayPurchase(
    val valid: Boolean,
    val isSubscription: Boolean,
    val productId: String,
    val purchaseToken: String,
    val orderId: String = "",
    val active: Boolean = false,
    val expiresAtSec: Long = 0L,
    val obfuscatedAccountId: String = "",
    val reason: String = ""
)

interface GooglePlayReceiptVerifier {
    fun verifySubscription(packageName: String, productId: String, purchaseToken: String): VerifiedPlayPurchase
    fun verifyOneTimeProduct(packageName: String, productId: String, purchaseToken: String): VerifiedPlayPurchase
}

/**
 * Production Google Play Developer API v3 verifier using Service Account RS256 OAuth2 JWT exchange.
 * When `serviceAccountJson` is not configured (local dev), rejects unknown tokens unless prefixed with `dev_test_`.
 */
class LiveGooglePlayReceiptVerifier(
    private val serviceAccountJson: String?,
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
) : GooglePlayReceiptVerifier {

    @Volatile
    private var cachedAccessToken: String? = null
    @Volatile
    private var cachedTokenExpiresAtMs: Long = 0L

    override fun verifySubscription(packageName: String, productId: String, purchaseToken: String): VerifiedPlayPurchase {
        if (serviceAccountJson.isNullOrBlank()) {
            return verifyDevFallback(isSubscription = true, productId = productId, purchaseToken = purchaseToken)
        }
        return try {
            val accessToken = fetchOAuthAccessToken(serviceAccountJson)
            val encodedPkg = URLEncoder.encode(packageName, StandardCharsets.UTF_8)
            val encodedTok = URLEncoder.encode(purchaseToken, StandardCharsets.UTF_8)
            val url = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$encodedPkg/purchases/subscriptionsv2/tokens/$encodedTok"
            val req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer $accessToken")
                .GET()
                .timeout(Duration.ofSeconds(15))
                .build()
            val resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (resp.statusCode() !in 200..299) {
                return VerifiedPlayPurchase(
                    valid = false,
                    isSubscription = true,
                    productId = productId,
                    purchaseToken = purchaseToken,
                    reason = "Google Play API returned HTTP ${resp.statusCode()}"
                )
            }
            val map = JsonUtil.parseJsonStringToMap(resp.body())
            val state = map["subscriptionState"]?.toString().orEmpty()
            val active = state in setOf(
                "SUBSCRIPTION_STATE_ACTIVE",
                "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"
            )
            val lineItems = map["lineItems"] as? List<*>
            val firstItem = lineItems?.firstOrNull() as? Map<*, *>
            val expiryIso = firstItem?.get("expiryTime")?.toString().orEmpty()
            val expiresSec = runCatching { Instant.parse(expiryIso).epochSecond }.getOrDefault(0L)
            val resolvedProductId = firstItem?.get("productId")?.toString()?.takeIf { it.isNotBlank() } ?: productId
            val orderId = map["latestOrderId"]?.toString().orEmpty()
            val extIds = map["externalAccountIdentifiers"] as? Map<*, *>
            val obfAccountId = extIds?.get("obfuscatedExternalAccountId")?.toString().orEmpty()

            VerifiedPlayPurchase(
                valid = true,
                isSubscription = true,
                productId = resolvedProductId,
                purchaseToken = purchaseToken,
                orderId = orderId,
                active = active,
                expiresAtSec = expiresSec,
                obfuscatedAccountId = obfAccountId,
                reason = state.ifBlank { "VERIFIED" }
            )
        } catch (e: Exception) {
            log.warn("Google Play subscription verification failed: ${e.message}")
            VerifiedPlayPurchase(
                valid = false,
                isSubscription = true,
                productId = productId,
                purchaseToken = purchaseToken,
                reason = "Verification error: ${e.message}"
            )
        }
    }

    override fun verifyOneTimeProduct(packageName: String, productId: String, purchaseToken: String): VerifiedPlayPurchase {
        if (serviceAccountJson.isNullOrBlank()) {
            return verifyDevFallback(isSubscription = false, productId = productId, purchaseToken = purchaseToken)
        }
        return try {
            val accessToken = fetchOAuthAccessToken(serviceAccountJson)
            val encodedPkg = URLEncoder.encode(packageName, StandardCharsets.UTF_8)
            val encodedProd = URLEncoder.encode(productId, StandardCharsets.UTF_8)
            val encodedTok = URLEncoder.encode(purchaseToken, StandardCharsets.UTF_8)
            val url = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$encodedPkg/purchases/products/$encodedProd/tokens/$encodedTok"
            val req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer $accessToken")
                .GET()
                .timeout(Duration.ofSeconds(15))
                .build()
            val resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (resp.statusCode() !in 200..299) {
                return VerifiedPlayPurchase(
                    valid = false,
                    isSubscription = false,
                    productId = productId,
                    purchaseToken = purchaseToken,
                    reason = "Google Play API returned HTTP ${resp.statusCode()}"
                )
            }
            val map = JsonUtil.parseJsonStringToMap(resp.body())
            val purchaseState = (map["purchaseState"] as? Number)?.toInt() ?: -1
            // 0 = Purchased, 1 = Canceled, 2 = Pending
            val active = purchaseState == 0
            val orderId = map["orderId"]?.toString().orEmpty()
            val obfAccountId = map["obfuscatedExternalAccountId"]?.toString().orEmpty()
            VerifiedPlayPurchase(
                valid = true,
                isSubscription = false,
                productId = productId,
                purchaseToken = purchaseToken,
                orderId = orderId,
                active = active,
                expiresAtSec = 0L,
                obfuscatedAccountId = obfAccountId,
                reason = if (active) "PURCHASED" else "STATE_$purchaseState"
            )
        } catch (e: Exception) {
            log.warn("Google Play product verification failed: ${e.message}")
            VerifiedPlayPurchase(
                valid = false,
                isSubscription = false,
                productId = productId,
                purchaseToken = purchaseToken,
                reason = "Verification error: ${e.message}"
            )
        }
    }

    private fun verifyDevFallback(isSubscription: Boolean, productId: String, purchaseToken: String): VerifiedPlayPurchase {
        if (!purchaseToken.startsWith("dev_test_")) {
            return VerifiedPlayPurchase(
                valid = false,
                isSubscription = isSubscription,
                productId = productId,
                purchaseToken = purchaseToken,
                reason = "GOOGLE_PLAY_SERVICE_ACCOUNT_JSON is not configured on this server."
            )
        }
        val nowSec = Instant.now().epochSecond
        return VerifiedPlayPurchase(
            valid = true,
            isSubscription = isSubscription,
            productId = productId,
            purchaseToken = purchaseToken,
            orderId = "DEV-${purchaseToken.takeLast(8)}",
            active = true,
            expiresAtSec = if (isSubscription) nowSec + 30L * 24 * 3600 else 0L,
            reason = "DEV_SANDBOX_VERIFIED"
        )
    }

    private fun fetchOAuthAccessToken(saJson: String): String {
        val nowMs = System.currentTimeMillis()
        val existing = cachedAccessToken
        if (existing != null && nowMs < cachedTokenExpiresAtMs - 60_000L) {
            return existing
        }
        val sa = JsonUtil.parseJsonStringToMap(saJson)
        val clientEmail = sa["client_email"]?.toString()
            ?: throw IllegalStateException("Service account JSON missing client_email")
        val privateKeyPem = sa["private_key"]?.toString()
            ?: throw IllegalStateException("Service account JSON missing private_key")
        val tokenUri = sa["token_uri"]?.toString()?.takeIf { it.isNotBlank() }
            ?: "https://oauth2.googleapis.com/token"

        val pemClean = privateKeyPem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("\\n", "")
            .replace("\n", "")
            .replace("\r", "")
            .trim()
        val keySpec = PKCS8EncodedKeySpec(Base64.getDecoder().decode(pemClean))
        val rsaPriv = KeyFactory.getInstance("RSA").generatePrivate(keySpec) as RSAPrivateKey

        val nowSec = nowMs / 1000L
        val assertion = JWT.create()
            .withIssuer(clientEmail)
            .withSubject(clientEmail)
            .withAudience(tokenUri)
            .withClaim("scope", "https://www.googleapis.com/auth/androidpublisher")
            .withIssuedAt(Date(nowSec * 1000L))
            .withExpiresAt(Date((nowSec + 3600L) * 1000L))
            .sign(Algorithm.RSA256(null, rsaPriv))

        val form = "grant_type=${URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8)}" +
            "&assertion=${URLEncoder.encode(assertion, StandardCharsets.UTF_8)}"
        val req = HttpRequest.newBuilder(URI.create(tokenUri))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .timeout(Duration.ofSeconds(10))
            .build()
        val resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
        if (resp.statusCode() !in 200..299) {
            throw IllegalStateException("Google OAuth token exchange failed: HTTP ${resp.statusCode()}")
        }
        val map = JsonUtil.parseJsonStringToMap(resp.body())
        val token = map["access_token"]?.toString()
            ?: throw IllegalStateException("Google OAuth response missing access_token")
        val expiresIn = (map["expires_in"] as? Number)?.toLong() ?: 3600L
        cachedAccessToken = token
        cachedTokenExpiresAtMs = nowMs + expiresIn * 1000L
        return token
    }
}

data class StripeCheckoutResult(
    val ok: Boolean,
    val checkoutUrl: String = "",
    val sessionId: String = "",
    val error: String = ""
)

interface StripeBillingGateway {
    fun createCheckoutSession(
        priceId: String,
        mode: String,
        deviceId: String,
        accountId: String,
        productId: String,
        successUrl: String,
        cancelUrl: String
    ): StripeCheckoutResult

    fun verifyWebhookSignature(payload: String, signatureHeader: String?): Boolean
}

/**
 * Production Stripe REST & HMAC-SHA256 webhook verifier (no external Stripe SDK needed).
 */
class LiveStripeBillingGateway(
    private val secretKey: String?,
    private val webhookSecret: String?,
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
) : StripeBillingGateway {

    override fun createCheckoutSession(
        priceId: String,
        mode: String,
        deviceId: String,
        accountId: String,
        productId: String,
        successUrl: String,
        cancelUrl: String
    ): StripeCheckoutResult {
        if (secretKey.isNullOrBlank()) {
            return StripeCheckoutResult(
                ok = false,
                error = "STRIPE_SECRET_KEY is not configured on this server."
            )
        }
        return try {
            val formParams = listOf(
                "mode" to mode,
                "line_items[0][price]" to priceId,
                "line_items[0][quantity]" to "1",
                "success_url" to successUrl,
                "cancel_url" to cancelUrl,
                "client_reference_id" to accountId.ifBlank { deviceId },
                "metadata[deviceId]" to deviceId,
                "metadata[accountId]" to accountId,
                "metadata[productId]" to productId
            ).joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, StandardCharsets.UTF_8)}=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
            }
            val req = HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/checkout/sessions"))
                .header("Authorization", "Bearer $secretKey")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(formParams))
                .timeout(Duration.ofSeconds(15))
                .build()
            val resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            val map = JsonUtil.parseJsonStringToMap(resp.body())
            if (resp.statusCode() !in 200..299) {
                return StripeCheckoutResult(ok = false, error = "Stripe HTTP ${resp.statusCode()}: ${map["error"]}")
            }
            StripeCheckoutResult(
                ok = true,
                checkoutUrl = map["url"]?.toString().orEmpty(),
                sessionId = map["id"]?.toString().orEmpty()
            )
        } catch (e: Exception) {
            StripeCheckoutResult(ok = false, error = "Stripe request failed: ${e.message}")
        }
    }

    override fun verifyWebhookSignature(payload: String, signatureHeader: String?): Boolean {
        val secret = webhookSecret?.trim().orEmpty()
        if (secret.isEmpty()) return false
        val header = signatureHeader?.trim().orEmpty()
        if (header.isEmpty()) return false
        val parts = header.split(',').mapNotNull { entry ->
            val kv = entry.split('=', limit = 2)
            if (kv.size == 2) kv[0].trim() to kv[1].trim() else null
        }
        val timestamp = parts.firstOrNull { it.first == "t" }?.second ?: return false
        val v1Sigs = parts.filter { it.first == "v1" }.map { it.second }
        if (v1Sigs.isEmpty()) return false

        val signedPayload = "$timestamp.$payload"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        val computedHex = mac.doFinal(signedPayload.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return v1Sigs.any { constantTimeEquals(it, computedHex) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }
}

interface SkillStoragePresigner {
    fun generatePresignedGetUrl(objectKey: String, expiresInSeconds: Long = 300L): String?
}

/**
 * Pure Kotlin AWS Signature V4 pre-signed GET URL generator compatible with
 * Cloudflare R2, AWS S3, Backblaze B2, and MinIO.
 */
class S3V4SkillPresigner(
    private val endpoint: String,
    private val bucket: String,
    private val accessKeyId: String,
    private val secretAccessKey: String,
    private val region: String = "auto"
) : SkillStoragePresigner {

    companion object {
        private val AMZ_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        private val DATE_STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)
    }

    override fun generatePresignedGetUrl(objectKey: String, expiresInSeconds: Long): String {
        val now = Instant.now()
        val amzDate = AMZ_DATE_FMT.format(now)
        val dateStamp = DATE_STAMP_FMT.format(now)
        val cleanEndpoint = endpoint.trimEnd('/')
        val uri = URI.create(cleanEndpoint)
        val host = if (uri.port > 0) "${uri.host}:${uri.port}" else uri.host
        val cleanKey = objectKey.trimStart('/')
        val canonicalUri = "/$bucket/$cleanKey"
        val credentialScope = "$dateStamp/$region/s3/aws4_request"
        val credential = "$accessKeyId/$credentialScope"

        val queryParams = sortedMapOf(
            "X-Amz-Algorithm" to "AWS4-HMAC-SHA256",
            "X-Amz-Credential" to credential,
            "X-Amz-Date" to amzDate,
            "X-Amz-Expires" to expiresInSeconds.coerceIn(60L, 3600L).toString(),
            "X-Amz-SignedHeaders" to "host"
        )
        val canonicalQuery = queryParams.entries.joinToString("&") { (k, v) ->
            "${awsUrlEncode(k)}=${awsUrlEncode(v)}"
        }
        val canonicalHeaders = "host:$host\n"
        val canonicalRequest = "GET\n$canonicalUri\n$canonicalQuery\n$canonicalHeaders\nhost\nUNSIGNED-PAYLOAD"
        val canonicalRequestHash = sha256Hex(canonicalRequest)
        val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$credentialScope\n$canonicalRequestHash"

        val kDate = hmacSha256("AWS4$secretAccessKey".toByteArray(StandardCharsets.UTF_8), dateStamp)
        val kRegion = hmacSha256(kDate, region)
        val kService = hmacSha256(kRegion, "s3")
        val kSigning = hmacSha256(kService, "aws4_request")
        val signature = hmacSha256(kSigning, stringToSign).joinToString("") { "%02x".format(it) }

        return "$cleanEndpoint$canonicalUri?$canonicalQuery&X-Amz-Signature=$signature"
    }

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
    }

    private fun sha256Hex(data: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(data.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun awsUrlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8)
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
}

interface SupportTicketNotifier {
    fun notify(ticket: Map<String, Any?>)
}

class WebhookSupportTicketNotifier(
    private val webhookUrl: String?,
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
) : SupportTicketNotifier {
    override fun notify(ticket: Map<String, Any?>) {
        val url = webhookUrl?.trim().orEmpty()
        if (url.isEmpty()) return
        runCatching {
            val payload = JsonUtil.toJsonString(
                mapOf(
                    "text" to "[Aegin Priority Support] #${ticket["ticketId"]} (${ticket["category"]}): ${ticket["subject"]}",
                    "ticket" to ticket
                )
            )
            val req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .timeout(Duration.ofSeconds(10))
                .build()
            httpClient.send(req, HttpResponse.BodyHandlers.discarding())
        }.onFailure {
            log.warn("Support webhook notification failed: ${it.message}")
        }
    }
}
