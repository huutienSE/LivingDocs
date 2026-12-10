package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01PublishAuthorizationClient;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.*;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.repository.DocumentPublishRepository;
import com.livingdocs.document.repository.DocumentPublishRepository.ApprovalProof;
import com.livingdocs.document.security.ManagerEligibilityGuard;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.service.DocumentPublishService;
import com.livingdocs.document.service.SourceReviewGuard;
import java.sql.SQLException;
import java.time.Instant;
import java.util.function.Supplier;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class DocumentPublishServiceImpl implements DocumentPublishService {
    private final DocumentVersionRepository versions;
    private final DocumentPublishRepository writes;
    private final S01PublishAuthorizationClient authority;
    private final SourceReviewGuard sources;
    private final DocumentContentRevisionJpaRepository contents;
    private final ManagerEligibilityGuard eligibility;
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Outcome publish(UUID versionId, long expectedRevision, String key, Jwt jwt, String correlation) {
        var actor = authority.resolve(jwt, correlation);
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var initial = read.execute(tx -> {
            versions.setTenant(actor.tenantId());
            return visible(versionId, actor, false);
        });
        var authorization = authority.requireAllowed(initial, jwt.getTokenValue(), correlation);
        var prepared = read.execute(tx -> {
            versions.setTenant(actor.tenantId());
            var current = visible(versionId, actor, false);
            requireFreshAuthorization(current, authorization);
            var replay = replay(current, actor.identityId(), key, expectedRevision);
            if (replay != null) return new Prepared(current, null, replay);
            requireApproved(current, expectedRevision);
            return new Prepared(current, requireApproval(current), null);
        });
        if (prepared.outcome() != null) return prepared.outcome();
        var approved = prepared.approval();
        String approvedGeneration = approvedGeneration(prepared.version(), approved);
        SourceReviewValidation source = validateSource(prepared.version(), correlation);
        return write(() -> {
            versions.setTenant(actor.tenantId());
            writes.boundLockWait();
            var before = visible(versionId, actor, true);
            requireFreshAuthorization(before, authorization);
            var replay = replay(before, actor.identityId(), key, expectedRevision);
            if (replay != null) return replay;
            if (!before.equals(prepared.version())) throw new ReviewRevisionConflictException();
            if (!approved.equals(requireApproval(before))) throw invalidApproval();
            var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Outcome result;
            if (source == null) {
                result = recordStale(before, actor.identityId(), key, correlation, authorization, approved, now);
            } else {
                requireCurrent(before, source, approvedGeneration, Instant.now());
                result = record(before, actor.identityId(), key, correlation, authorization, source, approved, now);
                // A slow audit or receipt write must not commit once the source evidence has expired.
                requireCurrent(before, source, approvedGeneration, Instant.now());
            }
            requireFreshAuthorization(before, authorization);
            return result;
        });
    }

    private Outcome write(Supplier<Outcome> action) {
        try {
            return new TransactionTemplate(transactions).execute(tx -> action.get());
        } catch (RuntimeException error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
                    throw new PublishException(ReviewErrorCode.PUBLISH_BUSY, "Retry with the same Idempotency-Key.");
                }
            }
            throw error;
        }
    }

    private record Prepared(DocumentVersion version, ApprovalProof approval, Outcome outcome) {}

    private Outcome replay(DocumentVersion version, UUID actor, String key, long expectedRevision) {
        var stored = writes.receipt(version, actor, key).orElse(null);
        if (stored == null) return null;
        // Version/scope/actor are in the unique key. The only accepted body is {}.
        if (stored.expectedRevision() != expectedRevision) throw new ReviewIdempotencyConflictException();
        return new Outcome(stored.status(), stored.status() == 200 ? expectedRevision + 1 : null, stored.response());
    }

    private String approvedGeneration(DocumentVersion version, ApprovalProof approval) {
        if (version.sourceSha() == null || version.sourceTargetKind() == null || version.sourceTargetRef() == null
                || version.sourceConfigRevision() == null || approval.sourceReceipt() == null) {
            throw new SourceEvidenceInsufficientException();
        }
        try {
            var receipt = json.readTree(approval.sourceReceipt());
            String generation = receipt.path("sourceRevision").asString();
            if (!generation.matches("[1-9][0-9]{0,18}")
                    || receipt.path("validationId").asString().isBlank()
                    || !version.id().toString().equals(receipt.path("versionId").asString())
                    || !version.tenantId().toString().equals(receipt.path("tenantId").asString())
                    || !version.workspaceId().toString().equals(receipt.path("workspaceId").asString())
                    || !version.repositoryConnectionId().toString().equals(receipt.path("repositoryConnectionId").asString())
                    || receipt.path("versionRevision").asLong(-1) != version.revision() - 1
                    || !version.sourceSha().equalsIgnoreCase(receipt.path("validatedHeadSha").asString())
                    || !version.sourceTargetKind().equals(receipt.path("targetKind").asString())
                    || !version.sourceTargetRef().equals(receipt.path("targetRef").asString())
                    || !version.sourceConfigRevision().equals(receipt.path("configRevision").asString())) {
                throw new SourceEvidenceInsufficientException();
            }
            return generation;
        } catch (tools.jackson.core.JacksonException error) {
            throw new SourceEvidenceInsufficientException();
        }
    }

    /** A null result is reserved for an authenticated upstream STALE_SHA response. */
    private SourceReviewValidation validateSource(DocumentVersion version, String correlation) {
        try {
            return sources.requireCurrent(version, correlation);
        } catch (SourceChangedException changed) {
            if (changed.confirmsStaleSha()) return null;
            throw changed;
        }
    }

    private void requireCurrent(DocumentVersion version, SourceReviewValidation source, String generation, Instant now) {
        source.requireMatches(version, now);
        if (!version.sourceTargetKind().equals(source.targetKind()) || !version.sourceTargetRef().equals(source.targetRef())
                || !version.sourceConfigRevision().equals(source.configRevision())
                || source.sourceRevision() == null || !source.sourceRevision().matches("[1-9][0-9]{0,18}")
                || source.expiresAt().isAfter(source.checkedAt().plusSeconds(30))) {
            throw SourceReviewValidation.unavailable();
        }
        if (!generation.equals(source.sourceRevision())) throw new SourceChangedException();
    }

    private DocumentVersion visible(UUID id, S01AccessContext actor, boolean lock) {
        var version = versions.find(id, actor.tenantId(), lock).orElseThrow(DocumentVersionNotFoundException::new);
        if (actor.grants().stream().noneMatch(g -> g.workspaceId().equals(version.workspaceId())
                && g.permissions().contains("DOCUMENT_READ")
                && (version.repositoryConnectionId() == null || g.repositoryIds().contains(version.repositoryConnectionId())))) {
            throw new DocumentVersionNotFoundException();
        }
        return version;
    }

    private static void requireFreshAuthorization(DocumentVersion version, AuthorizationDecision decision) {
        if (!decision.appliesTo(version, S01PublishAuthorizationClient.ACTION)) {
            throw new ReviewRevisionConflictException();
        }
        if (!decision.evaluatedAt().plusSeconds(30).isAfter(Instant.now())) {
            throw new ApprovalAuthorizationUnavailableException();
        }
    }

    private ApprovalProof requireApproval(DocumentVersion version) {
        var approval = writes.approval(version).orElseThrow(DocumentPublishServiceImpl::invalidApproval);
        var content = contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(version.tenantId(), version.id())
                .orElseThrow(DocumentPublishServiceImpl::invalidApproval);
        if (content.getContent() == null || content.getContentFormat() == null
                || !content.getId().toString().equals(approval.contentRevisionId())) throw invalidApproval();
        try {
            eligibility.requireEligible(version, approval.approverId());
        } catch (StaffEditException error) {
            throw invalidApproval();
        }
        return approval;
    }

    private static PublishException invalidApproval() {
        return new PublishException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                "The current version does not have a valid Final Approval.");
    }

    private void requireApproved(DocumentVersion version, long revision) {
        if (version.revision() != revision) throw new ReviewRevisionConflictException();
        if (version.state() != DocumentState.APPROVED) {
            throw new PublishException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN, "Only approved versions can be published.");
        }
    }

    private Outcome recordStale(DocumentVersion before, UUID actor, String key, String correlation,
                                AuthorizationDecision authorization, ApprovalProof approval, Instant now) {
        long revision = writes.transition(before, DocumentState.NEEDS_REVALIDATION, null);
        var metadata = auditMetadata(before, revision, correlation, authorization, approval);
        metadata.put("priorCheckpoint", "APPROVED");
        metadata.put("reason", "STALE_SHA");
        writes.audit(before, DocumentState.NEEDS_REVALIDATION, actor, "PUBLISH_SOURCE_STALE", now,
                json.writeValueAsString(metadata));
        var code = ReviewErrorCode.SOURCE_CHANGED_REVALIDATION_REQUIRED;
        var problem = json.createObjectNode()
                .put("type", "urn:livingdocs:problem:source-changed-revalidation-required")
                .put("title", code.getStatus().getReasonPhrase()).put("status", code.getStatus().value())
                .put("detail", "The bound source changed and requires revalidation.")
                .put("instance", "urn:uuid:" + UUID.randomUUID()).put("code", code.getWireCode())
                .put("correlationId", correlation);
        var receipt = writes.save(before, actor, key, before.revision(), 409, json.writeValueAsString(problem));
        return new Outcome(receipt.status(), null, receipt.response());
    }

    private static LinkedHashMap<String, Object> auditMetadata(DocumentVersion before, long revision,
            String correlation, AuthorizationDecision authorization, ApprovalProof approval) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("previousRevision", before.revision());
        metadata.put("newRevision", revision);
        metadata.put("correlationId", correlation);
        metadata.put("authorization", authorization);
        metadata.put("approvalDecisionId", approval.decisionId());
        metadata.put("contentRevisionId", approval.contentRevisionId());
        metadata.put("targetKind", before.sourceTargetKind());
        metadata.put("targetRef", before.sourceTargetRef());
        metadata.put("configRevision", before.sourceConfigRevision());
        return metadata;
    }

    private Outcome record(DocumentVersion before, UUID actor, String key, String correlation,
                           AuthorizationDecision authorization, SourceReviewValidation source,
                           ApprovalProof approval, Instant now) {
        long revision = writes.transition(before, DocumentState.PUBLISHED, now);
        var metadata = auditMetadata(before, revision, correlation, authorization, approval);
        metadata.put("sourceValidation", source);
        writes.audit(before, DocumentState.PUBLISHED, actor, "DOCUMENT_PUBLISHED", now, json.writeValueAsString(metadata));
        var binding = new ReviewResponse.SourceBinding(before.repositoryConnectionId(), before.sourceTargetKind(),
                before.sourceTargetRef(), before.sourceSha(), before.sourceComparisonSha(),
                before.sourceConfigRevision(), before.sourceCapturedAt());
        var view = new PublishedDocumentVersionView(before.documentId(), before.id(), DocumentState.PUBLISHED,
                null, revision, binding, now);
        var receipt = writes.save(before, actor, key, before.revision(), 200,
                json.writeValueAsString(SuccessResponse.of(SuccessCode.DOCUMENT_PUBLISHED, view)));
        return new Outcome(receipt.status(), revision, receipt.response());
    }
}
