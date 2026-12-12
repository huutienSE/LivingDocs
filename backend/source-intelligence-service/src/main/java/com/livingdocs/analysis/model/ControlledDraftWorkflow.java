package com.livingdocs.analysis.model;

import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public final class ControlledDraftWorkflow {
    private ControlledDraftWorkflow() {}

    public record Scope(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId) {}

    public record Source(TargetKind targetKind, String targetRef, String headSha, String comparisonSha,
                         String configRevision, RepositoryEventAuthority authority) {}

    public record SourceSide(String sha, String value, int startLine, int endLine) {}

    public record Fact(String evidenceId, String path, String symbol, String facet, SourceSide before, SourceSide after) {}

    public record Candidate(String candidateId, UUID documentId, UUID documentVersionId, String documentBoundSha,
                            UUID bindingId, String claimId, String httpMethod, Fact fact) {}

    public record Seed(Source source, List<Candidate> candidates, String reason) {
        public Seed {
            candidates = List.copyOf(candidates);
        }
    }

    public enum State {
        PREPARING, INDEXING, EXECUTING, MATERIALIZING, PREVIEW, DRAFT_CREATED,
        INCONCLUSIVE, BLOCKED, STALE, TIMED_OUT
    }

    public record Claim(Scope scope, UUID jobId, UUID lease) {}

    public record Work(Claim claim, String attemptId, UUID executionId, UUID operationId, Instant deadline,
                       Seed seed, State state, JsonNode execution, JsonNode materialization, int polls) {}

    public record Readback(String state, String reason, UUID executionId, UUID draftVersionId,
                           String confidenceBand, boolean needsAttention, String verdict) {}
}
