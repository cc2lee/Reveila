package com.reveila.spring.security;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.ldap.authentication.ad.ActiveDirectoryLdapAuthenticationProvider;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.service.TenantSsoService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Multi-tenant Active Directory / LDAP {@link AuthenticationProvider}.
 * <p>
 * Resolves the tenant's LDAP server via:
 * 1. {@code X-Tenant-Id} request header, or
 * 2. Username domain suffix (e.g. {@code alice@acme.corp} -> {@code ldapDomain = acme.corp}).
 * <p>
 * Returns {@code null} when no tenant LDAP binding matches so Spring Security cleanly falls
 * through to {@code DaoAuthenticationProvider} for local solo users.
 */
public class TenantLdapAuthenticationProvider implements AuthenticationProvider {

    private final TenantSsoService tenantSsoService;
    private final UserService userService;
    private final ReveilaAuthProperties authProperties;
    private final Function<TenantSsoConfig, AuthenticationProvider> delegateFactory;
    private final Map<UUID, AuthenticationProvider> providerCache = new ConcurrentHashMap<>();

    public TenantLdapAuthenticationProvider(
            TenantSsoService tenantSsoService,
            UserService userService,
            ReveilaAuthProperties authProperties
    ) {
        this.tenantSsoService = tenantSsoService;
        this.userService = userService;
        this.authProperties = authProperties;
        this.delegateFactory = this::buildAdProvider;
        this.tenantSsoService.addCacheInvalidationListener(this::evictTenant);
    }

    TenantLdapAuthenticationProvider(
            TenantSsoService tenantSsoService,
            UserService userService,
            ReveilaAuthProperties authProperties,
            Function<TenantSsoConfig, AuthenticationProvider> delegateFactory
    ) {
        this.tenantSsoService = tenantSsoService;
        this.userService = userService;
        this.authProperties = authProperties;
        this.delegateFactory = delegateFactory;
        this.tenantSsoService.addCacheInvalidationListener(this::evictTenant);
    }

    public void evictTenant(UUID tenantId) {
        if (tenantId != null) {
            providerCache.remove(tenantId);
        }
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        Optional<TenantSsoConfig> configOpt = resolveTenantLdapConfig(authentication.getName());
        if (configOpt.isEmpty()) {
            return null; // Let DaoAuthenticationProvider handle local users
        }
        TenantSsoConfig config = configOpt.get();
        AuthenticationProvider delegate = providerCache.computeIfAbsent(
                config.getTenantId(), id -> delegateFactory.apply(config)
        );
        return delegate.authenticate(authentication);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }

    private Optional<TenantSsoConfig> resolveTenantLdapConfig(String username) {
        HttpServletRequest request = currentRequest();
        if (request != null) {
            String rawTenantId = request.getHeader(TenantJwtAuthenticationManagerResolver.TENANT_HEADER);
            if (rawTenantId != null && !rawTenantId.isBlank()) {
                try {
                    UUID tenantId = UUID.fromString(rawTenantId.trim());
                    return tenantSsoService.findEnabledByTenantAndProvider(tenantId, User.PROVIDER_LDAP);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        if (username != null && username.contains("@")) {
            String domain = username.substring(username.indexOf('@') + 1).trim();
            if (!domain.isEmpty()) {
                return tenantSsoService.findEnabledLdapByDomain(domain);
            }
        }
        return Optional.empty();
    }

    private AuthenticationProvider buildAdProvider(TenantSsoConfig config) {
        String rootDn = (config.getLdapRootDn() != null && !config.getLdapRootDn().isBlank())
                ? config.getLdapRootDn()
                : null;
        ActiveDirectoryLdapAuthenticationProvider provider =
                new ActiveDirectoryLdapAuthenticationProvider(config.getLdapDomain(), config.getLdapUrl(), rootDn);
        provider.setConvertSubErrorCodesToExceptions(true);
        provider.setUseAuthenticationRequestCredentials(true);
        if (config.getLdapSearchFilter() != null && !config.getLdapSearchFilter().isBlank()) {
            provider.setSearchFilter(config.getLdapSearchFilter());
        }
        provider.setUserDetailsContextMapper(new ReveilaLdapUserDetailsMapper(userService, authProperties, config));
        return provider;
    }

    private HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }
}
