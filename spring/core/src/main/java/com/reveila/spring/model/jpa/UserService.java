package com.reveila.spring.model.jpa;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.repository.jpa.UserRepository;

@Service
public class UserService implements UserDetailsService {

    private final UserRepository repo;
    private final PasswordEncoder passwordEncoder;
    private final ReveilaAuthProperties authProperties;

    @Autowired
    public UserService(
            UserRepository repository,
            PasswordEncoder passwordEncoder,
            ReveilaAuthProperties authProperties
    ) {
        this.repo = repository;
        this.passwordEncoder = passwordEncoder;
        this.authProperties = authProperties;
    }

    // -------------------------------------------------------------------------
    // Local User Management (Solo / Self-Hosted / Break-Glass Admin)
    // -------------------------------------------------------------------------

    @Transactional
    public User createLocalUser(
            String username,
            String rawPassword,
            String email,
            String displayName,
            Collection<String> roles,
            Organization org,
            String s3FolderId
    ) {
        String cleanUsername = requireNonBlank(username, "Username is required");
        String cleanPassword = requireNonBlank(rawPassword, "Password is required");
        if (repo.existsByUsername(cleanUsername)) {
            throw new IllegalArgumentException("Username already exists: " + cleanUsername);
        }

        User user = new User();
        user.setUsername(cleanUsername);
        user.setPassword(passwordEncoder.encode(cleanPassword));
        user.setAuthProvider(User.PROVIDER_LOCAL);
        user.setEmail(trimToNull(email));
        user.setDisplayName(trimToNull(displayName));
        user.setOrg(org);
        user.setS3FolderId(trimToNull(s3FolderId));
        user.setEnabled(true);

        Set<String> normalizedRoles = normalizeRoleSet(roles);
        if (normalizedRoles.isEmpty()) {
            normalizedRoles.add(User.normalizeRole("ROLE_USER"));
        }
        user.setRoles(normalizedRoles);

        return repo.save(user);
    }

    @Transactional(readOnly = true)
    public List<User> listUsers() {
        return repo.findAll();
    }

    @Transactional(readOnly = true)
    public Optional<User> getUserById(UUID id) {
        return repo.findById(id);
    }

    @Transactional(readOnly = true)
    public Optional<User> getUserByUsername(String username) {
        return repo.findByUsername(username);
    }

