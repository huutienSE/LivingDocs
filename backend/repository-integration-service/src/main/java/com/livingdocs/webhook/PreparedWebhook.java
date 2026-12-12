package com.livingdocs.webhook;

import com.livingdocs.model.SourceRequestDeadline;
import java.util.List;
import java.util.Objects;

/** PR4 must use this same remaining deadline for admission; this is never a durable receipt or ACK. */
public record PreparedWebhook(
        List<WebhookFoundation.Proposal> proposals,
        SourceRequestDeadline deadline,
        String deliveryId,
        String event) {

    public PreparedWebhook {
        proposals = List.copyOf(proposals);
        Objects.requireNonNull(deadline);
    }

    public PreparedWebhook(List<WebhookFoundation.Proposal> proposals, SourceRequestDeadline deadline) {
        this(proposals, deadline, null, null);
    }
}
