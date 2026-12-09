package com.reveila.spring.config;

import java.io.IOException;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.NonNull;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.ldap.authentication.ad.ActiveDirectoryLdapAuthenticationProvider;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.saml2.provider.service.authentication.OpenSaml4AuthenticationProvider;
import org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import com.reveila.safety.SecretManager;
import com.reveila.spring.model.jpa.UserService;
import com.reveila.spring.security.ReveilaLdapUserDetailsMapper;
import com.reveila.spring.security.ReveilaOidcUserService;
import com.reveila.spring.security.ReveilaSaml2AuthenticationConverter;
import com.reveila.spring.security.TenantClientRegistrationRepository;
import com.reveila.spring.security.TenantJwtAuthenticationManagerResolver;
import com.reveila.spring.security.TenantLdapAuthenticationProvider;
import com.reveila.spring.security.TenantRelyingPartyRegistrationRepository;
import com.reveila.spring.service.TenantSsoService;
import com.reveila.system.Reveila;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(ReveilaAuthProperties.class)
public class SecurityConfig {

    private final Reveila reveila;
    private final ReveilaAuthProperties authProperties;

    public SecurityConfig(Reveila reveila, ReveilaAuthProperties authProperties) {
        this.reveila = reveila;
        this.authProperties = authProperties;
    }

