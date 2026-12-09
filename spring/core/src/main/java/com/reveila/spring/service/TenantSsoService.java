package com.reveila.spring.service;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.reveila.spring.model.jpa.Organization;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.repository.jpa.OrganizationRepository;
import com.reveila.spring.repository.jpa.TenantSsoConfigRepository;

/**
 * Manages per-tenant (Organization) SSO server bindings and notifies dynamic Spring Security
 * caches (JWT decoders, OAuth2 client registrations, SAML relying parties, LDAP providers)
 * whenever a tenant's SSO configuration changes.
 */
@Service
public class TenantSsoService {

    private static final Set<String> SUPPORTED_PROVIDERS = Set.of(
            User.PROVIDER_OAUTH2,
            User.PROVIDER_SAML2,
            User.PROVIDER_LDAP
    );

    private final TenantSsoConfigRepository ssoRepo;
    private final OrganizationRepository orgRepo;
    private final List<Consumer<UUID>> invalidationListeners = new CopyOnWriteArrayList<>();

    public TenantSsoService(TenantSsoConfigRepository ssoRepo, OrganizationRepository orgRepo) {
        this.ssoRepo = ssoRepo;
        this.orgRepo = orgRepo;
    }

    public void addCacheInvalidationListener(Consumer<UUID> listener) {
        if (listener != null) {
            invalidationListeners.add(listener);
        }
    }

    private void notifyTenantChanged(UUID tenantId) {
        for (Consumer<UUID> listener : invalidationListeners) {
            try {
                listener.accept(tenantId);
            } catch (Exception ignored) {
            }
        }
    }

    @Transactional(readOnly = true)
    public List<TenantSsoConfig> listForTenant(UUID tenantId) {
        return ssoRepo.findByOrg_Id(tenantId);
    }

    @Transactional(readOnly = true)
    public List<TenantSsoConfig> listEnabledForTenant(UUID tenantId) {
        return ssoRepo.findByOrg_IdAndEnabledTrue(tenantId);
    }

    @Transactional(readOnly = true)
    public Optional<TenantSsoConfig> findEnabledByRegistrationId(String registrationId) {
        if (registrationId == null || registrationId.isBlank()) {
            return Optional.empty();
        }
        return ssoRepo.findByRegistrationIdAndEnabledTrue(registrationId.trim());
    }

    @Transactional(readOnly = true)
    public Optional<TenantSsoConfig> findEnabledByTenantAndProvider(UUID tenantId, String providerType) {
        if (tenantId == null || providerType == null || providerType.isBlank()) {
            return Optional.empty();
        }
        return ssoRepo.findByOrg_IdAndProviderTypeAndEnabledTrue(tenantId, providerType.trim().toUpperCase());
    }

    @Transactional(readOnly = true)
    public Optional<TenantSsoConfig> findEnabledOAuth2ByIssuer(String issuerUri) {
        if (issuerUri == null || issuerUri.isBlank()) {
            return Optional.empty();
        }
        String trimmed = issuerUri.trim();
        Optional<TenantSsoConfig> exact = ssoRepo.findByProviderTypeAndIssuerUriAndEnabledTrue(
                User.PROVIDER_OAUTH2, trimmed
        );
        if (exact.isPresent()) {
            return exact;
        }
        // Tolerate trailing slash mismatch between JWT iss and stored issuerUri
        String alternate = trimmed.endsWith("/")
                ? trimmed.substring(0, trimmed.length() - 1)
                : trimmed + "/";
        return ssoRepo.findByProviderTypeAndIssuerUriAndEnabledTrue(User.PROVIDER_OAUTH2, alternate);
    }

    @Transactional(readOnly = true)
    public Optional<TenantSsoConfig> findEnabledLdapByDomain(String ldapDomain) {
        if (ldapDomain == null || ldapDomain.isBlank()) {
            return Optional.empty();
        }
        return ssoRepo.findByProviderTypeAndLdapDomainIgnoreCaseAndEnabledTrue(
                User.PROVIDER_LDAP, ldapDomain.trim()
        );
    }

