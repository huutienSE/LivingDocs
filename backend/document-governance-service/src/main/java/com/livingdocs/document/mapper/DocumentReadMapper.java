package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.DocumentVersionSummary;
import com.livingdocs.document.entity.DocumentVersionEntity;
import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.entity.DocumentEntity;
import java.util.UUID;
import org.mapstruct.*;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface DocumentReadMapper {
    @Mapping(target = "versionId", source = "id")
    DocumentVersionSummary summary(DocumentVersionEntity row);

    @Mapping(target = "documentId", source = "document.id")
    DocumentDetailsView document(DocumentEntity document, UUID workspaceId, UUID latestVersionId);
}
