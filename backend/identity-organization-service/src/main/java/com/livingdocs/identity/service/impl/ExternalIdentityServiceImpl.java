package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.entity.*;
import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.model.ExternalPrincipal;
import com.livingdocs.identity.repository.*;
import com.livingdocs.identity.service.ExternalIdentityService;
import com.livingdocs.identity.service.LoginService.AuthenticatedIdentity;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional
public class ExternalIdentityServiceImpl implements ExternalIdentityService {
    private final IdentityRepository identities;
    private final ExternalIdentityRepository external;

    private void validate(ExternalPrincipal p) {
        if (p == null
                || p.provider() == null
                || !p.provider().matches("[a-z0-9-]{1,64}")
                || p.issuer() == null
                || p.issuer().isBlank()
                || p.issuer().length() > 512
                || p.subject() == null
                || p.subject().isBlank()
                || p.subject().length() > 255) throw OAuthException.invalid();
    }

    private void active(UUID id) {
        if (!identities.findById(id).map(i -> "ACTIVE".equals(i.getStatus())).orElse(false))
            throw OAuthException.invalid();
    }

    @Transactional(readOnly = true)
    public Optional<AuthenticatedIdentity> authenticatedIdentity(ExternalPrincipal p) {
        validate(p);
        return external.findByProviderAndIssuerAndSubject(p.provider(), p.issuer(), p.subject())
                .map(
                        link -> {
                            var identity =
                                    identities
                                            .findById(link.getIdentityId())
                                            .orElseThrow(OAuthException::invalid);
                            if (!"ACTIVE".equals(identity.getStatus()))
                                throw OAuthException.invalid();
                            return new AuthenticatedIdentity(
                                    identity.getIdentityId(), identity.getAuthnVersion());
                        });
    }

    public UUID login(ExternalPrincipal p) {
        validate(p);
        var existing =
                external.findByProviderAndIssuerAndSubject(p.provider(), p.issuer(), p.subject());
        if (existing.isPresent()) {
            active(existing.get().getIdentityId());
            existing.get().recordLogin();
            return existing.get().getIdentityId();
        }
        if (!p.verified()
                || p.email() == null
                || p.email().length() > 320
                || !p.email().matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
            throw OAuthException.failure("OAUTH_EMAIL_UNVERIFIED");
        String email = p.email().strip();
        if (identities.findByNormalizedEmail(email).isPresent()) throw OAuthException.conflict();
        var identity = identities.saveAndFlush(Identity.external(email));
        external.saveAndFlush(
                new ExternalIdentity(
                        identity.getIdentityId(), p.provider(), p.issuer(), p.subject()));
        return identity.getIdentityId();
    }

    public void link(UUID actor, ExternalPrincipal p) {
        validate(p);
        active(actor);
        var old = external.findByProviderAndIssuerAndSubject(p.provider(), p.issuer(), p.subject());
        if (old.isPresent()) {
            if (!old.get().getIdentityId().equals(actor)) throw OAuthException.conflict();
            return;
        }
        external.saveAndFlush(new ExternalIdentity(actor, p.provider(), p.issuer(), p.subject()));
    }

    @Transactional(readOnly = true)
    public boolean owns(UUID actor, ExternalPrincipal p) {
        validate(p);
        return external.findByProviderAndIssuerAndSubject(p.provider(), p.issuer(), p.subject())
                .map(e -> actor.equals(e.getIdentityId()))
                .orElse(false);
    }
}
