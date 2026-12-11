package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.config.OAuthProperties;
import com.livingdocs.identity.dto.response.*;
import com.livingdocs.identity.entity.*;
import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.exception.SessionException;
import com.livingdocs.identity.model.ExternalPrincipal;
import com.livingdocs.identity.repository.*;
import com.livingdocs.identity.security.*;
import com.livingdocs.identity.service.*;

import jakarta.servlet.http.*;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

@Service
@ConditionalOnProperty(name = "livingdocs.security.oauth.enabled", havingValue = "true")
public class OAuthFlowServiceImpl implements OAuthFlowService {
    private final OAuthContextRepository contexts;
    private final IdentityRepository identities;
    private final ExternalIdentityService external;
    private final SessionLifecycleService sessions;
    private final LoginService login;
    private final JwtTokenIssuer tokens;
    private final SessionRequestGuard guard;
    private final OAuthContextCodec codec;
    private final TransactionTemplate tx;
    private final ClientRegistrationRepository registrations;
    private final OAuthProperties properties;

    public OAuthFlowServiceImpl(
            OAuthContextRepository contexts,
            IdentityRepository identities,
            ExternalIdentityService external,
            SessionLifecycleService sessions,
            LoginService login,
            JwtTokenIssuer tokens,
            SessionRequestGuard guard,
            OAuthContextCodec codec,
            TransactionTemplate tx,
            ClientRegistrationRepository registrations,
            OAuthProperties properties) {
        this.contexts = contexts;
        this.identities = identities;
        this.external = external;
        this.sessions = sessions;
        this.login = login;
        this.tokens = tokens;
        this.guard = guard;
        this.codec = codec;
        this.tx = tx;
        this.registrations = registrations;
        this.properties = properties;
    }

    private String configuration(ClientRegistration r) {
        return OAuthContextCodec.hash(
                r.getClientId()
                        + "|"
                        + r.getRedirectUri()
                        + "|"
                        + r.getProviderDetails().getAuthorizationUri()
                        + "|"
                        + r.getProviderDetails().getTokenUri()
                        + "|"
                        + r.getProviderDetails().getUserInfoEndpoint().getUri()
                        + "|"
                        + r.getProviderDetails().getIssuerUri()
                        + "|"
                        + authorizationResponseIssuer(r)
                        + "|"
                        + new TreeSet<>(r.getScopes()));
    }

    private String authorizationResponseIssuer(ClientRegistration registration) {
        return properties
                .getAuthorizationResponseIssuers()
                .getOrDefault(
                        registration.getRegistrationId(),
                        registration.getProviderDetails().getIssuerUri());
    }

    private UUID active(UUID actor, HttpServletRequest r) {
        guard.requireOrigin(r.getHeader("Origin"));
        guard.requireCsrf(OAuthCookieFactory.read(r, "ld_csrf"), r.getHeader("X-CSRF-Token"));
        return sessions.requireActive(
                actor, OAuthCookieFactory.read(r, "ld_refresh"), r.getHeader("X-CSRF-Token"));
    }

    private static UUID browserId(HttpServletRequest r) {
        try {
            return UUID.fromString(browser(r).split("\\.")[0]);
        } catch (Exception e) {
            throw OAuthException.invalid();
        }
    }

    private static String browser(HttpServletRequest r) {
        String b = OAuthCookieFactory.read(r, "__Secure-ld-oauth");
        if (b == null || !b.matches("[a-f0-9-]{36}\\.[A-Za-z0-9_-]{43}"))
            throw OAuthException.invalid();
        return b;
    }

    private OAuthContext bound(HttpServletRequest r) {
        var c = contexts.lockId(browserId(r)).orElseThrow(OAuthException::invalid);
        if (!c.getExpiresAt().isAfter(Instant.now())
                || !c.getBrowserHash().equals(OAuthContextCodec.hash(browser(r))))
            throw OAuthException.invalid();
        return c;
    }