    @Transactional
    public TenantSsoConfig upsertForTenant(UUID tenantId, TenantSsoConfig incoming) {
        Organization org = orgRepo.findById(tenantId)
                .orElseThrow(() -> new NoSuchElementException("Tenant organization not found: " + tenantId));

        String providerType = incoming.getProviderType();
        if (providerType == null || !SUPPORTED_PROVIDERS.contains(providerType.trim().toUpperCase())) {
            throw new IllegalArgumentException("Unsupported providerType: " + providerType + " (expected OAUTH2, SAML2, or LDAP)");
        }
        String normalizedProvider = providerType.trim().toUpperCase();

        TenantSsoConfig entity = ssoRepo.findByOrg_IdAndProviderType(tenantId, normalizedProvider)
                .orElseGet(TenantSsoConfig::new);

        entity.setOrg(org);
        entity.setProviderType(normalizedProvider);

        String regId = incoming.getRegistrationId();
        if (regId == null || regId.isBlank()) {
            regId = "tenant-" + tenantId + "-" + normalizedProvider.toLowerCase();
        }
        entity.setRegistrationId(regId.trim());
        entity.setDisplayName(incoming.getDisplayName());
        entity.setEnabled(incoming.isEnabled());

        // OAuth2 / OIDC
        entity.setIssuerUri(trimToNull(incoming.getIssuerUri()));
        entity.setJwkSetUri(trimToNull(incoming.getJwkSetUri()));
        entity.setAuthorizationUri(trimToNull(incoming.getAuthorizationUri()));
        entity.setTokenUri(trimToNull(incoming.getTokenUri()));
        entity.setUserInfoUri(trimToNull(incoming.getUserInfoUri()));
        entity.setClientId(trimToNull(incoming.getClientId()));
        if (incoming.getClientSecret() != null && !incoming.getClientSecret().isBlank()) {
            entity.setClientSecret(incoming.getClientSecret().trim());
        }
        if (incoming.getScopes() != null && !incoming.getScopes().isBlank()) {
            entity.setScopes(incoming.getScopes().trim());
        }
        if (incoming.getJwtRolesClaim() != null && !incoming.getJwtRolesClaim().isBlank()) {
            entity.setJwtRolesClaim(incoming.getJwtRolesClaim().trim());
        }

        // SAML 2.0
        entity.setSamlMetadataUri(trimToNull(incoming.getSamlMetadataUri()));
        entity.setSamlEntityId(trimToNull(incoming.getSamlEntityId()));

        // Active Directory / LDAP
        entity.setLdapDomain(trimToNull(incoming.getLdapDomain()));
        entity.setLdapUrl(trimToNull(incoming.getLdapUrl()));
        entity.setLdapRootDn(trimToNull(incoming.getLdapRootDn()));
        if (incoming.getLdapSearchFilter() != null && !incoming.getLdapSearchFilter().isBlank()) {
            entity.setLdapSearchFilter(incoming.getLdapSearchFilter().trim());
        }

        // Per-tenant JIT & role mapping
        entity.setJitProvisioningEnabled(incoming.isJitProvisioningEnabled());
        entity.setSyncIdpRoles(incoming.isSyncIdpRoles());
        if (incoming.getDefaultRole() != null && !incoming.getDefaultRole().isBlank()) {
            entity.setDefaultRole(User.normalizeRole(incoming.getDefaultRole()));
        }
        if (incoming.getRoleMappings() != null) {
            entity.setRoleMappings(incoming.getRoleMappings());
        }

        validateConfig(entity);
        TenantSsoConfig saved = ssoRepo.save(entity);
        notifyTenantChanged(tenantId);
        return saved;
    }

    @Transactional
    public void deleteForTenant(UUID tenantId, UUID configId) {
        TenantSsoConfig config = ssoRepo.findById(configId)
                .orElseThrow(() -> new NoSuchElementException("SSO config not found: " + configId));
        if (config.getOrg() == null || !tenantId.equals(config.getOrg().getId())) {
            throw new IllegalArgumentException("SSO config does not belong to tenant: " + tenantId);
        }
        ssoRepo.delete(config);
        notifyTenantChanged(tenantId);
    }

    private void validateConfig(TenantSsoConfig config) {
        switch (config.getProviderType()) {
            case User.PROVIDER_OAUTH2 -> {
                if (config.getIssuerUri() == null && config.getJwkSetUri() == null && config.getAuthorizationUri() == null) {
                    throw new IllegalArgumentException("OAUTH2 binding requires issuerUri (or jwkSetUri / authorizationUri)");
                }
            }
            case User.PROVIDER_SAML2 -> {
                if (config.getSamlMetadataUri() == null) {
                    throw new IllegalArgumentException("SAML2 binding requires samlMetadataUri");
                }
            }
            case User.PROVIDER_LDAP -> {
                if (config.getLdapUrl() == null || config.getLdapDomain() == null) {
                    throw new IllegalArgumentException("LDAP binding requires ldapDomain and ldapUrl");
                }
            }
            default -> throw new IllegalArgumentException("Unsupported providerType: " + config.getProviderType());
        }
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
