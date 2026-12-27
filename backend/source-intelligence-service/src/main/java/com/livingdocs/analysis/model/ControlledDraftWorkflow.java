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

    public record Locator(String path, String symbol, String sha, int startLine, int endLine) {}

    public record Fact(String evidenceId, String path, String symbol, String facet, SourceSide before, SourceSide after,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                       List<Locator> supports) {
        public Fact(String id, String path, String symbol, String facet, SourceSide before, SourceSide after) {
            this(id, path, symbol, facet, before, after, List.of());
        }
        public Fact { supports = supports == null ? List.of() : List.copyOf(supports); }
    }

    public record Candidate(String candidateId, UUID documentId, UUID documentVersionId, String documentBoundSha,
                            UUID bindingId, String claimId, String httpMethod, Fact fact, String sectionHint,
                            List<Fact> supportingFacts) {
        public Candidate {
            supportingFacts = supportingFacts == null ? List.of() : List.copyOf(supportingFacts);
            if (supportingFacts.size() > 7) throw new IllegalArgumentException("Source evidence budget exceeded");
        }
        public Candidate(String id, UUID doc, UUID version, String bound, UUID binding, String claim,
                         String method, Fact fact, String hint) {
            this(id, doc, version, bound, binding, claim, method, fact, hint, List.of());
        }
        private static final List<String> OBSERVATIONS = List.of("EFFECT_GET_DEFAULT_BASE",
                "CONDITIONAL_REUSE_OR_CREATE", "RESTORE_FIELDS_AND_KEYED_ITEMS", "FIRST_MISSING_KEY",
                "NO_GAP_LAST_ITEM", "PRINCIPAL_PARAMETER_NULL_FILTER_DESC_FIRST", "RETURN_RECORD_OR_NULL");

        public boolean pinnedChain(Source source) {
            return supportingFacts.size() == 7 && fact.before() != null && source.authority() != null
                    && ("link:" + bindingId).equals(claimId) && documentBoundSha.equals(source.comparisonSha())
                    && documentBoundSha.equals(fact.before().sha()) && !documentBoundSha.equals(source.headSha())
                    && "REACT_EFFECT".equals(fact.before().value()) && fact.after() != null
                    && "JSX_CALLBACK".equals(fact.after().value())
                    && supportingFacts.stream().noneMatch(f -> f.before() != null || f.after() == null)
                    && supportingFacts.stream().map(f -> f.after().value()).toList().equals(OBSERVATIONS)
                    && verifiedFacts().stream().map(Fact::evidenceId).distinct().count() == 8
                    && verifiedFacts().stream().allMatch(f -> "BEHAVIOR".equals(f.facet())
                        && f.after() != null && source.headSha().equals(f.after().sha())
                        && f.supports().stream().allMatch(loc -> source.headSha().equals(loc.sha())));
        }

        public List<Fact> verifiedFacts() {
            return java.util.stream.Stream.concat(java.util.stream.Stream.of(fact), supportingFacts.stream()).toList();
        }
        public Candidate(String candidateId, UUID documentId, UUID documentVersionId, String documentBoundSha,
                         UUID bindingId, String claimId, String httpMethod, Fact fact) {
            this(candidateId, documentId, documentVersionId, documentBoundSha, bindingId, claimId, httpMethod, fact, null);
        }
    }

    public enum BehaviorMode {
        OFF, PREVIEW_ONLY, OFFICIAL_ENABLED;

        public boolean admits(TargetKind kind) {
            return (kind == TargetKind.PULL_REQUEST && this != OFF)
                    || (kind == TargetKind.TRACKED_BRANCH && this == OFFICIAL_ENABLED);
        }
    }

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
                           String confidenceBand, boolean needsAttention, String verdict, JsonNode previewPatch) {
        public Readback(String state, String reason, UUID executionId, UUID draftVersionId,
                        String confidenceBand, boolean needsAttention, String verdict) {
            this(state, reason, executionId, draftVersionId, confidenceBand, needsAttention, verdict, null);
        }
    }
}
