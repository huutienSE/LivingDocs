package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** Append-only evidence for a document version. */
@Entity
@Table(name = "document_evidence_refs", schema = "document")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentEvidenceEntity {
    @Id
    @Column(name = "document_evidence_id", updatable = false)
    private UUID id;
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;
    @Column(name = "document_version_id", nullable = false, updatable = false)
    private UUID versionId;
    @Column(name = "evidence_type", nullable = false, length = 64, updatable = false)
    private String kind;
    @Column(name = "attached_at", nullable = false, updatable = false)
    private Instant attachedAt;
    @Column(name = "source_ref", columnDefinition = "text", updatable = false)
    private String sourceRef;
    @Column(name = "artifact_ref", columnDefinition = "text", updatable = false)
    private String artifactRef;

    public static DocumentEvidenceEntity forSource(UUID tenantId, UUID versionId, String kind,
            String sourceRef, Instant attachedAt) {
        var evidence = new DocumentEvidenceEntity();
        evidence.id = UUID.randomUUID();
        evidence.tenantId = tenantId;
        evidence.versionId = versionId;
        evidence.kind = kind;
        evidence.sourceRef = sourceRef;
        evidence.attachedAt = attachedAt;
        return evidence;
    }
}
