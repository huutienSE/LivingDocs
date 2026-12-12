package com.livingdocs.document.entity;

import com.livingdocs.document.model.ContentFormat;
import com.livingdocs.document.model.*;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import org.hibernate.annotations.Immutable;

@Entity @Table(schema = "document", name = "content_revisions") @Immutable
@Getter @Builder @NoArgsConstructor(access = AccessLevel.PROTECTED) @AllArgsConstructor(access = AccessLevel.PRIVATE)
public class DocumentContentRevisionEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Transient @Builder.Default private boolean newEntity = true;
    @Override public boolean isNew() { return newEntity; }
    @PostLoad @PostPersist private void markStored() { newEntity = false; }
    @Id @Column(name = "content_revision_id") private UUID id;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "document_version_id", nullable = false) private UUID versionId;
    @Column(name = "revision_no", nullable = false) private int revisionNo;
    @Column(name = "content_ref", nullable = false, columnDefinition = "text") private String contentRef;
    @Column(name = "content_text", columnDefinition = "text") private String content;
    @Enumerated(EnumType.STRING) @Column(name = "content_format", length = 16) private ContentFormat contentFormat;
    @Column(name = "editor_identity_id") private UUID editorIdentityId;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
    @Enumerated(EnumType.STRING) @Column(name = "origin", nullable = false, length = 32)
    @Builder.Default private ContentOrigin origin = ContentOrigin.UNVERIFIED;
    @Enumerated(EnumType.STRING) @Column(name = "actor_kind", nullable = false, length = 32)
    @Builder.Default private ContentActorKind actorKind = ContentActorKind.UNVERIFIED;
    @Column(name = "actor_ref", columnDefinition = "text") private String actorRef;
    @Column(name = "initiated_by_identity_id") private UUID initiatedByIdentityId;
    @Column(name = "predecessor_id") private UUID predecessorId;
    @Column(name = "hash_algorithm", length = 40) private String hashAlgorithm;
    @Column(name = "content_hash", length = 64) private String contentHash;
    @Column(name = "provenance_verified", nullable = false) private boolean provenanceVerified;
    @Column(name = "identity_verified", nullable = false) private boolean identityVerified;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name = "human_contributors", nullable = false, columnDefinition = "jsonb")
    @Builder.Default private List<UUID> humanContributors = List.of();
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(name = "provenance_evidence", nullable = false, columnDefinition = "jsonb")
    @Builder.Default private Map<String, String> provenanceEvidence = Map.of();

    public static DocumentContentRevisionEntity attributed(UUID id, UUID tenantId, UUID versionId, int revisionNo,
            String contentRef, String content, ContentFormat format, Instant at, UUID predecessorId,
            RevisionAttribution attribution) {
        attribution.validate();
        return builder().id(id).tenantId(tenantId).versionId(versionId).revisionNo(revisionNo).contentRef(contentRef)
                .content(content).contentFormat(format).createdAt(at).predecessorId(predecessorId)
                .editorIdentityId(attribution.getOrigin() == ContentOrigin.HUMAN_AUTHORED ? UUID.fromString(attribution.getActorRef()) : null)
                .origin(attribution.getOrigin()).actorKind(attribution.getActorKind()).actorRef(attribution.getActorRef())
                .initiatedByIdentityId(attribution.getInitiatedByIdentityId()).humanContributors(List.copyOf(attribution.getHumanContributors()))
                .provenanceEvidence(Map.copyOf(attribution.getEvidence())).identityVerified(attribution.isIdentityVerified())
                .provenanceVerified(true).hashAlgorithm(ContentHash.ALGORITHM).contentHash(ContentHash.digest(format, content)).build();
    }
}
