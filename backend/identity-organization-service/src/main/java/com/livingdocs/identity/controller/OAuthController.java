package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.*;
import com.livingdocs.identity.dto.response.*;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.security.*;
import com.livingdocs.identity.service.OAuthFlowService;
import com.livingdocs.identity.service.impl.OAuthFlowServiceImpl.LoginCompletion;

import io.swagger.v3.oas.annotations.Operation;

import jakarta.servlet.http.*;
import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "livingdocs.security.oauth.enabled", havingValue = "true")
public class OAuthController {
    private final OAuthFlowService flow;
    private final OAuth2AuthorizationRequestResolver resolver;
    private final OAuthRateLimiter limiter;
    private final SessionCookieFactory cookies;

    private ResponseEntity<SuccessResponse<OAuthStartResponse>> start(
            String provider,
            String purpose,
            UUID actor,
            String proof,
            HttpServletRequest req,
            HttpServletResponse res) {
        limiter.check(req.getRemoteAddr());
        var a = resolver.resolve(req, provider);
        flow.start(a, purpose, actor, proof, req, res);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        SuccessResponse.of(
                                SuccessCode.OAUTH_STARTED,
                                new OAuthStartResponse(a.getAuthorizationRequestUri(), 600)));
    }

    @Operation(operationId = "OAuthProviderStart")
    @GetMapping("/api/v1/auth/{provider}/start")
    public ResponseEntity<SuccessResponse<OAuthStartResponse>> start(
            @PathVariable String provider, HttpServletRequest req, HttpServletResponse res) {
        return start(provider, "LOGIN", null, null, req, res);
    }

    @Operation(operationId = "OAuthLinkStart")
    @PostMapping("/api/v1/auth/{provider}/link/start")
    public ResponseEntity<SuccessResponse<OAuthStartResponse>> link(
            @PathVariable String provider,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody OAuthLinkStartRequest body,
            HttpServletRequest req,
            HttpServletResponse res) {
        return start(
                provider, "LINK", UUID.fromString(jwt.getSubject()), body.getProof(), req, res);
    }

    @Operation(operationId = "OAuthReauthenticationStart")
    @PostMapping("/api/v1/auth/{provider}/reauthentication/start")
    public ResponseEntity<SuccessResponse<OAuthStartResponse>> reauth(
            @PathVariable String provider,
            @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest req,
            HttpServletResponse res) {
        return start(provider, "REAUTH", UUID.fromString(jwt.getSubject()), null, req, res);
    }

    @Operation(operationId = "OAuthPasswordProof")
    @PostMapping("/api/v1/auth/oauth/reauthenticate")
    public ResponseEntity<SuccessResponse<OAuthReauthenticationResponse>> password(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody OAuthReauthenticationRequest body,
            HttpServletRequest req) {
        String proof =
                flow.reauthenticate(UUID.fromString(jwt.getSubject()), body.getPassword(), req);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        SuccessResponse.of(
                                SuccessCode.OAUTH_REAUTHENTICATED,
                                new OAuthReauthenticationResponse(proof, 300)));
    }

    @Operation(operationId = "OAuthComplete")
    @PostMapping("/api/v1/auth/oauth/complete")
    public ResponseEntity<?> complete(HttpServletRequest req, HttpServletResponse res) {
        Object result = flow.complete(req, res);
        if (result instanceof LoginCompletion c) {
            for (String cookie : cookies.issued(c.session())) res.addHeader("Set-Cookie", cookie);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(SuccessResponse.of(SuccessCode.LOGIN_SUCCEEDED, c.response()));
        }
        if (result instanceof OAuthReauthenticationResponse proof)
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(SuccessResponse.of(SuccessCode.OAUTH_REAUTHENTICATED, proof));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.OAUTH_LINKED, (OAuthLinkResponse) result));
    }
}
