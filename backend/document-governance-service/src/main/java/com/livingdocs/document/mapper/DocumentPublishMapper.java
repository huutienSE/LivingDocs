package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.PublishedDocumentVersionView;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.model.DocumentVersion;
import java.time.Instant;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface DocumentPublishMapper {
    @Mapping(target = "versionId", source = "version.id")
    @Mapping(target = "state", constant = "PUBLISHED")
    @Mapping(target = "reviewStage", ignore = true)
    @Mapping(target = "revision", source = "revision")
    @Mapping(target = "sourceBinding", source = "version")
    PublishedDocumentVersionView toView(DocumentVersion version, long revision, Instant publishedAt);

    @Mapping(target = "targetKind", source = "sourceTargetKind")
    @Mapping(target = "targetRef", source = "sourceTargetRef")
    @Mapping(target = "headSha", source = "sourceSha")
    @Mapping(target = "comparisonSha", source = "sourceComparisonSha")
    @Mapping(target = "configRevision", source = "sourceConfigRevision")
    @Mapping(target = "capturedAt", source = "sourceCapturedAt")
    ReviewResponse.SourceBinding toSourceBinding(DocumentVersion version);
}
