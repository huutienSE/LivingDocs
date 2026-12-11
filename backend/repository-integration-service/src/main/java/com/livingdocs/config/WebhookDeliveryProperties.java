package com.livingdocs.config;

import java.nio.file.Path;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration for durable webhook admission (API-068). Disabled by default (fail-closed). */
@Getter
@ConfigurationProperties("livingdocs.webhook.admission")
public final class WebhookDeliveryProperties {
    private final boolean enabled;
    private final Path secretPath;

    public WebhookDeliveryProperties(Boolean enabled, Path secretPath) {
        this.enabled = Boolean.TRUE.equals(enabled);
        this.secretPath = secretPath;
    }
}
