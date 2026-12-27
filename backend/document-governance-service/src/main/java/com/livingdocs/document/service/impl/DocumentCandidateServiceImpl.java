package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Snapshot;
import com.livingdocs.document.client.S02SourceReviewValidator;
import com.livingdocs.document.dto.request.DocumentCandidateRequest;
import com.livingdocs.document.dto.response.DocumentCandidateResponse;
import com.livingdocs.document.entity.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.*;
import com.livingdocs.document.model.DocumentCandidateOperation.Scope;
import com.livingdocs.document.repository.DocumentCandidateRepository;
import com.livingdocs.document.repository.DocumentContextRepository;
import com.livingdocs.document.repository.DocumentVersionJpaRepository;
import com.livingdocs.document.service.DocumentCandidateService;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class DocumentCandidateServiceImpl implements DocumentCandidateService {
    private final ObjectProvider<S02SourceReviewValidator> validators;
    private final DocumentCandidateRepository candidates;
    private final com.livingdocs.document.client.DocumentSourcePathInspector inspector;
    private final DocumentContextRepository context;
    private final DocumentVersionJpaRepository versions;
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;

    @Override
    public DocumentCandidateResponse materialize(Scope scope, DocumentCandidateRequest request, String key, String correlation) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) throw problem(ReviewErrorCode.INVALID_REQUEST, "Invalid candidate key.");
        if (!scope.equals(new Scope(request.tenantId(), request.workspaceId(), request.repositoryConnectionId()))) {
            throw missing();
        }
        S02SourceReviewValidator validator = validator();
        validator.requireCandidateScope(scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), correlation);
        String fingerprint = fingerprint(request);
        DocumentCandidateOperation receipt = read().execute(status -> {
            candidates.bind(scope);
            return candidates.receipt(scope, request.operationId(), key).orElse(null);
        });
        if (receipt != null) return replay(receipt, request.operationId(), key, fingerprint);

        requireDeadline(request);
        verifyEligibility(request);
        var source = request.source();
        var validationTarget = new DocumentVersion(request.publishedVersionId(), scope.tenantId(), request.documentId(),
                scope.workspaceId(), scope.repositoryConnectionId(), source.headSha(), DocumentState.DRAFT, null, 0,
                source.targetKind(), source.targetRef(), source.configRevision());
        var event = json.createObjectNode().put("bindingRevision", source.bindingRevision())
                .put("policyRevision", source.policyRevision()).put("targetGeneration", source.targetGeneration())
                .put("providerRepositoryId", source.providerRepositoryId()).put("sourceRepositoryId", source.sourceRepositoryId());
        var authority = validator.validateCandidate(validationTarget, correlation, event);
        // Remote verification must not hold a document lock. Authority is checked again before commit.
        var verifiedPaths = BehavioralCandidateValidator.inspect(request, inspector, correlation);

        return new TransactionTemplate(transactions).execute(status -> {
            candidates.bind(scope);
            candidates.lockOperation(scope, request.operationId(), key);
            var concurrent = candidates.receipt(scope, request.operationId(), key);
            if (concurrent.isPresent()) return replay(concurrent.get(), request.operationId(), key, fingerprint);
            if (!candidates.lockDocument(scope, request.documentId())) throw missing();
            authority.requireMatches(validationTarget, Instant.now());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    requireDeadline(request);
                    authority.requireMatches(validationTarget, Instant.now());
                }
            });
            var base = context.read(scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(),
                    request.documentId(), true).orElseThrow(DocumentCandidateServiceImpl::missing);
            verifyPublished(base, request);
            if (candidates.hasDraftConflict(scope, request)) {
                throw problem(ReviewErrorCode.CANDIDATE_DRAFT_CONFLICT, "A candidate or active version already exists.");
            }
            requireClaimMappings(scope, request, verifiedPaths);
            return insert(scope, request, key, fingerprint, authority, base.content(), correlation);
        });
    }

    private void requireClaimMappings(Scope scope, DocumentCandidateRequest request, java.util.Set<String> verifiedPaths) {
        if (request.patch().behavioralEdits() != null) {
            BehavioralCandidateValidator.requireMappings(request, verifiedPaths,
                    path -> candidates.fileBindings(scope, request, path));
            return;
        }
        var evidenceIds = new java.util.HashSet<String>();
        boolean primary = false;
        for (var claim : request.patch().claims()) {
            UUID binding = claim.sourceBindingId() == null ? request.bindingId() : claim.sourceBindingId();
            primary |= request.bindingId().equals(binding);
            if (!evidenceIds.add(claim.evidenceId())
                    || candidates.mappedPath(scope, request, binding).filter(claim.sourcePath()::equals).isEmpty()) {
                throw problem(ReviewErrorCode.SOURCE_EVIDENCE_INSUFFICIENT, "Candidate evidence is outside the Published mapping.");
            }
        }
        if (!primary) throw problem(ReviewErrorCode.SOURCE_EVIDENCE_INSUFFICIENT, "Primary Published source mapping is absent.");
    }

    private static void requireDeadline(DocumentCandidateRequest request) {
        Instant now = Instant.now();
        if (!request.deadlineAt().isAfter(now) || request.deadlineAt().isAfter(now.plusSeconds(300))) {
            throw problem(ReviewErrorCode.CANDIDATE_BASE_CHANGED, "Candidate materialization deadline is no longer valid.");
        }
    }

    @Override
    public DocumentCandidateResponse lookup(Scope scope, UUID operationId, String correlation) {
        validator().requireCandidateScope(scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), correlation);
        return read().execute(status -> {
            candidates.bind(scope);
            var operation = candidates.receipt(scope, operationId, null).orElseThrow(DocumentCandidateServiceImpl::missing);
            var proof = candidates.publication(scope, operationId).flatMap(this::publicationProof).orElse(null);
            return new DocumentCandidateResponse(operation.operationId(), operation.draftVersionId(),
                    operation.publishedVersionId(), operation.confidenceBand(), "MEDIUM".equals(operation.confidenceBand()), proof);
        });
    }

    private Optional<DocumentCandidateResponse.PublicationProof> publicationProof(DocumentCandidateRepository.Publication row) {
        var metadata = json.readTree(row.materializedEvidence());
        var path = metadata.path("correctiveSectionPath");
        var ids = metadata.path("sourceEvidenceIds");
        if (!path.isArray() || path.isEmpty() || !ids.isArray() || ids.isEmpty() || row.content() == null
                || !ContentHash.digest(ContentFormat.MARKDOWN, row.content()).equals(row.contentHash())) return Optional.empty();
        var section = new java.util.ArrayList<String>();
        path.forEach(item -> section.add(item.asString()));
        var evidence = new java.util.ArrayList<String>();
        ids.forEach(item -> evidence.add(item.asString()));
        try {
            String hash = MarkdownCandidatePatch.uniqueSectionHash(row.content(), section);
            if (!hash.equals(metadata.path("correctiveSectionHash").asString())) return Optional.empty();
            return Optional.of(new DocumentCandidateResponse.PublicationProof(row.documentId(), row.versionId(),
                    row.contentId(), row.headSha(), hash, List.copyOf(evidence)));
        } catch (DocumentCandidateException changedSection) {
            return Optional.empty();
        }
    }

    private DocumentCandidateResponse insert(Scope scope, DocumentCandidateRequest request, String key, String fingerprint,
                                             SourceReviewValidation authority, String published, String correlation) {
        String content = MarkdownCandidatePatch.apply(published, request.patch());
        var latest = versions.findFirstByTenantIdAndDocumentIdOrderByVersionNoDesc(scope.tenantId(), request.documentId())
                .orElseThrow(DocumentCandidateServiceImpl::missing);
        var base = versions.findById(request.publishedVersionId())
                .filter(version -> scope.tenantId().equals(version.getTenantId())
                        && request.documentId().equals(version.getDocumentId()))
                .orElseThrow(DocumentCandidateServiceImpl::missing);
        var source = request.source();
        var evidence = request.evidence();
        var snapshot = new Snapshot(new com.livingdocs.document.client.DocumentDraftSourceResolver.Scope(
                scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId()),
                DraftSourceTargetKind.TRACKED_BRANCH, source.targetRef(), source.headSha(), source.configRevision());
        Instant now = Instant.now();
        var draft = DocumentVersionEntity.controlledDraft(request.documentId(), Math.incrementExact(latest.getVersionNo()),
                base.getTemplateVersionId(), request.executionId(), snapshot, source.comparisonSha(), authority.checkedAt(), now);
        candidates.persistVersion(draft);
        var attribution = RevisionAttribution.automaticCandidate(request.executionId(), Map.of(
                "aiExecutionRef", request.executionId().toString(), "provider", evidence.provider(), "model", evidence.model(),
                "modelVersion", evidence.modelVersion(), "promptVersion", evidence.promptVersion(),
                "configVersion", source.configRevision(), "publishedBase", request.publishedVersionId().toString(),
                "publishedContentRevision", request.contentRevisionId().toString(), "schemaVersion", evidence.schemaVersion(),
                "indexVersion", evidence.indexVersion()));
        UUID contentId = UUID.randomUUID();
        var revision = DocumentContentRevisionEntity.attributed(contentId, scope.tenantId(), draft.getId(), 1,
                "urn:livingdocs:s04:content-revision:" + contentId, content, ContentFormat.MARKDOWN, now, null, attribution);
        String sourceRef = "urn:livingdocs:s04:repository-connection:" + scope.repositoryConnectionId()
                + ":commit:" + source.headSha();
        var evidenceRow = DocumentEvidenceEntity.forSource(scope.tenantId(), draft.getId(), "AI_CANDIDATE_SOURCE", sourceRef, now);
        var metadata = json.createObjectNode().put("correlationId", correlation).put("serviceActor", "workload:s03")
                .put("operationId", request.operationId().toString()).put("executionId", request.executionId().toString())
                .put("jobId", request.jobId().toString()).put("attemptId", request.attemptId())
                .put("candidateId", request.candidateId()).put("bindingId", request.bindingId().toString())
                .put("claimId", request.claimId()).put("contentRevisionId", contentId.toString())
                .put("baseContentHash", request.contentHash()).put("baseSectionHash", request.patch().baseSectionSha256())
                .put("baseChunkId", request.patch().chunkId().toString()).put("validationId", authority.validationId())
                .put("targetGeneration", source.targetGeneration()).put("policyRevision", source.policyRevision())
                .put("bindingRevision", source.bindingRevision()).put("band", evidence.band()).put("score", evidence.score())
                .put("needsAttention", "MEDIUM".equals(evidence.band())).put("confidencePolicy", evidence.confidencePolicyVersion());
        var ids = metadata.putArray("sourceEvidenceIds");
        request.patch().claims().forEach(claim -> ids.add(claim.evidenceId()));
        metadata.set("correctiveSectionPath", json.valueToTree(request.patch().sectionPath()));
        metadata.put("correctiveSectionHash", MarkdownCandidatePatch.uniqueSectionHash(content, request.patch().sectionPath()));
        var audit = DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(scope.tenantId())
                .workspaceId(scope.workspaceId()).repositoryConnectionId(scope.repositoryConnectionId())
                .documentId(request.documentId()).versionId(draft.getId()).actorRef(request.executionId().toString())
                .action("DOCUMENT_CANDIDATE_MATERIALIZED").newState(DocumentState.DRAFT)
                .sourceSha(source.headSha()).metadataJson(metadata.toString()).occurredAt(now).build();
        candidates.persistContent(revision, evidenceRow, audit);
        candidates.inheritMapping(scope, request.publishedVersionId(), draft.getId());
        candidates.save(scope, request, key, fingerprint, draft.getId());
        return response(new DocumentCandidateOperation(request.operationId(), draft.getId(),
                request.publishedVersionId(), key, fingerprint, evidence.band()));
    }

    private static void verifyPublished(DocumentContextRepository.Snapshot base, DocumentCandidateRequest request) {
        if (!"ACTIVE".equals(base.documentState()) || !"PUBLISHED".equals(base.versionState()) || !base.verified()
                || !request.publishedVersionId().equals(base.versionId()) || !request.contentRevisionId().equals(base.contentRevisionId())
                || !"MARKDOWN".equals(base.format()) || !ContentHash.ALGORITHM.equals(base.algorithm()) || base.content() == null
                || !request.contentHash().equals(base.hash())
                || !request.contentHash().equals(ContentHash.digest(ContentFormat.MARKDOWN, base.content()))
                || !request.source().publishedSourceSha().equals(base.sourceSha())
                || !"TRACKED_BRANCH".equals(base.targetKind()) || !request.source().targetRef().equals(base.targetRef())) {
            throw problem(ReviewErrorCode.CANDIDATE_BASE_CHANGED, "The exact Published base is no longer eligible.");
        }
    }

    private static void verifyEligibility(DocumentCandidateRequest request) {
        var evidence = request.evidence();
        BigDecimal calculated = evidence.groundingMatch().multiply(new BigDecimal("0.55"))
                .add(evidence.semanticSimilarity().multiply(new BigDecimal("0.30")))
                .add(evidence.modelSelfScore().multiply(new BigDecimal("0.15")));
        String band = evidence.score().compareTo(new BigDecimal("0.85")) >= 0 ? "HIGH" : "MEDIUM";
        if (!"BEHAVIOR_MISMATCH".equals(evidence.verdict())
                || !"ld-dec-020-v1".equals(evidence.confidencePolicyVersion())
                || !"OFFICIAL_PROCESSING".equals(request.source().processingMode())
                || !"TRACKED_BRANCH".equals(request.source().targetKind())
                || request.source().headSha().equals(request.source().comparisonSha())
                || evidence.groundingMatch().compareTo(BigDecimal.ONE) != 0
                || evidence.score().compareTo(new BigDecimal("0.60")) < 0 || !band.equals(evidence.band())
                || calculated.subtract(evidence.score()).abs().compareTo(new BigDecimal("0.000000001")) > 0
                || !("link:" + request.bindingId()).equals(request.claimId())) {
            throw problem(ReviewErrorCode.SOURCE_EVIDENCE_INSUFFICIENT, "Candidate evidence does not meet the Draft policy.");
        }
    }

    private static DocumentCandidateResponse replay(DocumentCandidateOperation receipt, UUID operation, String key,
                                                     String fingerprint) {
        if (!operation.equals(receipt.operationId()) || !key.equals(receipt.idempotencyKey())
                || !fingerprint.equals(receipt.fingerprint())) throw new ReviewIdempotencyConflictException();
        return response(receipt);
    }

    private static DocumentCandidateResponse response(DocumentCandidateOperation receipt) {
        return new DocumentCandidateResponse(receipt.operationId(), receipt.draftVersionId(), receipt.publishedVersionId(),
                receipt.confidenceBand(), "MEDIUM".equals(receipt.confidenceBand()));
    }

    private String fingerprint(DocumentCandidateRequest request) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(request)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private TransactionTemplate read() {
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read;
    }

    private S02SourceReviewValidator validator() {
        var validator = validators.getIfAvailable();
        if (validator == null) throw new SourceValidationUnavailableException();
        return validator;
    }
    private static DocumentDraftException missing() {
        return problem(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Candidate operation or document not found.");
    }
    private static DocumentDraftException problem(ReviewErrorCode code, String message) {
        return new DocumentDraftException(code, message);
    }
}
