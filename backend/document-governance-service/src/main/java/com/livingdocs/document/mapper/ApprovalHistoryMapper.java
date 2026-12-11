package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.ApprovalHistoryItemView;
import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.entity.ApprovalDecisionEntity;
import com.livingdocs.document.model.DocumentVersion;
import java.util.List;
import java.util.UUID;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ApprovalHistoryMapper {
    @Mapping(target = "documentId", source = "version.documentId")
    @Mapping(target = "versionId", source = "version.id")
    @Mapping(target = "currentState", source = "version.state")
    @Mapping(target = "currentReviewStage", source = "version.reviewStage")
    @Mapping(target = "currentRevision", source = "version.revision")
    ApprovalHistoryView toView(DocumentVersion version, List<ApprovalHistoryItemView> items,
                               int page, int size, long totalElements, int totalPages);

    default ApprovalHistoryItemView toItem(ApprovalDecisionEntity entity, JsonMapper json) {
        String rawRefs = entity.getEvidenceRefsJson();
        List<UUID> refs = (rawRefs == null || rawRefs.isBlank())
                ? List.of()
                : List.copyOf(json.readValue(rawRefs, new TypeReference<List<UUID>>() {}));
        return mapItem(entity, refs);
    }

    @Mapping(target = "approvalDecisionId", source = "entity.id")
    @Mapping(target = "approverIdentityId", source = "entity.approverId")
    @Mapping(target = "evidenceRefs", source = "evidenceRefs")
    ApprovalHistoryItemView mapItem(ApprovalDecisionEntity entity, List<UUID> evidenceRefs);
}
