package com.reveila.spring.security;

import com.reveila.spring.model.jpa.User;

/**
 * Common contract for any Spring Security principal backed by a Reveila {@link User}
 * (local DB accounts, JWT-authenticated SSO users, OIDC browser sessions, SAML2 assertions,
 * and LDAP/AD users).
 */
public interface ReveilaUserPrincipal {
    User getReveilaUser();
}
