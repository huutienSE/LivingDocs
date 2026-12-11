package com.livingdocs.webhook;

import org.springframework.stereotype.Component;

@Component
public class WebhookClassifier {
    public Intent classify(String event, String action, boolean created, boolean deleted) {
        if (event.equals("pull_request") && java.util.Set.of("opened","synchronize","reopened").contains(action))
            return new Intent("PR_VERIFICATION","PULL_REQUEST","PR_BASE_HEAD");
        if (event.equals("push") && !deleted)
            return new Intent("OFFICIAL_PROCESSING","TRACKED_BRANCH",created ? "INITIAL_ASSESSMENT" : "PUSH_BEFORE_AFTER");
        return null;
    }
    public record Intent(String processingMode,String targetKind,String comparisonKind) {}
}
