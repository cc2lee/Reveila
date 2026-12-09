package com.reveila.spring.security;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.Organization;
import com.reveila.spring.model.jpa.TenantSsoConfig;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.repository.jpa.OrganizationRepository;
import com.reveila.spring.repository.jpa.TenantSsoConfigRepository;
import com.reveila.spring.repository.jpa.UserRepository;
import com.reveila.spring.service.TenantSsoService;
import com.reveila.spring.system.TenantSsoController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TenantSsoBindingTest {

    private UserRepository userRepository;
    private TenantSsoConfigRepository ssoRepo;
    private OrganizationRepository orgRepo;
    private ReveilaAuthProperties authProperties;
    private UserService userService;
    private TenantSsoService tenantSsoService;

    private UUID tenantAId;
    private UUID tenantBId;
    private Organization orgA;
    private Organization orgB;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        ssoRepo = mock(TenantSsoConfigRepository.class);
        orgRepo = mock(OrganizationRepository.class);
        authProperties = new ReveilaAuthProperties();

        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            if (u.getId() == null) u.setId(UUID.randomUUID());
            return u;
        });
        when(ssoRepo.save(any(TenantSsoConfig.class))).thenAnswer(inv -> {
            TenantSsoConfig c = inv.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });

        userService = new UserService(userRepository, new BCryptPasswordEncoder(), authProperties);
        tenantSsoService = new TenantSsoService(ssoRepo, orgRepo);

        tenantAId = UUID.randomUUID();
        tenantBId = UUID.randomUUID();
        orgA = mock(Organization.class);
        when(orgA.getId()).thenReturn(tenantAId);
        when(orgA.getName()).thenReturn("Acme Corp");
        orgB = mock(Organization.class);
        when(orgB.getId()).thenReturn(tenantBId);
        when(orgB.getName()).thenReturn("Beta LLC");
    }

    @Test
    void jwtResolver_routesByIssuerAndBindsShadowUserToTenantOrg() {
        TenantSsoConfig acmeSso = oauthConfig(orgA, "tenant-acme", "https://acme.okta.com/oauth2/default");
        acmeSso.setRoleMappings(Map.of("Acme-Admins", "ROLE_ADMIN"));

        when(ssoRepo.findByProviderTypeAndIssuerUriAndEnabledTrue(
                User.PROVIDER_OAUTH2, "https://acme.okta.com/oauth2/default"
        )).thenReturn(Optional.of(acmeSso));
        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(
                User.PROVIDER_OAUTH2, "https://acme.okta.com/oauth2/default", "acme-user-1"
        )).thenReturn(Optional.empty());
        when(userRepository.existsByUsername("alice@acme.com")).thenReturn(false);

        Jwt decodedJwt = new Jwt(
                "raw", Instant.now(), Instant.now().plusSeconds(3600),
                Map.of("alg", "RS256"),
                Map.of(
                        "iss", "https://acme.okta.com/oauth2/default",
                        "sub", "acme-user-1",
                        "preferred_username", "alice@acme.com",
                        "email", "alice@acme.com",
                        "groups", List.of("Acme-Admins")
                )
        );
        JwtDecoder fakeDecoder = token -> decodedJwt;

        TenantJwtAuthenticationManagerResolver resolver = new TenantJwtAuthenticationManagerResolver(
                tenantSsoService, userService, authProperties, null, cfg -> fakeDecoder
        );

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + fakeUnsignedJwt("https://acme.okta.com/oauth2/default"));

        AuthenticationManager manager = resolver.resolve(request);
        Authentication auth = manager.authenticate(new BearerTokenAuthenticationToken("raw"));

        User user = assertInstanceOf(User.class, auth.getPrincipal());
        assertEquals("alice@acme.com", user.getUsername());
        assertNotNull(user.getOrg());
        assertEquals(tenantAId, user.getOrg().getId());
        assertEquals(Set.of("ROLE_ADMIN"), user.getRoles());
    }

    @Test
    void jwtResolver_blocksCrossTenantTokenReplayWhenHeaderAndIssuerMismatch() {
        TenantSsoConfig acmeSso = oauthConfig(orgA, "tenant-acme", "https://acme.okta.com/oauth2/default");
        when(ssoRepo.findByOrg_IdAndProviderTypeAndEnabledTrue(tenantAId, User.PROVIDER_OAUTH2))
                .thenReturn(Optional.of(acmeSso));

        TenantJwtAuthenticationManagerResolver resolver = new TenantJwtAuthenticationManagerResolver(
                tenantSsoService, userService, authProperties, null, cfg -> mock(JwtDecoder.class)
        );

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantJwtAuthenticationManagerResolver.TENANT_HEADER, tenantAId.toString());
        request.addHeader("Authorization", "Bearer " + fakeUnsignedJwt("https://beta.auth0.com"));

        assertThrows(OAuth2AuthenticationException.class, () -> resolver.resolve(request));
    }

    @Test
    void resolveOrProvisionSsoUser_blocksCrossTenantAccountTakeover() {
        User existingInOrgA = new User();
        existingInOrgA.setUsername("shared-sub");
        existingInOrgA.setAuthProvider(User.PROVIDER_OAUTH2);
        existingInOrgA.setIssuer("https://shared.idp");
        existingInOrgA.setExternalSubject("sub-999");
        existingInOrgA.setOrg(orgA);
        existingInOrgA.setEnabled(true);

        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(
                User.PROVIDER_OAUTH2, "https://shared.idp", "sub-999"
        )).thenReturn(Optional.of(existingInOrgA));

        TenantSsoConfig orgBConfig = oauthConfig(orgB, "tenant-beta", "https://shared.idp");

        assertThrows(DisabledException.class, () -> userService.resolveOrProvisionSsoUser(
                User.PROVIDER_OAUTH2, "https://shared.idp", "sub-999",
                "shared-sub", null, null, List.of(), orgBConfig
        ));
    }

    @Test
    void tenantClientRegistrationRepository_buildsDynamicRegistrationFromTenantConfig() {
        TenantSsoConfig acmeSso = oauthConfig(orgA, "tenant-acme-oauth2", "https://acme.okta.com");
        acmeSso.setAuthorizationUri("https://acme.okta.com/v1/authorize");
        acmeSso.setTokenUri("https://acme.okta.com/v1/token");
        acmeSso.setJwkSetUri("https://acme.okta.com/v1/keys");
        acmeSso.setClientId("acme-client-id");
        acmeSso.setClientSecret("acme-secret");

        when(ssoRepo.findByRegistrationIdAndEnabledTrue("tenant-acme-oauth2"))
                .thenReturn(Optional.of(acmeSso));

        TenantClientRegistrationRepository repo = new TenantClientRegistrationRepository(tenantSsoService, null);
        ClientRegistration reg = repo.findByRegistrationId("tenant-acme-oauth2");

        assertNotNull(reg);
        assertEquals("tenant-acme-oauth2", reg.getRegistrationId());
        assertEquals("acme-client-id", reg.getClientId());
        assertEquals("https://acme.okta.com/v1/authorize", reg.getProviderDetails().getAuthorizationUri());
    }

    @Test
    void tenantLdapProvider_routesByDomainAndFallsThroughForLocalUsers() {
        TenantSsoConfig ldapCfg = new TenantSsoConfig();
        ldapCfg.setOrg(orgA);
        ldapCfg.setProviderType(User.PROVIDER_LDAP);
        ldapCfg.setLdapDomain("acme.corp");
        ldapCfg.setLdapUrl("ldaps://dc1.acme.corp:636/");
        ldapCfg.setEnabled(true);

        when(ssoRepo.findByProviderTypeAndLdapDomainIgnoreCaseAndEnabledTrue(User.PROVIDER_LDAP, "acme.corp"))
                .thenReturn(Optional.of(ldapCfg));

        AuthenticationProvider mockDelegate = mock(AuthenticationProvider.class);
        Authentication expected = new UsernamePasswordAuthenticationToken("alice@acme.corp", "pw", List.of());
        when(mockDelegate.authenticate(any())).thenReturn(expected);

        TenantLdapAuthenticationProvider provider = new TenantLdapAuthenticationProvider(
                tenantSsoService, userService, authProperties, cfg -> mockDelegate
        );

        // Domain user routes to tenant AD provider
        Authentication res = provider.authenticate(new UsernamePasswordAuthenticationToken("alice@acme.corp", "pw"));
        assertSame(expected, res);

        // Solo local user returns null so DaoAuthenticationProvider handles it
        Authentication localRes = provider.authenticate(new UsernamePasswordAuthenticationToken("admin", "admin123"));
        assertNull(localRes);
    }

    @Test
    void tenantSsoController_upsertsMasksSecretAndExposesDiscovery() {
        when(orgRepo.findById(tenantAId)).thenReturn(Optional.of(orgA));
        when(ssoRepo.findByOrg_IdAndProviderType(tenantAId, User.PROVIDER_OAUTH2)).thenReturn(Optional.empty());

        TenantSsoController controller = new TenantSsoController(tenantSsoService);
        ResponseEntity<Object> resp = controller.upsertTenantSso(tenantAId, new TenantSsoController.UpsertTenantSsoRequest(
                "acme-oidc", "OAUTH2", "Acme Okta", true,
                "https://acme.okta.com", null, null, null, null,
                "client-1", "super-secret", "openid,profile,email", "groups",
                null, null, null, null, null, null,
                true, false, "ROLE_USER", Map.of("Acme-Admins", "ROLE_ADMIN")
        ));

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        TenantSsoController.TenantSsoSummary summary =
                assertInstanceOf(TenantSsoController.TenantSsoSummary.class, resp.getBody());
        assertEquals(tenantAId, summary.tenantId());
        assertEquals("acme-oidc", summary.registrationId());
        assertTrue(summary.hasClientSecret());
        assertEquals("/oauth2/authorization/acme-oidc", summary.loginUrl());
    }

    private static TenantSsoConfig oauthConfig(Organization org, String regId, String issuerUri) {
        TenantSsoConfig cfg = new TenantSsoConfig();
        cfg.setOrg(org);
        cfg.setRegistrationId(regId);
        cfg.setProviderType(User.PROVIDER_OAUTH2);
        cfg.setIssuerUri(issuerUri);
        cfg.setEnabled(true);
        return cfg;
    }

    private static String fakeUnsignedJwt(String issuer) {
        String header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"iss\":\"" + issuer + "\",\"sub\":\"u1\"}").getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + ".sig";
    }
}
