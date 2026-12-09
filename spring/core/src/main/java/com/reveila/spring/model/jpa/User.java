package com.reveila.spring.model.jpa;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.reveila.spring.security.ReveilaUserPrincipal;
import jakarta.persistence.*;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(
    name = "users",
    uniqueConstraints = {
        @UniqueConstraint(
            name = "uk_users_sso_identity",
            columnNames = {"auth_provider", "issuer", "external_subject"}
        )
    }
)
public class User implements UserDetails, ReveilaUserPrincipal {

    public static final String PROVIDER_LOCAL = "LOCAL";
    public static final String PROVIDER_OAUTH2 = "OAUTH2";
    public static final String PROVIDER_SAML2 = "SAML2";
    public static final String PROVIDER_LDAP = "LDAP";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true)
    private String username;

    /**
     * BCrypt password hash for LOCAL users. Null for SSO-provisioned shadow users
     * (OAuth2/OIDC, SAML2, Active Directory / LDAP).
     */
    @JsonIgnore
    @Column(nullable = true)
    private String password;

    @Column(name = "auth_provider", nullable = false, length = 32)
    private String authProvider = PROVIDER_LOCAL;

    @Column(name = "issuer", length = 512)
    private String issuer;

    @Column(name = "external_subject", length = 512)
    private String externalSubject;

    @Column(name = "email", length = 255)
    private String email;

    @Column(name = "display_name", length = 255)
    private String displayName;

    private boolean enabled = true;

    private String s3FolderId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "org_id")
    private Organization org;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "role", nullable = false, length = 64)
    private Set<String> roles = new LinkedHashSet<>();

    // 1. Mandatory No-Args Constructor for Hibernate
    public User() {
    }

    // 2. Business Constructor (backward-compatible)
    public User(String username, String password, Collection<? extends GrantedAuthority> authorities) {
        this.username = username;
        this.password = password;
        this.authProvider = PROVIDER_LOCAL;
        if (authorities != null) {
            for (GrantedAuthority authority : authorities) {
                if (authority != null && authority.getAuthority() != null && !authority.getAuthority().isBlank()) {
                    this.roles.add(normalizeRole(authority.getAuthority()));
                }
            }
        }
    }

    public static String normalizeRole(String rawRole) {
        String trimmed = rawRole.trim().toUpperCase();
        return trimmed.startsWith("ROLE_") ? trimmed : "ROLE_" + trimmed;
    }

    // --- ReveilaUserPrincipal ---

    @Override
    @JsonIgnore
    public User getReveilaUser() {
        return this;
    }

    // --- UserDetails Interface Implementation ---

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        if (roles == null || roles.isEmpty()) {
            return Collections.emptyList();
        }
        return roles.stream()
                .map(User::normalizeRole)
                .map(SimpleGrantedAuthority::new)
                .toList();
    }

    @Override
    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    @Override
    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    // --- Standard Getters/Setters ---

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getAuthProvider() {
        return authProvider;
    }

    public void setAuthProvider(String authProvider) {
        this.authProvider = (authProvider == null || authProvider.isBlank()) ? PROVIDER_LOCAL : authProvider.trim().toUpperCase();
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public String getExternalSubject() {
        return externalSubject;
    }

    public void setExternalSubject(String externalSubject) {
        this.externalSubject = externalSubject;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getS3FolderId() {
        return s3FolderId;
    }

    public void setS3FolderId(String s3FolderId) {
        this.s3FolderId = s3FolderId;
    }

    public Organization getOrg() {
        return org;
    }

    public void setOrg(Organization org) {
        this.org = org;
    }

    public Set<String> getRoles() {
        return roles;
    }

    public void setRoles(Collection<String> newRoles) {
        this.roles.clear();
        if (newRoles != null) {
            for (String role : newRoles) {
                if (role != null && !role.isBlank()) {
                    this.roles.add(normalizeRole(role));
                }
            }
        }
    }

    public boolean isLocalAccount() {
        return PROVIDER_LOCAL.equalsIgnoreCase(this.authProvider);
    }
}
