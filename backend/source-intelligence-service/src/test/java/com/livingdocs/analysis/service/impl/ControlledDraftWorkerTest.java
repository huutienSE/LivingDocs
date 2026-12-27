package com.livingdocs.analysis.service.impl;

import static org.mockito.Mockito.*;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.client.C2SnapshotClient.WorkflowFailure;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.*;
import com.livingdocs.analysis.model.RepositoryEventAuthority;
import com.livingdocs.analysis.port.SemanticAssessmentPort;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.*;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ControlledDraftWorkerTest {
    private final JsonMapper json = new JsonMapper();
    private final ControlledDraftWorkRepository store = mock(ControlledDraftWorkRepository.class);
    private final SourceAuthorityPort source = mock(SourceAuthorityPort.class);
    private final SemanticAssessmentPort.Durable c3 = mock(SemanticAssessmentPort.Durable.class);
    private final ControlledDraftWorker worker = new ControlledDraftWorker(store, source, c3, json, BehaviorMode.PREVIEW_ONLY);
    private final Instant deadline = Instant.now().minusSeconds(2);

    private Work prepare(String status, Instant finished, Instant completed) {
        var scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        var claim = new Claim(scope, UUID.randomUUID(), UUID.randomUUID());
        var binding = new Source(TargetKind.PULL_REQUEST, "pr/7", "head", "base", "rev",
                new RepositoryEventAuthority(1, 1, 3, "1", "1", "main", "base", "base"));
        var fact = new Fact("e", "ui.jsx", "client.open", "BEHAVIOR", null, null);
        var seed = new Seed(binding, List.of(new Candidate("c", UUID.randomUUID(), UUID.randomUUID(),
                "base", UUID.randomUUID(), "claim", null, fact)), null);
        var request = json.createObjectNode().put("taskKind", "DOCUMENT_UPDATE_SUGGESTION");
        request.set("scope", json.valueToTree(scope));
        request.putObject("sourceBinding").put("headSha", "head");
        request.putArray("candidates").addObject().put("candidateId", "c");
        var work = new Work(claim, "attempt", UUID.randomUUID(), UUID.randomUUID(), deadline, seed,
                State.EXECUTING, request, null, 8);
        when(store.claim()).thenReturn(Optional.of(claim));
        when(store.load(claim)).thenReturn(Optional.of(work));
        when(store.currentForCompletedPreview(work)).thenReturn(true);
        var receipt = new ValidationReceipt(UUID.randomUUID(), scope.tenantId(), scope.repositoryConnectionId(),
                TargetKind.PULL_REQUEST, "pr/7", "head", "rev", 3, Optional.empty(), Instant.now(), Instant.now().plusSeconds(60));
        when(source.validateCurrentness(any())).thenReturn(new CurrentnessCheckResult(
                CurrentnessVerdict.CURRENT, Optional.of(receipt), Optional.empty()));
        var view = json.createObjectNode().put("executionId", work.executionId().toString())
                .put("jobId", claim.jobId().toString()).put("attemptId", "attempt").put("taskKind", "DOCUMENT_UPDATE_SUGGESTION")
                .put("deadlineAt", deadline.toString()).put("finishedAt", finished.toString()).put("status", status);
        when(c3.readStatus(work)).thenReturn(view);
        var result = view.deepCopy().put("completedAt", completed.toString()).put("outcome", "INCONCLUSIVE");
        result.set("scope", request.path("scope"));
        result.set("sourceBinding", request.path("sourceBinding"));
        result.putArray("assessments").addObject().put("candidateId", "c").put("verdict", "INCONCLUSIVE")
                .put("reasonCode", "MODEL_INCONCLUSIVE").putObject("confidence").put("band", "NOT_EVALUATED");
        when(c3.result(work)).thenReturn(result);
        return work;
    }

    @Test void readsTimelyResultWithoutStartingOrMaterializing() {
        var work = prepare("INCONCLUSIVE", deadline, deadline.minusMillis(1));
        worker.poll();
        verify(store).finish(eq(work), eq(State.INCONCLUSIVE), eq("MODEL_INCONCLUSIVE"), isNull(), eq("NOT_EVALUATED"), any());
        verify(c3).readStatus(work);
        verify(c3).result(work);
        verifyNoMoreInteractions(c3);
    }

    @Test void requiresOneCitationPerPinnedFactAndRejectsDuplicates() {
        var side = new SourceSide("sha", "CALL", 1, 2);
        var first = new Fact("first", "ui.jsx", "ui.load", "BEHAVIOR", side, side);
        var second = new Fact("second", "ui.jsx", "ui.restore", "BEHAVIOR", null, side);
        var candidate = new Candidate("c", UUID.randomUUID(), UUID.randomUUID(), "base", UUID.randomUUID(),
                "claim", null, first, null, List.of(second));
        var claim = json.createObjectNode().put("chunkId", "chunk").put("observedValue", "CALL")
                .put("documentQuote", "On load").put("evidenceId", "first");
        var other = claim.deepCopy().put("evidenceId", "second");
        org.junit.jupiter.api.Assertions.assertEquals(2, ControlledDraftWorker.matchClaims(candidate,
                List.of(other, claim), "chunk").size());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ControlledDraftWorker.matchClaims(candidate, List.of(claim, claim), "chunk"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ControlledDraftWorker.matchClaims(candidate, List.of(claim, other), "wrong"));
    }

    @Test void rejectsLateCommit() {
        var work = prepare("SUCCEEDED", deadline.plusMillis(1), deadline);
        worker.poll();
        verify(store).finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null, null);
        verify(c3).readStatus(work);
        verifyNoMoreInteractions(c3);
    }

    @Test void missingStatusNeverStartsAnotherExecution() {
        var work = prepare("RUNNING", deadline, deadline);
        var missing = mock(WorkflowFailure.class);
        when(missing.status()).thenReturn(404);
        when(c3.readStatus(work)).thenThrow(missing);
        worker.poll();
        verify(store).finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null, null);
        verify(c3).readStatus(work);
        verifyNoMoreInteractions(c3);
    }

    @Test void rejectsLateResult() {
        var work = prepare("SUCCEEDED", deadline, deadline.plusMillis(1));
        worker.poll();
        verify(store).finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null, null);
    }

    @Test void neverStartsPendingWorkAfterDeadline() {
        var work = prepare("RUNNING", deadline, deadline);
        worker.poll();
        verify(store).finish(work, State.TIMED_OUT, "EXECUTION_DEADLINE", null, null, null);
        verify(c3).readStatus(work);
        verifyNoMoreInteractions(c3);
    }

    @Test void permitsOnlyPinnedTrackedChainInOfficialMode() {
        var sample = prepare("RUNNING", deadline, deadline);
        var tracked = new Source(TargetKind.TRACKED_BRANCH, "refs/heads/main", "head", "base", "rev",
                new RepositoryEventAuthority(1, 1, 4, "1", "1", null, null, null));
        var binding = UUID.randomUUID();
        var trigger = new Fact("root", "ui.jsx", "start", "BEHAVIOR",
                new SourceSide("base", "REACT_EFFECT", 1, 2), new SourceSide("head", "JSX_CALLBACK", 3, 4));
        var observations = List.of("EFFECT_GET_DEFAULT_BASE", "CONDITIONAL_REUSE_OR_CREATE",
                "RESTORE_FIELDS_AND_KEYED_ITEMS", "FIRST_MISSING_KEY", "NO_GAP_LAST_ITEM",
                "PRINCIPAL_PARAMETER_NULL_FILTER_DESC_FIRST", "RETURN_RECORD_OR_NULL").stream().map(value ->
                new Fact("e" + value, "ui.jsx", "load", "BEHAVIOR", null, new SourceSide("head", value, 1, 1))).toList();
        var candidate = new Candidate("c", UUID.randomUUID(), UUID.randomUUID(), "base", binding,
                "link:" + binding, null, trigger, null, observations);
        var official = new ControlledDraftWorker(store, source, c3, json, BehaviorMode.OFFICIAL_ENABLED);
        var work = new Work(sample.claim(), "attempt", sample.executionId(), sample.operationId(),
                Instant.now().plusSeconds(10), new Seed(tracked, List.of(candidate), null),
                State.PREPARING, null, null, 1);
        org.junit.jupiter.api.Assertions.assertFalse(worker.allowsWork(work));
        org.junit.jupiter.api.Assertions.assertTrue(official.allowsWork(work));
        var other = new Source(TargetKind.TRACKED_BRANCH, "refs/heads/main", "next", "base", "rev", tracked.authority());
        org.junit.jupiter.api.Assertions.assertFalse(candidate.pinnedChain(other));
    }

    @Test void neverMaterializesPreviewOrPromotesItsTriggerToTrackedWork() {
        var work = prepare("RUNNING", deadline, deadline);
        var tracked = new Source(TargetKind.TRACKED_BRANCH, "refs/heads/main", "head", "base", "rev",
                work.seed().source().authority());
        for (var source : List.of(work.seed().source(), tracked)) {
            var pending = new Work(work.claim(), "attempt", work.executionId(), work.operationId(), deadline,
                    new Seed(source, work.seed().candidates(), null), State.MATERIALIZING, null, null, 1);
            org.junit.jupiter.api.Assertions.assertFalse(worker.allowsWork(pending));
            var official = new ControlledDraftWorker(store, this.source, c3, json, BehaviorMode.OFFICIAL_ENABLED);
            org.junit.jupiter.api.Assertions.assertFalse(official.allowsWork(pending));
        }
    }

    @Test void rejectsChangedFenceAfterResult() {
        var work = prepare("INCONCLUSIVE", deadline, deadline);
        when(store.currentForCompletedPreview(work)).thenReturn(true, false);
        worker.poll();
        verify(store).finish(work, State.STALE, "ANALYSIS_FENCE_SUPERSEDED", null, null, null);
        verify(c3, never()).cancel(any(), any());
    }
}
