package com.reveila.spring.security;

import java.util.Collection;
import java.util.List;

import org.springframework.lang.Nullable;
import org.springframework.ldap.core.DirContextOperations;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.ldap.userdetails.LdapUserDetailsMapper;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;

/**
 * Maps an authenticated Active Directory / LDAP user to Reveila's thin shadow {@link User}
 * record (bound to the tenant's Organization when configured per-tenant).
 */
public class ReveilaLdapUserDetailsMapper extends LdapUserDetailsMapper {

    private final UserService userService;
    private final ReveilaAuthProperties authProperties;
    @Nullable
    private final TenantSsoConfig tenantConfig;

    public ReveilaLdapUserDetailsMapper(UserService userService, ReveilaAuthProperties authProperties) {
        this(userService, authProperties, null);
    }

    public ReveilaLdapUserDetailsMapper(
            UserService userService,
            ReveilaAuthProperties authProperties,
            @Nullable TenantSsoConfig tenantConfig
    ) {
        this.userService = userService;
        this.authProperties = authProperties;
        this.tenantConfig = tenantConfig;
    }

    @Override
    public UserDetails mapUserFromContext(
            DirContextOperations ctx,
            String username,
            Collection<? extends GrantedAuthority> authorities
    ) {
        String issuer;
        if (tenantConfig != null) {
            issuer = (tenantConfig.getLdapDomain() != null && !tenantConfig.getLdapDomain().isBlank())
                    ? tenantConfig.getLdapDomain()
                    : tenantConfig.getLdapUrl();
        } else {
            issuer = authProperties.getLdap().getDomain();
            if (issuer == null || issuer.isBlank()) {
                issuer = authProperties.getLdap().getUrl();
            }
        }
        String dn = ctx.getNameInNamespace();
        String subject = (dn != null && !dn.isBlank()) ? dn : username;
        String email = ctx.getStringAttribute("mail");
        String displayName = ctx.getStringAttribute("displayName");
        if (displayName == null || displayName.isBlank()) {
            displayName = ctx.getStringAttribute("cn");
        }

        List<String> groupNames = authorities == null
                ? List.of()
                : authorities.stream().map(GrantedAuthority::getAuthority).toList();

        return userService.resolveOrProvisionSsoUser(
                User.PROVIDER_LDAP,
                issuer,
                subject,
                username,
                email,
                displayName,
                groupNames,
                tenantConfig
        );
    }
}
