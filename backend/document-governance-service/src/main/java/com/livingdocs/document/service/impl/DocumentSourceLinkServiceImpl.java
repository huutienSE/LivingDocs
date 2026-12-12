package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.client.DocumentSourcePathInspector;
import com.livingdocs.document.client.DocumentSourcePathInspector.InspectedPath;
import com.livingdocs.document.client.S01DocumentCreationAuthorizationClient;
import com.livingdocs.document.dto.request.DocumentSourceLinksRequest;
import com.livingdocs.document.dto.request.SourceLinkLookupRequest;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.entity.DocumentEvidenceEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.DocumentAuditJpaRepository;
import com.livingdocs.document.repository.DocumentSourceLinkRepository;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.DocumentContext;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.Link;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.VersionSource;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.DocumentSourceLinkService;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.HashMap;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service @RequiredArgsConstructor
public class DocumentSourceLinkServiceImpl implements DocumentSourceLinkService {
    private final DocumentSourceLinkRepository links;
    private final DocumentAuditJpaRepository audits;
    private final S01DocumentCreationAuthorizationClient authorizer;
    private final StaffReadAccessResolver reader;
    private final DocumentSourcePathInspector sourceInspector;
    private final EntityManager entities;
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;

    @Override
    public List<Link> replace(UUID documentId, DocumentSourceLinksRequest request, Jwt actor, String correlationId) {
        if (documentId == null || request == null || request.getDocumentVersionId() == null
                || request.getCompleteness() == null || request.getLinks() == null || actor == null) invalid();
        validateLinks(request.getLinks());
        if (request.getLinks().stream().anyMatch(link -> !request.getDocumentVersionId().equals(link.getDocumentVersionId()))
                || request.getCompleteness() == DocumentSourceLinksRequest.Completeness.UNMAPPED && !request.getLinks().isEmpty()
                || request.getCompleteness() == DocumentSourceLinksRequest.Completeness.COMPLETE && request.getLinks().isEmpty()) invalid();
        S01AccessContext context = authorizer.resolveAccessContext(actor, correlationId);
        UUID tenant = context.tenantId();
        DocumentContext initial = readDocument(tenant, documentId);
        if (initial == null || initial.repositoryConnectionId() == null || !"ACTIVE".equals(initial.status())) notFound();
        boolean grant = context.grants().stream().anyMatch(g -> g.workspaceId().equals(initial.workspaceId())
                && g.repositoryIds().contains(initial.repositoryConnectionId())
                && g.permissions().containsAll(Set.of("DOCUMENT_AUTHOR", "WORKSPACE_VIEW")));
        if (!grant) throw new InsufficientReviewScopeException();
        var decision = authorizer.requireDocumentAuthor(tenant, initial.workspaceId(),
                initial.repositoryConnectionId(), actor.getTokenValue(), correlationId);

        VersionSource preReadSource = null;
        Map<String, InspectedPath> verifiedPaths = Map.of();
        if (sourceInspector.isConfigured() && !request.getLinks().isEmpty()) {
            preReadSource = readVersionSource(tenant, documentId, request.getDocumentVersionId());
            if (preReadSource == null) notFound();
            if (!"DRAFT".equals(preReadSource.state())) throw new SourceMappingStateException();
            if (preReadSource.hasSourceBinding()) {
                verifiedPaths = DocumentSourcePathInspector.verifyPaths(
                        sourceInspector,
                        new Scope(tenant, initial.workspaceId(), initial.repositoryConnectionId()),
                        preReadSource.targetKind(),
                        preReadSource.targetRef(),
                        preReadSource.sourceSha(),
                        request.getLinks().stream().map(DocumentSourceLinksRequest.Link::getSourcePath).toList(),
                        correlationId);
            }
        }
        final VersionSource expectedSource = preReadSource;
        final Map<String, InspectedPath> verifiedByPath = verifiedPaths;

        return new TransactionTemplate(transactions).execute(tx -> {
            links.tenant(tenant);
            DocumentContext locked = links.document(tenant, documentId, true);
            if (!Objects.equals(initial, locked) || !"ACTIVE".equals(locked.status())) notFound();
            String versionState = links.lockVersion(tenant, documentId, request.getDocumentVersionId());
            if (versionState == null) notFound();
            if (!"DRAFT".equals(versionState)) throw new SourceMappingStateException();
            VersionSource lockedSource = links.versionSource(tenant, documentId, request.getDocumentVersionId());
            if (expectedSource != null && expectedSource.hasSourceBinding()
                    && (lockedSource == null || !Objects.equals(expectedSource.sourceSha(), lockedSource.sourceSha()))) {
                throw DocumentDraftException.staleSha();
            }
            List<Link> desired = new ArrayList<>();
            for (var link : request.getLinks()) {
                desired.add(new Link(UUID.randomUUID(), documentId, link.getDocumentVersionId(),
                        link.getSourcePath(), blankToNull(link.getSymbol()), null));
            }
            appendVerifiedEvidence(tenant, request.getDocumentVersionId(), locked.repositoryConnectionId(),
                    lockedSource, desired, verifiedByPath);
            List<Link> previous = links.byDocument(tenant, documentId).stream()
                    .filter(link -> request.getDocumentVersionId().equals(link.documentVersionId())).toList();
            String completeness = request.getCompleteness().name();
            if (same(previous, desired) && completeness.equals(links.assessment(tenant, request.getDocumentVersionId()))) return previous;
            links.replace(tenant, documentId, request.getDocumentVersionId(), locked.repositoryConnectionId(), desired);
            links.assess(tenant, documentId, request.getDocumentVersionId(), locked.repositoryConnectionId(), completeness,
                    context.identityId(), decision.decisionId());
            audits.saveAndFlush(DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(tenant)
                    .documentId(documentId).workspaceId(locked.workspaceId())
                    .repositoryConnectionId(locked.repositoryConnectionId())
                    .actorRef(context.identityId().toString()).action("SOURCE_LINKS_REPLACED")
                    .metadataJson(json.writeValueAsString(Map.of("count", desired.size(), "documentVersionId", request.getDocumentVersionId(),
                            "completeness", completeness,
                            "authzDecisionId", decision.decisionId().toString())))
                    .occurredAt(Instant.now()).build());
            return links.byDocument(tenant, documentId).stream()
                    .filter(link -> request.getDocumentVersionId().equals(link.documentVersionId())).toList();
        });
    }

