package com.livingdocs.document.dto.response;

import com.livingdocs.document.entity.ApprovalAssignmentEntity;
import java.time.Instant;
import java.util.UUID;

public record ApprovalAssignmentView(
        UUID assignmentId,
        UUID documentVersionId,
        UUID assigneeIdentityId,
        UUID assignedByIdentityId,
        String status,
        Instant createdAt) {

    public static ApprovalAssignmentView from(ApprovalAssignmentEntity entity) {
        return new ApprovalAssignmentView(entity.getId(), entity.getDocumentVersionId(),
                entity.getAssigneeIdentityId(), entity.getAssignedByIdentityId(), entity.getStatus(),
                entity.getCreatedAt());
    }
}
