package com.reveila.spring.system;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.service.TenantSsoService;

/**
 * REST endpoints for binding per-tenant SSO servers (OAuth2/OIDC, SAML 2.0, Active Directory/LDAP)
 * to a Reveila tenant (Organization ID), plus a public discovery endpoint for client login flows.
 */
@RestController
public class TenantSsoController {

    private final TenantSsoService tenantSsoService;

    public TenantSsoController(TenantSsoService tenantSsoService) {
        this.tenantSsoService = tenantSsoService;
    }

    public record TenantSsoSummary(
            UUID id,
            UUID tenantId,
            String registrationId,
            String providerType,
            String displayName,
            boolean enabled,
            String issuerUri,
            String jwkSetUri,
            String authorizationUri,
            String tokenUri,
            String userInfoUri,
            String clientId,
            boolean hasClientSecret,
            String scopes,
            String jwtRolesClaim,
            String samlMetadataUri,
            String samlEntityId,
            String ldapDomain,
            String ldapUrl,
            String ldapRootDn,
            String ldapSearchFilter,
            boolean jitProvisioningEnabled,
            boolean syncIdpRoles,
            String defaultRole,
            Map<String, String> roleMappings,
            String loginUrl
    ) {
        public static TenantSsoSummary from(TenantSsoConfig c) {
            return new TenantSsoSummary(
                    c.getId(),
                    c.getTenantId(),
                    c.getRegistrationId(),
                    c.getProviderType(),
                    c.getDisplayName(),
                    c.isEnabled(),
                    c.getIssuerUri(),
                    c.getJwkSetUri(),
                    c.getAuthorizationUri(),
                    c.getTokenUri(),
                    c.getUserInfoUri(),
                    c.getClientId(),
                    c.getClientSecret() != null && !c.getClientSecret().isBlank(),
                    c.getScopes(),
                    c.getJwtRolesClaim(),
                    c.getSamlMetadataUri(),
                    c.getSamlEntityId(),
                    c.getLdapDomain(),
                    c.getLdapUrl(),
                    c.getLdapRootDn(),
                    c.getLdapSearchFilter(),
                    c.isJitProvisioningEnabled(),
                    c.isSyncIdpRoles(),
                    c.getDefaultRole(),
                    Map.copyOf(c.getRoleMappings()),
                    buildLoginUrl(c)
            );
        }
    }

    public record TenantSsoDiscoveryItem(
            String providerType,
            String displayName,
            String registrationId,
            String loginUrl,
            String issuerUri,
            String ldapDomain
    ) {
        public static TenantSsoDiscoveryItem from(TenantSsoConfig c) {
            return new TenantSsoDiscoveryItem(
                    c.getProviderType(),
                    c.getDisplayName(),
                    c.getRegistrationId(),
                    buildLoginUrl(c),
                    c.getIssuerUri(),
                    c.getLdapDomain()
            );
        }
    }

    public record UpsertTenantSsoRequest(
            String registrationId,
            String providerType,
            String displayName,
            Boolean enabled,
            String issuerUri,
            String jwkSetUri,
            String authorizationUri,
            String tokenUri,
            String userInfoUri,
            String clientId,
            String clientSecret,
            String scopes,
            String jwtRolesClaim,
            String samlMetadataUri,
            String samlEntityId,
            String ldapDomain,
            String ldapUrl,
            String ldapRootDn,
            String ldapSearchFilter,
            Boolean jitProvisioningEnabled,
            Boolean syncIdpRoles,
            String defaultRole,
            Map<String, String> roleMappings
    ) {
    }

    private static String buildLoginUrl(TenantSsoConfig c) {
        if (User.PROVIDER_OAUTH2.equalsIgnoreCase(c.getProviderType())) {
            return "/oauth2/authorization/" + c.getRegistrationId();
        }
        if (User.PROVIDER_SAML2.equalsIgnoreCase(c.getProviderType())) {
            return "/saml2/authenticate/" + c.getRegistrationId();
        }
        return null;
    }

    @GetMapping("/api/public/tenants/{tenantId}/sso/discovery")
    public List<TenantSsoDiscoveryItem> discoverTenantSso(@PathVariable UUID tenantId) {
        return tenantSsoService.listEnabledForTenant(tenantId).stream()
                .map(TenantSsoDiscoveryItem::from)
                .toList();
    }

    @GetMapping("/api/admin/tenants/{tenantId}/sso")
    @PreAuthorize("hasRole('ADMIN')")
    public List<TenantSsoSummary> listTenantSso(@PathVariable UUID tenantId) {
        return tenantSsoService.listForTenant(tenantId).stream()
                .map(TenantSsoSummary::from)
                .toList();
    }

    @PutMapping("/api/admin/tenants/{tenantId}/sso")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> upsertTenantSso(
            @PathVariable UUID tenantId,
            @RequestBody UpsertTenantSsoRequest req
    ) {
        try {
            TenantSsoConfig incoming = new TenantSsoConfig();
            incoming.setRegistrationId(req.registrationId());
            incoming.setProviderType(req.providerType());
            incoming.setDisplayName(req.displayName());
            incoming.setEnabled(req.enabled() == null || req.enabled());
            incoming.setIssuerUri(req.issuerUri());
            incoming.setJwkSetUri(req.jwkSetUri());
            incoming.setAuthorizationUri(req.authorizationUri());
            incoming.setTokenUri(req.tokenUri());
            incoming.setUserInfoUri(req.userInfoUri());
            incoming.setClientId(req.clientId());
            incoming.setClientSecret(req.clientSecret());
            incoming.setScopes(req.scopes());
            incoming.setJwtRolesClaim(req.jwtRolesClaim());
            incoming.setSamlMetadataUri(req.samlMetadataUri());
            incoming.setSamlEntityId(req.samlEntityId());
            incoming.setLdapDomain(req.ldapDomain());
            incoming.setLdapUrl(req.ldapUrl());
            incoming.setLdapRootDn(req.ldapRootDn());
            incoming.setLdapSearchFilter(req.ldapSearchFilter());
            incoming.setJitProvisioningEnabled(req.jitProvisioningEnabled() == null || req.jitProvisioningEnabled());
            incoming.setSyncIdpRoles(req.syncIdpRoles() != null && req.syncIdpRoles());
            incoming.setDefaultRole(req.defaultRole());
            incoming.setRoleMappings(req.roleMappings());

            TenantSsoConfig saved = tenantSsoService.upsertForTenant(tenantId, incoming);
            return ResponseEntity.ok(TenantSsoSummary.from(saved));
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/api/admin/tenants/{tenantId}/sso/{configId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> deleteTenantSso(@PathVariable UUID tenantId, @PathVariable UUID configId) {
        try {
            tenantSsoService.deleteForTenant(tenantId, configId);
            return ResponseEntity.noContent().build();
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }
}
