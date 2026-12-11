package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.entity.ReviewHistoryEntry;
import com.livingdocs.document.model.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.mapstruct.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ReviewHistoryMapper {
    @Mapping(target = "versionId", source = "version.id")
    @Mapping(target = "documentId", source = "version.documentId")
    @Mapping(target = "state", source = "version.state")
    @Mapping(target = "reviewStage", source = "version.reviewStage")
    @Mapping(target = "revision", source = "version.revision")
    ReviewHistoryView toView(DocumentVersion version, List<ReviewHistoryItem> items, int page, int size, long totalElements);

    default ReviewHistoryItem toResponse(ReviewHistoryEntry row, JsonMapper json) {
        return toResponse(row, json, null);
    }

    default ReviewHistoryItem toResponse(ReviewHistoryEntry row, JsonMapper json, ContentProvenanceView provenance) {
        var metadata = json.readValue(row.getMetadataJson(), new TypeReference<Map<String, Object>>() {});
        return map(row, stage(metadata.get("previousReviewStage")),
                row.getResultingStage() != null ? row.getResultingStage() : stage(metadata.get("newReviewStage")),
                row.getExpectedRevision() != null ? row.getExpectedRevision() : revision(metadata.get("previousRevision")),
                row.getResultingRevision() != null ? row.getResultingRevision() : revision(metadata.get("newRevision")), provenance);
    }

    @Mapping(target = "previousReviewStage", source = "previousStage")
    @Mapping(target = "newReviewStage", source = "newStage")
    @Mapping(target = "previousRevision", source = "previousRevision")
    @Mapping(target = "newRevision", source = "newRevision")
    @Mapping(target = "contentProvenance", source = "provenance")
    @Mapping(target = "origin", source = "row.origin")
    @Mapping(target = "actorRef", source = "row.actorRef")
    ReviewHistoryItem map(ReviewHistoryEntry row, ReviewStage previousStage, ReviewStage newStage,
                          Long previousRevision, Long newRevision, ContentProvenanceView provenance);

    @Named("historyMetadataStage")
    default ReviewStage stage(Object value) {
        if (!(value instanceof String name)) return null;
        try { return ReviewStage.valueOf(name); } catch (IllegalArgumentException unknown) { return null; }
    }
    @Named("historyMetadataRevision")
    default Long revision(Object value) {
        if (!(value instanceof Number number)) return null;
        try { long n = new BigDecimal(number.toString()).longValueExact(); return n < 0 ? null : n; }
        catch (ArithmeticException | NumberFormatException unknown) { return null; }
    }
}
