package com.reveila.spring.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.core.convert.converter.Converter;
import org.springframework.lang.Nullable;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml4AuthenticationProvider;
import org.springframework.security.saml2.provider.service.authentication.Saml2AuthenticatedPrincipal;
import org.springframework.security.saml2.provider.service.authentication.Saml2Authentication;

import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.service.TenantSsoService;

/**
 * Converts a validated SAML 2.0 response into a {@link Saml2Authentication} backed by
 * Reveila's thin shadow {@link User} record, automatically bound to the tenant's Organization
 * via the SAML relying party {@code registrationId}.
 */
public class ReveilaSaml2AuthenticationConverter
        implements Converter<OpenSaml4AuthenticationProvider.ResponseToken, Saml2Authentication> {

    private final Converter<OpenSaml4AuthenticationProvider.ResponseToken, Saml2Authentication> delegate =
            OpenSaml4AuthenticationProvider.createDefaultResponseAuthenticationConverter();

    private final UserService userService;
    @Nullable
    private final TenantSsoService tenantSsoService;

    public ReveilaSaml2AuthenticationConverter(
            UserService userService,
            @Nullable TenantSsoService tenantSsoService
    ) {
        this.userService = userService;
        this.tenantSsoService = tenantSsoService;
    }

    @Override
    public Saml2Authentication convert(OpenSaml4AuthenticationProvider.ResponseToken responseToken) {
        Saml2Authentication defaultAuth = delegate.convert(responseToken);
        if (defaultAuth == null) {
            return null;
        }

        String regId = responseToken.getToken().getRelyingPartyRegistration().getRegistrationId();
        TenantSsoConfig tenantConfig = tenantSsoService != null
                ? tenantSsoService.findEnabledByRegistrationId(regId).orElse(null)
                : null;

        Object rawPrincipal = defaultAuth.getPrincipal();
        String subject = defaultAuth.getName();
        String issuer = responseToken.getToken().getRelyingPartyRegistration().getAssertingPartyDetails().getEntityId();
        String email = null;
        String displayName = null;
        List<String> groups = new ArrayList<>();

        if (rawPrincipal instanceof Saml2AuthenticatedPrincipal samlPrincipal) {
            email = firstAttribute(samlPrincipal, "email", "mail",
                    "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/emailaddress");
            displayName = firstAttribute(samlPrincipal, "displayName", "name", "cn",
                    "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/name");
            collectAttributes(groups, samlPrincipal, "groups", "roles", "memberOf",
                    "http://schemas.microsoft.com/ws/2008/06/identity/claims/groups",
                    "http://schemas.microsoft.com/ws/2008/06/identity/claims/role");
        }

        User user = userService.resolveOrProvisionSsoUser(
                User.PROVIDER_SAML2,
                issuer,
                subject,
                email != null ? email : subject,
                email,
                displayName,
                groups,
                tenantConfig
        );

        ReveilaSaml2Principal wrappedPrincipal = new ReveilaSaml2Principal(
                user,
                rawPrincipal instanceof Saml2AuthenticatedPrincipal p ? p : null
        );
        return new Saml2Authentication(wrappedPrincipal, defaultAuth.getSaml2Response(), user.getAuthorities());
    }

    private String firstAttribute(Saml2AuthenticatedPrincipal principal, String... names) {
        for (String name : names) {
            String value = principal.getFirstAttribute(name);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private void collectAttributes(List<String> target, Saml2AuthenticatedPrincipal principal, String... names) {
        for (String name : names) {
            List<Object> values = principal.getAttribute(name);
            if (values != null) {
                for (Object value : values) {
                    if (value != null && !value.toString().isBlank()) {
                        target.add(value.toString().trim());
                    }
                }
            }
        }
    }

    public static class ReveilaSaml2Principal implements Saml2AuthenticatedPrincipal, ReveilaUserPrincipal {
        private final User reveilaUser;
        private final Saml2AuthenticatedPrincipal delegate;

        public ReveilaSaml2Principal(User reveilaUser, Saml2AuthenticatedPrincipal delegate) {
            this.reveilaUser = reveilaUser;
            this.delegate = delegate;
        }

        @Override
        public User getReveilaUser() {
            return reveilaUser;
        }

        @Override
        public String getName() {
            return reveilaUser.getUsername();
        }

        @Override
        public String getRelyingPartyRegistrationId() {
            return delegate != null ? delegate.getRelyingPartyRegistrationId() : "saml2";
        }

        @Override
        public Map<String, List<Object>> getAttributes() {
            return delegate != null ? delegate.getAttributes() : Map.of();
        }
    }
}
