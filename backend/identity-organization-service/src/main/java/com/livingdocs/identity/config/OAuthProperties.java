package com.livingdocs.identity.config;

import lombok.*;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

@Getter
@Setter
@ConfigurationProperties("livingdocs.security.oauth")
public class OAuthProperties {
    private boolean enabled;
    private String keyPath = "";
    private String origin = "";
    private String completionUri = "";
    // Explicit RFC 9207 issuer support, separate from OIDC discovery and identity namespaces.
    private Map<String, String> authorizationResponseIssuers = new HashMap<>();
}
