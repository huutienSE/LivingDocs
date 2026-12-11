package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01FreshApprovalAuthorizationClient;
import com.livingdocs.document.exception.DocumentVersionNotFoundException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewEvidenceInvalidException;
import com.livingdocs.document.exception.ReviewIdempotencyConflictException;
import com.livingdocs.document.exception.ReviewReplaySnapshotUnavailableException;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.ApprovalScope;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.ManagerApprovalAudit;
import com.livingdocs.document.model.ManagerDecision;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ManagerDecisionCommand;
import com.livingdocs.document.model.ManagerDecisionPolicy;
import com.livingdocs.document.model.ManagerDecisionResult;
import com.livingdocs.document.model.SourceReviewValidation;
import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import com.livingdocs.document.repository.ApprovalDecisionRepository;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.repository.DocumentAuditRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.ActorContext;
import com.livingdocs.document.security.ManagerEligibilityGuard;
import com.livingdocs.document.service.ApprovalSnapshotCodec;
import com.livingdocs.document.service.DocumentApprovalDecisionService;
import com.livingdocs.document.service.SourceReviewGuard;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class DocumentApprovalDecisionServiceImpl implements DocumentApprovalDecisionService {
    private static final String ACTION = "DOCUMENT_FINAL_APPROVE";

    private final DocumentVersionRepository versions;
    private final ApprovalDecisionRepository decisions;
    private final DocumentAuditRepository audits;
    private final DocumentContentRevisionJpaRepository contents;
    private final ManagerDecisionPolicy policy;
    private final ManagerEligibilityGuard eligibilityGuard;
    private final SourceReviewGuard sourceGuard;
    private final ApprovalSnapshotCodec snapshots;
    private final S01FreshApprovalAuthorizationClient freshAuthorization;
    private final PlatformTransactionManager transactions;
    private final com.livingdocs.document.security.ContentProvenanceGuard provenance;
    private final com.livingdocs.document.service.ReviewFlowMetrics flowMetrics;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ManagerDecisionResult decide(UUID versionId, ManagerDecisionCommand command, long expectedRevision,
                                        String idempotencyKey, ActorContext actor, String userAccessToken,
                                        String correlationId) {
        if (expectedRevision < 0 || command == null
                || idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,
                    "A valid revision and Idempotency-Key are required.");
        }
        var initialScope = ApprovalScope.of(actor);

        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var scopeVersion = read.execute(status -> {
            versions.setTenant(actor.tenantId());
            var version = versions.find(versionId, actor.tenantId(), false)
                    .orElseThrow(DocumentVersionNotFoundException::new);
            initialScope.require(actor.tenantId(), version.workspaceId(), version.repositoryConnectionId());
            return version;
        });

        // Read transaction is closed before S01 fresh authorization HTTP call (also fails closed on D3 repo-free).
        var authorization = freshAuthorization.requireAllowed(scopeVersion, userAccessToken, correlationId);

        // Short transaction checks idempotent replay and preconditions under row lock before S02 network I/O.
        var prepared = new TransactionTemplate(transactions).execute(status -> {
            versions.setTenant(actor.tenantId());
            var before = versions.find(versionId, actor.tenantId(), true)
                    .orElseThrow(DocumentVersionNotFoundException::new);
            if (!authorization.appliesTo(before, ACTION)) {
                throw new ReviewRevisionConflictException();
            }
            initialScope.require(actor.tenantId(), before.workspaceId(), before.repositoryConnectionId());
            var replay = replay(before, command, expectedRevision, idempotencyKey, actor);
            if (replay != null) {
                return new PreparedDecision(before, replay);
            }
            requireNewDecision(before, command, expectedRevision, actor);
            return new PreparedDecision(before, null);
        });
        if (prepared.replay() != null) {
            return prepared.replay();
        }

        // D2: Only FINAL_APPROVE validates source freshness against S02; returns/reject proceed even if source drifted.
        var validation = command.decision() == ManagerDecisionAction.FINAL_APPROVE
                ? sourceGuard.requireCurrent(prepared.version(), correlationId)
                : null;

        return new TransactionTemplate(transactions).execute(status ->
                record(versionId, command, expectedRevision, idempotencyKey, actor, correlationId,
                        authorization, prepared.version(), validation));
    }

    private ManagerDecisionResult record(UUID versionId, ManagerDecisionCommand command, long expectedRevision,
                                         String idempotencyKey, ActorContext actor, String correlationId,
                                         AuthorizationDecision authorization, DocumentVersion prepared,
                                         SourceReviewValidation validation) {
        versions.setTenant(actor.tenantId());
        var scope = ApprovalScope.of(actor);
        var before = versions.find(versionId, actor.tenantId(), true)
                .orElseThrow(DocumentVersionNotFoundException::new);
        if (!authorization.appliesTo(before, ACTION)) {
            throw new ReviewRevisionConflictException();
        }
        scope.require(actor.tenantId(), before.workspaceId(), before.repositoryConnectionId());
        var replay = replay(before, command, expectedRevision, idempotencyKey, actor);
        if (replay != null) {
            return replay;
        }
        if (!before.equals(prepared)) {
            throw new ReviewRevisionConflictException();
        }
        var approvedContent = requireNewDecision(before, command, expectedRevision, actor);
        var after = before.decided(command.decision());
        var now = Instant.now();
        var decision = new ManagerDecision(UUID.randomUUID(), actor.tenantId(), versionId, actor.identityId(),
                command.decision(), command.reason(), decisions.nextRound(actor.tenantId(), versionId),
                idempotencyKey, expectedRevision, after.revision(), after.state(), after.reviewStage(),
                command.evidenceRefs(), now);
        if (validation != null) {
            validation.requireMatches(before, Instant.now());
        }
        UUID contentRevisionId = command.decision() == ManagerDecisionAction.FINAL_APPROVE
                ? contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(before.tenantId(), before.id())
                        .filter(revision -> revision.getContent() != null && revision.getContentFormat() != null)
                        .map(DocumentContentRevisionEntity::getId).orElse(null)
                : null;
        versions.updateManagerDecision(before, after);
        var result = ManagerDecisionResult.recorded(decision, before);
        var snapshot = snapshots.encode(result);
        decisions.insert(decision, snapshot, approvedContent);
        audits.insert(new ManagerApprovalAudit(UUID.randomUUID(), before, after, actor.identityId(),
                decision, correlationId, now, validation, authorization, contentRevisionId));
        flowMetrics.managerDecisionRecorded(command.decision(), before.state(), after.state()); // LIV-135: tang sau commit
        return result;
    }

    private ManagerDecisionResult replay(DocumentVersion version, ManagerDecisionCommand command,
                                         long expectedRevision, String key, ActorContext actor) {
        var previous = decisions.findRequest(actor.tenantId(), version.id(), actor.identityId(), key);
        if (previous.isEmpty()) {
            return null;
        }
        var d = previous.get();
        if (d.expectedRevision() != expectedRevision || d.decision() != command.decision()
                || !Objects.equals(d.reason(), command.reason())
                || !d.evidenceRefs().equals(command.evidenceRefs())) {
            throw new ReviewIdempotencyConflictException();
        }
        var snapshot = decisions.responseSnapshot(d.tenantId(), d.id())
                .orElseThrow(ReviewReplaySnapshotUnavailableException::new);
        return snapshots.decode(snapshot);
    }

    private com.livingdocs.document.entity.DocumentContentRevisionEntity requireNewDecision(DocumentVersion before, ManagerDecisionCommand command,
                                    long expectedRevision, ActorContext actor) {
        if (before.revision() != expectedRevision) {
            throw new ReviewRevisionConflictException();
        }
        policy.requireManagerDecision(before, command.decision(), command.reason(), command.evidenceRefs());
        if (command.decision() == ManagerDecisionAction.FINAL_APPROVE) {
            eligibilityGuard.requireEligible(before, actor.identityId());
        }
        if (!versions.hasEvidence(before.tenantId(), before.id(), command.evidenceRefs())) {
            throw new ReviewEvidenceInvalidException();
        }
        return command.decision() == ManagerDecisionAction.FINAL_APPROVE
                ? provenance.requireComplete(before.tenantId(), before.id(), true) : null;
    }

    private record PreparedDecision(DocumentVersion version, ManagerDecisionResult replay) {}
}
