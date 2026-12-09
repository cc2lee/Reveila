package com.reveila.server.runtime;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-JVM Dual-Key Oversight token authority (zero Spring dependencies).
 */
public class OversightTokenAuthority {

    private final Map<String, Long> activeTokens = new ConcurrentHashMap<>();

    public String issueToken(long ttlMillis) {
        String token = "OVS-" + UUID.randomUUID();
        activeTokens.put(token, System.currentTimeMillis() + ttlMillis);
        return token;
    }

    public boolean isValidToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        Long expiresAt = activeTokens.get(token);
        if (expiresAt == null) {
            return false;
        }
        if (System.currentTimeMillis() > expiresAt) {
            activeTokens.remove(token);
            return false;
        }
        return true;
    }

    public void revokeToken(String token) {
        if (token != null) {
            activeTokens.remove(token);
        }
    }
}
