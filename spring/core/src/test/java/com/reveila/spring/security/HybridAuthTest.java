package com.reveila.spring.security;

import com.reveila.spring.config.ReveilaAuthProperties;
import com.reveila.spring.model.jpa.Organization;
import com.reveila.spring.model.jpa.User;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.repository.jpa.UserRepository;
import com.reveila.spring.system.UserManagementController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HybridAuthTest {

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private ReveilaAuthProperties authProperties;
    private UserService userService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        passwordEncoder = new BCryptPasswordEncoder();
        authProperties = new ReveilaAuthProperties();
        authProperties.setRoleMappings(Map.of(
                "Reveila-Admins", "ROLE_ADMIN",
                "Reveila-Operators", "ROLE_USER"
        ));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            if (u.getId() == null) {
                u.setId(UUID.randomUUID());
            }
            return u;
        });
        userService = new UserService(userRepository, passwordEncoder, authProperties);
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Test
    void createLocalUser_encodesPasswordAndPersistsNormalizedRoles() {
        when(userRepository.existsByUsername("alice")).thenReturn(false);

        User created = userService.createLocalUser(
                "alice", "s3cr3t!", "alice@example.com", "Alice",
                List.of("admin", "ROLE_USER"), null, "s3-alice"
        );

        assertEquals("alice", created.getUsername());
        assertEquals(User.PROVIDER_LOCAL, created.getAuthProvider());
        assertNotEquals("s3cr3t!", created.getPassword());
        assertTrue(passwordEncoder.matches("s3cr3t!", created.getPassword()));
        assertEquals(Set.of("ROLE_ADMIN", "ROLE_USER"), created.getRoles());
        Set<String> authNames = created.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());
        assertEquals(Set.of("ROLE_ADMIN", "ROLE_USER"), authNames);
    }

    @Test
    void resolveOrProvisionSsoUser_createsShadowRecordWithoutPasswordAndMapsRoles() {
        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(
                User.PROVIDER_OAUTH2, "https://idp.example.com", "sub-123"
        )).thenReturn(Optional.empty());
        when(userRepository.existsByUsername("bob@corp.com")).thenReturn(false);

        User provisioned = userService.resolveOrProvisionSsoUser(
                User.PROVIDER_OAUTH2,
                "https://idp.example.com",
                "sub-123",
                "bob@corp.com",
                "bob@corp.com",
                "Bob Smith",
                List.of("Reveila-Admins")
        );

        assertEquals("bob@corp.com", provisioned.getUsername());
        assertNull(provisioned.getPassword(), "SSO shadow users must never store passwords");
        assertEquals(User.PROVIDER_OAUTH2, provisioned.getAuthProvider());
        assertEquals("https://idp.example.com", provisioned.getIssuer());
        assertEquals("sub-123", provisioned.getExternalSubject());
        assertEquals(Set.of("ROLE_ADMIN"), provisioned.getRoles());
    }

    @Test
    void resolveOrProvisionSsoUser_preservesInternalReveilaRolesWhenSyncDisabled() {
        User existing = new User();
        existing.setId(UUID.randomUUID());
        existing.setUsername("carol@corp.com");
        existing.setAuthProvider(User.PROVIDER_SAML2);
        existing.setIssuer("https://saml.corp.com");
        existing.setExternalSubject("carol-id");
        existing.setRoles(Set.of("ROLE_ADMIN")); // Locally promoted in Reveila
        existing.setEnabled(true);

        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(
                User.PROVIDER_SAML2, "https://saml.corp.com", "carol-id"
        )).thenReturn(Optional.of(existing));

        authProperties.setSyncIdpRoles(false);
        User resolved = userService.resolveOrProvisionSsoUser(
                User.PROVIDER_SAML2,
                "https://saml.corp.com",
                "carol-id",
                "carol@corp.com",
                "carol@corp.com",
                "Carol",
                List.of("Reveila-Operators")
        );

        assertEquals(Set.of("ROLE_ADMIN"), resolved.getRoles(),
                "Reveila DB roles must remain authoritative when syncIdpRoles=false");
    }

    @Test
    void resolveOrProvisionSsoUser_rejectsDisabledShadowUser() {
        User disabled = new User();
        disabled.setUsername("dave@corp.com");
        disabled.setAuthProvider(User.PROVIDER_LDAP);
        disabled.setIssuer("corp.local");
        disabled.setExternalSubject("CN=Dave");
        disabled.setEnabled(false);

        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(
                User.PROVIDER_LDAP, "corp.local", "CN=Dave"
        )).thenReturn(Optional.of(disabled));

        assertThrows(DisabledException.class, () -> userService.resolveOrProvisionSsoUser(
                User.PROVIDER_LDAP, "corp.local", "CN=Dave", "dave", null, null, List.of()
        ));
    }

    @Test
    void resolveOrProvisionSsoUser_rejectsUnknownUserWhenJitDisabled() {
        authProperties.setJitProvisioningEnabled(false);
        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(any(), any(), any()))
                .thenReturn(Optional.empty());

        assertThrows(UsernameNotFoundException.class, () -> userService.resolveOrProvisionSsoUser(
                User.PROVIDER_OAUTH2, "https://idp.example.com", "unknown-sub", "u", null, null, List.of()
        ));
    }

    @Test
    void jwtConverter_resolvesShadowUserAndAttachesReveilaAuthorities() {
        when(userRepository.findByAuthProviderAndIssuerAndExternalSubject(
                User.PROVIDER_OAUTH2, "https://idp.example.com", "jwt-sub-1"
        )).thenReturn(Optional.empty());
        when(userRepository.existsByUsername("erin")).thenReturn(false);

        Jwt jwt = new Jwt(
                "token-val",
                Instant.now(),
                Instant.now().plusSeconds(3600),
                Map.of("alg", "RS256"),
                Map.of(
                        "iss", "https://idp.example.com",
                        "sub", "jwt-sub-1",
                        "preferred_username", "erin",
                        "email", "erin@corp.com",
                        "name", "Erin",
                        "groups", List.of("Reveila-Operators")
                )
        );

        ReveilaJwtAuthenticationConverter converter =
                new ReveilaJwtAuthenticationConverter(userService, authProperties);
        AbstractAuthenticationToken auth = converter.convert(jwt);

        assertNotNull(auth);
        assertInstanceOf(User.class, auth.getPrincipal());
        User principal = (User) auth.getPrincipal();
        assertEquals("erin", principal.getUsername());
        assertEquals(Set.of("ROLE_USER"), principal.getRoles());
    }

    @Test
    void updatePassword_rejectsSsoShadowAccount() {
        UUID ssoId = UUID.randomUUID();
        User ssoUser = new User();
        ssoUser.setId(ssoId);
        ssoUser.setUsername("sso-user");
        ssoUser.setAuthProvider(User.PROVIDER_OAUTH2);

        when(userRepository.findById(ssoId)).thenReturn(Optional.of(ssoUser));

        assertThrows(IllegalStateException.class, () -> userService.updatePassword(ssoId, "newPass123"));
    }

    @Test
    void tenantInterceptor_resolvesTenantFromReveilaUserPrincipal() {
        Organization org = mock(Organization.class);
        UUID orgId = UUID.randomUUID();
        when(org.getId()).thenReturn(orgId);

        User shadow = new User();
        shadow.setUsername("sso-tenant-user");
        shadow.setAuthProvider(User.PROVIDER_OAUTH2);
        shadow.setOrg(org);
        shadow.setRoles(Set.of("ROLE_USER"));

        ReveilaUserPrincipal wrapped = () -> shadow;
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(wrapped, null, shadow.getAuthorities())
        );

        TenantInterceptor interceptor = new TenantInterceptor();
        interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object());
        assertEquals(orgId, TenantContext.getTenantId());

        interceptor.afterCompletion(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object(), null);
        assertNull(TenantContext.getTenantId());
    }

    @Test
    void userManagementController_createsLocalUserAndUpdatesSsoRoles() {
        when(userRepository.existsByUsername("solo")).thenReturn(false);
        UserManagementController controller = new UserManagementController(userService);

        ResponseEntity<Object> createResp = controller.createUser(new UserManagementController.CreateUserRequest(
                "solo", "pass1234", "solo@local", "Solo User", Set.of("USER"), null
        ));
        assertEquals(HttpStatus.CREATED, createResp.getStatusCode());
        UserManagementController.UserSummary created =
                assertInstanceOf(UserManagementController.UserSummary.class, createResp.getBody());
        assertEquals("solo", created.username());
        assertEquals(Set.of("ROLE_USER"), created.roles());

        User ssoUser = new User();
        UUID ssoId = UUID.randomUUID();
        ssoUser.setId(ssoId);
        ssoUser.setUsername("corp-user");
        ssoUser.setAuthProvider(User.PROVIDER_SAML2);
        ssoUser.setRoles(Set.of("ROLE_USER"));
        when(userRepository.findById(ssoId)).thenReturn(Optional.of(ssoUser));

        ResponseEntity<Object> roleResp = controller.updateRoles(
                ssoId, new UserManagementController.UpdateRolesRequest(Set.of("ADMIN"))
        );
        assertEquals(HttpStatus.OK, roleResp.getStatusCode());
        UserManagementController.UserSummary promoted =
                assertInstanceOf(UserManagementController.UserSummary.class, roleResp.getBody());
        assertEquals(Set.of("ROLE_ADMIN"), promoted.roles());
    }
}
