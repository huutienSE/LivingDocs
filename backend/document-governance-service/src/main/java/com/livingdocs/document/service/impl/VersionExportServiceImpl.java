package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01FreshApprovalAuthorizationClient;
import com.livingdocs.document.dto.request.VersionExportRequest;
import com.livingdocs.document.dto.response.VersionExportPage;
import com.livingdocs.document.dto.response.VersionExportView;
import com.livingdocs.document.entity.VersionExportEntity;
import com.livingdocs.document.exception.DocumentVersionNotFoundException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.ApprovalScope;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.GovernanceChainPolicy;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.repository.VersionExportJpaRepository;
import com.livingdocs.document.security.ActorContext;
import com.livingdocs.document.service.VersionExportService;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** API-128 queues a controlled Git export of a PUBLISHED version; API-129 lists its export history. */
@Service
public class VersionExportServiceImpl implements VersionExportService {
    private static final String ACTION = "DOCUMENT_FINAL_APPROVE";
    private static final String KEY_PATTERN = "[A-Za-z0-9._:-]{1,128}";

    private final DocumentVersionRepository versions;
    private final VersionExportJpaRepository exports;
    private final S01FreshApprovalAuthorizationClient freshAuthorization;
    private final GovernanceChainPolicy policy;
    private final PlatformTransactionManager transactions;

    public VersionExportServiceImpl(DocumentVersionRepository versions,
                                    VersionExportJpaRepository exports,
                                    S01FreshApprovalAuthorizationClient freshAuthorization,
                                    GovernanceChainPolicy policy,
                                    PlatformTransactionManager transactions) {
        this.versions = versions;
        this.exports = exports;
        this.freshAuthorization = freshAuthorization;
        this.policy = policy;
        this.transactions = transactions;
    }

    @Override
    public VersionExportView requestExport(UUID versionId, VersionExportRequest request, String idempotencyKey,
                                           ActorContext actor, String userAccessToken, String correlationId) {
        if (idempotencyKey == null || !idempotencyKey.matches(KEY_PATTERN)) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "A valid Idempotency-Key is required.");
        }
        if (request == null || !GovernanceChainPolicy.isValidBranch(request.targetBranch())) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "A valid target branch is required.");
        }
        var scoped = loadScopedVersion(versionId, actor);
        var authorization = freshAuthorization.requireAllowed(scoped, userAccessToken, correlationId);
        var fingerprint = GovernanceChainPolicy.fingerprint(versionId, request.targetBranch());

        return new TransactionTemplate(transactions).execute(status -> {
            versions.setTenant(actor.tenantId());
            var before = versions.find(versionId, actor.tenantId(), true)
                    .orElseThrow(DocumentVersionNotFoundException::new);
            if (!authorization.appliesTo(before, ACTION)) {
                throw new ReviewRevisionConflictException();
            }
            ApprovalScope.of(actor).require(actor.tenantId(), before.workspaceId(), before.repositoryConnectionId());

            // Replay before the state check so a client retry still gets its original job after a state change.
            var previous = exports.findFirstByTenantIdAndDocumentVersionIdAndRequestedByIdentityIdAndIdempotencyKey(
                    actor.tenantId(), versionId, actor.identityId(), idempotencyKey);
            if (previous.isPresent()) {
                if (!previous.get().getRequestFingerprint().equals(fingerprint)) {
                    throw new ReviewRequestException(ReviewErrorCode.IDEMPOTENCY_CONFLICT,
                            "The Idempotency-Key was already used with a different export request.");
                }
                return VersionExportView.from(previous.get());
            }

            policy.requireExportable(before);
            var entity = VersionExportEntity.queued(actor.tenantId(), versionId, before.workspaceId(),
                    before.repositoryConnectionId(), actor.identityId(), idempotencyKey, fingerprint,
                    request.targetBranch(), correlationId, Instant.now());
            try {
                exports.saveAndFlush(entity);
            } catch (DataIntegrityViolationException e) {
                // A concurrent request with the same key won the unique constraint; the client should replay.
                throw new ReviewRequestException(ReviewErrorCode.IDEMPOTENCY_CONFLICT,
                        "The Idempotency-Key is already in use. Retry with the same request.");
            }
            return VersionExportView.from(entity);
        });
    }

    @Override
    public VersionExportPage history(UUID versionId, int page, int size, ActorContext actor) {
        var scope = ApprovalScope.of(actor);
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            versions.setTenant(actor.tenantId());
            var version = versions.find(versionId, actor.tenantId(), false)
                    .orElseThrow(DocumentVersionNotFoundException::new);
            scope.require(actor.tenantId(), version.workspaceId(), version.repositoryConnectionId());
            var result = exports.findByTenantIdAndDocumentVersionIdOrderByCreatedAtDescIdDesc(
                    actor.tenantId(), versionId, PageRequest.of(page, size));
            return new VersionExportPage(result.getContent().stream().map(VersionExportView::from).toList(),
                    page, size, result.getTotalElements());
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
