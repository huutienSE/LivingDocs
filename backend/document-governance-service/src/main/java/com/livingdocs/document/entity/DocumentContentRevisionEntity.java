package com.livingdocs.document.entity;

import com.livingdocs.document.model.ContentFormat;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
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
    @Column(name = "editor_identity_id", nullable = false) private UUID editorIdentityId;
    @Column(name = "created_at", nullable = false) private Instant createdAt;
}
