package com.livingdocs.webhook;

import com.livingdocs.config.WebhookDeliveryProperties;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/** Loads the external webhook HMAC secret per call and zeros the byte buffer immediately after use. */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(WebhookDeliveryProperties.class)
public class WebhookSecretProvider {
    private static final int MAX_SECRET_BYTES = 4096;

    private final WebhookDeliveryProperties properties;

    public <T> T withSecret(Function<byte[], T> consumer) {
        Objects.requireNonNull(consumer, "consumer required");
        Path secretPath = properties.getSecretPath();
        if (secretPath == null || !Files.isRegularFile(secretPath)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_SECRET_UNAVAILABLE);
        }
        byte[] secret;
        try (var input = Files.newInputStream(secretPath)) {
            secret = input.readNBytes(MAX_SECRET_BYTES + 1);
        } catch (IOException unavailable) {
            throw new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_SECRET_UNAVAILABLE, unavailable);
        }
        if (secret.length < 16 || secret.length > MAX_SECRET_BYTES) {
            Arrays.fill(secret, (byte) 0);
            throw new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_SECRET_UNAVAILABLE);
        }
        try {
            return consumer.apply(secret);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }
}
