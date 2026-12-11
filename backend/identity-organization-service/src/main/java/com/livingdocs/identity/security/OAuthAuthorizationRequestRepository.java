package com.livingdocs.identity.security;

import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.service.OAuthFlowService;

import jakarta.servlet.http.*;

import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

public class OAuthAuthorizationRequestRepository
        implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private final OAuthFlowService flow;

    public OAuthAuthorizationRequestRepository(OAuthFlowService flow) {
        this.flow = flow;
    }

    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        throw new UnsupportedOperationException("Only atomic remove/claim is supported");
    }

    public OAuth2AuthorizationRequest removeAuthorizationRequest(
            HttpServletRequest req, HttpServletResponse res) {
        try {
            return flow.claim(req);
        } catch (OAuthException ex) {
            throw new OAuth2AuthenticationException(new OAuth2Error("invalid_request"));
        }
    }

    public void saveAuthorizationRequest(
            OAuth2AuthorizationRequest value, HttpServletRequest req, HttpServletResponse res) {
        throw new UnsupportedOperationException("Start controller owns persistence");
    }
}
