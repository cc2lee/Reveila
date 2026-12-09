package com.reveila.spring.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.springframework.core.convert.converter.Converter;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;

/**
 * Converts validated OAuth2/OIDC Bearer JWTs into a Spring Security authentication token backed
 * by Reveila's thin shadow {@link User} record (bound to the tenant's Organization when resolved
 * via a per-tenant {@link TenantSsoConfig}).
 */
public class ReveilaJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserService userService;
    private final ReveilaAuthProperties authProperties;
    @Nullable
    private final TenantSsoConfig tenantConfig;

    public ReveilaJwtAuthenticationConverter(UserService userService, ReveilaAuthProperties authProperties) {
        this(userService, authProperties, null);
    }

    public ReveilaJwtAuthenticationConverter(
            UserService userService,
            ReveilaAuthProperties authProperties,
            @Nullable TenantSsoConfig tenantConfig
    ) {
        this.userService = userService;
        this.authProperties = authProperties;
        this.tenantConfig = tenantConfig;
    }

    @Override
    public AbstractAuthenticationToken convert(@NonNull Jwt jwt) {
        String issuer = jwt.getIssuer() != null ? jwt.getIssuer().toString() : "";
        String subject = jwt.getSubject();
        String preferredUsername = jwt.getClaimAsString("preferred_username");
        String email = jwt.getClaimAsString("email");
        String displayName = jwt.getClaimAsString("name");

        List<String> externalRoles = extractExternalRoles(jwt);

        User user = userService.resolveOrProvisionSsoUser(
                User.PROVIDER_OAUTH2,
                issuer,
                subject,
                preferredUsername,
                email,
                displayName,
                externalRoles,
                tenantConfig
        );

        return new UsernamePasswordAuthenticationToken(user, jwt, user.getAuthorities());
    }

    private List<String> extractExternalRoles(Jwt jwt) {
        List<String> collected = new ArrayList<>();
        String primaryClaim = (tenantConfig != null && tenantConfig.getJwtRolesClaim() != null && !tenantConfig.getJwtRolesClaim().isBlank())
                ? tenantConfig.getJwtRolesClaim()
                : authProperties.getJwtRolesClaim();
        if (primaryClaim != null && !primaryClaim.isBlank()) {
            addClaimValues(collected, jwt.getClaim(primaryClaim));
        }
        if (!"groups".equals(primaryClaim)) {
            addClaimValues(collected, jwt.getClaim("groups"));
        }
        if (!"roles".equals(primaryClaim)) {
            addClaimValues(collected, jwt.getClaim("roles"));
        }
        Object realmAccess = jwt.getClaim("realm_access");
        if (realmAccess instanceof Map<?, ?> map) {
            addClaimValues(collected, map.get("roles"));
        }
        return collected;
    }

    private void addClaimValues(List<String> target, Object claimValue) {
        if (claimValue instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    String text = item.toString().trim();
                    if (!text.isEmpty()) {
                        target.add(text);
                    }
                }
            }
        } else if (claimValue instanceof String str && !str.isBlank()) {
            for (String part : str.split("[,\\s]+")) {
                if (!part.isBlank()) {
                    target.add(part.trim());
                }
            }
        }
    }
}
