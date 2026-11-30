package com.livingdocs.document.mapper;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.entity.ReviewCommentEntity;
import com.livingdocs.document.model.DocumentVersion;
import java.util.List;
import org.mapstruct.*;
@Mapper(componentModel="spring", unmappedTargetPolicy=ReportingPolicy.ERROR)
public interface ReviewCommentsMapper {
    ReviewCommentView toResponse(ReviewCommentEntity row);
    @Mapping(target="versionId", source="version.id")
    ReviewCommentList toList(DocumentVersion version, List<ReviewCommentView> items, int page, int size, long totalElements);
}
