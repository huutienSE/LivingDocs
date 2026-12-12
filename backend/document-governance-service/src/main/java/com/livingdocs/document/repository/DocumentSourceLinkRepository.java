package com.livingdocs.document.repository;

import com.livingdocs.document.exception.SourceEvidenceInsufficientException;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.DraftSourceTargetKind;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository @RequiredArgsConstructor
public class DocumentSourceLinkRepository {
    // The latest published version uses the same version ordering as the Published context API.
    private static final String MAPPING_VERSION_SCOPE = """
            and (v.state in ('DRAFT','IN_REVIEW','APPROVED','NEEDS_REVALIDATION')
                 or (v.state='PUBLISHED' and not exists (
                     select 1 from document.document_versions newer
                     where newer.tenant_id=v.tenant_id and newer.document_id=v.document_id
                       and newer.version_no>v.version_no
                       and (newer.published_at is not null or newer.state='PUBLISHED')
                 )))
            """;

    private final EntityManager entityManager;

    public void tenant(UUID tenantId) {
        entityManager.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                .setParameter("tenant", tenantId.toString()).getSingleResult();
    }

    public DocumentContext document(UUID tenantId, UUID documentId, boolean lock) {
        String sql = """
                select d.repository_connection_id, c.workspace_id, d.status
                from document.documents d join document.document_collections c
                    on c.tenant_id=d.tenant_id and c.collection_id=d.collection_id
                where d.tenant_id=:tenant and d.document_id=:document
                """ + (lock ? " for update of d" : "");
        List<?> rows = entityManager.createNativeQuery(sql).setParameter("tenant", tenantId)
                .setParameter("document", documentId).getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        return new DocumentContext((UUID) row[0], (UUID) row[1], (String) row[2]);
    }

    public String lockVersion(UUID tenantId, UUID documentId, UUID versionId) {
        List<?> rows = entityManager.createNativeQuery("""
                select state from document.document_versions
                where tenant_id=:tenant and document_id=:document and document_version_id=:version
                for update
                """).setParameter("tenant", tenantId).setParameter("document", documentId)
                .setParameter("version", versionId).getResultList();
        return rows.isEmpty() ? null : (String) rows.getFirst();
    }

    public record VersionLink(UUID sourceLinkId, String sourcePath, String symbol, String sectionRef) {}

