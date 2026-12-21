package com.reveila.server.ktor

import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.reveila.error.ConfigurationException
import com.reveila.error.SecurityException
import com.reveila.error.VersionConflictException
import com.reveila.server.api.ApiResult
import com.reveila.server.api.InvocationPayload
import com.reveila.server.api.ServerApiHandlers
import com.reveila.server.db.JdbcDataStore
import com.reveila.server.ktor.marketplace.MarketplaceConfig
import com.reveila.server.ktor.marketplace.MarketplaceService
import com.reveila.server.ktor.marketplace.registerMarketplaceRoutes
import com.reveila.server.runtime.ReveilaServerRuntime
import com.reveila.system.Constants
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.jackson.jackson
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticFiles
import io.ktor.server.http.content.staticResources
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URI
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.TimeUnit

private val logger = LoggerFactory.getLogger("ReveilaKtorServer")

data class KtorAuthConfig(
    val localEnabled: Boolean = true,
    val bootstrapAdminUser: String = "admin",
    val bootstrapAdminPassword: String = "admin123",
    val jwtIssuer: String? = null,
    val jwtJwksUrl: String? = null,
    val jwtRolesClaim: String = "roles"
) {
    companion object {
        fun fromRuntime(runtime: ReveilaServerRuntime): KtorAuthConfig {
            val props = runtime.reveila.systemContext?.properties
            fun prop(key: String, env: String, default: String?): String? {
                val p = props?.getProperty(key)?.takeIf { it.isNotBlank() && !it.startsWith("\${") }
                if (p != null) return p.trim()
                val sys = System.getProperty(key)?.takeIf { it.isNotBlank() }
                if (sys != null) return sys.trim()
                val e = System.getenv(env)?.takeIf { it.isNotBlank() }
                if (e != null) return e.trim()
                return default
            }
            return KtorAuthConfig(
                localEnabled = prop("reveila.auth.local-enabled", "REVEILA_AUTH_LOCAL_ENABLED", "true")
                    .equals("true", ignoreCase = true),
                bootstrapAdminUser = prop("reveila.auth.bootstrap-admin-username", "REVEILA_ADMIN_USER", "admin")!!,
                bootstrapAdminPassword = prop("reveila.auth.bootstrap-admin-password", "REVEILA_ADMIN_PASSWORD", "admin123")!!,
                jwtIssuer = prop("reveila.auth.jwt.issuer", "REVEILA_AUTH_JWT_ISSUER", null),
                jwtJwksUrl = prop("reveila.auth.jwt.jwks-url", "REVEILA_AUTH_JWT_JWKS_URL", null),
                jwtRolesClaim = prop("reveila.auth.jwt-roles-claim", "REVEILA_AUTH_JWT_ROLES_CLAIM", "roles")!!
            )
        }
    }
}

fun main(args: Array<String>) {
    val runtime = ReveilaServerRuntime.start(args)
    val props = runtime.reveila.systemContext?.properties
    val port = (System.getProperty("server.port")
        ?: System.getenv("SERVER_PORT")
        ?: props?.getProperty("server.port")
        ?: "8080").toIntOrNull() ?: 8080

    val authConfig = KtorAuthConfig.fromRuntime(runtime)

    Runtime.getRuntime().addShutdownHook(Thread {
        logger.info("Shutting down Reveila Ktor Server...")
        runtime.close()
    })

    logger.info("Starting Reveila Ktor Server (Zero-Spring Default Host) on port {}", port)
    embeddedServer(Netty, port = port) {
        configureReveilaKtor(
            handlers = runtime.apiHandlers,
            dataStore = runtime.dataStore,
            authConfig = authConfig
        )
    }.start(wait = true)
}