    public void start(
            OAuth2AuthorizationRequest a,
            String purpose,
            UUID actor,
            String proof,
            HttpServletRequest r,
            HttpServletResponse response) {
        // Same-origin GET fetch may omit Origin. Sec-Fetch-Site is browser-controlled;
        // cross-site navigations and clients without either proof stay denied.
        if (r.getHeader("Origin") != null) guard.requireOrigin(r.getHeader("Origin"));
        else if (!"same-origin".equals(r.getHeader("Sec-Fetch-Site")))
            throw SessionException.origin();

        UUID id = UUID.randomUUID();
        String binding = id + "." + OAuthContextCodec.secret(), csrf = OAuthContextCodec.secret();
        String provider = a.getAttribute("registration_id");
        tx.executeWithoutResult(
                t -> {
                    UUID session = actor == null ? null : active(actor, r);
                    if ("LINK".equals(purpose)) {
                        var p =
                                contexts.lockProof(OAuthContextCodec.hash(proof))
                                        .orElseThrow(OAuthException::invalid);
                        if (!p.getExpiresAt().isAfter(Instant.now())
                                || !"PROVEN".equals(p.getStatus())
                                || !actor.equals(p.getActorId())
                                || !session.equals(p.getSessionId()))
                            throw OAuthException.invalid();
                        p.consume();
                    }
                    String old = OAuthCookieFactory.read(r, "__Secure-ld-oauth");
                    if (old != null) {
                        try {
                            var previous = contexts.lockId(browserId(r));
                            previous.filter(
                                            c ->
                                                    c.getBrowserHash()
                                                            .equals(OAuthContextCodec.hash(old)))
                                    .ifPresent(OAuthContext::consume);
                        } catch (OAuthException ignored) {
                        }
                    }
                    Map<String, Object> payload = new HashMap<>();
                    payload.put(
                            "config", configuration(registrations.findByRegistrationId(provider)));
                    payload.put("uri", a.getAuthorizationUri());
                    payload.put("redirect", a.getRedirectUri());
                    payload.put("client", a.getClientId());
                    payload.put("scopes", a.getScopes());
                    payload.put("attributes", a.getAttributes());
                    payload.put("parameters", a.getAdditionalParameters());
                    payload.put("requestUri", a.getAuthorizationRequestUri());
                    contexts.saveAndFlush(
                            new OAuthContext(
                                    id,
                                    OAuthContextCodec.hash(a.getState()),
                                    OAuthContextCodec.hash(binding),
                                    OAuthContextCodec.hash(csrf),
                                    provider,
                                    purpose,
                                    codec.seal(id, payload),
                                    actor,
                                    session));
                });
        OAuthCookieFactory.issue(response, binding, csrf);
    }

    @SuppressWarnings("unchecked")
    public OAuth2AuthorizationRequest claim(HttpServletRequest r) {
        if (!"GET".equals(r.getMethod())) throw OAuthException.invalid();
        return tx.execute(
                t -> {
                    String state = r.getParameter("state");
                    if (r.getParameterValues("state") == null
                            || r.getParameterValues("state").length != 1)
                        throw OAuthException.invalid();
                    var c = bound(r);
                    if (!"PENDING".equals(c.getStatus())
                            || !c.getStateHash().equals(OAuthContextCodec.hash(state))
                            || !r.getRequestURI()
                                    .equals("/api/v1/auth/" + c.getProvider() + "/callback"))
                        throw OAuthException.invalid();
                    var responseParameters =
                            Set.of(
                                    "state",
                                    "code",
                                    "error",
                                    "error_description",
                                    "error_uri",
                                    "iss");
                    for (String key : r.getParameterMap().keySet()) {
                        // Google returns additional metadata (for example scope/authuser).
                        // RFC 6749 requires clients to ignore unrecognized response parameters;
                        // none of them supplies identity, granted scopes or authorization proof.
                        if (responseParameters.contains(key)) {
                            if (r.getParameterValues(key).length != 1)
                                throw OAuthException.invalid();
                        } else if (!"google".equals(c.getProvider())) {
                            throw OAuthException.invalid();
                        }
                    }
                    if ((r.getParameter("code") == null) == (r.getParameter("error") == null))
                        throw OAuthException.invalid();
                    Map<String, Object> p = codec.open(c.getId(), c.getPayload(), Map.class);
                    var reg = registrations.findByRegistrationId(c.getProvider());
                    if (reg == null
                            || !configuration(reg).equals(p.get("config"))
                            || !reg.getClientId().equals(p.get("client"))
                            || !reg.getRedirectUri().equals(p.get("redirect")))
                        throw OAuthException.invalid();
                    String iss = r.getParameter("iss");
                    boolean issuerRequired =
                            properties
                                    .getAuthorizationResponseIssuers()
                                    .containsKey(c.getProvider());
                    if ((issuerRequired && iss == null)
                            || (iss != null && !iss.equals(authorizationResponseIssuer(reg))))
                        throw OAuthException.invalid();
                    c.transition("EXCHANGING", "");
                    r.setAttribute("oauth.context", c.getId());
                    return OAuth2AuthorizationRequest.authorizationCode()
                            .authorizationUri((String) p.get("uri"))
                            .clientId((String) p.get("client"))
                            .redirectUri((String) p.get("redirect"))
                            .scopes(new HashSet<>((List<String>) p.get("scopes")))
                            .state(state)
                            .attributes(
                                    attrs ->
                                            attrs.putAll((Map<String, Object>) p.get("attributes")))
                            .additionalParameters((Map<String, Object>) p.get("parameters"))
                            .authorizationRequestUri((String) p.get("requestUri"))
                            .build();
                });
    }