    public List<VersionLink> byVersion(DocumentVersion version) {
        List<?> rows = entityManager.createNativeQuery("""
                SELECT source_link_id, source_path, symbol, section_ref, repository_connection_id
                FROM document.source_links
                WHERE tenant_id=:tenant AND document_id=:document AND document_version_id=:version
                ORDER BY source_link_id
                """).setParameter("tenant", version.tenantId()).setParameter("document", version.documentId())
                .setParameter("version", version.id()).getResultList();
        var links = new ArrayList<VersionLink>();
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            if (!version.repositoryConnectionId().equals(row[4]) || ((String) row[1]).isBlank()
                    || (row[2] != null && ((String) row[2]).isBlank())
                    || (row[3] != null && ((String) row[3]).isBlank())) {
                throw new SourceEvidenceInsufficientException();
            }
            links.add(new VersionLink((UUID) row[0], (String) row[1], (String) row[2], (String) row[3]));
        }
        return links;
    }

    public VersionSource versionSource(UUID tenantId, UUID documentId, UUID versionId) {
        List<?> rows = entityManager.createNativeQuery("""
                select state, source_target_kind, source_target_ref, source_sha
                from document.document_versions
                where tenant_id=:tenant and document_id=:document and document_version_id=:version
                """).setParameter("tenant", tenantId).setParameter("document", documentId)
                .setParameter("version", versionId).getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        String state = (String) row[0];
        String kindRaw = (String) row[1];
        DraftSourceTargetKind kind = null;
        if (kindRaw != null) {
            try { kind = DraftSourceTargetKind.valueOf(kindRaw); } catch (IllegalArgumentException ignored) {}
        }
        return new VersionSource(state, kind, (String) row[2], (String) row[3]);
    }

    public Set<String> evidenceSourceRefs(UUID tenantId, UUID versionId) {
        List<?> rows = entityManager.createNativeQuery("""
                select source_ref from document.document_evidence_refs
                where tenant_id=:tenant and document_version_id=:version and source_ref is not null
                """).setParameter("tenant", tenantId).setParameter("version", versionId).getResultList();
        Set<String> refs = new HashSet<>();
        for (Object item : rows) {
            if (item instanceof String s) refs.add(s);
        }
        return refs;
    }

    public List<Link> byDocument(UUID tenantId, UUID documentId) {
        List<?> rows = entityManager.createNativeQuery("""
                select source_link_id, document_version_id, source_path, symbol, null::text
                from document.source_links where tenant_id=:tenant and document_id=:document
                order by source_path, symbol nulls first, section_ref nulls first
                """).setParameter("tenant", tenantId).setParameter("document", documentId).getResultList();
        List<Link> links = new ArrayList<>();
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            links.add(new Link((UUID) row[0], documentId, (UUID) row[1], (String) row[2],
                    (String) row[3], (String) row[4]));
        }
        return links;
    }

    public void replace(UUID tenantId, UUID documentId, UUID versionId, UUID repositoryConnectionId, List<Link> links) {
        entityManager.createNativeQuery("delete from document.source_links where tenant_id=:tenant and document_id=:document and document_version_id=:version")
                .setParameter("tenant", tenantId).setParameter("document", documentId).setParameter("version", versionId).executeUpdate();
        for (Link link : links) {
            entityManager.createNativeQuery("""
                    insert into document.source_links
                        (source_link_id,tenant_id,document_id,document_version_id,repository_connection_id,
                         source_path,symbol,section_ref)
                    values (:id,:tenant,:document,:version,:repository,:path,:symbol,:section)
                    """).setParameter("id", link.id()).setParameter("tenant", tenantId)
                    .setParameter("document", documentId).setParameter("version", link.documentVersionId())
                    .setParameter("repository", repositoryConnectionId).setParameter("path", link.sourcePath())
                    .setParameter("symbol", link.symbol()).setParameter("section", link.sectionRef())
                    .executeUpdate();
        }
    }

    public String assessment(UUID tenantId, UUID versionId) {
        List<?> rows = entityManager.createNativeQuery("select completeness from document.source_mapping_assessments where tenant_id=:tenant and document_version_id=:version")
                .setParameter("tenant", tenantId).setParameter("version", versionId).getResultList();
        return rows.isEmpty() ? null : (String) rows.getFirst();
    }

    public void assess(UUID tenantId, UUID documentId, UUID versionId, UUID repositoryId, String completeness,
                       UUID actorId, UUID decisionId) {
        entityManager.createNativeQuery("""
                insert into document.source_mapping_assessments
                    (tenant_id,document_id,document_version_id,repository_connection_id,completeness,
                     assessed_by_identity_id,authorization_decision_id)
                values (:tenant,:document,:version,:repository,:completeness,:actor,:decision)
                on conflict (tenant_id,document_version_id) do update
                set completeness=excluded.completeness, assessed_by_identity_id=excluded.assessed_by_identity_id,
                    authorization_decision_id=excluded.authorization_decision_id, assessed_at=statement_timestamp()
                """).setParameter("tenant", tenantId).setParameter("document", documentId).setParameter("version", versionId)
                .setParameter("repository", repositoryId).setParameter("completeness", completeness)
                .setParameter("actor", actorId).setParameter("decision", decisionId).executeUpdate();
    }

    /** Enumerate all relevant versions and links, including versions with no assessment or no matching path. */
    public List<?> coverageFacts(UUID tenantId, UUID workspaceId, UUID repositoryId) {
        return entityManager.createNativeQuery("""
                select v.document_version_id, v.state, v.revision, coalesce(a.completeness,'INCOMPLETE'),
                       l.source_link_id, l.source_path, l.symbol, l.section_ref
                from document.document_versions v join document.documents d
                  on d.tenant_id=v.tenant_id and d.document_id=v.document_id
                join document.document_collections c on c.tenant_id=d.tenant_id and c.collection_id=d.collection_id
                left join document.source_mapping_assessments a on a.tenant_id=v.tenant_id
                  and a.document_version_id=v.document_version_id and a.repository_connection_id=d.repository_connection_id
                left join document.source_links l on l.tenant_id=v.tenant_id and l.document_version_id=v.document_version_id
                  and l.repository_connection_id=d.repository_connection_id
                where v.tenant_id=:tenant and c.workspace_id=:workspace and d.repository_connection_id=:repository
                  and d.status='ACTIVE'
                %s
                order by v.document_version_id,l.source_link_id
                """.formatted(MAPPING_VERSION_SCOPE)).setParameter("tenant", tenantId).setParameter("workspace", workspaceId)
                .setParameter("repository", repositoryId).getResultList();
    }

    public List<MatchedLink> lookup(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId,
                                    List<String> paths, String symbol, int limit, int offset) {
        List<?> rows = entityManager.createNativeQuery("""
                select l.source_link_id, l.document_id, l.document_version_id, l.source_path,
                       l.symbol, null::text, v.source_sha, v.state, d.status
                from document.source_links l join document.documents d
                    on d.tenant_id=l.tenant_id and d.document_id=l.document_id
                join document.document_collections c
                    on c.tenant_id=d.tenant_id and c.collection_id=d.collection_id
                join document.document_versions v
                    on v.tenant_id=l.tenant_id and v.document_version_id=l.document_version_id
                where l.tenant_id=:tenant and c.workspace_id=:workspace
                  and l.repository_connection_id=:repository and d.repository_connection_id=:repository
                  and d.status='ACTIVE'
                %s
                  and l.source_path in (:paths)
                  and (:allSymbols = true or l.symbol = :symbol or l.symbol is null)
                order by l.source_path, l.source_link_id
                limit :limit offset :offset
                """.formatted(MAPPING_VERSION_SCOPE)).setParameter("tenant", tenantId).setParameter("workspace", workspaceId)
                .setParameter("repository", repositoryConnectionId).setParameter("paths", paths)
                .setParameter("allSymbols", symbol == null).setParameter("symbol", symbol)
                .setParameter("limit", limit).setParameter("offset", offset).getResultList();
        List<MatchedLink> links = new ArrayList<>();
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            links.add(new MatchedLink((UUID) row[0], (UUID) row[1], (UUID) row[2], (String) row[3],
                    (String) row[4], (String) row[5], (String) row[6], (String) row[7], (String) row[8]));
        }
        return links;
    }

    public record VersionSource(String state, DraftSourceTargetKind targetKind, String targetRef, String sourceSha) {
        public boolean hasSourceBinding() {
            return targetKind != null && targetRef != null && !targetRef.isBlank()
                    && sourceSha != null && !sourceSha.isBlank();
        }
    }
    public record DocumentContext(UUID repositoryConnectionId, UUID workspaceId, String status) {}
    public record Link(UUID id, UUID documentId, UUID documentVersionId, String sourcePath,
                       String symbol, String sectionRef) {}
    public record MatchedLink(UUID sourceLinkId, UUID documentId, UUID documentVersionId, String sourcePath,
                              String symbol, String sectionRef, String sourceSha, String versionState,
                              String documentStatus) {}
}