fun Application.configureReveilaKtor(
    handlers: ServerApiHandlers,
    dataStore: JdbcDataStore?,
    authConfig: KtorAuthConfig = KtorAuthConfig(),
    marketplaceService: MarketplaceService? = null
) {
    val activeMarketplace = marketplaceService ?: MarketplaceService(
        MarketplaceConfig.fromEnv(handlers.resolveSystemHomeFile())
    )
    install(ContentNegotiation) {
        jackson {
            registerModule(JavaTimeModule())
            disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            setSerializationInclusion(JsonInclude.Include.NON_NULL)
        }
    }

    install(CORS) {
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Post)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Options)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        allowHeader("X-Tenant-Id")
        allowHeader("X-Reveila-Oversight-Token")
        allowHeader(Constants.CLUSTER_TOKEN_HEADER)
        allowCredentials = true
        anyHost()
    }

    install(StatusPages) {
        exception<VersionConflictException> { call, ex ->
            call.respond(
                HttpStatusCode.Conflict,
                mapOf(
                    "error" to "API Version Conflict",
                    "message" to (ex.message ?: "API Version Conflict"),
                    "clientVersion" to (ex.clientVersion ?: "missing"),
                    "backendVersion" to ex.backendVersion
                )
            )
        }
        exception<SecurityException> { call, ex ->
            call.respond(HttpStatusCode.Forbidden, mapOf("error" to (ex.message ?: "Forbidden")))
        }
        exception<ConfigurationException> { call, ex ->
            call.respond(HttpStatusCode.NotFound, mapOf("error" to (ex.message ?: "Not found")))
        }
        exception<NoSuchMethodException> { call, ex ->
            call.respond(HttpStatusCode.BadRequest, mapOf("error" to (ex.message ?: "Method not found")))
        }
        exception<IllegalArgumentException> { call, ex ->
            call.respond(HttpStatusCode.NotFound, mapOf("error" to (ex.message ?: "Invalid argument")))
        }
        exception<IllegalStateException> { call, ex ->
            call.respond(HttpStatusCode.ServiceUnavailable, mapOf("error" to (ex.message ?: "Service unavailable")))
        }
        exception<Throwable> { call, ex ->
            logger.error("Unhandled exception in Ktor server", ex)
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to "An internal server error occurred."))
        }
    }

    val jwkProvider = authConfig.jwtJwksUrl?.takeIf { it.isNotBlank() }?.let { url ->
        JwkProviderBuilder(URI.create(url).toURL())
            .cached(10, 24, TimeUnit.HOURS)
            .rateLimited(10, 1, TimeUnit.MINUTES)
            .build()
    }

    fun authenticateCall(call: ApplicationCall): List<String>? {
        // 1. Inter-node cluster token
        val clusterToken = call.request.headers[Constants.CLUSTER_TOKEN_HEADER]
        if (!clusterToken.isNullOrBlank() && handlers.isValidClusterToken(clusterToken)) {
            return listOf("ROLE_SYSTEM")
        }

        val authHeader = call.request.headers[HttpHeaders.Authorization]
        if (!authHeader.isNullOrBlank()) {
            // 2. Bearer token: Sandbox JIT token OR OIDC/JWT
            if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
                val token = authHeader.substring(7).trim()
                if (token.isNotEmpty() && handlers.isValidJitToken(token)) {
                    return listOf("ROLE_SYSTEM", "ROLE_PLUGIN")
                }
                if (jwkProvider != null && token.isNotEmpty()) {
                    try {
                        val decoded = JWT.decode(token)
                        val jwk = jwkProvider.get(decoded.keyId)
                        val algorithm = Algorithm.RSA256(jwk.publicKey as RSAPublicKey, null)
                        val verifierBuilder = JWT.require(algorithm)
                        authConfig.jwtIssuer?.takeIf { it.isNotBlank() }?.let { verifierBuilder.withIssuer(it) }
                        val verified = verifierBuilder.build().verify(token)
                        val claimRoles = verified.getClaim(authConfig.jwtRolesClaim).asList(String::class.java)
                        return if (!claimRoles.isNullOrEmpty()) claimRoles else listOf("ROLE_USER")
                    } catch (e: Exception) {
                        logger.debug("JWT verification failed: {}", e.message)
                    }
                }
            }

            // 3. HTTP Basic Auth (Local DB or bootstrap admin)
            if (authConfig.localEnabled && authHeader.startsWith("Basic ", ignoreCase = true)) {
                try {
                    val decoded = String(Base64.getDecoder().decode(authHeader.substring(6).trim()))
                    val idx = decoded.indexOf(':')
                    if (idx > 0) {
                        val user = decoded.substring(0, idx)
                        val pass = decoded.substring(idx + 1)
                        val dbAuth = dataStore?.authenticateLocalUser(user, pass)
                        if (dbAuth != null && dbAuth.isPresent) {
                            return dbAuth.get().roles()
                        }
                        if (user == authConfig.bootstrapAdminUser && pass == authConfig.bootstrapAdminPassword) {
                            return listOf("ROLE_ADMIN", "ROLE_USER")
                        }
                    }
                } catch (ignored: Exception) {
                }
            }
        }
        return null
    }

    suspend fun ApplicationCall.requireAuth(requireAdmin: Boolean = false): List<String>? {
        val roles = authenticateCall(this)
        if (roles == null) {
            response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"Reveila\"")
            respond(HttpStatusCode.Unauthorized, mapOf("error" to "Authentication required"))
            return null
        }
        if (requireAdmin && roles.none { it.equals("ROLE_ADMIN", ignoreCase = true) || it.equals("ROLE_SYSTEM", ignoreCase = true) }) {
            respond(HttpStatusCode.Forbidden, mapOf("error" to "Admin role required"))
            return null
        }
        return roles
    }

    routing {
        // Public operational endpoints
        get("/health") { call.respondApiResult(handlers.health()) }
        get("/info") { call.respondApiResult(handlers.info("ktor")) }

        // Public governance audit endpoint
        post("/api/governance/audit") {
            val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
            call.respondApiResult(handlers.recordGovernanceAudit(body))
        }

        // Unified Reveila Component Invocation
        post("/api/components/{componentName}/invoke") {
            val roles = call.requireAuth() ?: return@post
            val componentName = call.parameters["componentName"] ?: ""
            val payload = call.receive<InvocationPayload>()
            val result = handlers.invokeComponent(
                componentName,
                payload,
                call.request.origin.remoteHost,
                roles,
                call.request.headers[HttpHeaders.Authorization],
                call.request.headers["X-Reveila-Oversight-Token"]
            )
            call.respondApiResult(result)
        }

        // Cluster endpoints
        route("/api/cluster") {
            get("/status") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.getClusterStatus())
            }
            post("/verify") {
                call.requireAuth() ?: return@post
                call.respondApiResult(handlers.verifyLeadership())
            }
            post("/instructions/sync") {
                call.requireAuth() ?: return@post
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                call.respondApiResult(handlers.syncInstructions(body, call.request.origin.remoteHost))
            }
            get("/plugins/catalog") {
                call.respondApiResult(handlers.getPluginCatalog(call.request.headers[Constants.CLUSTER_TOKEN_HEADER]))
            }
            get("/plugins/files/{pluginId}/{fileName}") {
                val pluginId = call.parameters["pluginId"] ?: ""
                val fileName = call.parameters["fileName"] ?: ""
                call.respondApiResult(
                    handlers.downloadPluginArtifact(
                        pluginId,
                        fileName,
                        call.request.headers[Constants.CLUSTER_TOKEN_HEADER]
                    )
                )
            }
        }

        // Inbound channel webhooks
        route("/api/channels/{channel}/webhook") {
            get {
                val channel = call.parameters["channel"] ?: ""
                call.respondApiResult(
                    handlers.verifyChannelWebhook(
                        channel,
                        call.request.queryParameters["hub.verify_token"],
                        call.request.queryParameters["hub.challenge"],
                        call.request.origin.remoteHost
                    )
                )
            }
            post {
                val channel = call.parameters["channel"] ?: ""
                val autoReply = call.request.queryParameters["autoReply"]?.toBooleanStrictOrNull() ?: false
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                call.respondApiResult(
                    handlers.receiveChannelWebhook(channel, autoReply, body, call.request.origin.remoteHost)
                )
            }
        }

        // Tasks
        route("/api/tasks") {
            get {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listTasks())
            }
            post("/{filename}") {
                call.requireAuth() ?: return@post
                val filename = call.parameters["filename"] ?: ""
                val content = call.receiveText()
                call.respondApiResult(handlers.saveTask(filename, content))
            }
            delete("/{filename}") {
                call.requireAuth() ?: return@delete
                val filename = call.parameters["filename"] ?: ""
                call.respondApiResult(handlers.deleteTask(filename))
            }
        }

        // UI Config
        get("/api/config/ui") {
            call.requireAuth() ?: return@get
            call.respondApiResult(handlers.getUiConfig(call.request.queryParameters["tableId"]))
        }

        // Settings & Plugins
        route("/api/settings") {
            get {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listSettingsTabs())
            }
            get("/plugins") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listRegisteredPlugins())
            }
            post("/plugins") {
                call.requireAuth() ?: return@post
                val body = call.receive<Map<String, Any?>>()
                call.respondApiResult(handlers.registerPlugin(body))
            }
            get("/plugins/pool") {
                call.requireAuth() ?: return@get
                val refresh = call.request.queryParameters["refresh"]?.toBooleanStrictOrNull() ?: false
                call.respondApiResult(handlers.listPluginPool(refresh))
            }
            get("/plugins/installed") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listInstalledPlugins())
            }
            post("/plugins/install") {
                call.requireAuth() ?: return@post
                val body = call.receive<Map<String, Any?>>()
                call.respondApiResult(handlers.installPluginFromPool(body))
            }
            post("/plugins/assign") {
                call.requireAuth() ?: return@post
                val body = call.receive<Map<String, Any?>>()
                call.respondApiResult(handlers.assignPluginsToCluster(body))
            }
            delete("/plugins/{pluginId}") {
                call.requireAuth() ?: return@delete
                call.respondApiResult(handlers.deletePlugin(call.parameters["pluginId"]))
            }
            get("/ui/text") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.getUiText(call.request.queryParameters["lang"]))
            }
            get("/{tab}") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.getSettingsTab(call.parameters["tab"] ?: ""))
            }
            post("/{tab}") {
                call.requireAuth() ?: return@post
                val updates = call.receive<Map<String, Any?>>()
                call.respondApiResult(handlers.saveSettingsTab(call.parameters["tab"] ?: "", updates))
            }
        }

        // Local GGUF Model Management
        route("/api/local-models") {
            val mgr = handlers.localModelManager
            get("/status") {
                call.requireAuth() ?: return@get
                call.respond(mgr?.engineStatus ?: mapOf("available" to false))
            }
            get("/capabilities") {
                call.requireAuth() ?: return@get
                call.respond(mgr?.capabilities ?: emptyMap<String, Any>())
            }
            get("/catalog") {
                call.requireAuth() ?: return@get
                call.respond(mgr?.catalogForServer ?: emptyList<Any>())
            }
            get("/check") {
                call.requireAuth() ?: return@get
                call.respond(mgr?.checkModelAvailability(call.request.queryParameters["model"]) ?: emptyMap<String, Any>())
            }
            get("/download-state") {
                call.requireAuth() ?: return@get
                call.respond(mgr?.downloadState ?: emptyMap<String, Any>())
            }
            post("/download") {
                call.requireAuth() ?: return@post
                val body = call.receive<Map<String, Any?>>()
                val modelName = body["modelName"]?.toString() ?: ""
                val deleteExisting = body["deleteExistingModels"] == true
                call.respond(mapOf("started" to (mgr?.startManifestDownload(modelName, deleteExisting) ?: false)))
            }
            post("/download-custom") {
                call.requireAuth() ?: return@post
                val body = call.receive<Map<String, Any?>>()
                val url = body["url"]?.toString() ?: ""
                val filename = body["filename"]?.toString() ?: ""
                val deleteExisting = body["deleteExistingModels"] == true
                call.respond(mapOf("started" to (mgr?.startCustomDownload(url, filename, deleteExisting) ?: false)))
            }
            post("/pause") {
                call.requireAuth() ?: return@post
                mgr?.pauseDownload()
                call.respond(mapOf("ok" to true))
            }
            post("/cancel") {
                call.requireAuth() ?: return@post
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                mgr?.cancelDownload(body["modelName"]?.toString() ?: "")
                call.respond(mapOf("ok" to true))
            }
            post("/install-runtime") {
                call.requireAuth() ?: return@post
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                call.respond(mgr?.installLlamaRuntime(body["forceReinstall"] == true) ?: emptyMap<String, Any>())
            }
            post("/ensure-ready") {
                call.requireAuth() ?: return@post
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                call.respond(mapOf("ready" to (mgr?.ensureLlamaServerReady(body["modelName"]?.toString() ?: "") ?: false)))
            }
            get("/detected-apps") {
                call.requireAuth() ?: return@get
                call.respond(mgr?.detectLocalLlmApps() ?: emptyList<Any>())
            }
        }

        // Self-Improving Plugin Forge (/api/forge/**)
        route("/api/forge") {
            get("/status") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.getForgeStatus())
            }
            post("/settings") {
                call.requireAuth(requireAdmin = true) ?: return@post
                val body = call.receive<Map<String, Any?>>()
                call.respondApiResult(handlers.updateForgeSettings(body))
            }
            get("/pending") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listPendingForgedPlugins())
            }
            get("/plugins") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listForgedPlugins())
            }
            get("/plugins/{pluginId}") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.getForgedPluginDetail(call.parameters["pluginId"] ?: ""))
            }
            post("/approve/{pluginId}") {
                call.requireAuth() ?: return@post
                call.respondApiResult(handlers.approveForgedPlugin(call.parameters["pluginId"] ?: ""))
            }
            post("/reject/{pluginId}") {
                call.requireAuth() ?: return@post
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                call.respondApiResult(
                    handlers.rejectForgedPlugin(
                        call.parameters["pluginId"] ?: "",
                        body["reason"]?.toString()
                    )
                )
            }
            delete("/plugins/{pluginId}") {
                call.requireAuth() ?: return@delete
                call.respondApiResult(handlers.uninstallForgedPlugin(call.parameters["pluginId"] ?: ""))
            }
        }

        // Self-Healing Runtime (/api/heal/**)
        route("/api/heal") {
            get("/status") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.getHealStatus())
            }
            post("/settings") {
                call.requireAuth(requireAdmin = true) ?: return@post
                val body = call.receive<Map<String, Any?>>()
                call.respondApiResult(handlers.updateHealSettings(body))
            }
            get("/incidents") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listHealIncidents(call.request.queryParameters["status"]))
            }
            get("/pending") {
                call.requireAuth() ?: return@get
                call.respondApiResult(handlers.listPendingHeals())
            }
            post("/approve/{incidentId}") {
                call.requireAuth() ?: return@post
                call.respondApiResult(handlers.approveHeal(call.parameters["incidentId"] ?: ""))
            }
            post("/reject/{incidentId}") {
                call.requireAuth() ?: return@post
                val body = runCatching { call.receive<Map<String, Any?>>() }.getOrDefault(emptyMap())
                call.respondApiResult(
                    handlers.rejectHeal(
                        call.parameters["incidentId"] ?: "",
                        body["reason"]?.toString()
                    )
                )
            }
        }

        // Aegin Marketplace, Entitlements, Google Play + RTDN + Stripe Billing, Skills CDN & Priority Support (/v1/**)
        registerMarketplaceRoutes(
            service = activeMarketplace,
            requireAdmin = { requireAuth(requireAdmin = true) != null }
        )

        // Static Aegin WasmJS UI (external web/ override first, then bundled classpath:/static/)
        val webDir = File(handlers.resolveSystemHomeFile(), "web")
        if (webDir.exists() && webDir.isDirectory) {
            staticFiles("/", webDir, index = "index.html")
        }
        staticResources("/", "static", index = "index.html")
    }
}

private suspend fun ApplicationCall.respondApiResult(result: ApiResult) {
    val status = HttpStatusCode.fromValue(result.status())
    if (result.fileAttachment() != null) {
        val file = result.fileAttachment()
        response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${file.name}\"")
        respondFile(file)
        return
    }
    val ct = result.contentType() ?: "application/json"
    when {
        ct.startsWith("text/plain") -> respondText(
            text = result.body()?.toString() ?: "",
            contentType = ContentType.Text.Plain,
            status = status
        )
        ct == "application/json" && result.body() is String -> respondText(
            text = result.body() as String,
            contentType = ContentType.Application.Json,
            status = status
        )
        else -> respond(status, result.body() ?: mapOf("ok" to true))
    }
}
