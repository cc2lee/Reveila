package com.reveila.server.api;

import com.reveila.safety.SecretManager;
import com.reveila.server.runtime.OversightTokenAuthority;
import com.reveila.system.Proxy;
import com.reveila.system.Reveila;
import com.reveila.system.Subject;
import com.reveila.system.SystemContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ServerApiHandlersTest {

    @Test
    void oversightTokenAuthority_issuesValidatesAndRevokes() {
        OversightTokenAuthority authority = new OversightTokenAuthority();
        String token = authority.issueToken(60_000L);
        assertNotNull(token);
        assertTrue(token.startsWith("OVS-"));
        assertTrue(authority.isValidToken(token));

        authority.revokeToken(token);
        assertFalse(authority.isValidToken(token));
    }

    @Test
    void invokeComponent_rejectsMissingMethodNameAndVersionConflict() throws Exception {
        Reveila stubReveila = new Reveila() {
            @Override
            public String getVersion() {
                return "1.0.0";
            }
        };
        ServerApiHandlers handlers = new ServerApiHandlers(stubReveila, null, null, new OversightTokenAuthority());

        ApiResult badReq = handlers.invokeComponent("DataService", new InvocationPayload("1.0.0", "", new Object[0]),
                "127.0.0.1", List.of("ROLE_USER"), null, null);
        assertEquals(400, badReq.status());

        ApiResult conflict = handlers.invokeComponent("DataService", new InvocationPayload("2.0.0", "search", new Object[0]),
                "127.0.0.1", List.of("ROLE_USER"), null, null);
        assertEquals(409, conflict.status());
        assertInstanceOf(Map.class, conflict.body());
        assertEquals("API Version Conflict", ((Map<?, ?>) conflict.body()).get("error"));
    }

    @Test
    void invokeComponent_rejectsInvalidOversightToken() throws Exception {
        Reveila stubReveila = new Reveila() {
            @Override
            public String getVersion() {
                return "1.0.0";
            }
        };
        ServerApiHandlers handlers = new ServerApiHandlers(stubReveila, null, null, new OversightTokenAuthority());

        ApiResult forbidden = handlers.invokeComponent("DataService", new InvocationPayload("1.0.0", "search", new Object[0]),
                "127.0.0.1", List.of("ROLE_USER"), null, "OVS-invalid");
        assertEquals(403, forbidden.status());
    }

    @Test
    void healthAndInfo_returnExpectedPayload() {
        Reveila stubReveila = new Reveila() {
            @Override
            public String getVersion() {
                return "1.0.0";
            }
        };
        ServerApiHandlers handlers = new ServerApiHandlers(stubReveila, null, null, new OversightTokenAuthority());

        ApiResult health = handlers.health();
        assertEquals(200, health.status());
        assertEquals("UP", ((Map<?, ?>) health.body()).get("status"));

        ApiResult info = handlers.info("ktor");
        assertEquals(200, info.status());
        assertEquals("ktor", ((Map<?, ?>) info.body()).get("host"));
    }
}
