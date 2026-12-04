package com.livingdocs.document.mapper;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.entity.ReviewCommentEntity;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.dto.request.ReviewCommentCreate;
import com.livingdocs.document.model.DocumentVersion;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import org.mapstruct.*;
@Mapper(componentModel="spring", unmappedTargetPolicy=ReportingPolicy.ERROR)
public interface ReviewCommentsMapper {
    ReviewCommentView toResponse(ReviewCommentEntity row);
    @Mapping(target="newEntity", ignore=true)
    ReviewCommentEntity toEntity(ReviewCommentCreate request, UUID id, UUID tenantId, UUID versionId,
                                UUID actorIdentityId, Instant createdAt);
    default DocumentAuditEntity toAudit(DocumentVersion version, ReviewCommentEntity comment, String metadataJson) {
        return DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(version.tenantId())
                .documentId(version.documentId()).versionId(version.id()).workspaceId(version.workspaceId())
                .repositoryConnectionId(version.repositoryConnectionId()).actorRef(comment.getActorIdentityId().toString())
                .action("REVIEW_COMMENT_CREATED").previousState(version.state()).newState(version.state())
                .sourceSha(version.sourceSha()).metadataJson(metadataJson).occurredAt(comment.getCreatedAt()).build();
    }
    @Mapping(target="versionId", source="version.id")
    ReviewCommentList toList(DocumentVersion version, List<ReviewCommentView> items, int page, int size, long totalElements);
}
