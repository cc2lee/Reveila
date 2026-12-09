package com.reveila.spring.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Configuration for Reveila's hybrid authentication model:
 * local DB user accounts (for solo/self-hosted users and break-glass admins)
 * alongside optional enterprise SSO (OAuth2/OIDC, SAML 2.0, Active Directory / LDAP)
 * with thin shadow-record JIT provisioning.
 */
@ConfigurationProperties(prefix = "reveila.auth")
public class ReveilaAuthProperties {

    /**
     * Enable local database username/password authentication (HTTP Basic / DaoAuthenticationProvider).
     */
    private boolean localEnabled = true;

    /**
     * Automatically create a thin shadow User record on first SSO login (no password stored).
     */
    private boolean jitProvisioningEnabled = true;

    /**
     * Default Reveila role assigned to newly JIT-provisioned SSO users when no IdP group mapping matches.
     */
    private String defaultSsoRole = "ROLE_USER";

    /**
     * When false (default), Reveila's internal DB roles remain the source of truth after initial JIT creation.
     * When true, mapped IdP groups/roles are merged into the user's DB roles on every login.
     */
    private boolean syncIdpRoles = false;

    /**
     * Maps external IdP group/role names (e.g. "Reveila-Admins") to Reveila roles (e.g. "ROLE_ADMIN").
     */
    private Map<String, String> roleMappings = new LinkedHashMap<>();

    /**
     * Primary JWT claim name containing roles or groups (also checks "groups" and Keycloak "realm_access.roles").
     */
    private String jwtRolesClaim = "roles";

    /**
     * Initial bootstrap admin username seeded when the users table is empty.
     */
    private String bootstrapAdminUsername = "admin";

    /**
     * Initial bootstrap admin password seeded when the users table is empty.
     * Override via REVEILA_ADMIN_PASSWORD or reveila.auth.bootstrap-admin-password in production.
     */
    private String bootstrapAdminPassword = "admin123";

    private Ldap ldap = new Ldap();

    public boolean isLocalEnabled() {
        return localEnabled;
    }

    public void setLocalEnabled(boolean localEnabled) {
        this.localEnabled = localEnabled;
    }

    public boolean isJitProvisioningEnabled() {
        return jitProvisioningEnabled;
    }

    public void setJitProvisioningEnabled(boolean jitProvisioningEnabled) {
        this.jitProvisioningEnabled = jitProvisioningEnabled;
    }

    public String getDefaultSsoRole() {
        return defaultSsoRole;
    }

    public void setDefaultSsoRole(String defaultSsoRole) {
        this.defaultSsoRole = defaultSsoRole;
    }

    public boolean isSyncIdpRoles() {
        return syncIdpRoles;
    }

    public void setSyncIdpRoles(boolean syncIdpRoles) {
        this.syncIdpRoles = syncIdpRoles;
    }

    public Map<String, String> getRoleMappings() {
        return roleMappings;
    }

    public void setRoleMappings(Map<String, String> roleMappings) {
        this.roleMappings = roleMappings != null ? roleMappings : new LinkedHashMap<>();
    }

    public String getJwtRolesClaim() {
        return jwtRolesClaim;
    }

    public void setJwtRolesClaim(String jwtRolesClaim) {
        this.jwtRolesClaim = jwtRolesClaim;
    }

    public String getBootstrapAdminUsername() {
        return bootstrapAdminUsername;
    }

    public void setBootstrapAdminUsername(String bootstrapAdminUsername) {
        this.bootstrapAdminUsername = bootstrapAdminUsername;
    }

    public String getBootstrapAdminPassword() {
        return bootstrapAdminPassword;
    }

    public void setBootstrapAdminPassword(String bootstrapAdminPassword) {
        this.bootstrapAdminPassword = bootstrapAdminPassword;
    }

    public Ldap getLdap() {
        return ldap;
    }

    public void setLdap(Ldap ldap) {
        this.ldap = ldap != null ? ldap : new Ldap();
    }

    public static class Ldap {
        private boolean enabled = false;
        private String domain = "";
        private String url = "";
        private String rootDn = "";
        private String searchFilter = "(&(objectClass=user)(userPrincipalName={0}))";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getDomain() {
            return domain;
        }

        public void setDomain(String domain) {
            this.domain = domain;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getRootDn() {
            return rootDn;
        }

        public void setRootDn(String rootDn) {
            this.rootDn = rootDn;
        }

        public String getSearchFilter() {
            return searchFilter;
        }

        public void setSearchFilter(String searchFilter) {
            this.searchFilter = searchFilter;
        }
    }
}
