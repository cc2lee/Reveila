package com.reveila.spring.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.springframework.lang.Nullable;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.service.TenantSsoService;

/**
 * OIDC login service that resolves the tenant's {@link TenantSsoConfig} by {@code registrationId},
 * provisions/resolves the tenant-bound shadow {@link User}, and returns a principal exposing both
 * {@link OidcUser} and {@link ReveilaUserPrincipal}.
 */
public class ReveilaOidcUserService extends OidcUserService {

    private final UserService userService;
    private final ReveilaAuthProperties authProperties;
    @Nullable
    private final TenantSsoService tenantSsoService;

    public ReveilaOidcUserService(
            UserService userService,
            ReveilaAuthProperties authProperties,
            @Nullable TenantSsoService tenantSsoService
    ) {
        this.userService = userService;
        this.authProperties = authProperties;
        this.tenantSsoService = tenantSsoService;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        OidcUser delegate = super.loadUser(userRequest);
        String regId = userRequest.getClientRegistration().getRegistrationId();
        TenantSsoConfig tenantConfig = tenantSsoService != null
                ? tenantSsoService.findEnabledByRegistrationId(regId).orElse(null)
                : null;

        String issuer = delegate.getIssuer() != null ? delegate.getIssuer().toString() : "";
        String subject = delegate.getSubject();
        String preferredUsername = delegate.getPreferredUsername();
        String email = delegate.getEmail();
        String displayName = delegate.getFullName();

        List<String> externalRoles = new ArrayList<>();
        String primaryClaim = (tenantConfig != null && tenantConfig.getJwtRolesClaim() != null && !tenantConfig.getJwtRolesClaim().isBlank())
                ? tenantConfig.getJwtRolesClaim()
                : authProperties.getJwtRolesClaim();
        if (primaryClaim != null && !primaryClaim.isBlank()) {
            collectClaim(externalRoles, delegate.getClaims().get(primaryClaim));
        }
        collectClaim(externalRoles, delegate.getClaims().get("groups"));
        collectClaim(externalRoles, delegate.getClaims().get("roles"));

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

        return new ReveilaOidcPrincipal(user, delegate.getIdToken(), delegate.getUserInfo());
    }

    private void collectClaim(List<String> target, Object claim) {
        if (claim instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null && !item.toString().isBlank()) {
                    target.add(item.toString().trim());
                }
            }
        } else if (claim instanceof String s && !s.isBlank()) {
            for (String part : s.split("[,\\s]+")) {
                if (!part.isBlank()) {
                    target.add(part.trim());
                }
            }
        }
    }

    public static class ReveilaOidcPrincipal extends DefaultOidcUser implements ReveilaUserPrincipal {
        private final User reveilaUser;

        public ReveilaOidcPrincipal(User reveilaUser, OidcIdToken idToken, OidcUserInfo userInfo) {
            super(reveilaUser.getAuthorities(), idToken, userInfo);
            this.reveilaUser = reveilaUser;
        }

        @Override
        public User getReveilaUser() {
            return reveilaUser;
        }

        @Override
        public Collection<? extends GrantedAuthority> getAuthorities() {
            return reveilaUser.getAuthorities();
        }

        @Override
        public String getName() {
            return reveilaUser.getUsername();
        }
    }
}
