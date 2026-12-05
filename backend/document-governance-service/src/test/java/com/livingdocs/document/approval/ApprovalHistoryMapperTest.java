package com.livingdocs.document.approval;

import com.livingdocs.document.entity.ApprovalDecisionEntity;
import com.livingdocs.document.mapper.ApprovalHistoryMapper;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ReviewStage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class ApprovalHistoryMapperTest {
    private final ApprovalHistoryMapper mapper = Mappers.getMapper(ApprovalHistoryMapper.class);
    private final JsonMapper json = new JsonMapper();

    @Test
    void mapsV10EntityAndLegacyPreV10EntityAndVersionHeader() {
        UUID tenantId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID decisionId = UUID.randomUUID();
        UUID approverId = UUID.randomUUID();
        UUID evidence1 = UUID.randomUUID();
        UUID evidence2 = UUID.randomUUID();
        Instant decidedAt = Instant.parse("2026-12-04T10:15:30Z");

        var v10Entity = ApprovalDecisionEntity.builder()
                .id(decisionId)
                .tenantId(tenantId)
                .versionId(versionId)
                .approverId(approverId)
                .decision(ManagerDecisionAction.RETURN_TO_STAFF)
                .reason("Missing evidence detail")
                .roundNo(2)
                .idempotencyKey("k-1")
                .expectedRevision(4L)
                .resultingRevision(5L)
                .resultingState(DocumentState.IN_REVIEW)
                .resultingStage(ReviewStage.STAFF_REVIEW)
                .evidenceRefsJson("[\"" + evidence1 + "\",\"" + evidence2 + "\"]")
                .decidedAt(decidedAt)
                .build();

        var item = mapper.toItem(v10Entity, json);
        assertThat(item.getApprovalDecisionId()).isEqualTo(decisionId);
        assertThat(item.getRoundNo()).isEqualTo(2);
        assertThat(item.getApproverIdentityId()).isEqualTo(approverId);
        assertThat(item.getDecision()).isEqualTo(ManagerDecisionAction.RETURN_TO_STAFF);
        assertThat(item.getReason()).isEqualTo("Missing evidence detail");
        assertThat(item.getDecidedAt()).isEqualTo(decidedAt);
        assertThat(item.getResultingState()).isEqualTo(DocumentState.IN_REVIEW);
        assertThat(item.getResultingStage()).isEqualTo(ReviewStage.STAFF_REVIEW);
        assertThat(item.getResultingRevision()).isEqualTo(5L);
        assertThat(item.getEvidenceRefs()).containsExactly(evidence1, evidence2);

        var legacyEntity = ApprovalDecisionEntity.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .versionId(versionId)
                .approverId(approverId)
                .decision(ManagerDecisionAction.FINAL_APPROVE)
                .reason(null)
                .roundNo(1)
                .evidenceRefsJson("[]")
                .decidedAt(decidedAt)
                .build();

        var legacyItem = mapper.toItem(legacyEntity, json);
        assertThat(legacyItem.getResultingState()).isNull();
        assertThat(legacyItem.getResultingStage()).isNull();
        assertThat(legacyItem.getResultingRevision()).isNull();
        assertThat(legacyItem.getEvidenceRefs()).isEmpty();

        var version = new DocumentVersion(versionId, tenantId, documentId, UUID.randomUUID(),
                UUID.randomUUID(), "a".repeat(40), DocumentState.APPROVED, null, 6L);
        var view = mapper.toView(version, List.of(legacyItem, item), 0, 20, 2L, 1);
        assertThat(view.getDocumentId()).isEqualTo(documentId);
        assertThat(view.getVersionId()).isEqualTo(versionId);
        assertThat(view.getCurrentState()).isEqualTo(DocumentState.APPROVED);
        assertThat(view.getCurrentReviewStage()).isNull();
        assertThat(view.getCurrentRevision()).isEqualTo(6L);
        assertThat(view.getItems()).hasSize(2);
        assertThat(view.getPage()).isZero();
        assertThat(view.getSize()).isEqualTo(20);
        assertThat(view.getTotalElements()).isEqualTo(2L);
        assertThat(view.getTotalPages()).isEqualTo(1);
    }
}
