package com.livingdocs.identity.service;

import jakarta.servlet.http.*;

import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.user.OAuth2User;

import java.util.UUID;

public interface OAuthFlowService {
    void start(
            OAuth2AuthorizationRequest authorization,
            String purpose,
            UUID actor,
            String proof,
            HttpServletRequest request,
            HttpServletResponse response);

    OAuth2AuthorizationRequest claim(HttpServletRequest request);

    void verified(HttpServletRequest request, OAuth2User user);

    void failed(HttpServletRequest request);

    void failed(HttpServletRequest request, String safeCode);

    Object complete(HttpServletRequest request, HttpServletResponse response);

    String reauthenticate(UUID actor, String password, HttpServletRequest request);
}