    public void verified(HttpServletRequest r, OAuth2User user) {
        tx.executeWithoutResult(
                t -> {
                    var c = bound(r);
                    if (!"EXCHANGING".equals(c.getStatus())
                            || !c.getId().equals(r.getAttribute("oauth.context")))
                        throw OAuthException.invalid();
                    var reg = registrations.findByRegistrationId(c.getProvider());
                    String issuer = reg.getProviderDetails().getIssuerUri();
                    if (issuer == null) issuer = reg.getProviderDetails().getAuthorizationUri();
                    String subject = user.getName();
                    if (user instanceof OidcUser oidc) {
                        issuer = reg.getProviderDetails().getIssuerUri();
                        if (issuer == null || !issuer.equals(oidc.getIssuer().toString()))
                            throw OAuthException.invalid();
                        subject = oidc.getSubject();
                    }
                    var p =
                            new ExternalPrincipal(
                                    c.getProvider(),
                                    issuer,
                                    subject,
                                    user.getAttribute("email"),
                                    Boolean.TRUE.equals(user.getAttribute("email_verified")));
                    if ("REAUTH".equals(c.getPurpose()) && !external.owns(c.getActorId(), p))
                        throw OAuthException.invalid();
                    // Capture the authenticated epoch at callback, before browser completion.
                    // A disable/reactivate between these steps must not upgrade old provider proof.
                    var authenticated = external.authenticatedIdentity(p).orElse(null);
                    c.verified(codec.seal(c.getId(), new VerifiedPrincipal(p, authenticated)));
                });
    }

    public void failed(HttpServletRequest r) {
        markFailed(r, null);
    }

    public void failed(HttpServletRequest r, String safeCode) {
        markFailed(r, OAuthException.failure(safeCode).getCode());
    }

    private void markFailed(HttpServletRequest r, String safeCode) {
        tx.executeWithoutResult(
                t -> {
                    Object id = r.getAttribute("oauth.context");
                    if (id instanceof UUID uuid) {
                        contexts.lockId(uuid)
                                .ifPresent(
                                        c ->
                                                c.transition(
                                                        "FAILED",
                                                        safeCode == null
                                                                ? ""
                                                                : codec.seal(
                                                                        uuid,
                                                                        Map.of("code", safeCode))));
                    }
                });
    }

