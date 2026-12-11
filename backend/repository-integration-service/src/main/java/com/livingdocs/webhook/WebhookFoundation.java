package com.livingdocs.webhook;

import com.livingdocs.model.TargetKind;
import com.livingdocs.repository.WebhookBindingDirectory;
import java.time.Instant;
import java.util.UUID;

public interface WebhookFoundation {
    java.util.List<Proposal> prepare(VerifiedWebhookParser.VerifiedPayload payload);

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
            RepositoryIdentity headRepository,
            String headRef,
            String mergeBaseSha) {

        public Proposal(
                WebhookBindingDirectory.Binding binding, TargetKind kind, String ref,
                WebhookClassifier.Intent intent, String baseSha, String headSha, String baseRef,
                String sourceRepositoryId, boolean forcePush, boolean deleted, String configRevision,
                long bindingRevision, long policyRevision, long expectedObservationVersion, Instant expiresAt,
                UUID githubConnectionId, RepositoryIdentity repository, RepositoryIdentity headRepository) {
            this(binding, kind, ref, intent, baseSha, headSha, baseRef, sourceRepositoryId, forcePush, deleted,
                    configRevision, bindingRevision, policyRevision, expectedObservationVersion, expiresAt,
                    githubConnectionId, repository, headRepository, null, null);
        }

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
