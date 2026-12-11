package com.livingdocs.webhook;
import com.livingdocs.repository.WebhookBindingDirectory;
import com.livingdocs.model.TargetKind;
import java.time.Instant;
import java.util.List;
public interface WebhookFoundation {
    List<Proposal> prepare(VerifiedWebhookParser.VerifiedPayload payload);
    /** PR4 must recheck all fences and currentness before core+receipt+occurrence+outbox in one transaction. */
    public record Proposal(WebhookBindingDirectory.Binding binding,TargetKind kind,String ref,WebhookClassifier.Intent intent,
            String baseSha,String headSha,String baseRef,String sourceRepositoryId,boolean forcePush,boolean deleted,
            String configRevision,long bindingRevision,long policyRevision,long expectedObservationVersion,Instant expiresAt) {
        public String canonicalRef() { return kind==TargetKind.PR ? "refs/pull/"+ref+"/head" : ref; }
    }
}
