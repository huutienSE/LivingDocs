package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.*;
import com.livingdocs.document.dto.response.RevalidationResultView;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.DocumentRevalidationMapper;
import com.livingdocs.document.model.*;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.repository.DocumentRevalidationRepository.Checkpoint;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.VersionLink;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.DocumentRevalidationService;
import com.livingdocs.document.service.SourceReviewGuard;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class DocumentRevalidationServiceImpl implements DocumentRevalidationService {
    private final PlatformTransactionManager transactions;
    private final DocumentVersionRepository versions;
    private final DocumentRevalidationRepository records;
    private final DocumentPublishRepository writes;
    private final DocumentSourceLinkRepository links;
    private final S01PublishAuthorizationClient contexts;
    private final S01FreshAuthorizationClient authority;
    private final DocumentDraftSourceResolver resolver;
    private final S03RevalidationClient impact;
    private final SourceReviewGuard sources;
    private final JsonMapper json;
    private final DocumentRevalidationMapper mapper;

    private record Snapshot(DocumentVersion version, Checkpoint checkpoint, List<VersionLink> links) {}

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SuccessResponse<RevalidationResultView> revalidate(UUID versionId, long revision, Jwt jwt, String correlation) {
        var actor = contexts.resolve(jwt, correlation);
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var initial = read.execute(tx -> snapshot(actor, versionId, revision, false));
        var version = initial.version();
        var prior = initial.checkpoint().prior();
        var authorization = authorize(version, jwt, prior.action, correlation);
        String head = resolveHead(version, correlation);
        var evaluation = impact.evaluate(version, head, initial.links(), correlation);
        if (!"VERIFIED".equals(evaluation.evidenceStatus()) || !head.equals(evaluation.evaluatedHeadSha())
                || !Set.of("RELEVANT_IMPACT", "NO_RELEVANT_IMPACT").contains(evaluation.outcome())) {
            throw SourceReviewValidation.unavailable();
        }
        boolean restore = "NO_RELEVANT_IMPACT".equals(evaluation.outcome());
        // Bind API-070 to the evaluated HEAD after API-097, before taking any database locks.
        var candidate = version.withSourceSha(head);
        var receipt = sources.requireCurrent(candidate, correlation);
        if (!candidate.sourceTargetKind().equals(receipt.targetKind())
                || !candidate.sourceTargetRef().equals(receipt.targetRef())
                || !candidate.sourceConfigRevision().equals(receipt.configRevision())
                || receipt.sourceRevision() == null || !receipt.sourceRevision().matches("[1-9][0-9]{0,18}")
                || receipt.expiresAt().isAfter(receipt.checkedAt().plusSeconds(30))
                || !receipt.validationId().matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw SourceReviewValidation.unavailable();
        }
        return new TransactionTemplate(transactions).execute(tx -> {
            if (!initial.equals(snapshot(actor, versionId, revision, true))) throw new ReviewRevisionConflictException();
            var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            var result = new RevalidationResult(UUID.randomUUID(), versionId, prior,
                    restore ? prior.state : DocumentState.NEEDS_REVALIDATION, restore ? prior.stage : null,
                    evaluation.outcome(), evaluation.evidenceStatus(), head, restore ? revision + 1 : revision, now);
            var code = restore ? SuccessCode.DOCUMENT_REVALIDATED : SuccessCode.DOCUMENT_REVALIDATION_BLOCKED;
            records.record(version, initial.checkpoint(), receipt, result);
            var metadata = Map.of("previousRevision", revision, "newRevision", result.revision(),
                    "revalidationId", result.revalidationId(), "priorCheckpoint", prior, "correlationId", correlation,
                    "authorization", authorization, "impact", evaluation, "sourceValidation", receipt);
            writes.audit(version, result.resultingState(), actor.identityId(), code.name(), now, json.writeValueAsString(metadata));
            receipt.requireMatches(candidate, Instant.now());
            if (!authorization.appliesTo(version, prior.action)
                    || !authorization.evaluatedAt().plusSeconds(30).isAfter(Instant.now())) {
                throw new ReviewAuthorizationUnavailableException();
            }
            return SuccessResponse.of(code, mapper.toView(result));
        });
    }

    private Snapshot snapshot(S01AccessContext actor, UUID id, long revision, boolean lock) {
        versions.setTenant(actor.tenantId());
        if (lock) writes.boundLockWait();
        var version = versions.find(id, actor.tenantId(), lock).orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(DocumentReadPolicy.grants(actor), version.workspaceId(),
                version.repositoryConnectionId())) throw new DocumentVersionNotFoundException();
        if (version.revision() != revision) throw new ReviewRevisionConflictException();
        if (version.state() != DocumentState.NEEDS_REVALIDATION) throw RevalidationException.invalidCheckpoint();
        if (version.repositoryConnectionId() == null || version.sourceSha() == null
                || !version.sourceSha().matches("(?!0{40}$)[0-9a-fA-F]{40}") || version.sourceConfigRevision() == null) {
            throw new SourceEvidenceInsufficientException();
        }
        CanonicalSourceTarget.from(version);
        return new Snapshot(version, records.checkpoint(version), links.byVersion(version));
    }

    private AuthorizationDecision authorize(DocumentVersion version, Jwt jwt, String action, String correlation) {
        try {
            return authority.requireAllowed(version, jwt.getTokenValue(), correlation, action);
        } catch (S01AuthorityException error) {
            throw switch (error.getKind()) {
                case FORBIDDEN -> RevalidationException.forbidden();
                case UNAUTHENTICATED -> new ReviewAuthenticationRequiredException();
                case UNAVAILABLE -> new ReviewAuthorizationUnavailableException();
            };
        }
    }

    private String resolveHead(DocumentVersion version, String correlation) {
        var scope = new DocumentDraftSourceResolver.Scope(version.tenantId(), version.workspaceId(),
                version.repositoryConnectionId());
        var kind = DraftSourceTargetKind.valueOf(version.sourceTargetKind());
        var selection = new DocumentDraftSourceResolver.Selection(scope, kind, version.sourceTargetRef(), null);
        var source = resolver.resolve(selection, correlation);
        if (!scope.equals(source.scope()) || kind != source.targetKind() || !selection.targetRef().equals(source.targetRef())
                || !version.sourceConfigRevision().equals(source.configRevision())
                || source.resolvedSha() == null || !source.resolvedSha().matches("(?!0{40}$)[0-9a-fA-F]{40}")) {
            throw SourceReviewValidation.unavailable();
        }
        return source.resolvedSha().toLowerCase(Locale.ROOT);
    }
}
