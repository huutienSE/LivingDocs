package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01DocumentCreationAuthorizationClient;
import com.livingdocs.document.dto.request.DocumentSourceLinksRequest;
import com.livingdocs.document.dto.request.SourceLinkLookupRequest;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.DocumentAuditJpaRepository;
import com.livingdocs.document.repository.DocumentSourceLinkRepository;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.DocumentContext;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.Link;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.DocumentSourceLinkService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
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
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;

    @Override
    public List<Link> replace(UUID documentId, DocumentSourceLinksRequest request, Jwt actor, String correlationId) {
        if (documentId == null || request == null || request.getLinks() == null || actor == null) invalid();
        validateLinks(request.getLinks());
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
        return new TransactionTemplate(transactions).execute(tx -> {
            links.tenant(tenant);
            DocumentContext locked = links.document(tenant, documentId, true);
            if (!Objects.equals(initial, locked) || !"ACTIVE".equals(locked.status())) notFound();
            List<Link> desired = new ArrayList<>();
            for (var link : request.getLinks()) {
                if (!links.ownsVersion(tenant, documentId, link.getDocumentVersionId())) notFound();
                desired.add(new Link(UUID.randomUUID(), documentId, link.getDocumentVersionId(),
                        link.getSourcePath(), blankToNull(link.getSymbol()), blankToNull(link.getSectionRef())));
            }
            List<Link> previous = links.byDocument(tenant, documentId);
            if (same(previous, desired)) return previous;
            links.replace(tenant, documentId, locked.repositoryConnectionId(), desired);
            audits.saveAndFlush(DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(tenant)
                    .documentId(documentId).workspaceId(locked.workspaceId())
                    .repositoryConnectionId(locked.repositoryConnectionId())
                    .actorRef(context.identityId().toString()).action("SOURCE_LINKS_REPLACED")
                    .metadataJson(json.writeValueAsString(Map.of("count", desired.size(),
                            "authzDecisionId", decision.decisionId().toString())))
                    .occurredAt(Instant.now()).build());
            return links.byDocument(tenant, documentId);
        });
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
                || request.getChangedPaths().isEmpty() || request.getChangedPaths().size() > 100
                || request.getPage() < 0 || request.getSize() < 1 || request.getSize() > 100) invalid();
        request.getChangedPaths().forEach(DocumentSourceLinkServiceImpl::validatePath);
        int offset;
        try { offset = Math.multiplyExact(request.getPage(), request.getSize()); }
        catch (ArithmeticException error) { invalid(); return null; }
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tx.execute(status -> {
            links.tenant(request.getTenantId());
            var found = links.lookup(request.getTenantId(), request.getWorkspaceId(),
                    request.getRepositoryConnectionId(), request.getChangedPaths(),
                    blankToNull(request.getSymbol()), request.getSize() + 1, offset);
            boolean more = found.size() > request.getSize();
            var page = found.subList(0, Math.min(request.getSize(), found.size()));
            boolean incomplete = page.stream().anyMatch(link -> !"ACTIVE".equals(link.documentStatus())
                    || link.sourceSha() == null);
            String completeness = more || incomplete ? "PARTIAL" : page.isEmpty() && request.getPage() == 0
                    ? "COMPLETE_EMPTY" : "COMPLETE_MATCHES";
            return new LookupResult(completeness, request.getRepositoryConnectionId(),
                    request.getPage(), request.getSize(), page.stream()
                            .filter(link -> "ACTIVE".equals(link.documentStatus())).toList());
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
            String key = link.getSourcePath() + "\u0000" + blankToNull(link.getSymbol())
                    + "\u0000" + blankToNull(link.getSectionRef());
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
    private static void invalid() { throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid source mapping."); }
    private static void notFound() { throw new DocumentReadException(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Document or version not found."); }
}
