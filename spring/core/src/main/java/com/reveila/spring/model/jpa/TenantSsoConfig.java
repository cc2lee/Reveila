package com.reveila.spring.model.jpa;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-tenant (Organization) SSO server binding.
 * Each tenant can bind its own OAuth2/OIDC, SAML 2.0, or Active Directory / LDAP identity provider
 * without requiring server restarts or shared global IdP credentials.
 */
@Entity
@Table(
    name = "tenant_sso_configs",
    uniqueConstraints = {
        @UniqueConstraint(name = "uk_tenant_sso_reg_id", columnNames = {"registration_id"}),
        @UniqueConstraint(name = "uk_tenant_sso_org_provider", columnNames = {"org_id", "provider_type"})
    }
)
public class TenantSsoConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "org_id", nullable = false)
    private Organization org;

    /**
     * Unique Spring Security registration ID used in login/callback URLs
     * (e.g. {@code /oauth2/authorization/{registrationId}} or {@code /saml2/authenticate/{registrationId}}).
     */
    @Column(name = "registration_id", nullable = false, unique = true, length = 128)
    private String registrationId;

    /**
     * Protocol type: {@code OAUTH2}, {@code SAML2}, or {@code LDAP}.
     */
    @Column(name = "provider_type", nullable = false, length = 32)
    private String providerType;

    @Column(name = "display_name", length = 128)
    private String displayName;

    @Column(nullable = false)
    private boolean enabled = true;

    // --- OAuth2 / OIDC fields ---
    @Column(name = "issuer_uri", length = 512)
    private String issuerUri;

    @Column(name = "jwk_set_uri", length = 512)
    private String jwkSetUri;

    @Column(name = "authorization_uri", length = 512)
    private String authorizationUri;

    @Column(name = "token_uri", length = 512)
    private String tokenUri;

    @Column(name = "user_info_uri", length = 512)
    private String userInfoUri;

    @Column(name = "client_id", length = 255)
    private String clientId;

    @JsonIgnore
    @Column(name = "client_secret", length = 512)
    private String clientSecret;

    @Column(name = "scopes", length = 255)
    private String scopes = "openid,profile,email";

    @Column(name = "jwt_roles_claim", length = 128)
    private String jwtRolesClaim = "roles";

    // --- SAML 2.0 fields ---
    @Column(name = "saml_metadata_uri", length = 512)
    private String samlMetadataUri;

    @Column(name = "saml_entity_id", length = 512)
    private String samlEntityId;

    // --- Active Directory / LDAP fields ---
    @Column(name = "ldap_domain", length = 255)
    private String ldapDomain;

    @Column(name = "ldap_url", length = 512)
    private String ldapUrl;

    @Column(name = "ldap_root_dn", length = 255)
    private String ldapRootDn;

    @Column(name = "ldap_search_filter", length = 255)
    private String ldapSearchFilter = "(&(objectClass=user)(userPrincipalName={0}))";

    // --- Per-tenant JIT & Role Mapping ---
    @Column(name = "jit_provisioning_enabled", nullable = false)
    private boolean jitProvisioningEnabled = true;

    @Column(name = "sync_idp_roles", nullable = false)
    private boolean syncIdpRoles = false;

    @Column(name = "default_role", nullable = false, length = 64)
    private String defaultRole = "ROLE_USER";

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "tenant_sso_role_mappings", joinColumns = @JoinColumn(name = "sso_config_id"))
    @MapKeyColumn(name = "idp_group", length = 255)
    @Column(name = "reveila_role", nullable = false, length = 64)
    private Map<String, String> roleMappings = new LinkedHashMap<>();

    public TenantSsoConfig() {
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public Organization getOrg() { return org; }
    public void setOrg(Organization org) { this.org = org; }

    public UUID getTenantId() {
        return org != null ? org.getId() : null;
    }

    public String getRegistrationId() { return registrationId; }
    public void setRegistrationId(String registrationId) { this.registrationId = registrationId; }

    public String getProviderType() { return providerType; }
    public void setProviderType(String providerType) {
        this.providerType = providerType != null ? providerType.trim().toUpperCase() : null;
    }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getIssuerUri() { return issuerUri; }
    public void setIssuerUri(String issuerUri) { this.issuerUri = issuerUri; }

    public String getJwkSetUri() { return jwkSetUri; }
    public void setJwkSetUri(String jwkSetUri) { this.jwkSetUri = jwkSetUri; }

    public String getAuthorizationUri() { return authorizationUri; }
    public void setAuthorizationUri(String authorizationUri) { this.authorizationUri = authorizationUri; }

    public String getTokenUri() { return tokenUri; }
    public void setTokenUri(String tokenUri) { this.tokenUri = tokenUri; }

    public String getUserInfoUri() { return userInfoUri; }
    public void setUserInfoUri(String userInfoUri) { this.userInfoUri = userInfoUri; }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }

    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }

    public String getScopes() { return scopes; }
    public void setScopes(String scopes) { this.scopes = scopes; }

    public String getJwtRolesClaim() { return jwtRolesClaim; }
    public void setJwtRolesClaim(String jwtRolesClaim) { this.jwtRolesClaim = jwtRolesClaim; }

    public String getSamlMetadataUri() { return samlMetadataUri; }
    public void setSamlMetadataUri(String samlMetadataUri) { this.samlMetadataUri = samlMetadataUri; }

    public String getSamlEntityId() { return samlEntityId; }
    public void setSamlEntityId(String samlEntityId) { this.samlEntityId = samlEntityId; }

    public String getLdapDomain() { return ldapDomain; }
    public void setLdapDomain(String ldapDomain) { this.ldapDomain = ldapDomain; }

    public String getLdapUrl() { return ldapUrl; }
    public void setLdapUrl(String ldapUrl) { this.ldapUrl = ldapUrl; }

    public String getLdapRootDn() { return ldapRootDn; }
    public void setLdapRootDn(String ldapRootDn) { this.ldapRootDn = ldapRootDn; }

    public String getLdapSearchFilter() { return ldapSearchFilter; }
    public void setLdapSearchFilter(String ldapSearchFilter) { this.ldapSearchFilter = ldapSearchFilter; }

    public boolean isJitProvisioningEnabled() { return jitProvisioningEnabled; }
    public void setJitProvisioningEnabled(boolean jitProvisioningEnabled) { this.jitProvisioningEnabled = jitProvisioningEnabled; }

    public boolean isSyncIdpRoles() { return syncIdpRoles; }
    public void setSyncIdpRoles(boolean syncIdpRoles) { this.syncIdpRoles = syncIdpRoles; }

    public String getDefaultRole() { return defaultRole; }
    public void setDefaultRole(String defaultRole) { this.defaultRole = defaultRole; }

    public Map<String, String> getRoleMappings() { return roleMappings; }
    public void setRoleMappings(Map<String, String> roleMappings) {
        this.roleMappings.clear();
        if (roleMappings != null) {
            this.roleMappings.putAll(roleMappings);
        }
    }
}