    @Transactional
    public User updateRoles(UUID id, Collection<String> roles) {
        User user = repo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + id));
        Set<String> normalized = normalizeRoleSet(roles);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("At least one role is required");
        }
        user.setRoles(normalized);
        return repo.save(user);
    }

    @Transactional
    public User updatePassword(UUID id, String newRawPassword) {
        String cleanPassword = requireNonBlank(newRawPassword, "New password is required");
        User user = repo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + id));
        if (!user.isLocalAccount()) {
            throw new IllegalStateException(
                    "Cannot set local password on externally managed SSO user (" + user.getAuthProvider() + ")"
            );
        }
        user.setPassword(passwordEncoder.encode(cleanPassword));
        return repo.save(user);
    }

    @Transactional
    public User setEnabled(UUID id, boolean enabled) {
        User user = repo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + id));
        user.setEnabled(enabled);
        return repo.save(user);
    }

    @Transactional
    public void deactivateUser(UUID id) {
        setEnabled(id, false);
    }

    @Transactional
    public void deleteUser(UUID id) {
        if (!repo.existsById(id)) {
            throw new NoSuchElementException("User not found: " + id);
        }
        repo.deleteById(id);
    }

    // -------------------------------------------------------------------------
    // Hybrid SSO Shadow Record Resolution & JIT Provisioning
    // -------------------------------------------------------------------------

    /**
     * Resolves an externally authenticated SSO user (OAuth2/OIDC, SAML2, or LDAP/AD) to a thin
     * internal {@link User} shadow record (no password stored). Creates the shadow record on first
     * login when {@code reveila.auth.jit-provisioning-enabled=true}, while keeping Reveila's own
     * internal role definitions authoritative after initial provisioning (unless
     * {@code reveila.auth.sync-idp-roles=true}).
     */
    @Transactional
    public User resolveOrProvisionSsoUser(
            String authProvider,
            String issuer,
            String externalSubject,
            String preferredUsername,
            String email,
            String displayName,
            Collection<String> externalGroupsOrRoles
    ) {
        return resolveOrProvisionSsoUser(
                authProvider,
                issuer,
                externalSubject,
                preferredUsername,
                email,
                displayName,
                externalGroupsOrRoles,
                null
        );
    }

    /**
     * Tenant-aware overload: binds the resolved/JIT-provisioned shadow {@link User} to
     * {@code tenantConfig.getOrg()} and applies per-tenant role mappings, default role,
     * and JIT/sync policies (falling back to global {@link ReveilaAuthProperties} when null).
     */
    @Transactional
    public User resolveOrProvisionSsoUser(
            String authProvider,
            String issuer,
            String externalSubject,
            String preferredUsername,
            String email,
            String displayName,
            Collection<String> externalGroupsOrRoles,
            TenantSsoConfig tenantConfig
    ) {
        String provider = requireNonBlank(authProvider, "authProvider is required").toUpperCase();
        String normalizedIssuer = issuer == null ? "" : issuer.trim();
        String subject = requireNonBlank(externalSubject, "externalSubject is required");

        Optional<User> existingOpt = repo.findByAuthProviderAndIssuerAndExternalSubject(
                provider, normalizedIssuer, subject
        );

        Map<String, String> effectiveMappings = (tenantConfig != null && tenantConfig.getRoleMappings() != null && !tenantConfig.getRoleMappings().isEmpty())
                ? tenantConfig.getRoleMappings()
                : authProperties.getRoleMappings();
        boolean jitEnabled = tenantConfig != null
                ? tenantConfig.isJitProvisioningEnabled()
                : authProperties.isJitProvisioningEnabled();
        boolean syncIdpRoles = tenantConfig != null
                ? tenantConfig.isSyncIdpRoles()
                : authProperties.isSyncIdpRoles();
        String defaultRole = (tenantConfig != null && tenantConfig.getDefaultRole() != null && !tenantConfig.getDefaultRole().isBlank())
                ? tenantConfig.getDefaultRole()
                : authProperties.getDefaultSsoRole();
        Organization boundOrg = tenantConfig != null ? tenantConfig.getOrg() : null;

        Set<String> mappedIdpRoles = mapExternalRoles(externalGroupsOrRoles, effectiveMappings);

        if (existingOpt.isPresent()) {
            User existing = existingOpt.get();
            if (!existing.isEnabled()) {
                throw new DisabledException("User account is disabled: " + existing.getUsername());
            }
            // Enforce tenant isolation: never allow an SSO identity bound to Tenant A to authenticate into Tenant B
            if (boundOrg != null && existing.getOrg() != null
                    && !boundOrg.getId().equals(existing.getOrg().getId())) {
                throw new DisabledException(
                        "Cross-tenant SSO mismatch: user belongs to a different organization"
                );
            }

            boolean dirty = false;
            if (boundOrg != null && existing.getOrg() == null) {
                existing.setOrg(boundOrg);
                dirty = true;
            }
            String cleanEmail = trimToNull(email);
            if (cleanEmail != null && !cleanEmail.equals(existing.getEmail())) {
                existing.setEmail(cleanEmail);
                dirty = true;
            }
            String cleanDisplay = trimToNull(displayName);
            if (cleanDisplay != null && !cleanDisplay.equals(existing.getDisplayName())) {
                existing.setDisplayName(cleanDisplay);
                dirty = true;
            }
            if (syncIdpRoles && !mappedIdpRoles.isEmpty()) {
                Set<String> merged = new LinkedHashSet<>(existing.getRoles());
                if (merged.addAll(mappedIdpRoles)) {
                    existing.setRoles(merged);
                    dirty = true;
                }
            }
            // Touch lazy org inside transaction so TenantInterceptor can safely access org.getId()
            if (existing.getOrg() != null) {
                existing.getOrg().getId();
            }
            return dirty ? repo.save(existing) : existing;
        }

        if (!jitEnabled) {
            throw new UsernameNotFoundException(
                    "SSO user is not pre-provisioned in Reveila and JIT provisioning is disabled: " + subject
            );
        }

        User shadow = new User();
        shadow.setUsername(allocateUniqueUsername(preferredUsername, email, subject, provider));
        shadow.setPassword(null); // Never store passwords for SSO shadow records
        shadow.setAuthProvider(provider);
        shadow.setIssuer(normalizedIssuer);
        shadow.setExternalSubject(subject);
        shadow.setEmail(trimToNull(email));
        shadow.setDisplayName(trimToNull(displayName));
        shadow.setOrg(boundOrg);
        shadow.setEnabled(true);

        Set<String> initialRoles = new LinkedHashSet<>(mappedIdpRoles);
        if (initialRoles.isEmpty()) {
            initialRoles.add(User.normalizeRole(
                    (defaultRole == null || defaultRole.isBlank()) ? "ROLE_USER" : defaultRole
            ));
        }
        shadow.setRoles(initialRoles);

        return repo.save(shadow);
    }

    public Set<String> mapExternalRoles(Collection<String> externalGroupsOrRoles) {
        return mapExternalRoles(externalGroupsOrRoles, authProperties.getRoleMappings());
    }

    public Set<String> mapExternalRoles(Collection<String> externalGroupsOrRoles, Map<String, String> mappings) {
        Set<String> resolved = new LinkedHashSet<>();
        if (externalGroupsOrRoles == null || externalGroupsOrRoles.isEmpty()) {
            return resolved;
        }
        for (String raw : externalGroupsOrRoles) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String trimmed = raw.trim();
            if (mappings != null && !mappings.isEmpty()) {
                String mapped = mappings.get(trimmed);
                if (mapped == null) {
                    // Case-insensitive lookup fallback
                    for (Map.Entry<String, String> entry : mappings.entrySet()) {
                        if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(trimmed)) {
                            mapped = entry.getValue();
                            break;
                        }
                    }
                }
                if (mapped != null && !mapped.isBlank()) {
                    resolved.add(User.normalizeRole(mapped));
                }
            }
        }
        return resolved;
    }

    // -------------------------------------------------------------------------
    // Spring Security UserDetailsService (Local DaoAuthenticationProvider)
    // -------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        com.reveila.data.Filter filter = new com.reveila.data.Filter()
                .add("username", username, com.reveila.data.Filter.SearchOp.EQUAL);

        com.reveila.data.Page<User> page = repo.fetchPage(
                filter,
                null,
                List.of("org"),
                0, 1,
                false
        );

        User user = page.getContent().stream()
                .findFirst()
                .orElseGet(() -> repo.findByUsername(username)
                        .orElseThrow(() -> new UsernameNotFoundException("User not found: " + username)));

        if (!user.isLocalAccount() || user.getPassword() == null || user.getPassword().isBlank()) {
            throw new UsernameNotFoundException(
                    "User '" + username + "' is authenticated via " + user.getAuthProvider() + " SSO, not local password."
            );
        }
        if (user.getOrg() != null) {
            user.getOrg().getId();
        }
        return user;
    }

    private String allocateUniqueUsername(String preferredUsername, String email, String subject, String provider) {
        String base = trimToNull(preferredUsername);
        if (base == null) {
            base = trimToNull(email);
        }
        if (base == null) {
            base = provider.toLowerCase() + "-" + subject;
        }
        if (!repo.existsByUsername(base)) {
            return base;
        }
        String candidate = base + "@" + provider.toLowerCase();
        if (!repo.existsByUsername(candidate)) {
            return candidate;
        }
        return base + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Set<String> normalizeRoleSet(Collection<String> roles) {
        Set<String> normalized = new LinkedHashSet<>();
        if (roles != null) {
            for (String role : roles) {
                if (role != null && !role.isBlank()) {
                    normalized.add(User.normalizeRole(role));
                }
            }
        }
        return normalized;
    }

    private static String requireNonBlank(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
