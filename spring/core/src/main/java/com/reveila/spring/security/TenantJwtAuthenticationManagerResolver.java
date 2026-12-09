package com.reveila.spring.security;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.springframework.lang.Nullable;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.service.TenantSsoService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Multi-tenant OAuth2 Resource Server resolver that routes each incoming Bearer JWT to the
 * tenant's own {@link JwtDecoder} and binds the authenticated user to that tenant's Organization.
 * <p>
 * Tenant resolution order:
 * 1. {@code X-Tenant-Id} header (validates that JWT {@code iss} matches the tenant's configured issuer).
 * 2. JWT {@code iss} claim matched against enabled {@link TenantSsoConfig} rows.
 * 3. Optional global {@link JwtDecoder} fallback from {@code application.properties}.
 */
public class TenantJwtAuthenticationManagerResolver implements AuthenticationManagerResolver<HttpServletRequest> {

    public static final String TENANT_HEADER = "X-Tenant-Id";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TenantSsoService tenantSsoService;
    private final UserService userService;
    private final ReveilaAuthProperties authProperties;
    @Nullable
    private final AuthenticationManager globalFallbackManager;
    private final Function<TenantSsoConfig, JwtDecoder> decoderFactory;
    private final Map<UUID, AuthenticationManager> tenantManagers = new ConcurrentHashMap<>();

    public TenantJwtAuthenticationManagerResolver(
            TenantSsoService tenantSsoService,
            UserService userService,
            ReveilaAuthProperties authProperties,
            @Nullable JwtDecoder globalFallbackDecoder
    ) {
        this(tenantSsoService, userService, authProperties, globalFallbackDecoder,
                TenantJwtAuthenticationManagerResolver::defaultDecoderFactory);
    }

    TenantJwtAuthenticationManagerResolver(
            TenantSsoService tenantSsoService,
            UserService userService,
            ReveilaAuthProperties authProperties,
            @Nullable JwtDecoder globalFallbackDecoder,
            Function<TenantSsoConfig, JwtDecoder> decoderFactory
    ) {
        this.tenantSsoService = tenantSsoService;
        this.userService = userService;
        this.authProperties = authProperties;
        this.decoderFactory = decoderFactory;
        if (globalFallbackDecoder != null) {
            JwtAuthenticationProvider fallbackProvider = new JwtAuthenticationProvider(globalFallbackDecoder);
            fallbackProvider.setJwtAuthenticationConverter(
                    new ReveilaJwtAuthenticationConverter(userService, authProperties, null)
            );
            this.globalFallbackManager = new ProviderManager(fallbackProvider);
        } else {
            this.globalFallbackManager = null;
        }
        this.tenantSsoService.addCacheInvalidationListener(this::evictTenant);
    }

    public void evictTenant(UUID tenantId) {
        if (tenantId != null) {
            tenantManagers.remove(tenantId);
        }
    }

    @Override
    public AuthenticationManager resolve(HttpServletRequest request) {
        String rawTenantHeader = request.getHeader(TENANT_HEADER);
        String jwtIssuer = extractUnverifiedIssuer(request);

        if (rawTenantHeader != null && !rawTenantHeader.isBlank()) {
            UUID tenantId;
            try {
                tenantId = UUID.fromString(rawTenantHeader.trim());
            } catch (IllegalArgumentException e) {
                throw new OAuth2AuthenticationException(
                        new OAuth2Error("invalid_request", "Invalid X-Tenant-Id UUID", null)
                );
            }

            TenantSsoConfig config = tenantSsoService
                    .findEnabledByTenantAndProvider(tenantId, User.PROVIDER_OAUTH2)
                    .orElseThrow(() -> new OAuth2AuthenticationException(
                            new OAuth2Error("invalid_token", "No enabled OAuth2 SSO binding for tenant " + tenantId, null)
                    ));

            // Guard against cross-tenant token replay: JWT issuer must match the tenant's configured issuer
            if (config.getIssuerUri() != null && !config.getIssuerUri().isBlank() && jwtIssuer != null) {
                if (!issuersMatch(config.getIssuerUri(), jwtIssuer)) {
                    throw new OAuth2AuthenticationException(
                            new OAuth2Error("invalid_token", "Token issuer does not match tenant SSO binding", null)
                    );
                }
            }
            return getOrCreateManager(config);
        }

        if (jwtIssuer != null && !jwtIssuer.isBlank()) {
            Optional<TenantSsoConfig> byIssuer = tenantSsoService.findEnabledOAuth2ByIssuer(jwtIssuer);
            if (byIssuer.isPresent()) {
                return getOrCreateManager(byIssuer.get());
            }
        }

        if (globalFallbackManager != null) {
            return globalFallbackManager;
        }

        throw new OAuth2AuthenticationException(
                new OAuth2Error("invalid_token", "Unable to resolve tenant SSO provider for Bearer token", null)
        );
    }

    private AuthenticationManager getOrCreateManager(TenantSsoConfig config) {
        UUID tenantId = config.getTenantId();
        return tenantManagers.computeIfAbsent(tenantId, id -> {
            JwtDecoder decoder = decoderFactory.apply(config);
            JwtAuthenticationProvider provider = new JwtAuthenticationProvider(decoder);
            provider.setJwtAuthenticationConverter(
                    new ReveilaJwtAuthenticationConverter(userService, authProperties, config)
            );
            return new ProviderManager(provider);
        });
    }

    private static JwtDecoder defaultDecoderFactory(TenantSsoConfig config) {
        if (config.getJwkSetUri() != null && !config.getJwkSetUri().isBlank()) {
            return NimbusJwtDecoder.withJwkSetUri(config.getJwkSetUri()).build();
        }
        if (config.getIssuerUri() != null && !config.getIssuerUri().isBlank()) {
            return JwtDecoders.fromIssuerLocation(config.getIssuerUri());
        }
        throw new IllegalStateException("Tenant OAuth2 config requires jwkSetUri or issuerUri");
    }

    private static boolean issuersMatch(String configured, String actual) {
        String a = configured.trim().replaceAll("/+$", "");
        String b = actual.trim().replaceAll("/+$", "");
        return a.equals(b);
    }

    @Nullable
    private static String extractUnverifiedIssuer(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authHeader.substring(7).trim();
        String[] parts = token.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(parts[1]);
            Map<String, Object> claims = MAPPER.readValue(
                    new String(decoded, StandardCharsets.UTF_8),
                    new TypeReference<>() {}
            );
            Object iss = claims.get("iss");
            return iss != null ? iss.toString().trim() : null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
