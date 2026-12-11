package com.livingdocs.controller;

import com.livingdocs.dto.response.WebhookDeliveryResponse;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.security.SourceCorrelationFilter;
import com.livingdocs.service.WebhookDeliveryService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public API-068 GitHub HMAC webhook endpoint. Active only when durable admission is enabled. */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "livingdocs.webhook.admission.enabled", havingValue = "true")
public class WebhookDeliveryController {
    private final WebhookDeliveryService webhookDeliveryService;

    @PostMapping("/integrations/github/webhooks")
    public ResponseEntity<WebhookDeliveryResponse> receiveWebhook(HttpServletRequest request) throws IOException {
        String contentType = request.getContentType();
        if (contentType == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE);
        }
        try {
            MediaType parsed = MediaType.parseMediaType(contentType);
            if (parsed.isWildcardType() || parsed.isWildcardSubtype()
                    || !MediaType.APPLICATION_JSON.isCompatibleWith(parsed)) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE);
            }
        } catch (IllegalArgumentException invalid) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE);
        }

        Map<String, List<String>> headers = new LinkedHashMap<>();
        var names = request.getHeaderNames();
        if (names != null) {
            while (names.hasMoreElements()) {
                String name = names.nextElement();
                headers.put(name, Collections.list(request.getHeaders(name)));
            }
        }

        UUID correlationId = resolveCorrelationId(request);
        WebhookDeliveryResponse response = webhookDeliveryService.handle(request.getInputStream(), headers, correlationId);
        return ResponseEntity.accepted()
                .cacheControl(CacheControl.noStore())
                .header("X-Correlation-ID", correlationId.toString())
                .body(response);
    }

    private static UUID resolveCorrelationId(HttpServletRequest request) {
        Object attr = request.getAttribute(SourceCorrelationFilter.ATTRIBUTE);
        if (attr instanceof String text) {
            try {
                return UUID.fromString(text);
            } catch (IllegalArgumentException ignored) {
                // Fall through to generated UUID
            }
        }
        UUID generated = UUID.randomUUID();
        request.setAttribute(SourceCorrelationFilter.ATTRIBUTE, generated.toString());
        return generated;
    }
}
