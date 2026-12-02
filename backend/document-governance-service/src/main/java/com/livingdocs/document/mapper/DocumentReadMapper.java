package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.DocumentVersionDetailsView;
import com.livingdocs.document.dto.response.DocumentDraftCreatedResponse;
import com.livingdocs.document.entity.DocumentContentRevisionEntity;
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

    @Mapping(target = "versionId", source = "id")
    DocumentDraftCreatedResponse draftCreated(DocumentVersionEntity version);

    @Mapping(target = "versionId", source = "version.id")
    @Mapping(target = "revision", source = "version.revision")
    @Mapping(target = "createdAt", source = "version.createdAt")
    @Mapping(target = "contentRevisionNo", source = "content.revisionNo")
    @Mapping(target = "contentCreatedAt", source = "content.createdAt")
    DocumentVersionDetailsView version(DocumentVersionEntity version,
            DocumentContentRevisionEntity content);

    @Mapping(target = "documentId", source = "document.id")
    DocumentDetailsView document(DocumentEntity document, UUID workspaceId, UUID latestVersionId);
}