    private void appendVerifiedEvidence(UUID tenantId, UUID versionId, UUID repositoryConnectionId,
                                        VersionSource lockedSource, List<Link> desired,
                                        Map<String, InspectedPath> verifiedByPath) {
        if (verifiedByPath.isEmpty() || lockedSource == null || !lockedSource.hasSourceBinding()) {
            return;
        }
        Set<String> existingRefs = links.evidenceSourceRefs(tenantId, versionId);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (Link link : desired) {
            InspectedPath inspected = verifiedByPath.get(link.sourcePath());
            if (inspected != null && inspected.blobSha() != null) {
                String fileRef = DocumentSourcePathInspector.fileEvidenceRef(
                        repositoryConnectionId, lockedSource.sourceSha(), link.sourcePath(),
                        inspected.blobSha(), link.symbol());
                if (existingRefs.add(fileRef)) {
                    entities.persist(DocumentEvidenceEntity.forSource(
                            tenantId, versionId, "MANUAL_DRAFT_SOURCE_FILE", fileRef, now));
                }
            }
        }
    }

    @Override
    public List<Link> list(UUID documentId, Jwt actor, String correlationId) {
        if (documentId == null || actor == null) invalid();
        S01AccessContext context = reader.resolve(actor, correlationId);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tx.execute(status -> {
            links.tenant(context.tenantId());
            DocumentContext document = links.document(context.tenantId(), documentId, false);
            if (document == null || document.repositoryConnectionId() == null) notFound();
            if (!DocumentReadPolicy.permits(DocumentReadPolicy.grants(context), document.workspaceId(),
                    document.repositoryConnectionId())) throw new InsufficientReviewScopeException();
            return links.byDocument(context.tenantId(), documentId);
        });
    }

