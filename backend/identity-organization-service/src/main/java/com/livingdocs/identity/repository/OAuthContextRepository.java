package com.livingdocs.identity.repository;

import com.livingdocs.identity.entity.OAuthContext;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.*;

public interface OAuthContextRepository extends JpaRepository<OAuthContext, UUID> {
    /** Scalar projection avoids populating the persistence context before taking the row lock. */
    @Query("select c.actorId from OAuthContext c where c.id=:id")
    Optional<UUID> findActorId(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from OAuthContext c where c.stateHash=:hash")
    Optional<OAuthContext> lockState(@Param("hash") String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from OAuthContext c where c.id=:id")
    Optional<OAuthContext> lockId(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from OAuthContext c where c.proofHash=:hash")
    Optional<OAuthContext> lockProof(@Param("hash") String hash);

    long deleteByExpiresAtBefore(Instant time);
}
