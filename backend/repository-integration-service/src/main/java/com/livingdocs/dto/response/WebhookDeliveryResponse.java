package com.livingdocs.dto.response;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** HTTP 202 response DTO for API-068 GitHub webhook admission. */
@Getter
@AllArgsConstructor
public class WebhookDeliveryResponse {
    private final String deliveryId;
    private final String outcome;
    private final int acceptedCount;
}
