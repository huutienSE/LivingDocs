package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.port.SemanticAssessmentPort;
import com.livingdocs.analysis.adapter.S02TargetRefCodec;
import com.livingdocs.analysis.client.C2SnapshotClient.WorkflowFailure;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Outcome;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.*;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessCheckRequest;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** One short, leased step per poll. C3 inference runs in S05, outside every S03 transaction. */
@Component
@ConditionalOnProperty(name = "livingdocs.s03.ai.enabled", havingValue = "true")
public class ControlledDraftWorker {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(ControlledDraftWorker.class);
    private final ControlledDraftWorkRepository store;
    private final SourceAuthorityPort source;
    private final SemanticAssessmentPort.Durable c3;
    private final JsonMapper json;
    private final BehaviorMode behaviorMode;

    public ControlledDraftWorker(ControlledDraftWorkRepository store, SourceAuthorityPort source,
                                 SemanticAssessmentPort.Durable c3, JsonMapper json,
                                 @org.springframework.beans.factory.annotation.Value("${livingdocs.s03.ai.behavior.mode:OFF}")
                                 BehaviorMode behaviorMode) {
        this.store = store;
        this.source = source;
        this.c3 = c3;
        this.json = json;
        this.behaviorMode = behaviorMode;
    }

    @Scheduled(fixedDelayString = "${livingdocs.s03.ai.poll-delay:1000}")
    public void poll() {
        try {
            store.claim().flatMap(store::load).ifPresent(this::process);
        } catch (RuntimeException failure) {
            LOG.warn("Controlled Draft poll deferred ({})",
                    failure.getClass().getSimpleName());
        }
    }

