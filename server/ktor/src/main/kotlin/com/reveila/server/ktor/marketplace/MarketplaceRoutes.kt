package com.reveila.server.ktor.marketplace

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/**
 * Mounts all Phase 1, 2, and 3 Aegin Marketplace, Entitlement, Billing (Google Play + RTDN + Stripe),
 * Skills CDN Distribution, Community Submission, and Priority Support routes under `/v1/...`.
 */
fun Route.registerMarketplaceRoutes(
    service: MarketplaceService,
    requireAdmin: suspend ApplicationCall.() -> Boolean
) {
    route("/v1") {

        // --- Billing: Google Play + RTDN + Stripe ---
        route("/billing") {
            post("/google-play/verify") {
                val body = call.receive<Map<String, Any?>>()
                val res = service.verifyGooglePlayPurchase(
                    deviceId = body["deviceId"]?.toString().orEmpty(),
                    productId = body["productId"]?.toString().orEmpty(),
                    purchaseToken = body["purchaseToken"]?.toString().orEmpty(),
                    isSubscription = body["isSubscription"] as? Boolean,
                    accountId = body["accountId"]?.toString().orEmpty()
                )
                val status = if (res["ok"] == true) HttpStatusCode.OK else HttpStatusCode.BadRequest
                call.respond(status, res)
            }

            post("/google-play/rtdn") {
                val body = call.receive<Map<String, Any?>>()
                val res = service.handleGooglePlayRtdn(body)
                val status = if (res["ok"] == true) HttpStatusCode.OK else HttpStatusCode.BadRequest
                call.respond(status, res)
            }

            post("/stripe/checkout") {
                val body = call.receive<Map<String, Any?>>()
                val res = service.createStripeCheckout(
                    deviceId = body["deviceId"]?.toString().orEmpty(),
                    productId = body["productId"]?.toString().orEmpty(),
                    accountId = body["accountId"]?.toString().orEmpty()
                )
                val status = if (res["ok"] == true) HttpStatusCode.OK else HttpStatusCode.BadRequest
                call.respond(status, res)
            }

            post("/stripe/webhook") {
                val rawPayload = call.receiveText()
                val sig = call.request.headers["Stripe-Signature"]
                val res = service.handleStripeWebhook(rawPayload, sig)
                val statusCode = (res["status"] as? Int) ?: if (res["ok"] == true) 200 else 400
                call.respond(HttpStatusCode.fromValue(statusCode), res)
            }
        }

        // --- Entitlements & Cross-Device Account Linking ---
        route("/entitlements") {
            post("/refresh") {
                val body = call.receive<Map<String, Any?>>()
                val res = service.refreshEntitlements(
                    deviceId = body["deviceId"]?.toString().orEmpty(),
                    accountId = body["accountId"]?.toString().orEmpty()
                )
                val status = if (res["ok"] == true) HttpStatusCode.OK else HttpStatusCode.BadRequest
                call.respond(status, res)
            }

            post("/link-account") {
                val body = call.receive<Map<String, Any?>>()
                val res = service.linkAccount(
                    deviceId = body["deviceId"]?.toString().orEmpty(),
                    accountId = body["accountId"]?.toString().orEmpty()
                )
                val status = if (res["ok"] == true) HttpStatusCode.OK else HttpStatusCode.BadRequest
                call.respond(status, res)
            }
        }

        // --- Skills Catalog, Entitled Download & Phase 3 Community Submissions ---
        route("/skills") {
            get("/catalog") {
                call.respond(HttpStatusCode.OK, service.getCatalogMap())
            }

            get("/{skillId}/download") {
                val skillId = call.parameters["skillId"].orEmpty()
                val bearer = call.request.headers[HttpHeaders.Authorization]
                    ?.removePrefix("Bearer ")
                    ?.trim()
                    ?: call.request.queryParameters["token"]
                val (code, res) = service.resolveSkillDownload(skillId, bearer)
                call.respond(HttpStatusCode.fromValue(code), res)
            }

            post("/submit") {
                val body = call.receive<Map<String, Any?>>()
                val bundleJson = body["bundleJson"]?.toString()
                    ?: com.reveila.util.json.JsonUtil.toJsonString(body["bundle"] as? Map<*, *> ?: emptyMap<String, Any?>())
                val submitterEmail = body["submitterEmail"]?.toString().orEmpty()
                val (code, res) = service.submitCommunitySkill(bundleJson, submitterEmail)
                call.respond(HttpStatusCode.fromValue(code), res)
            }

            get("/submissions") {
                if (!call.requireAdmin()) return@get
                call.respond(HttpStatusCode.OK, service.listCommunitySubmissions())
            }

            post("/submissions/{submissionId}/approve") {
                if (!call.requireAdmin()) return@post
                val id = call.parameters["submissionId"].orEmpty()
                val (code, res) = service.approveAndCountersignSubmission(id)
                call.respond(HttpStatusCode.fromValue(code), res)
            }
        }

        // --- Priority Support Tickets ---
        route("/support") {
            post("/tickets") {
                val body = call.receive<Map<String, Any?>>()
                val bearer = call.request.headers[HttpHeaders.Authorization]
                    ?.removePrefix("Bearer ")
                    ?.trim()
                    ?: body["licenseToken"]?.toString()
                @Suppress("UNCHECKED_CAST")
                val diagnostics = (body["diagnostics"] as? Map<String, Any?>).orEmpty()
                val (code, res) = service.createSupportTicket(
                    rvlToken = bearer,
                    subject = body["subject"]?.toString().orEmpty(),
                    message = body["message"]?.toString().orEmpty(),
                    category = body["category"]?.toString().orEmpty(),
                    contactEmail = body["contactEmail"]?.toString().orEmpty(),
                    diagnostics = diagnostics
                )
                call.respond(HttpStatusCode.fromValue(code), res)
            }
        }
    }
}
