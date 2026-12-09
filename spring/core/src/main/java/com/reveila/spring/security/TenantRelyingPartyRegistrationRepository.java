package com.reveila.spring.security;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.lang.Nullable;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistration;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrationRepository;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrations;

import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.service.TenantSsoService;

/**
 * Dynamic {@link RelyingPartyRegistrationRepository} backed by per-tenant {@link TenantSsoConfig} rows.
 * Tenants initiate SAML 2.0 login at {@code /saml2/authenticate/{registrationId}}.
 */
public class TenantRelyingPartyRegistrationRepository implements RelyingPartyRegistrationRepository {

    private final TenantSsoService tenantSsoService;
    @Nullable
    private final RelyingPartyRegistrationRepository fallbackRepository;
    private final Map<String, RelyingPartyRegistration> cache = new ConcurrentHashMap<>();
    private final Map<String, UUID> registrationToTenant = new ConcurrentHashMap<>();

    public TenantRelyingPartyRegistrationRepository(
            TenantSsoService tenantSsoService,
            @Nullable RelyingPartyRegistrationRepository fallbackRepository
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
    public RelyingPartyRegistration findByRegistrationId(String registrationId) {
        if (registrationId == null || registrationId.isBlank()) {
            return null;
        }
        RelyingPartyRegistration cached = cache.get(registrationId);
        if (cached != null) {
            return cached;
        }

        TenantSsoConfig config = tenantSsoService.findEnabledByRegistrationId(registrationId)
                .filter(c -> User.PROVIDER_SAML2.equalsIgnoreCase(c.getProviderType()))
                .orElse(null);

        if (config != null) {
            RelyingPartyRegistration.Builder builder =
                    RelyingPartyRegistrations.fromMetadataLocation(config.getSamlMetadataUri())
                            .registrationId(config.getRegistrationId());
            if (config.getSamlEntityId() != null && !config.getSamlEntityId().isBlank()) {
                builder.entityId(config.getSamlEntityId());
            }
            RelyingPartyRegistration built = builder.build();
            cache.put(registrationId, built);
            if (config.getTenantId() != null) {
                registrationToTenant.put(registrationId, config.getTenantId());
            }
            return built;
        }

        return fallbackRepository != null ? fallbackRepository.findByRegistrationId(registrationId) : null;
    }
}