    private void process(Work work) {
        try (var correlation = MDC.putCloseable("correlationId", work.executionId().toString())) {
            try {
                // A receipt may have committed before a timeout. Lookup is read-only and never admits another Draft.
                if (work.state() == State.MATERIALIZING && lookupCommittedDraft(work)) return;
                if (!allowsWork(work)) {
                    finish(work, State.BLOCKED, "BEHAVIOR_MODE_BLOCKED", null, null);
                    return;
                }
                if (!Instant.now().isBefore(work.deadline())) {
                    if (previewExecution(work)) {
                        execution(work);
                        return;
                    }
                    cancel(work, "CALLER_DEADLINE");
                    finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null);
                    return;
                }
                if (!current(work, previewExecution(work))) return;
                switch (work.state()) {
                    case PREPARING, INDEXING -> prepare(work);
                    case EXECUTING -> execution(work);
                    case MATERIALIZING -> recordDraft(work, c3.materialize(work));
                    default -> throw new IllegalStateException("Unexpected claim state");
                }
            } catch (WorkflowFailure failure) {
                if (failure.status() == 401 || failure.status() == 403) {
                    finish(work, State.BLOCKED, "SCOPE_DENIED", null, null);
                } else if (failure.status() >= 500 || failure.status() == 429) {
                    if (!Instant.now().isBefore(work.deadline()) && work.state() != State.MATERIALIZING) {
                        if (!previewExecution(work)) cancel(work, "CALLER_DEADLINE");
                        finish(work, State.TIMED_OUT, "DEPENDENCY_UNAVAILABLE_AT_DEADLINE", null, null);
                    } else if (!Instant.now().isBefore(work.deadline().plusSeconds(300))) {
                        finish(work, State.BLOCKED, "C4_RECEIPT_RECONCILIATION_UNAVAILABLE", null, null);
                    } else {
                        defer(work, work.state(), "DEPENDENCY_UNAVAILABLE");
                    }
                } else {
                    finish(work, State.BLOCKED, "SCOPED_REQUEST_REJECTED_" + failure.status(), null, null);
                }
            } catch (DependencyFailure failure) {
                if (failure.getOutcome() == Outcome.DENIED) finish(work, State.BLOCKED, "SCOPE_DENIED", null, null);
                else if (Instant.now().isBefore(work.deadline())) defer(work, work.state(), "AUTHORITY_UNAVAILABLE");
                else finish(work, State.BLOCKED, "AUTHORITY_UNAVAILABLE_AT_DEADLINE", null, null);
            } catch (IllegalArgumentException | java.time.format.DateTimeParseException invalid) {
                finish(work, State.BLOCKED, "INVALID_SCOPED_RESPONSE", null, null);
            }
        }
    }

    boolean allowsWork(Work work) {
        var source = work.seed().source();
        if (work.state() == State.MATERIALIZING && source.targetKind() != TargetKind.TRACKED_BRANCH) return false;
        for (var candidate : work.seed().candidates()) {
            if (!"BEHAVIOR".equals(candidate.fact().facet())) continue;
            if (!behaviorMode.admits(source.targetKind())) return false;
            if (source.targetKind() == TargetKind.TRACKED_BRANCH
                    && (!candidate.pinnedChain(source) || !source.targetRef().startsWith("refs/heads/"))) return false;
        }
        return true;
    }

    private boolean current(Work work, boolean previewRead) {
        if (!(previewRead ? store.currentForCompletedPreview(work) : store.current(work))) {
            if (!previewRead) cancel(work, "SOURCE_SUPERSEDED");
            finish(work, State.STALE, "ANALYSIS_FENCE_SUPERSEDED", null, null);
            return false;
        }
        Scope scope = work.claim().scope();
        Source binding = work.seed().source();
        var current = source.validateCurrentness(new CurrentnessCheckRequest(scope.tenantId(), scope.workspaceId(),
                scope.repositoryConnectionId(), binding.targetKind(), binding.targetRef(), binding.headSha(),
                binding.configRevision(), binding.authority()));
        return switch (current.verdict()) {
            case CURRENT -> {
                var receipt = current.receipt().orElseThrow(() -> new IllegalArgumentException("Missing authority receipt"));
                if (receipt.sourceRevision() != binding.authority().targetGeneration()
                        || !binding.headSha().equals(receipt.validatedHeadSha())
                        || !binding.configRevision().equals(receipt.configRevision())
                        || !Instant.now().isBefore(receipt.expiresAt())) {
                    finish(work, State.STALE, "AUTHORITY_RECEIPT_MISMATCH", null, null);
                    yield false;
                }
                yield true;
            }
            case UNKNOWN -> {
                if (previewRead && !Instant.now().isBefore(work.deadline())) {
                    finish(work, State.BLOCKED, "AUTHORITY_UNAVAILABLE_AT_DEADLINE", null, null);
                } else defer(work, work.state(), "SOURCE_AUTHORITY_UNAVAILABLE");
                yield false;
            }
            case DENIED, STALE -> {
                if (!previewRead) cancel(work, "SOURCE_SUPERSEDED");
                finish(work, State.STALE, "SOURCE_AUTHORITY_CHANGED", null, null);
                yield false;
            }
        };
    }

    private void prepare(Work work) {
        Candidate candidate = work.seed().candidates().getFirst();
        boolean behavior = "BEHAVIOR".equals(candidate.fact().facet());
        if (behavior && !behaviorMode.admits(work.seed().source().targetKind())) {
            finish(work, State.BLOCKED, "BEHAVIOR_MODE_BLOCKED", null, null);
            return;
        }
        ObjectNode body = json.createObjectNode();
        body.set("scope", json.valueToTree(work.claim().scope()));
        body.put("queryText", behavior ? candidate.fact().symbol() + " initialization start on screen open or reload "
                + "khởi tạo khi mở hoặc tải lại màn hình"
                : candidate.httpMethod() + " " + candidate.fact().before().value());
        body.put("topK", 10);
        var target = body.putArray("targets").addObject();
        target.put("documentId", candidate.documentId().toString());
        target.put("documentVersionId", candidate.documentVersionId().toString());
        JsonNode result = c3.context(work, body);
        List<JsonNode> coverage = elements(result.path("coverage"));
        if (coverage.size() != 1 || !isTarget(coverage.getFirst(), candidate)) {
            finish(work, State.INCONCLUSIVE, "PUBLISHED_TARGET_UNVERIFIED", null, null);
            return;
        }
        if (text(coverage.getFirst(), "status").equals("NOT_INDEXED")) {
            synchronizeIndex(work, candidate);
            return;
        }
        if (!text(coverage.getFirst(), "status").equals("INDEXED")) {
            finish(work, State.INCONCLUSIVE, "NO_ELIGIBLE_PUBLISHED_CONTEXT", null, null);
            return;
        }
        List<JsonNode> matching = elements(result.path("contextRefs")).stream()
                .filter(chunk -> isTarget(chunk, candidate) && candidate.documentBoundSha().equals(text(chunk, "sourceSha")))
                .filter(chunk -> behavior ? selectsBehaviorSection(chunk, candidate) : containsRoute(text(chunk, "text"), candidate))
                .filter(chunk -> chunk.path("sectionPath").isArray() && !chunk.path("sectionPath").isEmpty()).toList();
        if (matching.size() != 1) {
            finish(work, State.INCONCLUSIVE, "EXACT_SECTION_UNVERIFIED", null, null);
            return;
        }
        var source = work.seed().source();
        var expected = source.authority();
        String ref = S02TargetRefCodec.toS02Wire(source.targetKind(), source.targetRef()).targetRef();
        ObjectNode request = json.createObjectNode().put("executionId", work.executionId().toString())
                .put("jobId", work.claim().jobId().toString()).put("attemptId", work.attemptId())
                .put("taskKind", "DOCUMENT_UPDATE_SUGGESTION").put("providerAttemptBudget", 4)
                .put("deadlineAt", work.deadline().toString());
        request.set("scope", json.valueToTree(work.claim().scope()));
        var binding = request.putObject("sourceBinding").put("targetKind", source.targetKind().name()).put("targetRef", ref)
                .put("headSha", source.headSha()).put("comparisonSha", source.comparisonSha())
                .put("configRevision", source.configRevision()).put("bindingRevision", expected.bindingRevision())
                .put("policyRevision", expected.policyRevision()).put("targetGeneration", expected.targetGeneration());
        if (source.targetKind() == TargetKind.PULL_REQUEST) binding.put("prBaseSha", expected.prBaseSha());
        var selected = request.putArray("candidates").addObject().put("candidateId", candidate.candidateId())
                .put("documentId", candidate.documentId().toString())
                .put("documentVersionId", candidate.documentVersionId().toString())
                .put("documentBoundSha", candidate.documentBoundSha()).put("bindingId", candidate.bindingId().toString())
                .put("claimId", candidate.claimId());
        selected.set("sectionPath", matching.getFirst().path("sectionPath"));
        if (!candidate.supportingFacts().isEmpty() && !candidate.pinnedChain(source)) {
            finish(work, State.BLOCKED, "UNVERIFIED_BEHAVIOR_SCOPE", null, null);
            return;
        }
        selected.set("sourceFacts", json.valueToTree(candidate.verifiedFacts()));
        store.checkpointExecution(work, request);
        logBudget(work, "checkpoint");
    }

    private void synchronizeIndex(Work work, Candidate candidate) {
        var request = json.createObjectNode().put("documentId", candidate.documentId().toString())
                .put("expectedDocumentVersionId", candidate.documentVersionId().toString());
        request.set("scope", json.valueToTree(work.claim().scope()));
        JsonNode response = c3.index(work, request);
        if (!candidate.documentId().toString().equals(text(response, "documentId"))
                || !candidate.documentVersionId().toString().equals(text(response, "documentVersionId"))) {
            finish(work, State.STALE, "INDEX_TARGET_CHANGED", null, null);
            return;
        }
        switch (text(response, "status")) {
            case "QUEUED", "RUNNING" -> defer(work, State.INDEXING, "INDEX_PENDING");
            case "INDEXED" -> {
                if (work.state() == State.INDEXING) finish(work, State.INCONCLUSIVE, "INDEX_NOT_CURRENT", null, null);
                else defer(work, State.INDEXING, "INDEX_READY");
            }
            default -> finish(work, State.INCONCLUSIVE, "INDEX_SYNC_" + safe(text(response, "status")), null, null);
        }
    }

    private static boolean previewExecution(Work work) {
        return work.state() == State.EXECUTING && work.execution() != null
                && work.seed().source().targetKind() == TargetKind.PULL_REQUEST;
    }

    private static void logBudget(Work work, String phase) {
        LOG.info("Draft executionId={} phase={} polls={} remainingMs={}",
                work.executionId(), phase, work.polls(), Duration.between(Instant.now(), work.deadline()).toMillis());
    }

    private void execution(Work work) {
        boolean preview = previewExecution(work);
        boolean finalRead = preview && !Instant.now().isBefore(work.deadline());
        if (finalRead && !current(work, true)) return;
        logBudget(work, finalRead ? "finalRead" : "reconcile");
        JsonNode status;
        try {
            status = finalRead ? c3.readStatus(work) : c3.reconcile(work);
        } catch (WorkflowFailure failure) {
            if (!preview || failure.status() != 404 || Instant.now().isBefore(work.deadline())) throw failure;
            finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null);
            return;
        }
        verifyIdentity(work, status);
        switch (text(status, "status")) {
            case "QUEUED", "RUNNING" -> {
                if (finalRead) finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null);
                else defer(work, State.EXECUTING, "S05_" + text(status, "status"));
            }
            case "SUCCEEDED", "INCONCLUSIVE" -> {
                if (preview && (!Instant.parse(text(status, "deadlineAt")).equals(work.deadline())
                        || Instant.parse(text(status, "finishedAt")).isAfter(work.deadline()))) {
                    finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null);
                    return;
                }
                JsonNode result = c3.result(work);
                verifyIdentity(work, result);
                if (preview && Instant.parse(text(result, "completedAt")).isAfter(work.deadline())) {
                    finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null);
                    return;
                }
                if (current(work, preview)) acceptResult(work, result);
            }
            case "TIMED_OUT" -> finish(work, State.TIMED_OUT, "S05_" + safe(text(status, "reasonCode")), null, null);
            case "STALE" -> finish(work, State.STALE, "S05_STALE", null, null);
            default -> finish(work, State.BLOCKED, "S05_" + safe(text(status, "reasonCode")), null, null);
        }
    }

    private void acceptResult(Work work, JsonNode result) {
        var expected = work.execution();
        if (!expected.path("scope").equals(result.path("scope"))
                || !sameFields(expected.path("sourceBinding"), result.path("sourceBinding"))) {
            throw new IllegalArgumentException("Unexpected authority binding");
        }
        List<JsonNode> assessments = elements(result.path("assessments"));
        if (assessments.size() != 1) throw new IllegalArgumentException("Exactly one assessment expected");
        JsonNode assessment = assessments.getFirst();
        JsonNode candidate = expected.path("candidates").get(0);
        if (!sameFields(candidate, assessment)) throw new IllegalArgumentException("Unexpected candidate");
        var confidence = assessment.path("confidence");
        String band = text(confidence, "band");
        if (!List.of("HIGH", "MEDIUM", "LOW", "NOT_EVALUATED").contains(band)) throw new IllegalArgumentException("Invalid band");
        var metadata = json.createObjectNode().put("verdict", text(assessment, "verdict"))
                .put("headSha", work.seed().source().headSha()).put("provider", text(result, "provider"))
                .put("modelDigest", text(result, "modelDigest"));
        for (String field : List.of("providerDurationMs", "providerTiming", "promptVersion", "schemaVersion")) {
            if (result.hasNonNull(field)) metadata.set(field, result.path(field));
        }
        metadata.set("confidence", confidence);
        if (result.hasNonNull("dataPolicyVersion")) metadata.set("dataPolicyVersion", result.path("dataPolicyVersion"));
        String reason = safe(text(assessment, "reasonCode"));
        if (work.seed().source().targetKind() == TargetKind.PULL_REQUEST) {
            if ("BEHAVIOR".equals(work.seed().candidates().getFirst().fact().facet())) {
                if (!"ASSESSED".equals(text(result, "outcome"))
                        || !"BEHAVIOR_MISMATCH".equals(text(assessment, "verdict"))
                        || !assessment.path("suggestion").isObject()) {
                    finish(work, State.INCONCLUSIVE, reason, band, metadata);
                    return;
                }
                metadata.set("previewPatch", candidateRequest(work, result, assessment).path("patch"));
            }
            finish(work, State.PREVIEW, reason, band, metadata);
            return;
        }
        if (!text(result, "outcome").equals("ASSESSED") || !text(assessment, "verdict").equals("BEHAVIOR_MISMATCH")
                || !List.of("HIGH", "MEDIUM").contains(band) || !text(confidence, "policyVersion").equals("ld-dec-020-v1")
                || !assessment.path("suggestion").isObject()) {
            finish(work, State.INCONCLUSIVE, reason.equals("UNSPECIFIED") ? "NO_ELIGIBLE_GROUNDED_SUGGESTION" : reason, band, metadata);
            return;
        }
        store.checkpointCandidate(work, candidateRequest(work, result, assessment), metadata);
    }

    private ObjectNode candidateRequest(Work work, JsonNode result, JsonNode assessment) {
        var pinned = work.seed().candidates().getFirst();
        var suggestion = assessment.path("suggestion");
        var stamps = elements(result.path("publishedTargets")).stream().filter(stamp -> isTarget(stamp, pinned)).toList();
        var citations = elements(assessment.path("contextRefs")).stream()
                .filter(citation -> isTarget(citation, pinned) && text(citation, "chunkId").equals(text(suggestion, "baseChunkId")))
                .toList();
        if (citations.size() != 1 || stamps.size() != 1 || !text(suggestion, "operation").equals("REPLACE_SECTION")) {
            throw new IllegalArgumentException("Unexpected Published provenance");
        }
        var citation = citations.getFirst();
        if (!text(suggestion, "baseDocumentVersionId").equals(pinned.documentVersionId().toString())
                || !text(suggestion, "baseContentRevisionId").equals(text(citation, "contentRevisionId"))
                || !text(suggestion, "baseContentHash").equals(text(citation, "contentHash"))
                || !text(citation, "contentRevisionId").equals(text(stamps.getFirst(), "contentRevisionId"))
                || !text(citation, "snapshotFingerprint").equals(text(stamps.getFirst(), "snapshotFingerprint"))
                || !pinned.documentBoundSha().equals(text(citation, "sourceSha"))
                || !pinned.documentBoundSha().equals(text(stamps.getFirst(), "sourceSha"))
                || !suggestion.path("sectionPath").equals(citation.path("sectionPath"))
                || !suggestion.path("sectionPath").equals(assessment.path("sectionPath"))
                || suggestion.path("baseChunkOrdinal").asInt(-1) != citation.path("chunkOrdinal").asInt(-2)) {
            throw new IllegalArgumentException("Incompatible Published citations");
        }
        var req = json.createObjectNode().put("operationId", work.operationId().toString())
                .put("tenantId", work.claim().scope().tenantId().toString())
                .put("workspaceId", work.claim().scope().workspaceId().toString())
                .put("repositoryConnectionId", work.claim().scope().repositoryConnectionId().toString())
                .put("jobId", work.claim().jobId().toString()).put("attemptId", work.attemptId())
                .put("executionId", work.executionId().toString()).put("candidateId", pinned.candidateId())
                .put("documentId", pinned.documentId().toString()).put("publishedVersionId", pinned.documentVersionId().toString())
                .put("contentRevisionId", text(suggestion, "baseContentRevisionId"))
                .put("contentHash", text(suggestion, "baseContentHash")).put("bindingId", pinned.bindingId().toString())
                .put("claimId", pinned.claimId()).put("deadlineAt", work.deadline().toString());
        var authority = work.seed().source().authority();
        var source = req.putObject("source").put("processingMode", "OFFICIAL_PROCESSING");
        for (String field : List.of("targetKind", "targetRef", "headSha", "comparisonSha", "configRevision",
                "bindingRevision", "policyRevision", "targetGeneration")) source.set(field, result.path("sourceBinding").path(field));
        source.put("providerRepositoryId", authority.providerRepositoryId())
                .put("sourceRepositoryId", authority.sourceRepositoryId()).put("publishedSourceSha", pinned.documentBoundSha());
        var confidence = assessment.path("confidence");
        var evidence = req.putObject("evidence").put("verdict", "BEHAVIOR_MISMATCH")
                .put("confidencePolicyVersion", text(confidence, "policyVersion")).put("modelVersion", text(result, "modelDigest"))
                .put("indexVersion", text(result, "embeddingModelVersion"));
        for (String field : List.of("band", "score", "groundingMatch", "semanticSimilarity", "modelSelfScore")) evidence.set(field, confidence.path(field));
        for (String field : List.of("provider", "model", "promptVersion", "schemaVersion")) evidence.set(field, result.path(field));
        var patch = req.putObject("patch").put("chunkId", text(citation, "chunkId"))
                .put("chunkOrdinal", suggestion.path("baseChunkOrdinal").asInt())
                .put("baseSectionSha256", text(suggestion, "baseSectionSha256"))
                .put("replacementMarkdown", text(suggestion, "replacementMarkdown"));
        patch.set("sectionPath", suggestion.path("sectionPath"));
        if (!pinned.supportingFacts().isEmpty() && work.seed().source().targetKind() == TargetKind.TRACKED_BRANCH) {
            if (!pinned.pinnedChain(work.seed().source()) || !allowsWork(work)
                    || !"s05-execution-tracked-chain-v1".equals(text(result, "dataPolicyVersion"))
                    || !suggestion.path("behavioralEdits").isArray() || suggestion.path("behavioralEdits").isEmpty()) {
                throw new IllegalArgumentException("Unverified tracked edits");
            }
            patch.set("behavioralEdits", suggestion.path("behavioralEdits"));
        }
        var claims = elements(assessment.path("groundedClaims"));
        var verified = matchClaims(pinned, claims, text(citation, "chunkId"));
        var rows = patch.putArray("claims");
        for (var fact : pinned.verifiedFacts()) {
            var claim = verified.get(fact.evidenceId());
            var row = rows.addObject().put("evidenceId", fact.evidenceId()).put("sourcePath", fact.path())
                    .put("documentQuote", text(claim, "documentQuote"))
                    .put("oldValue", fact.before() == null ? "NOT_ASSERTED" : fact.before().value())
                    .put("observedValue", fact.after().value());
            if (!pinned.supportingFacts().isEmpty()) {
                row.put("sourceSha", fact.after().sha()).put("symbol", fact.symbol())
                        .put("startLine", fact.after().startLine()).put("endLine", fact.after().endLine());
                row.set("supports", json.valueToTree(fact.supports()));
            }
        }
        return req;
    }

    static java.util.Map<String, JsonNode> matchClaims(Candidate pinned, List<JsonNode> claims, String chunk) {
        var matched = new java.util.HashMap<String, JsonNode>();
        if (claims.size() != pinned.verifiedFacts().size() || chunk.isBlank()) {
            throw new IllegalArgumentException("Incomplete claim set");
        }
        for (var claim : claims) {
            if (!chunk.equals(text(claim, "chunkId")) || text(claim, "documentQuote").isBlank()
                    || matched.put(text(claim, "evidenceId"), claim) != null) {
                throw new IllegalArgumentException("Invalid citation");
            }
        }
        for (var fact : pinned.verifiedFacts()) {
            var claim = matched.get(fact.evidenceId());
            if (claim == null || !fact.after().value().equals(text(claim, "observedValue"))) {
                throw new IllegalArgumentException("Unexpected grounded claim");
            }
        }
        return matched;
    }

    private static boolean sameFields(JsonNode expected, JsonNode actual) {
        if (expected.isObject()) return actual.isObject() && expected.properties().stream()
                .allMatch(entry -> sameFields(entry.getValue(), actual.path(entry.getKey())));
        if (expected.isArray()) {
            if (!actual.isArray() || actual.size() != expected.size()) return false;
            for (int i = 0; i < expected.size(); i++) if (!sameFields(expected.get(i), actual.get(i))) return false;
            return true;
        }
        if (expected.isNumber() && actual.isNumber()) return expected.decimalValue().compareTo(actual.decimalValue()) == 0;
        return expected.equals(actual);
    }

    private boolean lookupCommittedDraft(Work work) {
        try {
            recordDraft(work, c3.receipt(work));
            return true;
        } catch (WorkflowFailure missing) {
            if (missing.status() != 404) throw missing;
            return false;
        }
    }

    private void recordDraft(Work work, JsonNode receipt) {
        var expected = work.materialization();
        String band = text(receipt, "confidenceBand");
        if (!work.operationId().toString().equals(text(receipt, "operationId"))
                || !text(expected, "publishedVersionId").equals(text(receipt, "publishedVersionId"))
                || !text(expected.path("evidence"), "band").equals(band)
                || !receipt.path("needsAttention").isBoolean()
                || receipt.path("needsAttention").asBoolean() != band.equals("MEDIUM")) {
            throw new IllegalArgumentException("Unexpected materialization receipt");
        }
        store.finish(work, State.DRAFT_CREATED, null, UUID.fromString(text(receipt, "draftVersionId")), band, null);
    }

    private void cancel(Work work, String reason) {
        try {
            c3.cancel(work, reason);
        } catch (WorkflowFailure | DependencyFailure unavailable) {
            // S05 still owns its deadline and fences late provider completions.
        }
    }

    private static boolean containsRoute(String chunk, Candidate candidate) {
        String route = Pattern.quote(candidate.fact().before().value());
        return Pattern.compile("\\b" + candidate.httpMethod() + "[ \\t`]+" + route + "(?![a-zA-Z0-9/_-])")
                .matcher(chunk).find();
    }

    private static boolean selectsBehaviorSection(JsonNode chunk, Candidate candidate) {
        var path = chunk.path("sectionPath");
        if (!path.isArray() || path.isEmpty()) return false;
        if (candidate.sectionHint() != null && !candidate.sectionHint().equals(path.get(path.size() - 1).asString())) {
            return false;
        }
        // This is a retrieval heuristic. Grounding and section validation still run against the exact Published excerpt.
        String body = text(chunk, "text");
        return Pattern.compile("(?iu)\\b(?:on (?:page |screen )?(?:open|load|mount)|khi.{0,110}(?:mở|tải lại))\\b")
                .matcher(body).find();
    }

    private static boolean isTarget(JsonNode item, Candidate candidate) {
        return candidate.documentId().toString().equals(text(item, "documentId"))
                && candidate.documentVersionId().toString().equals(text(item, "documentVersionId"));
    }

    private void verifyIdentity(Work work, JsonNode response) {
        if (!work.executionId().toString().equals(text(response, "executionId"))
                || !work.claim().jobId().toString().equals(text(response, "jobId"))
                || !work.attemptId().equals(text(response, "attemptId"))
                || !text(work.execution(), "taskKind").equals(text(response, "taskKind"))) {
            throw new IllegalArgumentException("Unexpected C3 execution identity");
        }
    }

    private void defer(Work work, State state, String reason) {
        store.reschedule(work, state, reason, Math.min(10, 1 << Math.min(4, Math.max(0, work.polls() - 1))));
    }

    private void finish(Work work, State state, String reason, String confidenceBand, JsonNode metadata) {
        store.finish(work, state, reason, null, confidenceBand, metadata);
    }

    private static String text(JsonNode node, String field) { return node.path(field).asString(""); }
    private static List<JsonNode> elements(JsonNode node) {
        if (!node.isArray()) throw new IllegalArgumentException("Expected array");
        return StreamSupport.stream(node.spliterator(), false).toList();
    }
    private static String safe(String value) { return value.matches("[A-Z][A-Z0-9_]{0,70}") ? value : "UNSPECIFIED"; }
}
