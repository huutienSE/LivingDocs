package com.livingdocs.webhook;

import java.security.*;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import com.livingdocs.config.WebhookIngressProperties;
import com.livingdocs.exception.WebhookIngressException;
import com.livingdocs.model.RepositoryConnectionError;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@Component @RequiredArgsConstructor
@EnableConfigurationProperties(WebhookIngressProperties.class)
public class WebhookSignatureVerifier {
    private final WebhookIngressProperties limits;
    public void verify(byte[] raw, String signature, byte[] secret) {
        if (raw==null || raw.length==0)
            throw new WebhookIngressException(RepositoryConnectionError.INVALID_REQUEST, "Webhook body is empty");
        if (raw.length>limits.getMaxBodyBytes())
            throw new WebhookIngressException(RepositoryConnectionError.PAYLOAD_TOO_LARGE, "Webhook body exceeds configured limit");
        if (secret==null || secret.length<16)
            throw new WebhookIngressException(RepositoryConnectionError.WEBHOOK_SECRET_UNAVAILABLE, "Webhook secret is missing or too short");
        if (signature==null || !signature.matches("sha256=[0-9a-fA-F]{64}"))
            throw new WebhookIngressException(RepositoryConnectionError.WEBHOOK_SIGNATURE_INVALID, "Invalid webhook signature");
        try {
            Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            if (!MessageDigest.isEqual(mac.doFinal(raw),HexFormat.of().parseHex(signature.substring(7))))
                throw new WebhookIngressException(RepositoryConnectionError.WEBHOOK_SIGNATURE_INVALID, "Invalid webhook signature");
        } catch (GeneralSecurityException unavailable) { throw new IllegalStateException("HMAC unavailable",unavailable); }
    }
}