    @Bean
    public SecurityFilterChain filterChain(
            HttpSecurity http,
            UserService userService,
            TenantSsoService tenantSsoService,
            ObjectProvider<JwtDecoder> globalJwtDecoderProvider,
            ObjectProvider<ClientRegistrationRepository> globalClientRegistrationProvider,
            ObjectProvider<RelyingPartyRegistrationRepository> globalSamlRegistrationProvider
    ) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterBefore(jitTokenAuthenticationFilter(), BasicAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/public/**", "/api/sandbox/**", "/api/governance/**").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated());

        // 1. Local DB + Per-Tenant/Global Active Directory / LDAP Basic Authentication
        http.httpBasic(basic -> {
        });

        // 2. Multi-Tenant OAuth2 / OIDC Resource Server (Bearer JWT routed by X-Tenant-Id / iss)
        TenantJwtAuthenticationManagerResolver jwtResolver = new TenantJwtAuthenticationManagerResolver(
                tenantSsoService,
                userService,
                authProperties,
                globalJwtDecoderProvider.getIfAvailable()
        );
        http.oauth2ResourceServer(oauth2 -> oauth2
                .authenticationManagerResolver(jwtResolver));

        // 3. Multi-Tenant OAuth2 / OIDC Browser Login (/oauth2/authorization/{registrationId})
        TenantClientRegistrationRepository tenantClients = new TenantClientRegistrationRepository(
                tenantSsoService,
                globalClientRegistrationProvider.getIfAvailable()
        );
        ReveilaOidcUserService oidcUserService =
                new ReveilaOidcUserService(userService, authProperties, tenantSsoService);
        http.oauth2Login(oauth2 -> oauth2
                .clientRegistrationRepository(tenantClients)
                .userInfoEndpoint(userInfo -> userInfo.oidcUserService(oidcUserService)));

        // 4. Multi-Tenant SAML 2.0 Login (/saml2/authenticate/{registrationId})
        TenantRelyingPartyRegistrationRepository tenantSamlParties = new TenantRelyingPartyRegistrationRepository(
                tenantSsoService,
                globalSamlRegistrationProvider.getIfAvailable()
        );
        OpenSaml4AuthenticationProvider samlProvider = new OpenSaml4AuthenticationProvider();
        samlProvider.setResponseAuthenticationConverter(
                new ReveilaSaml2AuthenticationConverter(userService, tenantSsoService)
        );
        http.saml2Login(saml2 -> saml2
                .relyingPartyRegistrationRepository(tenantSamlParties)
                .authenticationManager(new ProviderManager(samlProvider)));

        return http.build();
    }

    /**
     * Authenticates isolated Docker sandbox callbacks carrying a valid JIT Bearer token
     * and inter-node ClusterService RPCs carrying a valid cluster secret token.
     */
    private OncePerRequestFilter jitTokenAuthenticationFilter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(
                    @NonNull HttpServletRequest request,
                    @NonNull HttpServletResponse response,
                    @NonNull FilterChain filterChain) throws ServletException, IOException {
                if (SecurityContextHolder.getContext().getAuthentication() == null) {
                    String clusterToken = request.getHeader(com.reveila.system.Constants.CLUSTER_TOKEN_HEADER);
                    if (clusterToken != null && !clusterToken.isBlank() && isValidClusterToken(clusterToken)) {
                        UsernamePasswordAuthenticationToken clusterAuth =
                                new UsernamePasswordAuthenticationToken(
                                        "reveila-cluster-peer",
                                        clusterToken,
                                        List.of(new SimpleGrantedAuthority("ROLE_SYSTEM")));
                        SecurityContextHolder.getContext().setAuthentication(clusterAuth);
                    }
                }
                if (SecurityContextHolder.getContext().getAuthentication() == null) {
                    String authHeader = request.getHeader("Authorization");
                    if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        String token = authHeader.substring(7).trim();
                        if (!token.isEmpty() && isValidJitToken(token)) {
                            UsernamePasswordAuthenticationToken authentication =
                                    new UsernamePasswordAuthenticationToken(
                                            "jit-sandbox-worker",
                                            token,
                                            List.of(
                                                    new SimpleGrantedAuthority("ROLE_SYSTEM"),
                                                    new SimpleGrantedAuthority("ROLE_PLUGIN")
                                            ));
                            SecurityContextHolder.getContext().setAuthentication(authentication);
                        }
                    }
                }
                filterChain.doFilter(request, response);
            }
        };
    }

    private boolean isValidClusterToken(String token) {
        try {
            if (reveila != null && reveila.getSystemContext() != null) {
                String expected = reveila.getSystemContext().getProperties()
                        .getProperty(com.reveila.system.Constants.CLUSTER_SECRET);
                return expected != null && !expected.isBlank() && expected.equals(token);
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private boolean isValidJitToken(String token) {
        try {
            if (reveila != null && reveila.getSystemContext() != null) {
                Object smObj = reveila.getSystemContext().getProxy("SecretManager").getInstance();
                if (smObj instanceof SecretManager sm) {
                    return sm.validateToken(token);
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Bean
    public RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.fromHierarchy("ROLE_ADMIN > ROLE_USER \n ROLE_USER > ROLE_GUEST");
    }

    @Bean
    @ConditionalOnProperty(prefix = "reveila.auth", name = "local-enabled", havingValue = "true", matchIfMissing = true)
    public DaoAuthenticationProvider authenticationProvider(
            UserService userService,
            PasswordEncoder passwordEncoder
    ) {
        DaoAuthenticationProvider authProvider = new DaoAuthenticationProvider(userService);
        authProvider.setPasswordEncoder(passwordEncoder);
        return authProvider;
    }

    @Bean
    public TenantLdapAuthenticationProvider tenantLdapAuthenticationProvider(
            TenantSsoService tenantSsoService,
            UserService userService
    ) {
        return new TenantLdapAuthenticationProvider(tenantSsoService, userService, authProperties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "reveila.auth.ldap", name = "enabled", havingValue = "true")
    public ActiveDirectoryLdapAuthenticationProvider activeDirectoryAuthenticationProvider(
            UserService userService
    ) {
        ReveilaAuthProperties.Ldap ldap = authProperties.getLdap();
        String rootDn = (ldap.getRootDn() != null && !ldap.getRootDn().isBlank()) ? ldap.getRootDn() : null;
        ActiveDirectoryLdapAuthenticationProvider provider =
                new ActiveDirectoryLdapAuthenticationProvider(ldap.getDomain(), ldap.getUrl(), rootDn);
        provider.setConvertSubErrorCodesToExceptions(true);
        provider.setUseAuthenticationRequestCredentials(true);
        if (ldap.getSearchFilter() != null && !ldap.getSearchFilter().isBlank()) {
            provider.setSearchFilter(ldap.getSearchFilter());
        }
        provider.setUserDetailsContextMapper(new ReveilaLdapUserDetailsMapper(userService, authProperties));
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authConfig) throws Exception {
        return authConfig.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
