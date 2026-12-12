package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01FreshApprovalAuthorizationClient;
import com.livingdocs.document.dto.request.ApprovalAssignmentRequest;
import com.livingdocs.document.dto.response.ApprovalAssignmentView;
import com.livingdocs.document.entity.ApprovalAssignmentEntity;
import com.livingdocs.document.exception.DocumentVersionNotFoundException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.ApprovalScope;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.GovernanceChainPolicy;
import com.livingdocs.document.repository.ApprovalAssignmentJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.ActorContext;
import com.livingdocs.document.service.ApprovalAssignmentService;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * API-126: Manager delegates or reassigns final approval of a version that is waiting at MANAGER_APPROVAL.
 * The version row is locked, so this cannot interleave with API-124 final decision on the same version.
 */
@Service
public class ApprovalAssignmentServiceImpl implements ApprovalAssignmentService {
    private static final String ACTION = "DOCUMENT_FINAL_APPROVE";

    private final DocumentVersionRepository versions;
    private final ApprovalAssignmentJpaRepository assignments;
    private final S01FreshApprovalAuthorizationClient freshAuthorization;
    private final GovernanceChainPolicy policy;
    private final PlatformTransactionManager transactions;

    public ApprovalAssignmentServiceImpl(DocumentVersionRepository versions,
                                         ApprovalAssignmentJpaRepository assignments,
                                         S01FreshApprovalAuthorizationClient freshAuthorization,
                                         GovernanceChainPolicy policy,
                                         PlatformTransactionManager transactions) {
        this.versions = versions;
        this.assignments = assignments;
        this.freshAuthorization = freshAuthorization;
        this.policy = policy;
        this.transactions = transactions;
    }

    @Override
    public ApprovalAssignmentView assign(UUID versionId, ApprovalAssignmentRequest request, ActorContext actor,
                                         String userAccessToken, String correlationId) {
        var scoped = loadScopedVersion(versionId, actor);
        // S01 fresh authorization is an HTTP call, so it runs outside the database transaction.
        var authorization = freshAuthorization.requireAllowed(scoped, userAccessToken, correlationId);

        return new TransactionTemplate(transactions).execute(status -> {
            versions.setTenant(actor.tenantId());
            var before = versions.find(versionId, actor.tenantId(), true)
                    .orElseThrow(DocumentVersionNotFoundException::new);
            if (!authorization.appliesTo(before, ACTION)) {
                throw new ReviewRevisionConflictException();
            }
            ApprovalScope.of(actor).require(actor.tenantId(), before.workspaceId(), before.repositoryConnectionId());
            policy.requireApprovalAssignable(before, actor.identityId(), request.assigneeIdentityId());

            // Supersede and insert in one transaction: if the insert fails, the old assignee stays active.
            assignments.findFirstByTenantIdAndDocumentVersionIdAndStatus(
                            actor.tenantId(), versionId, ApprovalAssignmentEntity.ACTIVE)
                    .ifPresent(ApprovalAssignmentEntity::supersede);
            assignments.flush();

            var entity = ApprovalAssignmentEntity.active(actor.tenantId(), versionId, request.assigneeIdentityId(),
                    actor.identityId(), request.reason(), correlationId, Instant.now());
            try {
                assignments.saveAndFlush(entity);
            } catch (DataIntegrityViolationException e) {
                // A concurrent assignment won the partial unique index on ACTIVE rows.
                throw new ReviewRequestException(ReviewErrorCode.CONCURRENT_REVIEW,
                        "The approval assignment changed concurrently. Reload and retry.");
            }
            return ApprovalAssignmentView.from(entity);
        });
    }

    private DocumentVersion loadScopedVersion(UUID versionId, ActorContext actor) {
        var scope = ApprovalScope.of(actor);
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            versions.setTenant(actor.tenantId());
            var version = versions.find(versionId, actor.tenantId(), false)
                    .orElseThrow(DocumentVersionNotFoundException::new);
            scope.require(actor.tenantId(), version.workspaceId(), version.repositoryConnectionId());
            return version;
        });
    }
}
