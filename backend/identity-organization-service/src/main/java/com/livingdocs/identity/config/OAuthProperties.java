package com.livingdocs.identity.config;

import lombok.*;

import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("livingdocs.security.oauth")
public class OAuthProperties {
    private boolean enabled;
    private String keyPath = "";
    private String origin = "";
    private String completionUri = "";
}