    @Override
    public LookupResult lookup(SourceLinkLookupRequest request) {
        if (request == null || request.getTenantId() == null || request.getWorkspaceId() == null
                || request.getRepositoryConnectionId() == null || request.getChangedPaths() == null
                || request.getChangedPaths().size() > 100
                || request.getPage() < 0 || request.getSize() < 1 || request.getSize() > 100) invalid();
        request.getChangedPaths().forEach(DocumentSourceLinkServiceImpl::validatePath);
        int offset;
        try { offset = Math.multiplyExact(request.getPage(), request.getSize()); }
        catch (ArithmeticException error) { invalid(); return null; }
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx.execute(status -> {
            links.tenant(request.getTenantId());
            var facts = links.coverageFacts(request.getTenantId(), request.getWorkspaceId(), request.getRepositoryConnectionId());
            Map<UUID, Boolean> versions = new HashMap<>();
            for (Object fact : facts) {
                Object[] row = (Object[]) fact;
                boolean incomplete = "INCOMPLETE".equals(row[3]) || "COMPLETE".equals(row[3]) && row[4] == null
                        || "UNMAPPED".equals(row[3]) && row[4] != null;
                versions.merge((UUID) row[0], incomplete, (left, right) -> left || right);
            }
            long incompleteCount = versions.values().stream().filter(Boolean::booleanValue).count();
            var found = request.getChangedPaths().isEmpty() ? List.<com.livingdocs.document.repository.DocumentSourceLinkRepository.MatchedLink>of()
                    : links.lookup(request.getTenantId(), request.getWorkspaceId(),
                    request.getRepositoryConnectionId(), request.getChangedPaths(),
                    blankToNull(request.getSymbol()), request.getSize() + 1, offset);
            boolean more = found.size() > request.getSize();
            var page = found.subList(0, Math.min(request.getSize(), found.size()));
            String completeness = incompleteCount == 0 ? "COMPLETE" : "PARTIAL";
            return new LookupResult(completeness, request.getRepositoryConnectionId(),
                    request.getPage(), request.getSize(), more, versions.size(), incompleteCount,
                    fingerprint(request, facts), List.copyOf(page));
        });
    }

    private DocumentContext readDocument(UUID tenant, UUID documentId) {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tx.execute(status -> {
            links.tenant(tenant);
            return links.document(tenant, documentId, false);
        });
    }

    private VersionSource readVersionSource(UUID tenant, UUID documentId, UUID versionId) {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tx.execute(status -> {
            links.tenant(tenant);
            return links.versionSource(tenant, documentId, versionId);
        });
    }

    private static boolean same(List<Link> left, List<Link> right) {
        return left.size() == right.size() && new HashSet<>(left.stream().map(DocumentSourceLinkServiceImpl::key).toList())
                .equals(new HashSet<>(right.stream().map(DocumentSourceLinkServiceImpl::key).toList()));
    }

    private static String key(Link link) {
        return link.documentVersionId() + "\u0000" + link.sourcePath() + "\u0000"
                + link.symbol() + "\u0000" + link.sectionRef();
    }

    private static void validateLinks(List<DocumentSourceLinksRequest.Link> items) {
        Set<String> unique = new HashSet<>();
        for (var link : items) {
            if (link == null || link.getDocumentVersionId() == null) invalid();
            validatePath(link.getSourcePath());
            String key = link.getSourcePath() + "\u0000" + blankToNull(link.getSymbol());
            if (!unique.add(key)) invalid();
        }
    }

    private static void validatePath(String path) {
        if (path == null || path.isBlank() || path.length() > 1024 || path.startsWith("/")
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) invalid();
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) invalid();
        }
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value; }
    private String fingerprint(SourceLinkLookupRequest request, List<?> facts) {
        try {
            byte[] snapshot = json.writeValueAsString(List.of(request.getTenantId(), request.getWorkspaceId(),
                    request.getRepositoryConnectionId(), facts)).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(snapshot));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required", unavailable);
        }
    }
    private static void invalid() { throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid source mapping."); }
    private static void notFound() { throw new DocumentReadException(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Document or version not found."); }
}
