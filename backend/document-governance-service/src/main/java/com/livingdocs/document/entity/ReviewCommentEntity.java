package com.livingdocs.document.entity;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.*;
import org.hibernate.annotations.Immutable;
/** Canonical immutable feedback. A section reference is historical and is never remapped by GET. */
@Entity @Table(name="review_comments", schema="document") @Immutable
@Getter @Builder @NoArgsConstructor(access=AccessLevel.PROTECTED) @AllArgsConstructor(access=AccessLevel.PRIVATE)
public class ReviewCommentEntity implements org.springframework.data.domain.Persistable<UUID> {
    @Transient @Builder.Default private boolean newEntity = true;
    @Override public boolean isNew() { return newEntity; }
    @PostLoad @PostPersist private void markStored() { newEntity = false; }
    @Id @Column(name="review_comment_id") private UUID id;
    @Column(name="tenant_id", nullable=false) private UUID tenantId;
    @Column(name="document_version_id", nullable=false) private UUID versionId;
    @Column(name="actor_identity_id", nullable=false) private UUID actorIdentityId;
    @Column(name="section_ref", length=255) private String sectionRef;
    @Column(nullable=false, columnDefinition="text") private String message;
    @Column(name="created_at", nullable=false) private Instant createdAt;
}
