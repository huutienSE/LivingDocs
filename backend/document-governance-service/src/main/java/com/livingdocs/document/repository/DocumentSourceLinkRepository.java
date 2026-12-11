package com.livingdocs.document.repository;

import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository @RequiredArgsConstructor
public class DocumentSourceLinkRepository {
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

    public boolean ownsVersion(UUID tenantId, UUID documentId, UUID versionId) {
        return !entityManager.createNativeQuery("""
                select 1 from document.document_versions
                where tenant_id=:tenant and document_id=:document and document_version_id=:version
                """).setParameter("tenant", tenantId).setParameter("document", documentId)
                .setParameter("version", versionId).getResultList().isEmpty();
    }

    public List<Link> byDocument(UUID tenantId, UUID documentId) {
        List<?> rows = entityManager.createNativeQuery("""
                select source_link_id, document_version_id, source_path, symbol, section_ref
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

    public void replace(UUID tenantId, UUID documentId, UUID repositoryConnectionId, List<Link> links) {
        entityManager.createNativeQuery("delete from document.source_links where tenant_id=:tenant and document_id=:document")
                .setParameter("tenant", tenantId).setParameter("document", documentId).executeUpdate();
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

    public List<MatchedLink> lookup(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId,
                                    List<String> paths, String symbol, int limit, int offset) {
        List<?> rows = entityManager.createNativeQuery("""
                select l.source_link_id, l.document_id, l.document_version_id, l.source_path,
                       l.symbol, l.section_ref, v.source_sha, v.state, d.status
                from document.source_links l join document.documents d
                    on d.tenant_id=l.tenant_id and d.document_id=l.document_id
                join document.document_collections c
                    on c.tenant_id=d.tenant_id and c.collection_id=d.collection_id
                join document.document_versions v
                    on v.tenant_id=l.tenant_id and v.document_version_id=l.document_version_id
                where l.tenant_id=:tenant and c.workspace_id=:workspace
                  and l.repository_connection_id=:repository and d.repository_connection_id=:repository
                  and l.source_path in (:paths)
                  and (:allSymbols = true or l.symbol = :symbol or l.symbol is null)
                order by l.source_path, l.source_link_id
                limit :limit offset :offset
                """).setParameter("tenant", tenantId).setParameter("workspace", workspaceId)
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

    public record DocumentContext(UUID repositoryConnectionId, UUID workspaceId, String status) {}
    public record Link(UUID id, UUID documentId, UUID documentVersionId, String sourcePath,
                       String symbol, String sectionRef) {}
    public record MatchedLink(UUID sourceLinkId, UUID documentId, UUID documentVersionId, String sourcePath,
                              String symbol, String sectionRef, String sourceSha, String versionState,
                              String documentStatus) {}
}
