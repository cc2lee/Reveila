package com.reveila.spring.repository.jpa;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.reveila.spring.model.jpa.TenantSsoConfig;

@org.springframework.stereotype.Repository
public interface TenantSsoConfigRepository extends JpaRepository<TenantSsoConfig, UUID> {

    List<TenantSsoConfig> findByOrg_Id(UUID orgId);

    List<TenantSsoConfig> findByOrg_IdAndEnabledTrue(UUID orgId);

    Optional<TenantSsoConfig> findByRegistrationIdAndEnabledTrue(String registrationId);

    Optional<TenantSsoConfig> findByOrg_IdAndProviderType(UUID orgId, String providerType);

    Optional<TenantSsoConfig> findByOrg_IdAndProviderTypeAndEnabledTrue(UUID orgId, String providerType);

    Optional<TenantSsoConfig> findByProviderTypeAndIssuerUriAndEnabledTrue(String providerType, String issuerUri);

    Optional<TenantSsoConfig> findByProviderTypeAndLdapDomainIgnoreCaseAndEnabledTrue(String providerType, String ldapDomain);

    boolean existsByEnabledTrue();

    boolean existsByProviderTypeAndEnabledTrue(String providerType);
}
