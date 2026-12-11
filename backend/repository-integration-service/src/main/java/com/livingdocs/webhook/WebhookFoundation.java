package com.livingdocs.webhook;

import com.livingdocs.model.TargetKind;
import com.livingdocs.repository.WebhookBindingDirectory;
import java.time.Instant;
import java.util.UUID;

public interface WebhookFoundation {
    ListWrapperResult prepareResult(VerifiedWebhookParser.VerifiedPayload payload);

    default java.util.List<Proposal> prepare(VerifiedWebhookParser.VerifiedPayload payload) {
        return prepareResult(payload).proposals();
    }

    record ListWrapperResult(java.util.List<Proposal> proposals) {}

    /** PR4 must recheck all fences and currentness before core+receipt+occurrence+outbox in one transaction. */
    record Proposal(
            WebhookBindingDirectory.Binding binding,
            TargetKind kind,
            String ref,
            WebhookClassifier.Intent intent,
            String baseSha,
            String headSha,
            String baseRef,
            String sourceRepositoryId,
            boolean forcePush,
            boolean deleted,
            String configRevision,
            long bindingRevision,
            long policyRevision,
            long expectedObservationVersion,
            Instant expiresAt,
            UUID githubConnectionId,
            RepositoryIdentity repository,
            RepositoryIdentity headRepository) {

        public Proposal(
                WebhookBindingDirectory.Binding binding,
                TargetKind kind,
                String ref,
                WebhookClassifier.Intent intent,
                String baseSha,
                String headSha,
                String baseRef,
                String sourceRepositoryId,
                boolean forcePush,
                boolean deleted,
                String configRevision,
                long bindingRevision,
                long policyRevision,
                long expectedObservationVersion,
                Instant expiresAt) {
            this(binding, kind, ref, intent, baseSha, headSha, baseRef, sourceRepositoryId, forcePush, deleted,
                    configRevision, bindingRevision, policyRevision, expectedObservationVersion, expiresAt,
                    null, null, null);
        }

        public String canonicalRef() {
            return kind == TargetKind.PR ? "refs/pull/" + ref + "/head" : ref;
        }
    }
}
