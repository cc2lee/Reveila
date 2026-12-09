package com.reveila.spring.security;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.lang.Nullable;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.service.TenantSsoService;

/**
 * Dynamic {@link ClientRegistrationRepository} backed by per-tenant {@link TenantSsoConfig} rows.
 * Tenants initiate OAuth2/OIDC browser login at {@code /oauth2/authorization/{registrationId}}.
 */
public class TenantClientRegistrationRepository implements ClientRegistrationRepository {

    private final TenantSsoService tenantSsoService;
    @Nullable
    private final ClientRegistrationRepository fallbackRepository;
    private final Map<String, ClientRegistration> cache = new ConcurrentHashMap<>();
    private final Map<String, UUID> registrationToTenant = new ConcurrentHashMap<>();

    public TenantClientRegistrationRepository(
            TenantSsoService tenantSsoService,
            @Nullable ClientRegistrationRepository fallbackRepository
    ) {
        this.tenantSsoService = tenantSsoService;
        this.fallbackRepository = fallbackRepository;
        this.tenantSsoService.addCacheInvalidationListener(this::evictTenant);
    }

    public void evictTenant(UUID tenantId) {
        if (tenantId == null) return;
        registrationToTenant.forEach((regId, tid) -> {
            if (tenantId.equals(tid)) {
                cache.remove(regId);
                registrationToTenant.remove(regId);
            }
        });
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        if (registrationId == null || registrationId.isBlank()) {
            return null;
        }
        ClientRegistration cached = cache.get(registrationId);
        if (cached != null) {
            return cached;
        }

        TenantSsoConfig config = tenantSsoService.findEnabledByRegistrationId(registrationId)
                .filter(c -> User.PROVIDER_OAUTH2.equalsIgnoreCase(c.getProviderType()))
                .orElse(null);

        if (config != null) {
            ClientRegistration built = buildRegistration(config);
            cache.put(registrationId, built);
            if (config.getTenantId() != null) {
                registrationToTenant.put(registrationId, config.getTenantId());
            }
            return built;
        }

        return fallbackRepository != null ? fallbackRepository.findByRegistrationId(registrationId) : null;
    }

    private ClientRegistration buildRegistration(TenantSsoConfig config) {
        List<String> scopes = config.getScopes() != null && !config.getScopes().isBlank()
                ? Arrays.stream(config.getScopes().split("[,\\s]+")).filter(s -> !s.isBlank()).toList()
                : List.of("openid", "profile", "email");

        ClientRegistration.Builder builder;
        if (config.getAuthorizationUri() != null && config.getTokenUri() != null) {
            builder = ClientRegistration.withRegistrationId(config.getRegistrationId())
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .authorizationUri(config.getAuthorizationUri())
                    .tokenUri(config.getTokenUri())
                    .jwkSetUri(config.getJwkSetUri())
                    .userInfoUri(config.getUserInfoUri())
                    .issuerUri(config.getIssuerUri())
                    .userNameAttributeName("sub");
        } else if (config.getIssuerUri() != null && !config.getIssuerUri().isBlank()) {
            builder = ClientRegistrations.fromIssuerLocation(config.getIssuerUri())
                    .registrationId(config.getRegistrationId());
        } else {
            throw new IllegalStateException(
                    "Tenant OAuth2 registration '" + config.getRegistrationId() + "' requires issuerUri or explicit URIs"
            );
        }

        builder.clientId(config.getClientId())
                .clientSecret(config.getClientSecret())
                .scope(scopes);

        if (config.getDisplayName() != null && !config.getDisplayName().isBlank()) {
            builder.clientName(config.getDisplayName());
        }
        return builder.build();
    }
}
