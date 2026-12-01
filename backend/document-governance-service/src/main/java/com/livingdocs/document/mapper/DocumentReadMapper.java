package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.entity.DocumentEntity;
import java.util.UUID;
import org.mapstruct.*;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface DocumentReadMapper {
    @Mapping(target = "documentId", source = "document.id")
    DocumentDetailsView document(DocumentEntity document, UUID workspaceId, UUID latestVersionId);
}