    public Object complete(HttpServletRequest r, HttpServletResponse response) {
        guard.requireOrigin(r.getHeader("Origin"));
        guard.requireCsrf(OAuthCookieFactory.read(r, "ld_oauth_csrf"), r.getHeader("X-OAuth-CSRF"));
        Object result;
        try {
            result = completeTransaction(r);
        } catch (DataIntegrityViolationException failure) {
            Throwable cause = failure;
            boolean duplicate = false;
            boolean knownConstraint = false;
            while (cause != null) {
                if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState()))
                    duplicate = true;
                if (cause instanceof ConstraintViolationException constraint
                        && constraint.getConstraintName() != null
                        && Set.of("uq_external_subject", "uq_identities_email")
                                .contains(constraint.getConstraintName())) knownConstraint = true;
                cause = cause.getCause();
            }
            boolean unique = duplicate && knownConstraint;
            if (!unique) throw failure;
            // The failed transaction has rolled back. A concurrent winner can now be resolved
            // safely.
            result = completeTransaction(r);
        }
        OAuthCookieFactory.clear(response);
        if (result instanceof OAuthException failure) throw failure;
        return result;
    }

    private Object completeTransaction(HttpServletRequest r) {
        return tx.execute(
                t -> {
                    // Lock session before context, matching start(). Read only an actor scalar:
                    // loading an entity here would cache stale context state before FOR UPDATE.
                    contexts.findActorId(browserId(r)).ifPresent(actor -> active(actor, r));
                    var c = bound(r);
                    if (!c.getCsrfHash()
                            .equals(OAuthContextCodec.hash(r.getHeader("X-OAuth-CSRF"))))
                        throw OAuthException.invalid();
                    if ("FAILED".equals(c.getStatus())) {
                        var error = codec.open(c.getId(), c.getPayload(), Map.class);
                        c.consume();
                        return OAuthException.failure((String) error.get("code"));
                    }
                    if (!"VERIFIED".equals(c.getStatus())) throw OAuthException.invalid();
                    var verified = codec.open(c.getId(), c.getPayload(), VerifiedPrincipal.class);
                    var p = verified.principal();
                    if (!"LOGIN".equals(c.getPurpose())) {
                        UUID session = active(c.getActorId(), r);
                        if (!session.equals(c.getSessionId())) throw OAuthException.invalid();
                        if ("REAUTH".equals(c.getPurpose())) {
                            String proof = OAuthContextCodec.secret();
                            c.proof(OAuthContextCodec.hash(proof));
                            return new OAuthReauthenticationResponse(proof, 300);
                        }
                        external.link(c.getActorId(), p);
                        c.consume();
                        return new OAuthLinkResponse(c.getProvider());
                    }
                    UUID identity = external.login(p);
                    var authenticated = verified.authenticated();
                    if (authenticated != null && !identity.equals(authenticated.identityId()))
                        throw OAuthException.invalid();
                    long epoch = authenticated == null ? 0 : authenticated.authnVersion();
                    var session = sessions.create(identity, epoch);
                    String jwt = tokens.issue(identity, epoch);
                    c.consume();
                    return new LoginCompletion(
                            new LoginResponse(jwt, JwtTokenIssuer.EXPIRES_IN_SECONDS), session);
                });
    }

    public String reauthenticate(UUID actor, String password, HttpServletRequest r) {
        return tx.execute(
                t -> {
                    UUID session = active(actor, r);
                    var identity = identities.findById(actor).orElseThrow(OAuthException::invalid);
                    if (!actor.equals(
                            login.verifyCredentials(identity.getEmail(), password).identityId()))
                        throw OAuthException.invalid();
                    String proof = OAuthContextCodec.secret();
                    UUID id = UUID.randomUUID();
                    var row =
                            new OAuthContext(
                                    id,
                                    OAuthContextCodec.hash(OAuthContextCodec.secret()),
                                    OAuthContextCodec.hash(OAuthContextCodec.secret()),
                                    OAuthContextCodec.hash(OAuthContextCodec.secret()),
                                    "local",
                                    "PROOF",
                                    "",
                                    actor,
                                    session);
                    row.proof(OAuthContextCodec.hash(proof));
                    contexts.save(row);
                    return proof;
                });
    }

    @Scheduled(fixedDelay = 60000)
    public void cleanup() {
        tx.executeWithoutResult(t -> contexts.deleteByExpiresAtBefore(Instant.now()));
    }

    public record VerifiedPrincipal(
            ExternalPrincipal principal, LoginService.AuthenticatedIdentity authenticated) {}

    public record LoginCompletion(
            LoginResponse response, SessionLifecycleService.BrowserSession session) {}
}
