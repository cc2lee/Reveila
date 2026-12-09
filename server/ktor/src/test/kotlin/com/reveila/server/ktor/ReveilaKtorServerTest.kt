package com.reveila.server.ktor

import com.reveila.server.api.ServerApiHandlers
import com.reveila.server.runtime.OversightTokenAuthority
import com.reveila.system.Reveila
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class ReveilaKtorServerTest {

    private fun stubHandlers(): ServerApiHandlers {
        val stubReveila = object : Reveila() {
            override fun getVersion(): String = "1.0.0"
        }
        return ServerApiHandlers(stubReveila, null, null, OversightTokenAuthority())
    }

    private fun basicAuthHeader(user: String, pass: String): String =
        "Basic " + Base64.getEncoder().encodeToString("$user:$pass".toByteArray())

    @Test
    fun healthAndInfo_arePublicAndReturnKtorHost() = testApplication {
        application {
            configureReveilaKtor(stubHandlers(), null)
        }
        val health = client.get("/health")
        assertEquals(HttpStatusCode.OK, health.status)
        assertTrue(health.bodyAsText().contains("\"status\":\"UP\""))

        val info = client.get("/info")
        assertEquals(HttpStatusCode.OK, info.status)
        assertTrue(info.bodyAsText().contains("\"host\":\"ktor\""))
    }

    @Test
    fun invokeComponent_requiresAuthAndChecksVersion() = testApplication {
        application {
            configureReveilaKtor(stubHandlers(), null)
        }

        val unauth = client.post("/api/components/DataService/invoke") {
            contentType(ContentType.Application.Json)
            setBody("""{"version":"1.0.0","methodName":"search","args":[]}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        val conflict = client.post("/api/components/DataService/invoke") {
            header(HttpHeaders.Authorization, basicAuthHeader("admin", "admin123"))
            contentType(ContentType.Application.Json)
            setBody("""{"version":"9.9.9","methodName":"search","args":[]}""")
        }
        assertEquals(HttpStatusCode.Conflict, conflict.status)
        assertTrue(conflict.bodyAsText().contains("API Version Conflict"))
    }

    @Test
    fun governanceAudit_isPublicAndReturnsApproved() = testApplication {
        application {
            configureReveilaKtor(stubHandlers(), null)
        }
        val resp = client.post("/api/governance/audit") {
            contentType(ContentType.Application.Json)
            setBody("""{"proposedAction":"read weather forecast"}""")
        }
        assertEquals(HttpStatusCode.OK, resp.status)
        assertTrue(resp.bodyAsText().contains("\"status\":\"APPROVED\""))
    }
}
