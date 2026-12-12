package com.livingdocs.service;

import com.livingdocs.dto.response.WebhookDeliveryResponse;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Public API-068 use-case boundary: raw-body HMAC verification followed by durable atomic admission. */
public interface WebhookDeliveryService {
    WebhookDeliveryResponse handle(InputStream body, Map<String, List<String>> headers, UUID correlationId);
}
