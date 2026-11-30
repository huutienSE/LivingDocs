package com.livingdocs.document.service.impl;

import tools.jackson.core.type.TypeReference;
import com.livingdocs.document.client.S01FreshReviewAuthorizationClient;
import com.livingdocs.document.client.S02SourceValidationClient;
import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.entity.ApprovalDecisionEntity;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.entity.OutboxEventEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.*;
import com.livingdocs.document.repository.ApprovalAttributionRepository;
import com.livingdocs.document.repository.ApprovalAttributionRepository.SourceBindingRow;
import com.livingdocs.document.repository.ApprovalDecisionRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.ActorContext;
import com.livingdocs.document.service.DocumentApprovalService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class DocumentApprovalServiceImpl implements DocumentApprovalService {
    static final int MAX_PAGE_SIZE = 100;
    private static final String AGGREGATE_TYPE = "Document";
    private static final String LIFECYCLE_EVENT = "CandidateLifecycleOutcome";

    private final DocumentVersionRepository versions;
    private final ApprovalDecisionRepository decisions;
    private final ApprovalAttributionRepository attribution;
    private final ManagerTransitionPolicy policy;
    private final S01FreshReviewAuthorizationClient freshAuthorization;
    private final S02SourceValidationClient sourceValidator;
    private final JsonMapper json;
    private final PlatformTransactionManager transactions;

    /** Preflight result carried out of the read transaction; no connection is held during S01/S02 calls. */
    private record Preflight(DocumentVersion version, SourceBindingRow binding) {}

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SuccessResponse<ReviewResponse> decide(UUID versionId, ManagerDecisionCommand command, long expectedRevision,
                                                  String key, ActorContext actor, String userAccessToken,
                                                  String correlationId) {
        if (expectedRevision < 0 || key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "A valid revision and Idempotency-Key are required.");
        }
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var preflight = read.execute(status -> {
            versions.setTenant(actor.tenantId());
            var version = versions.find(versionId, actor.tenantId(), false).orElseThrow(DocumentVersionNotFoundException::new);
            actor.requireManagerScope(version);
            if (isSelfApprover(actor, version)) throw new SelfApprovalForbiddenException();
            return new Preflight(version, attribution.sourceBinding(actor.tenantId(), versionId).orElse(null));
        });
        var version = preflight.version();
        // Fail-closed fresh authorization for every Manager decision, including idempotent replays.
        var authorization = freshAuthorization.requireAllowed(version, userAccessToken, correlationId,
                S01FreshReviewAuthorizationClient.FINAL_APPROVE_ACTION);
        SourceReviewValidation validation = null;
        // Source guard applies only to FINAL_APPROVE; S02 is called outside the write transaction.
        if (command.decision() == ManagerDecision.FINAL_APPROVE && version.repositoryConnectionId() != null) {
            validation = sourceValidator.validate(actor.tenantId(), version.workspaceId(), versionId,
                    version.revision(), version.repositoryConnectionId(), version.sourceSha(),
                    preflight.binding(), correlationId);
            validation.requireMatches(version, Instant.now());
        }
        final SourceReviewValidation sourceValidation = validation;
        return new TransactionTemplate(transactions).execute(status ->
                record(versionId, command, expectedRevision, key, actor, correlationId, authorization, sourceValidation));
    }

    private SuccessResponse<ReviewResponse> record(UUID versionId, ManagerDecisionCommand command, long expectedRevision,
                                                   String key, ActorContext actor, String correlationId,
                                                   ReviewAuthorizationDecision authorization,
                                                   SourceReviewValidation validation) {
        versions.setTenant(actor.tenantId());
        // Serialize decisions for the same version; scope rows stay share-locked (see DocumentVersionRepository.find).
        var before = versions.find(versionId, actor.tenantId(), true).orElseThrow(DocumentVersionNotFoundException::new);
        if (!authorization.appliesTo(before, S01FreshReviewAuthorizationClient.FINAL_APPROVE_ACTION)) {
            throw new ReviewRevisionConflictException();
        }
        actor.requireManagerScope(before);
        var previous = decisions.findRequest(actor.tenantId(), versionId, actor.identityId(), key);
        if (previous.isPresent()) {
            var d = previous.get();
            if (d.getExpectedRevision() == null || d.getExpectedRevision() != expectedRevision
                    || d.getDecision() != command.decision() || !Objects.equals(d.getReason(), command.reason())
                    || !Objects.equals(d.getSourceEvidenceRef(), command.sourceEvidenceRef())) {
                throw new ReviewIdempotencyConflictException();
            }
            var snapshot = d.getResponseSnapshot();
            if (snapshot == null) throw new ReviewReplaySnapshotUnavailableException();
            return json.readValue(snapshot, new TypeReference<SuccessResponse<ReviewResponse>>() {});
        }
        if (before.revision() != expectedRevision) throw new ReviewRevisionConflictException();
        policy.requireDecidable(before, command);
        if (isSelfApprover(actor, before)) throw new SelfApprovalForbiddenException();
        var now = Instant.now();
        if (validation != null) validation.requireMatches(before, now);

        var target = policy.target(command.decision());
        var after = before.transitioned(target);
        var binding = attribution.sourceBinding(actor.tenantId(), versionId).orElse(null);
        var decisionId = UUID.randomUUID();
        var data = response(after, binding);
        var envelope = SuccessResponse.of(SuccessCode.MANAGER_DECISION_RECORDED, data);
        var snapshot = json.writeValueAsString(envelope);
        var entity = ApprovalDecisionEntity.builder()
                .id(decisionId).tenantId(actor.tenantId()).versionId(versionId).approverId(actor.identityId())
                .decision(command.decision()).reason(command.reason()).decidedAt(now)
                .roundNo(decisions.nextRound(actor.tenantId(), versionId))
                .idempotencyKey(key).expectedRevision(expectedRevision).resultingRevision(after.revision())
                .fromState(before.state()).fromStage(before.reviewStage())
                .resultingState(after.state()).resultingStage(after.reviewStage())
                .sourceEvidenceRef(command.sourceEvidenceRef()).correlationId(correlationId)
                .responseSnapshot(snapshot).build();

        versions.applyApproval(before, after);
        decisions.insert(entity);
        decisions.insertAudit(audit(before, after, actor, command, decisionId, correlationId, now, validation, authorization));
        if (command.decision().emitsLifecycleOutcome()) {
            decisions.insertOutbox(outbox(before, after, command, decisionId, now));
        }
        return envelope;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ApprovalHistoryView history(UUID versionId, int page, int size, ActorContext actor) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "page must be >= 0 and size must be 1..100.");
        }
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            versions.setTenant(actor.tenantId());
            var version = versions.find(versionId, actor.tenantId(), false).orElseThrow(DocumentVersionNotFoundException::new);
            // Out-of-scope versions look like missing ones; the existence of the document is not disclosed.
            if (!actor.covers(version)) throw new DocumentVersionNotFoundException();
            var pageable = PageRequest.of(page, size,
                    Sort.by(Sort.Direction.DESC, "decidedAt").and(Sort.by(Sort.Direction.DESC, "id")));
            return ApprovalHistoryView.of(versionId, version.revision(),
                    decisions.page(actor.tenantId(), versionId, pageable));
        });
    }

    /** Creator and editor attribution. Compares identity UUID text with creator_actor_ref. */
    private boolean isSelfApprover(ActorContext actor, DocumentVersion version) {
        var self = actor.identityId();
        boolean creator = attribution.creator(actor.tenantId(), version.id())
                .map(ref -> ref.equalsIgnoreCase(self.toString())).orElse(false);
        return creator || attribution.editedBy(actor.tenantId(), version.id(), self);
    }

    private static ReviewResponse response(DocumentVersion version, SourceBindingRow binding) {
        var source = binding == null && version.repositoryConnectionId() == null ? null
                : new ReviewResponse.SourceBinding(version.repositoryConnectionId(),
                        binding == null ? null : binding.targetKind(),
                        binding == null ? null : binding.targetRef(),
                        version.sourceSha(), null,
                        binding == null ? null : binding.configRevision(), null);
        return new ReviewResponse(version.documentId(), version.id(), version.state(), version.reviewStage(),
                version.revision(), source);
    }

    private DocumentAuditEntity audit(DocumentVersion before, DocumentVersion after, ActorContext actor,
                                      ManagerDecisionCommand command, UUID decisionId, String correlationId,
                                      Instant now, SourceReviewValidation validation,
                                      ReviewAuthorizationDecision authorization) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("decisionId", decisionId);
        metadata.put("previousReviewStage", before.reviewStage());
        metadata.put("newReviewStage", after.reviewStage());
        metadata.put("previousRevision", before.revision());
        metadata.put("newRevision", after.revision());
        metadata.put("sourceEvidenceRef", command.sourceEvidenceRef());
        metadata.put("correlationId", correlationId);
        if (validation != null) metadata.put("sourceValidationId", validation.validationId());
        metadata.put("authorizationDecisionId", authorization.decisionId());
        metadata.put("authzRevision", authorization.authzRevision());
        return DocumentAuditEntity.builder()
                .id(UUID.randomUUID()).tenantId(before.tenantId()).documentId(before.documentId())
                .versionId(before.id()).workspaceId(before.workspaceId())
                .repositoryConnectionId(before.repositoryConnectionId())
                .actorRef(actor.identityId().toString())
                .action("MANAGER_" + command.decision().name())
                .previousState(before.state()).newState(after.state())
                .sourceSha(before.sourceSha())
                .metadataJson(json.writeValueAsString(metadata))
                .occurredAt(now).build();
    }

    private OutboxEventEntity outbox(DocumentVersion before, DocumentVersion after, ManagerDecisionCommand command,
                                     UUID decisionId, Instant now) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("eventType", LIFECYCLE_EVENT);
        payload.put("documentId", before.documentId());
        payload.put("documentVersionId", before.id());
        payload.put("aggregateRevision", after.revision());
        payload.put("outcome", command.decision().name());
        payload.put("decisionId", decisionId);
        payload.put("occurredAt", now);
        return OutboxEventEntity.builder()
                .id(UUID.randomUUID()).tenantId(before.tenantId()).versionId(before.id())
                .aggregateType(AGGREGATE_TYPE).aggregateId(before.documentId())
                .eventType(LIFECYCLE_EVENT).partitionKey(before.documentId().toString())
                .payload(json.writeValueAsString(payload)).createdAt(now).build();
    }
}
