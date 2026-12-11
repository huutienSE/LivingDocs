package com.livingdocs.identity.repository;

import com.livingdocs.identity.entity.ExternalIdentity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.*;

public interface ExternalIdentityRepository extends JpaRepository<ExternalIdentity, UUID> {
    Optional<ExternalIdentity> findByProviderAndIssuerAndSubject(
            String provider, String issuer, String subject);
}
