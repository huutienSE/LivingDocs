package com.livingdocs.document.service.impl;

import lombok.RequiredArgsConstructor;
import com.livingdocs.document.model.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.ActorContext;
import com.livingdocs.document.client.S01FreshReviewAuthorizationClient;
import com.livingdocs.document.service.SourceReviewGuard;
import com.livingdocs.document.service.DocumentReviewService;
import com.livingdocs.document.service.ReviewSnapshotCodec;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class DocumentReviewServiceImpl implements DocumentReviewService {
    private final DocumentVersionRepository versions;
    private final ReviewDecisionRepository decisions;
    private final DocumentAuditRepository audits;
    private final ReviewTransitionPolicy policy;
    private final SourceReviewGuard sourceGuard;
    private final ReviewSnapshotCodec snapshots;
    private final S01FreshReviewAuthorizationClient freshAuthorization;
    private final PlatformTransactionManager transactions;
    private final com.livingdocs.document.security.ContentProvenanceGuard provenance;
    private final com.livingdocs.document.service.ReviewFlowMetrics flowMetrics;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StaffReviewResult review(UUID versionId, StaffDecisionCommand request, long expectedRevision,
                                 String key, ActorContext actor, String userAccessToken, String correlationId) {
        if (expectedRevision < 0 || key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "A valid revision and Idempotency-Key are required.");
        }
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var scope = read.execute(status -> {
            versions.setTenant(actor.tenantId());
            var version = versions.find(versionId, actor.tenantId(), false).orElseThrow(DocumentVersionNotFoundException::new);
            actor.requireStaffReview(version);
            return version;
        });
        // The read transaction is closed before either S01 internal HTTP request.
        var authorization = freshAuthorization.requireAllowed(scope, userAccessToken, correlationId);
        // A short transaction checks replay/preconditions before any S02 network I/O.
        var prepared = new TransactionTemplate(transactions).execute(status -> {
            versions.setTenant(actor.tenantId());
            var before = versions.find(versionId, actor.tenantId(), true).orElseThrow(DocumentVersionNotFoundException::new);
            if (!authorization.appliesTo(before)) throw new ReviewRevisionConflictException();
            actor.requireStaffReview(before);
            var replay = replay(before, request, expectedRevision, key, actor);
            if (replay != null) return new PreparedReview(before, replay);
            requireNewDecision(before, request, expectedRevision);
            return new PreparedReview(before, null);
        });
        if (prepared.replay() != null) return prepared.replay();
        var validation = request.decision() == ReviewAction.PASS
                ? sourceGuard.requireCurrent(prepared.version(), correlationId) : null;
        return new TransactionTemplate(transactions).execute(status ->
                record(versionId, request, expectedRevision, key, actor, correlationId, authorization,
                        prepared.version(), validation));
    }

    private StaffReviewResult record(UUID versionId, StaffDecisionCommand request, long expectedRevision,
                                     String key, ActorContext actor, String correlationId,
                                     AuthorizationDecision authorization, DocumentVersion prepared,
                                     SourceReviewValidation validation) {
        versions.setTenant(actor.tenantId());
        // Serialize decisions for the same version, including retries and review-round allocation.
        // Scope rows stay share-locked so a concurrent move cannot invalidate authorization.
        var before = versions.find(versionId, actor.tenantId(), true).orElseThrow(DocumentVersionNotFoundException::new);
        if (!authorization.appliesTo(before)) throw new ReviewRevisionConflictException();
        actor.requireStaffReview(before);
        var replay = replay(before, request, expectedRevision, key, actor);
        if (replay != null) return replay;
        // A move or binding/state/revision change during HTTP invalidates the entire observation.
        if (!before.equals(prepared)) throw new ReviewRevisionConflictException();
        requireNewDecision(before, request, expectedRevision);
        var after = before.reviewed(request.decision());
        var now = Instant.now();
        var decision = new ReviewDecision(UUID.randomUUID(), actor.tenantId(), versionId, actor.identityId(),
                request.decision(), request.feedback(), decisions.nextRound(actor.tenantId(), versionId), key,
                expectedRevision, after.revision(), after.state(), after.reviewStage(), request.evidenceRefs(), now);
        if (validation != null) validation.requireMatches(before, Instant.now());
        versions.update(before, after);
        var result = StaffReviewResult.recorded(decision, before);
        var snapshot = snapshots.encode(result);
        decisions.insert(decision, snapshot);
        audits.insert(new DocumentAudit(UUID.randomUUID(), before, after, actor.identityId(), decision, correlationId, now, validation, authorization));
        flowMetrics.staffDecisionRecorded(request.decision(), before.state(), after.state()); // LIV-135: tang sau commit
        return result;
    }

    private StaffReviewResult replay(DocumentVersion version, StaffDecisionCommand request, long expectedRevision,
                                     String key, ActorContext actor) {
        var previous = decisions.findRequest(actor.tenantId(), version.id(), actor.identityId(), key);
        if (previous.isPresent()) {
            var d = previous.get();
            if (d.expectedRevision() != expectedRevision || d.decision() != request.decision()
                    || !Objects.equals(d.feedback(), request.feedback()) || !d.evidenceRefs().equals(request.evidenceRefs())) {
                throw new ReviewIdempotencyConflictException();
            }
            var snapshot = decisions.responseSnapshot(d.tenantId(), d.id())
                    .orElseThrow(ReviewReplaySnapshotUnavailableException::new);
            return snapshots.decode(snapshot);
        }
        return null;
    }

    private void requireNewDecision(DocumentVersion before, StaffDecisionCommand request, long expectedRevision) {
        if (before.revision() != expectedRevision) throw new ReviewRevisionConflictException();
        policy.requireStaffReview(before, request.decision(), request.feedback(), request.evidenceRefs());
        if (!versions.hasEvidence(before.tenantId(), before.id(), request.evidenceRefs())) {
            throw new ReviewEvidenceInvalidException();
        }
        if (request.decision() == ReviewAction.PASS) provenance.requireComplete(before.tenantId(), before.id(), false);
    }

    private record PreparedReview(DocumentVersion version, StaffReviewResult replay) {}
}
